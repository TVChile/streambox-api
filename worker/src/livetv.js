// "En vivo" (pedido del usuario, 04-11): canales en directo por m3u8 que se agregan desde la página /tv, como
// /mifuente pero para señales en vivo. Desde el 05-12 (pedido del usuario: «no debe ponerme limitación») se acepta
// cualquier enlace, también los de tipo IPTV: la REGLA 3 sigue valiendo para películas y series, no para los canales
// que el usuario agrega a mano en /tv. Se prueba que el m3u8 responda antes de guardarlo (1 petición, como un enlace de Mi fuente). El Worker no guarda cuentas ni gasta reproducciones.
//
// Consumo (REGLA 1): la lista vive en memoria 60 s (1 lectura de D1 por minuto por instancia, y solo si hay
// canales). Agregar: 1 petición de prueba + 1 escritura. Importar un M3U: 1 petición (la lista) + 1 escritura en
// lote; no se prueba canal por canal (serían cientos de peticiones), se prueba al reproducir.
// Editar un canal: 1 escritura (+1 petición de prueba si cambia el enlace). Reordenar: 1 lectura + 1 escritura por
// canal que cambia de lugar, en lote. Imagen de fondo (1.9.30+): subirla es
// 1 escritura en lote (live_images + image_ver); cada equipo la baja una vez (GET /v1/live/img/:id?v=…, 1 lectura,
// guardada en caché un año: la versión cambia al subir otra) y el Worker la guarda en memoria.
import { etagOf } from './cache.js';
import epgCfg from '../../epg/channels.json';

// Guía de un canal sin tvg-id (09-12, el usuario: «eso no debería pasar», tras quedar Mega 2 sin guía al cambiarle el
// enlace principal): la app empareja la guía por tvg-id o por un trozo de la dirección PRINCIPAL, así que al cambiar el
// enlace un canal podía quedar sin guía. Si el canal no tiene tvg-id, la API lo deduce, en este orden: su dirección
// principal (trozos de epg/channels.json → match), el tvg-id de un respaldo, la dirección de un respaldo y su nombre
// («Mega 2» = «mega2»). Vale para todas las apps ya instaladas (TV, celular, LG). Consumo: 0 lecturas ni
// subpeticiones; se calcula una vez por cada lectura de D1 (la lista ya armada queda en memoria).
const EPG_MATCH = Object.entries(epgCfg.match || {}).map(([id, m]) => ({
  tvg: (m.tvgId && m.tvgId[0]) || id,
  urlHas: m.urlHas || [],
  names: new Set([id, ...(m.tvgId || [])].map(normName)),
}));
function normName(s) {
  return String(s || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]/g, '');
}
function byUrl(u) {
  if (!u) return null;
  const e = EPG_MATCH.find((m) => m.urlHas.some((h) => h && u.includes(h)));
  return e ? e.tvg : null;
}
function guessTvg(r) {
  if (r.tvg_id) return r.tvg_id;
  if (/^sim:[a-z0-9-]{1,40}$/i.test(r.url || '')) return `sim-${r.url.slice(4).trim().toLowerCase()}`;
  const main = byUrl(r.url);
  if (main) return main;
  const backups = r.backups ? (safeJson(r.backups) || []) : [];
  const bt = backups.find((b) => b && b.tvgId);
  if (bt) return bt.tvgId;
  for (const b of backups) { const t = byUrl(b && b.url); if (t) return t; }
  const n = normName(r.name);
  const e = n && EPG_MATCH.find((m) => m.names.has(n));
  return e ? e.tvg : null;
}

const MEMO_MS = 60 * 1000;
let memo = { at: 0, rows: null };

async function channels(c, fresh = false) {
  if (!fresh && memo.rows && Date.now() - memo.at < MEMO_MS) return memo.rows;
  const { results } = await c.db.prepare('SELECT id, name, category, url, logo, logo_ver, tvg_id, image_ver, wlogo_ver, wsvg_ver, wsvg_src, description, resolved_url, resolved_at, drm, logo_flat, wlogo_scale, headers, volume, backups, hidden, load_bg FROM live_channels ORDER BY pos, id').all();
  memo = { at: Date.now(), rows: results };
  return results;
}

// GET /v1/live ya convertido a texto, con su huella (ETag, 17-11): la app guarda la lista en el equipo y la vuelve a
// pedir con If-None-Match; si no cambió nada, la respuesta es un 304 vacío (~0 KB en vez de ~14 KB comprimidos) y la
// app usa la guardada. El texto y la huella se arman UNA vez por cada lectura de D1 (misma lista en memoria = mismo
// texto), así que un 304 no gasta ni CPU de más ni lecturas. La huella sale del contenido: es la misma en todas las
// instancias de Cloudflare.
let listMemo = null;
export async function liveListText(c, origin = '') {
  const rows = await channels(c);
  if (listMemo && listMemo.rows === rows && listMemo.origin === origin) return listMemo;
  const text = JSON.stringify(await liveList(c, origin));
  listMemo = { rows, origin, text, etag: etagOf(text) };
  return listMemo;
}

// GET /v1/live: los canales para la app, agrupados por categoría
export async function liveList(c, origin = '') {
  // Los canales ocultos desde /tv (15-11) no llegan a la app; siguen guardados y se vuelven a mostrar desde /tv
  const rows = (await channels(c)).filter((r) => !r.hidden);
  const cats = [];
  const byCat = new Map();
  for (const r of rows) {
    const cat = r.category || 'General';
    if (!byCat.has(cat)) { byCat.set(cat, []); cats.push(cat); }
    byCat.get(cat).push({ id: r.id, name: r.name, category: cat, url: r.url, logo: logoUrl(c, r, origin), tvgId: guessTvg(r) });
  }
  return {
    categories: cats,
    channels: rows.map((r) => ({
      id: r.id, name: r.name, category: r.category || 'General', url: r.url,
      logo: logoUrl(c, r, origin), tvgId: guessTvg(r), image: imagePath(r), description: r.description || null,
      // Logo blanco (PNG con transparencia, subido en /tv): va arriba de la guía, al lado de "ESTÁS VIENDO"
      ...(r.wlogo_ver ? { whiteLogo: wlogoPath(r) } : {}),
      // El mismo logo blanco en vector (07-12): la app nueva lo dibuja al tamaño exacto (nítido en la pantalla de carga)
      ...(wsvgPath(r) ? { whiteLogoSvg: wsvgPath(r) } : {}),
      // Tamaño del logo blanco en % del normal (se elige por canal en /tv); solo si no es el normal
      ...(r.wlogo_ver && r.wlogo_scale && r.wlogo_scale !== 100 ? { whiteLogoScale: r.wlogo_scale } : {}),
      // Logo sin las esquinas redondeadas (la app las redondea por defecto; se elige por canal en /tv)
      ...(r.logo_flat ? { logoFlat: true } : {}),
      // Canales page:<url> (su m3u8 cambia de servidor): el último enlace que sacó una app, para que TODOS lo usen
      // al instante. La app lo refresca y vuelve a guardar si falla o si quedó muy viejo.
      ...(/^page:/i.test(r.url || '') ? { resolved: r.resolved_url || null, resolvedAt: r.resolved_at || 0 } : {}),
      // DRM del canal (ClearKey / Widevine / PlayReady), ya normalizado: la app lo usa al reproducir (LiveDrm.kt)
      ...(r.drm ? { drm: safeJson(r.drm) } : {}),
      // Cabeceras del video (Referer, Origin, User-Agent…): la app las manda en cada pedido de este canal (09-11)
      ...(r.headers ? { headers: safeJson(r.headers) } : {}),
      // Volumen del canal en % (25 a 300), para nivelar canales que suenan más fuerte o más bajo; solo si no es 100
      ...(r.volume && r.volume !== 100 ? { volume: r.volume } : {}),
      // Fondo de la carga sin imagen del programa (27-12): 'img' = la imagen de fondo del canal, '#a,#b' = degradado; sin nada, gris
      ...(r.load_bg ? { loadBg: r.load_bg } : {}),
      // Enlaces de respaldo, en orden (cada uno con su DRM y cabeceras): si el principal falla, la app sigue con estos
      ...(r.backups ? { backups: safeJson(r.backups) || [] } : {}),
    })),
  };
}

// Dirección de la imagen de fondo del canal (o null). Lleva la versión: al subir otra, cambia y los equipos la bajan
const imagePath = (r) => (r.image_ver ? `/v1/live/img/${r.id}?v=${r.image_ver}` : null);
// Lo mismo para el logo blanco del canal (PNG)
const wlogoPath = (r) => (r.wlogo_ver ? `/v1/live/wlogo/${r.id}?v=${r.wlogo_ver}` : null);
// Y su vector (SVG), solo si salió de ESE PNG (misma versión)
const wsvgPath = (r) => (r.wlogo_ver && r.wsvg_ver && r.wsvg_src === r.wlogo_ver ? `/v1/live/wsvg/${r.id}?v=${r.wsvg_ver}` : null);
// Logo SUBIDO del canal (09-11): le gana al logo por dirección. En /v1/live va como dirección COMPLETA (con la clave
// pública de la web, la misma de config.js), así la app lo carga como cualquier logo por dirección, sin versión nueva
const logoPath = (r) => (r.logo_ver ? `/v1/live/logo/${r.id}?v=${r.logo_ver}` : null);
const logoUrl = (c, r, origin) => {
  if (!r.logo_ver) return r.logo || null;
  const key = c.cfg?.apiKey ? `&key=${encodeURIComponent(c.cfg.apiKey)}` : '';
  return `${origin}${logoPath(r)}${key}`;
};

// GET /v1/live/img/:id?v=…: la imagen de fondo de un canal (en memoria hasta 40 imágenes, ~100 KB cada una).
// La memoria es de cada instancia del Worker: si se pide una versión distinta a la guardada (se subió otra imagen
// desde otra instancia), se vuelve a leer de D1. Antes se entregaba la vieja con la dirección nueva y quedaba en la
// caché del equipo un año (el usuario cambiaba la imagen y seguía la anterior). Solo se guarda en caché larga si la
// versión pedida es la que hay en D1.
// kind 'wlogo' (GET /v1/live/wlogo/:id?v=…): el logo blanco del canal, igual pero de la tabla live_wlogos.
// kind 'logo' (GET /v1/live/logo/:id?v=…): el logo normal SUBIDO del canal (tabla live_logos, 09-11).
const imgMemo = new Map(); // clave: "img:<id>" o "wlogo:<id>"
export async function liveImage(c, id, ver = 0, kind = 'img') {
  const key = `${kind}:${id}`;
  let img = imgMemo.get(key);
  if (!img || (ver && img.updated !== ver)) {
    const table = kind === 'wsvg' ? 'live_wsvgs' : kind === 'wlogo' ? 'live_wlogos' : kind === 'logo' ? 'live_logos' : 'live_images';
    const row = await c.db.prepare(`SELECT type, data, updated FROM ${table} WHERE id = ?`).bind(id).first();
    if (!row) { imgMemo.delete(key); return new Response('Sin imagen', { status: 404, headers: { 'Cache-Control': 'no-store' } }); }
    const bin = Uint8Array.from(atob(row.data), (ch) => ch.charCodeAt(0));
    img = { type: row.type, bin, updated: Number(row.updated) };
    imgMemo.delete(key);
    if (imgMemo.size >= 40) imgMemo.delete(imgMemo.keys().next().value);
    imgMemo.set(key, img);
  }
  const exact = ver && img.updated === ver;
  // Un SVG abierto en el navegador no puede correr nada (además se revisa al guardarlo)
  const svg = img.type === 'image/svg+xml' ? { 'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'", 'X-Content-Type-Options': 'nosniff' } : {};
  return new Response(img.bin, { headers: { 'Content-Type': img.type, 'Cache-Control': exact ? 'public, max-age=31536000, immutable' : 'no-cache', 'Access-Control-Allow-Origin': '*', ...svg } });
}

// SVG de un logo blanco (07-12): solo dibujo. Sin scripts, eventos, enlaces de afuera ni HTML adentro; hasta ~200 KB.
// Se guarda en base64 (como los PNG) para entregarlo con liveImage
function cleanSvg(v) {
  const s = String(v || '').replace(/^\uFEFF/, '').replace(/<\?xml[^>]*\?>/i, '').replace(/<!--[\s\S]*?-->/g, '').trim();
  if (!/^<svg[\s>]/i.test(s) || !/<\/svg>\s*$/i.test(s)) throw new Error('El archivo no es un SVG');
  if (s.length > 200_000) throw new Error('El SVG es muy grande (máximo ~200 KB)');
  if (/<(script|foreignObject|iframe|object|embed|image|use|a|!DOCTYPE|!ENTITY)[\s>]/i.test(s) || /\son\w+\s*=|javascript:|url\(\s*['"]?(?!#)/i.test(s))
    throw new Error('El SVG trae cosas que no son dibujo (scripts, imágenes o enlaces): guárdalo solo con las formas');
  const bytes = new TextEncoder().encode(s);
  let bin = ''; for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(bin);
}

// Tamaño del logo blanco: porcentaje entero de 25 a 200 (25 desde la 1.9.132: los logos muy anchos necesitan menos de 50) (100 = normal)
// Fondo de la pantalla de carga elegido en /tv: 'img', dos colores '#rrggbb,#rrggbb' o null (gris)
const loadBg = (v) => { const s = String(v || '').trim().toLowerCase(); return s === 'img' || /^#[0-9a-f]{6},#[0-9a-f]{6}$/.test(s) ? s : null; };
const wlScale = (v, def = 100) => { const n = Math.round(Number(v)); return Number.isFinite(n) && n > 0 ? Math.min(200, Math.max(25, n)) : def; };
// Volumen del canal: porcentaje entero de 25 a 300 (100 = normal)
const volPct = (v, def = 100) => { const n = Math.round(Number(v)); return Number.isFinite(n) && n > 0 ? Math.min(300, Math.max(25, n)) : def; };
const clean = (s, max = 200) => String(s || '').replace(/[\u0000-\u001f]/g, ' ').trim().slice(0, max);
// Descripción del canal (se muestra en la guía cuando no hay EPG): una o dos frases, hasta 300 letras
const cleanText = (s) => String(s || '').replace(/[\u0000-\u001f]+/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 300) || null;

// Canales de Mega (Mediastream): "mega:<id de la transmisión>" (p. ej. mega:631a1d95d3d77c082535e614 = Señal Mega 2).
// Su m3u8 lleva un token que vence, atado a la IP del que mira y solo para Chile: el Worker no puede sacarlo ni
// probarlo. Lo saca la app de Android al reproducir, desde la casa (Mega.kt). No es IPTV (REGLA 3). 0 peticiones.
const isMega = (url) => /^mega:[0-9a-f]{24}$/i.test(url);
// "page:<url>": canal cuyo m3u8 cambia de servidor cada tanto (p. ej. teleclasica.com). El Worker no puede resolverlo
// (puede ser http, certificado propio o depender de la red del usuario): la app busca el m3u8 actual al reproducir
// (LiveResolve.kt). No es IPTV. 0 peticiones en el Worker.
const isPage = (url) => /^page:https?:\/\/.+/i.test(url);
// "sim:<nombre>" (29-11): canal simulado 24/7 (p. ej. sim:heidi). Su grilla es un archivo de la web (/sim/<nombre>.json)
// y cada app calcula con su reloj qué capítulo va; el Worker no prueba nada (0 subpeticiones)
const isSim = (url) => /^sim:[a-z0-9-]{1,40}$/i.test(url);

// ---------- DRM de los canales (pedido del usuario, 06-11: ".mpd con keys, de todo tipo") ----------
// Acepta:
//   ClearKey en JSON:  {"keys":[{"kty":"oct","k":"…","kid":"…"}],"type":"temporary"}  (base64 o base64url)
//   ClearKey en hex:   kid:clave,kid:clave  (32 caracteres hex cada uno; separados por coma, espacio o salto de línea)
//   Servidor de licencias (ClearKey, Widevine o PlayReady): la dirección https://… en la 1.ª línea y, si hace falta,
//   cabeceras en las siguientes ("Nombre: valor").
// Se guarda normalizado: {type:"clearkey", keys:[{kid,k}]} (base64url sin relleno) o {type, license, headers}.
// Nota: la clave de la API es pública (va en config.js de la web), así que quien tenga la API puede leer estas claves.
const safeJson = (t) => { try { return JSON.parse(t); } catch { return null; } };
const toB64url = (bytes) => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const hexBytes = (h) => Uint8Array.from(h.match(/../g).map((x) => parseInt(x, 16)));
const normB64 = (v) => String(v || '').trim().replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const b64Len = (v) => {
  try { const t = v.replace(/-/g, '+').replace(/_/g, '/'); return atob(t + '='.repeat((4 - (t.length % 4)) % 4)).length; } catch { return -1; }
};

export function parseDrm(typeIn, textIn) {
  let text = String(textIn || '').trim();
  let type = String(typeIn || '').toLowerCase().trim();
  if (!text || type === 'none' || type === 'ninguno') return null;
  if (text.length > 8000) throw new Error('El DRM es demasiado largo');
  // Formato KODIPROP (listas de Kodi, pedido del usuario): líneas #KODIPROP:inputstream.adaptive.license_type=… y
  // license_key=…. Se saca el tipo y la clave (JSON de ClearKey, kid:clave o URL de licencia); el resto del parser
  // ya los entiende. license_key con cabeceras al final (…|Nombre=valor&Otra=valor) pasa a líneas "Nombre: valor".
  if (/#KODIPROP:/i.test(text)) {
    const lt = /#KODIPROP:inputstream\.adaptive\.license_type\s*=\s*(.+)$/im.exec(text);
    const lk = /#KODIPROP:inputstream\.adaptive\.license_key\s*=\s*(.+)$/im.exec(text);
    if (lt) {
      const t = lt[1].toLowerCase();
      type = /widevine/.test(t) ? 'widevine' : /playready/.test(t) ? 'playready' : 'clearkey';
    }
    if (lk) {
      let key = lk[1].trim();
      // URL de licencia con cabeceras pegadas (url|Header=valor&Header2=valor): se separan en líneas
      if (/^https?:\/\//i.test(key) && key.includes('|')) {
        const [u, hdrs] = key.split('|');
        key = u.trim() + hdrs.split('&').map((h) => '\n' + h.replace('=', ': ')).join('');
      }
      text = key;
    }
  }
  // Tipo detectado solo (pedido del usuario: "debería detectar qué DRM es"): claves (JSON o kid:clave) → ClearKey; un
  // servidor de licencias → por su dirección: "playready"/"rightsmanager" → PlayReady, "clearkey" → ClearKey, si no
  // Widevine (el que traen casi todos los equipos Android). Igual se puede forzar con "playready:https://…" etc.
  const forced = /^(clearkey|widevine|playready)\s*:\s*(https?:\/\/.*)$/is.exec(text);
  let body = text;
  if (forced) { type = forced[1].toLowerCase(); body = forced[2].trim(); }
  if (!type || type === 'auto') {
    if (/^https?:\/\//i.test(body)) {
      const first = body.split(/\r?\n/)[0].toLowerCase();
      type = /playready|rightsmanager/.test(first) ? 'playready' : /clearkey|clear-key/.test(first) ? 'clearkey' : 'widevine';
    } else type = 'clearkey';
  }
  if (!['clearkey', 'widevine', 'playready'].includes(type)) throw new Error('Tipo de DRM desconocido (usa ClearKey, Widevine o PlayReady)');
  // Servidor de licencias (cualquiera de los tres tipos)
  if (/^https?:\/\//i.test(body)) {
    const lines = body.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
    const license = lines.shift();
    if (!/^https?:\/\/\S+$/i.test(license)) throw new Error('Pon la dirección del servidor de licencias (https://…) en la primera línea');
    const headers = {};
    for (const l of lines) {
      const i = l.indexOf(':');
      if (i < 1) throw new Error(`Cabecera no válida: "${l.slice(0, 40)}" (escríbela como Nombre: valor)`);
      headers[l.slice(0, i).trim()] = l.slice(i + 1).trim();
    }
    return { type, license, headers };
  }
  if (type !== 'clearkey') throw new Error('Para Widevine o PlayReady pon la dirección del servidor de licencias (https://…)');
  const keys = [];
  if (text.startsWith('{') || text.startsWith('[')) {
    const j = safeJson(text);
    if (!j) throw new Error('El JSON de claves no es válido');
    for (const k of (Array.isArray(j) ? j : j.keys) || []) {
      const kid = normB64(k.kid), key = normB64(k.k);
      if (b64Len(kid) !== 16 || b64Len(key) !== 16) throw new Error('Una clave del JSON no tiene el largo correcto (16 bytes)');
      keys.push({ kid, k: key });
    }
  } else {
    // Pares kid:clave (32 hex : 32 hex). Se sacan de donde sea: ignora "--key", comas, saltos de línea y demás texto
    // alrededor (1.9.x, pedido del usuario: pegar la salida de una herramienta con "--key kid:clave" debe funcionar)
    const re = /([0-9a-f]{32}):([0-9a-f]{32})/ig;
    let m;
    while ((m = re.exec(text))) keys.push({ kid: toB64url(hexBytes(m[1])), k: toB64url(hexBytes(m[2])) });
    if (!keys.length) throw new Error('No encontré claves: escribe kid:clave en hexadecimal (32 caracteres cada uno)');
  }
  if (!keys.length) throw new Error('No encontré claves');
  if (keys.length > 50) throw new Error('Son demasiadas claves (máximo 50)');
  return { type: 'clearkey', keys };
}

function validUrl(url) {
  if (/^mega:/i.test(url)) {
    if (!isMega(url)) throw new Error('Para Mega escribe mega: y el id de la transmisión (24 letras y números), p. ej. mega:631a1d95d3d77c082535e614');
    return null;
  }
  if (/^sim:/i.test(url)) {
    if (!isSim(url)) throw new Error('Para un canal simulado escribe sim: y su nombre, p. ej. sim:heidi');
    return null;
  }
  if (/^page:/i.test(url)) {
    if (!isPage(url)) throw new Error('Para un canal que cambia de servidor escribe page: y la dirección de la página, p. ej. page:http://teleclasica.com/');
    return null;
  }
  let u;
  try { u = new URL(url); } catch { throw new Error('Pega un enlace completo (https://…)'); }
  if (!/^https?:$/.test(u.protocol) || url.length > 2000) throw new Error('El enlace debe empezar con https:// o http://');
  return u;
}

// Cabeceras del video de un canal (09-11, pedido del usuario: «¿existe para poner Referer?»). Acepta, una por línea:
//   «Referer: https://…», «User-Agent=…», las de las listas M3U «#EXTVLCOPT:http-referrer=…», «http-user-agent=…»,
//   «http-origin=…», o un JSON {"Referer":"…"} (#EXTHTTP). Devuelve un objeto con nombres normales o null. Hasta 8,
//   sin saltos de línea; no se aceptan las que manejan la conexión (Host, Content-Length…).
const HEADER_NAMES = { referer: 'Referer', referrer: 'Referer', 'http-referrer': 'Referer', 'http-referer': 'Referer',
  'user-agent': 'User-Agent', 'http-user-agent': 'User-Agent', useragent: 'User-Agent', origin: 'Origin', 'http-origin': 'Origin',
  cookie: 'Cookie', authorization: 'Authorization' };
const HEADER_BLOCK = /^(host|content-length|connection|transfer-encoding|range|accept-encoding)$/i;
export function parseHeaders(input) {
  if (input == null) return null;
  const out = {};
  const put = (k, v) => {
    let name = String(k || '').trim().replace(/^#EXTVLCOPT:/i, '');
    const value = String(v ?? '').replace(/[\r\n]+/g, ' ').trim().replace(/^["']|["']$/g, '');
    if (!name || !value) return;
    name = HEADER_NAMES[name.toLowerCase()] || name.replace(/(^|-)([a-z])/g, (_, a, b) => a + b.toUpperCase());
    if (!/^[A-Za-z0-9-]{1,40}$/.test(name) || HEADER_BLOCK.test(name) || /^http-/i.test(name)) return;
    if (Object.keys(out).length < 8) out[name] = value.slice(0, 500);
  };
  if (typeof input === 'object') { for (const [k, v] of Object.entries(input)) put(k, v); }
  else {
    const text = String(input).trim();
    if (!text) return null;
    const json = text.replace(/^#EXTHTTP:/i, '');
    if (json.startsWith('{')) { try { for (const [k, v] of Object.entries(JSON.parse(json))) put(k, v); } catch { /* no era JSON */ } }
    else {
      // Una por línea; el «&» solo separa en la forma «Nombre=valor&Nombre=valor» (no dentro de «Referer: …?a=1&b=2»)
      const parts = text.split(/\r?\n/).flatMap((ln) => (/^\s*(#EXTVLCOPT:|[A-Za-z0-9-]+\s*:)/i.test(ln) ? [ln] : ln.split(/&(?=[A-Za-z][A-Za-z0-9-]*=)/)));
      for (const line of parts) {
        const l = line.trim().replace(/^#EXTVLCOPT:/i, '');
        const m = /^([A-Za-z0-9-]+)\s*[:=]\s*(.+)$/.exec(l);
        if (m) put(m[1], m[2]);
      }
    }
  }
  return Object.keys(out).length ? out : null;
}
// «enlace|Referer=…&User-Agent=…» (forma de Kodi/algunas listas): separa el enlace de sus cabeceras
function splitPipe(url) {
  const i = String(url || '').indexOf('|');
  return i < 0 ? { url, headers: null } : { url: url.slice(0, i).trim(), headers: parseHeaders(url.slice(i + 1)) };
}
const mergeHeaders = (...hs) => { const o = Object.assign({}, ...hs.filter(Boolean)); return Object.keys(o).length ? o : null; };

// Enlaces de respaldo de un canal (pedido del usuario, 09-11): hasta 4, en orden. Cada uno: { url, drm?, headers?, tvgId? }
// (tvgId: la guía del respaldo, si es otra señal con otra programación; sin él, usa la del canal)
// (url como el principal: m3u8, mpd, page:… o mega:…; drm y cabeceras en el mismo formato que los del canal). Solo se
// valida el formato; no se prueban: se prueban al reproducir. Devuelve el JSON o null.
const MAX_BACKUPS = 4;
function parseBackups(list, mainUrl) {
  if (!Array.isArray(list)) return null;
  const out = [];
  const seen = new Set([mainUrl]);
  for (const [i, b] of list.entries()) {
    const piped = splitPipe(clean(b?.url, 2500));
    const url = clean(piped.url, 2000);
    if (!url) continue;
    const n = i + 1;
    try { validUrl(url); } catch (e) { throw new Error(`Respaldo ${n}: ${e.message}`); }
    if (seen.has(url)) continue; // repetido (o igual al principal)
    seen.add(url);
    let drm;
    try { drm = typeof b.drm === 'object' && b.drm ? b.drm : parseDrm('', b.drm); } catch (e) { throw new Error(`Respaldo ${n}: ${e.message}`); }
    const headers = mergeHeaders(piped.headers, parseHeaders(b.headers));
    const tvgId = clean(b.tvgId, 120);
    out.push({ url, ...(drm ? { drm } : {}), ...(headers ? { headers } : {}), ...(tvgId ? { tvgId } : {}) });
    if (out.length > MAX_BACKUPS) throw new Error(`Son demasiados respaldos (máximo ${MAX_BACKUPS})`);
  }
  return out.length ? JSON.stringify(out) : null;
}

async function nextPos(c) {
  const row = await c.db.prepare('SELECT MAX(pos) AS m FROM live_channels').first();
  return (row?.m || 0) + 1;
}

// Una línea #EXTINF de un M3U: #EXTINF:-1 tvg-id="x" tvg-logo="y" group-title="z",Nombre
function parseExtinf(line) {
  const attr = (n) => (new RegExp(`${n}="([^"]*)"`, 'i').exec(line)?.[1] || '').trim();
  const name = (line.split(',').slice(1).join(',') || '').trim();
  return { name, tvgId: attr('tvg-id'), logo: attr('tvg-logo'), category: attr('group-title') };
}

const actions = {
  // Ocultar o mostrar un canal en la app (15-11, pedido del usuario). 1 escritura
  async setHidden(c, body) {
    const id = Number(body.id);
    const hidden = body.hidden ? 1 : 0;
    const r = await c.db.prepare('UPDATE live_channels SET hidden = ? WHERE id = ?').bind(hidden, id).run();
    if (!r.meta?.changes) throw new Error('Ese canal ya no existe');
    memo.at = 0;
    return { ok: true, hidden: !!hidden };
  },

  async state(c) {
    return { channels: (await channels(c, true)).map((r) => ({ ...r, drm: r.drm ? safeJson(r.drm) : null, image: imagePath(r), whiteLogo: wlogoPath(r), whiteLogoSvg: wsvgPath(r), upLogo: logoPath(r), headers: r.headers ? safeJson(r.headers) : null, backups: r.backups ? safeJson(r.backups) || [] : [] })) };
  },

  // Agregar un canal (se prueba que responda como video). 1 petición + 1 escritura
  async add(c, body) {
    const piped = splitPipe(clean(body.url, 2500));
    const url = clean(piped.url, 2000);
    validUrl(url);
    const headers = mergeHeaders(piped.headers, parseHeaders(body.headers));
    const name = clean(body.name, 120);
    if (!name) throw new Error('Ponle un nombre al canal');
    // No se prueba el enlace: solo se valida el formato (solo el formato, en validUrl) y se guarda (pedido del
    // usuario, 06-11: "que la web no pruebe y agregue, solo agregue"). Se verifica al reproducir en la app.
    const drm = parseDrm(body.drmType, body.drm);
    const backups = parseBackups(body.backups, url);
    const info = await c.db
      .prepare('INSERT INTO live_channels (name, category, url, logo, tvg_id, pos, added, description, drm, logo_flat, wlogo_scale, headers, volume, backups, load_bg) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)')
      .bind(name, clean(body.category, 60) || 'General', url, clean(body.logo, 500) || null, clean(body.tvgId, 120) || null, await nextPos(c), Date.now(), cleanText(body.description), drm ? JSON.stringify(drm) : null, body.logoFlat ? 1 : 0, wlScale(body.wlogoScale), headers ? JSON.stringify(headers) : null, volPct(body.volume), backups, loadBg(body.loadBg))
      .run();
    memo.at = 0;
    return {
      ok: true,
      id: info.meta?.last_row_id,
      warning: isSim(url) ? 'Canal simulado 24/7: solo en la app de Android (1.9.298 o más nueva).' : isMega(url) ? 'Canal de Mega: solo se ve en la app de Android (1.9.60 o más nueva) y desde Chile.' : isPage(url) ? 'Canal que cambia de servidor: la app (1.9.68 o más nueva) busca el enlace actual al reproducir. En la web no funciona.' : url.startsWith('http:') ? 'Es http: la app lo reproduce directo, pero la web tiene que pasarlo por el proxy (gasta). Si hay versión https, mejor usa esa.' : null,
    };
  },

  // Importar una lista M3U (muchos canales de una vez). No se prueba uno por uno (serían cientos de peticiones):
  // se prueban al reproducir. 1 petición (la lista) + 1 escritura en lote
  async importM3u(c, body) {
    const src = clean(body.url, 2000);
    validUrl(src);
    const res = await fetch(src, { headers: { 'User-Agent': 'VLC/3.0' }, signal: AbortSignal.timeout(15000) }).catch(() => null);
    if (!res || !res.ok) throw new Error('No pude leer la lista M3U (no respondió)');
    const text = await res.text();
    if (!/#EXTM3U|#EXTINF/i.test(text)) throw new Error('Eso no parece una lista M3U');
    const lines = text.split(/\r?\n/);
    const found = [];
    const seenInList = new Set();
    let meta = null;
    let iptv = 0;
    let opts = []; // cabeceras del canal que viene (#EXTVLCOPT:http-referrer=…, #EXTHTTP:{…}), 09-11
    for (const line of lines) {
      const t = line.trim();
      if (t.startsWith('#EXTINF')) { meta = parseExtinf(t); opts = []; }
      else if (/^#EXTVLCOPT:http-/i.test(t) || /^#EXTHTTP:/i.test(t)) opts.push(t);
      else if (t && !t.startsWith('#')) {
        const piped = splitPipe(t);
        const u = piped.url;
        if (/^https?:\/\//i.test(u)) {
          if (!seenInList.has(u)) {
            seenInList.add(u);
            const headers = mergeHeaders(...opts.map((o) => parseHeaders(o)), piped.headers);
            found.push({ name: meta?.name || u, category: meta?.category || 'General', url: u, logo: meta?.logo || null, tvgId: meta?.tvgId || null, headers });
          }
        }
        meta = null; opts = [];
      }
    }
    if (!found.length) throw new Error('La lista no trae canales válidos ');
    // Tope para no pasarse (REGLA 1): hasta 400 canales por importación
    const list = found.slice(0, 400);
    // Mismo canal varias veces en la lista (mismo nombre): el primero queda de principal y los demás de respaldo, en
    // orden (hasta 4; pedido del usuario, 09-11). Así si uno falla, la app sigue con el otro
    const byName = new Map();
    const grouped = [];
    for (const ch of list) {
      const key = String(ch.name || '').trim().toLowerCase().replace(/\s+/g, ' ');
      const first = key && byName.get(key);
      if (first) { if (first.backups.length < MAX_BACKUPS) first.backups.push({ url: ch.url, ...(ch.headers ? { headers: ch.headers } : {}) }); continue; }
      const g = { ...ch, backups: [] };
      if (key) byName.set(key, g);
      grouped.push(g);
    }
    // No duplicar por URL: los que ya están se saltan
    const have = new Set((await channels(c, true)).map((r) => r.url));
    const nuevos = grouped.filter((ch) => !have.has(ch.url));
    let pos = await nextPos(c);
    const now = Date.now();
    const stmts = nuevos.map((ch) =>
      c.db.prepare('INSERT INTO live_channels (name, category, url, logo, tvg_id, pos, added, headers, backups) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)')
        .bind(clean(ch.name, 120) || 'Canal', clean(ch.category, 60) || 'General', ch.url, clean(ch.logo, 500) || null, clean(ch.tvgId, 120) || null, pos++, now, ch.headers ? JSON.stringify(ch.headers) : null, ch.backups.length ? JSON.stringify(ch.backups) : null),
    );
    for (let i = 0; i < stmts.length; i += 50) await c.db.batch(stmts.slice(i, i + 50));
    memo.at = 0;
    const joined = list.length - grouped.length;
    return { ok: true, added: nuevos.length, skipped: grouped.length - nuevos.length, iptv, joined };
  },

  // Editar un canal (nombre, categoría, enlace y logo). Si cambia el enlace se vuelve a probar. 1 escritura
  async update(c, body) {
    const id = Number(body.id);
    const cur = (await channels(c, true)).find((r) => r.id === id);
    if (!cur) throw new Error('Ese canal ya no existe');
    const name = clean(body.name, 120);
    if (!name) throw new Error('Ponle un nombre al canal');
    const piped = splitPipe(clean(body.url, 2500));
    const url = clean(piped.url, 2000) || cur.url;
    let warning = null;
    if (url !== cur.url) {
      validUrl(url); // solo formato; no se prueba el enlace
      if (url.startsWith('http:')) warning = 'Es http: la app lo reproduce directo, pero la web tiene que pasarlo por el proxy (gasta). Si hay versión https, mejor usa esa.';
    }
    // DRM: si el formulario lo manda, se reemplaza (vacío = sin DRM); si no lo manda, queda como estaba
    const drm = body.drm === undefined ? cur.drm : (parseDrm(body.drmType, body.drm) ? JSON.stringify(parseDrm(body.drmType, body.drm)) : null);
    // tvg-id (para emparejar con la guía EPG): si el formulario lo manda, se reemplaza (vacío = sin tvg-id)
    const tvgId = body.tvgId === undefined ? (cur.tvg_id || null) : (clean(body.tvgId, 120) || null);
    // Logo sin redondear: si el formulario lo manda, se reemplaza; si no, queda como estaba
    const logoFlat = body.logoFlat === undefined ? (cur.logo_flat ? 1 : 0) : (body.logoFlat ? 1 : 0);
    // Tamaño del logo blanco: si el formulario lo manda, se reemplaza; si no, queda como estaba
    const wscale = body.wlogoScale === undefined ? wlScale(cur.wlogo_scale) : wlScale(body.wlogoScale);
    // Volumen del canal: si el formulario lo manda, se reemplaza; si no, queda como estaba
    const vol = body.volume === undefined ? volPct(cur.volume) : volPct(body.volume);
    const lbg = body.loadBg === undefined ? (cur.load_bg || null) : loadBg(body.loadBg);
    // Respaldos: si el formulario los manda, se reemplazan (lista vacía = sin respaldos); si no, quedan como estaban
    const backups = body.backups === undefined ? (cur.backups || null) : parseBackups(body.backups, url);
    // Cabeceras del video: si el formulario las manda, se reemplazan (vacío = sin cabeceras); si no, quedan como estaban
    const hdrs = body.headers === undefined && !piped.headers ? (cur.headers || null)
      : (() => { const h = mergeHeaders(piped.headers, parseHeaders(body.headers)); return h ? JSON.stringify(h) : null; })();
    // Si cambió el enlace principal (p. ej. un respaldo pasó a principal, 12-11), el m3u8 extraído de un page: era del
    // enlace viejo: se borra (la app saca el del nuevo al reproducirlo)
    const same = url === cur.url;
    await c.db.prepare('UPDATE live_channels SET name = ?, category = ?, url = ?, logo = ?, tvg_id = ?, description = ?, drm = ?, logo_flat = ?, wlogo_scale = ?, headers = ?, volume = ?, backups = ?, load_bg = ?, resolved_url = ?, resolved_at = ? WHERE id = ?')
      .bind(name, clean(body.category, 60) || 'General', url, clean(body.logo, 500) || null, tvgId, cleanText(body.description), drm || null, logoFlat, wscale, hdrs, vol, backups, lbg, same ? (cur.resolved_url || null) : null, same ? (cur.resolved_at || 0) : 0, id).run();
    memo.at = 0;
    return { ok: true, warning };
  },

  // Volumen parejo: quitado el 17-11 (pedido del usuario: «quita lo de medir volumen… que se ahorre esos recursos»).
  // Las apps viejas que aún manden `loud` reciben un error y no se escribe nada

  // Imagen de fondo del canal: llega ya achicada por el navegador (data:image/jpeg;base64,…). Tope 400 KB
  async setImage(c, body) {
    const id = Number(body.id);
    const m = /^data:(image\/(?:jpeg|webp|png));base64,([A-Za-z0-9+/=]+)$/.exec(String(body.data || ''));
    if (!m) throw new Error('La imagen debe ser JPG, PNG o WebP');
    if (m[2].length > 560_000) throw new Error('La imagen es muy grande (máximo ~400 KB)');
    if (!(await channels(c, true)).some((r) => r.id === id)) throw new Error('Ese canal ya no existe');
    const now = Date.now();
    await c.db.batch([
      c.db.prepare('INSERT OR REPLACE INTO live_images (id, type, data, updated) VALUES (?, ?, ?, ?)').bind(id, m[1], m[2], now),
      c.db.prepare('UPDATE live_channels SET image_ver = ? WHERE id = ?').bind(now, id),
    ]);
    imgMemo.delete(`img:${id}`);
    memo.at = 0;
    return { ok: true, image: `/v1/live/img/${id}?v=${now}` };
  },

  async removeImage(c, body) {
    const id = Number(body.id);
    await c.db.batch([
      c.db.prepare('DELETE FROM live_images WHERE id = ?').bind(id),
      c.db.prepare('UPDATE live_channels SET image_ver = NULL WHERE id = ?').bind(id),
    ]);
    imgMemo.delete(`img:${id}`);
    memo.at = 0;
    return { ok: true };
  },

  // Logo normal SUBIDO (pedido del usuario, 09-11): PNG, WebP o JPEG ya achicado por el navegador (data:…;base64,…;
  // tope ~150 KB). Le gana al logo por dirección. 1 escritura en lote; cada equipo lo baja una vez (lleva versión).
  async setLogo(c, body) {
    const id = Number(body.id);
    const m = /^data:(image\/(?:png|webp|jpeg));base64,([A-Za-z0-9+/=]+)$/.exec(String(body.data || ''));
    if (!m) throw new Error('El logo debe ser una imagen PNG, WebP o JPG');
    if (m[2].length > 210_000) throw new Error('El logo es muy grande (máximo ~150 KB)');
    if (!(await channels(c, true)).some((r) => r.id === id)) throw new Error('Ese canal ya no existe');
    const now = Date.now();
    await c.db.batch([
      c.db.prepare('INSERT OR REPLACE INTO live_logos (id, type, data, updated) VALUES (?, ?, ?, ?)').bind(id, m[1], m[2], now),
      c.db.prepare('UPDATE live_channels SET logo_ver = ? WHERE id = ?').bind(now, id),
    ]);
    imgMemo.delete(`logo:${id}`);
    memo.at = 0;
    return { ok: true, upLogo: `/v1/live/logo/${id}?v=${now}` };
  },

  async removeLogo(c, body) {
    const id = Number(body.id);
    await c.db.batch([
      c.db.prepare('DELETE FROM live_logos WHERE id = ?').bind(id),
      c.db.prepare('UPDATE live_channels SET logo_ver = NULL WHERE id = ?').bind(id),
    ]);
    imgMemo.delete(`logo:${id}`);
    memo.at = 0;
    return { ok: true };
  },

  // Logo blanco del canal (pedido del usuario, 07-11): PNG con transparencia, ya achicado por el navegador
  // (data:image/png;base64,…; tope ~150 KB). 1 escritura en lote; cada equipo lo baja una vez (lleva versión).
  async setWhiteLogo(c, body) {
    const id = Number(body.id);
    const m = /^data:image\/png;base64,([A-Za-z0-9+/=]+)$/.exec(String(body.data || ''));
    if (!m) throw new Error('El logo debe ser PNG (con fondo transparente)');
    if (m[1].length > 210_000) throw new Error('El logo es muy grande (máximo ~150 KB)');
    if (!(await channels(c, true)).some((r) => r.id === id)) throw new Error('Ese canal ya no existe');
    // Subido como SVG (07-12): el navegador manda además el PNG (para las versiones viejas de la app)
    const svg = body.svg ? cleanSvg(body.svg) : null;
    const now = Date.now();
    await c.db.batch([
      c.db.prepare('INSERT OR REPLACE INTO live_wlogos (id, type, data, updated) VALUES (?, ?, ?, ?)').bind(id, 'image/png', m[1], now),
      c.db.prepare('UPDATE live_channels SET wlogo_ver = ?, wsvg_ver = ?, wsvg_src = ? WHERE id = ?').bind(now, svg ? now : null, svg ? now : null, id),
      ...(svg ? [c.db.prepare('INSERT OR REPLACE INTO live_wsvgs (id, type, data, updated) VALUES (?, ?, ?, ?)').bind(id, 'image/svg+xml', svg, now)] : []),
    ]);
    imgMemo.delete(`wlogo:${id}`); imgMemo.delete(`wsvg:${id}`);
    memo.at = 0;
    return { ok: true, whiteLogo: `/v1/live/wlogo/${id}?v=${now}` };
  },

  // El vector de un logo blanco ya subido como PNG (07-12): lo calca scripts/wlogo-svg.py (en GitHub, en cada vuelta
  // del cron, solo los que falten). ver = la versión del PNG calcado: si mientras tanto se subió otro, no se guarda.
  // 1 escritura en lote por logo, una sola vez.
  async setWhiteLogoSvg(c, body) {
    const id = Number(body.id), ver = Number(body.ver);
    const svg = cleanSvg(body.svg);
    const row = (await channels(c, true)).find((r) => r.id === id);
    if (!row) throw new Error('Ese canal ya no existe');
    if (!ver || row.wlogo_ver !== ver) throw new Error('El logo blanco cambió: hay que calcar el nuevo');
    // Versión propia del SVG (07-12): si se cambia (p. ej. por el oficial) los equipos lo vuelven a bajar
    const now = Math.max(Date.now(), (row.wsvg_ver || 0) + 1);
    await c.db.batch([
      c.db.prepare('INSERT OR REPLACE INTO live_wsvgs (id, type, data, updated) VALUES (?, ?, ?, ?)').bind(id, 'image/svg+xml', svg, now),
      c.db.prepare('UPDATE live_channels SET wsvg_ver = ?, wsvg_src = ? WHERE id = ?').bind(now, ver, id),
    ]);
    imgMemo.delete(`wsvg:${id}`);
    memo.at = 0;
    return { ok: true, whiteLogoSvg: `/v1/live/wsvg/${id}?v=${now}` };
  },

  async removeWhiteLogo(c, body) {
    const id = Number(body.id);
    await c.db.batch([
      c.db.prepare('DELETE FROM live_wlogos WHERE id = ?').bind(id),
      c.db.prepare('DELETE FROM live_wsvgs WHERE id = ?').bind(id),
      c.db.prepare('UPDATE live_channels SET wlogo_ver = NULL, wsvg_ver = NULL, wsvg_src = NULL WHERE id = ?').bind(id),
    ]);
    imgMemo.delete(`wlogo:${id}`); imgMemo.delete(`wsvg:${id}`);
    memo.at = 0;
    return { ok: true };
  },

  async remove(c, body) {
    const id = Number(body.id);
    await c.db.batch([
      c.db.prepare('DELETE FROM live_channels WHERE id = ?').bind(id),
      c.db.prepare('DELETE FROM live_images WHERE id = ?').bind(id),
      c.db.prepare('DELETE FROM live_wlogos WHERE id = ?').bind(id),
      c.db.prepare('DELETE FROM live_wsvgs WHERE id = ?').bind(id),
      c.db.prepare('DELETE FROM live_logos WHERE id = ?').bind(id),
    ]);
    imgMemo.delete(`img:${id}`); imgMemo.delete(`wlogo:${id}`); imgMemo.delete(`logo:${id}`); imgMemo.delete(`wsvg:${id}`);
    memo.at = 0;
    return { ok: true };
  },

  // La app guarda el m3u8 actual de un canal page:<url> (ya comprobado que reproduce) para todos los usuarios.
  // Debe ser http(s). 1 escritura, solo cuando cambia.
  async resolved(c, body) {
    const id = Number(body.id);
    const url = clean(body.url, 2000);
    const cur = (await channels(c, true)).find((r) => r.id === id);
    if (!cur) throw new Error('Ese canal ya no existe');
    if (!/^page:/i.test(cur.url || '')) throw new Error('Ese canal no es de tipo page:');
    let u; try { u = new URL(url); } catch { throw new Error('Enlace no válido'); }
    if (!/^https?:$/.test(u.protocol)) throw new Error('El enlace debe ser http(s)');
    // No escribir si no cambió (REGLA 6)
    if (cur.resolved_url === url) {
      await c.db.prepare('UPDATE live_channels SET resolved_at = ? WHERE id = ?').bind(Date.now(), id).run();
    } else {
      await c.db.prepare('UPDATE live_channels SET resolved_url = ?, resolved_at = ? WHERE id = ?').bind(url, Date.now(), id).run();
    }
    memo.at = 0;
    return { ok: true };
  },

  // Reordenar los canales desde /tv (pedido del usuario, 09-11): `ids` en el nuevo orden (todos los canales). La app
  // los muestra y numera en este orden (número = posición). Solo se escriben los que cambian de lugar (REGLA 6): mover
  // un canal de la posición 9 a la 2 son 8 escrituras, en un lote. Otras instancias del Worker lo ven en ≤ 60 s.
  async reorder(c, body) {
    const ids = Array.isArray(body.ids) ? body.ids.map(Number) : [];
    const { results } = await c.db.prepare('SELECT id, pos FROM live_channels').all();
    const cur = new Map(results.map((r) => [r.id, r.pos]));
    if (ids.length !== cur.size || new Set(ids).size !== ids.length || ids.some((id) => !cur.has(id))) {
      throw new Error('La lista de canales cambió mientras ordenabas: recarga la página e inténtalo de nuevo');
    }
    const updates = [];
    ids.forEach((id, i) => { if (cur.get(id) !== i + 1) updates.push(c.db.prepare('UPDATE live_channels SET pos = ? WHERE id = ?').bind(i + 1, id)); });
    for (let i = 0; i < updates.length; i += 100) await c.db.batch(updates.slice(i, i + 100));
    memo.at = 0;
    return { ok: true, changed: updates.length };
  },

  async clear(c) {
    await c.db.batch([c.db.prepare('DELETE FROM live_channels'), c.db.prepare('DELETE FROM live_images'), c.db.prepare('DELETE FROM live_wlogos'), c.db.prepare('DELETE FROM live_wsvgs'), c.db.prepare('DELETE FROM live_logos')]);
    imgMemo.clear();
    memo.at = 0;
    return { ok: true };
  },
};

// POST /v1/tv { action, ... }
export async function liveAdmin(c, body) {
  const fn = actions[body?.action];
  if (!fn) return { status: 400, body: { error: { code: 'bad_action', message: 'Acción desconocida' } } };
  try {
    return { status: 200, body: await fn(c, body) };
  } catch (err) {
    return { status: 400, body: { error: { code: 'failed', message: err.name === 'TimeoutError' ? 'El servidor tardó demasiado' : err.message } } };
  }
}
