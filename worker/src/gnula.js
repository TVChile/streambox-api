// GnulaHD (ww3.gnulahd.nu), pedido del usuario 12-11: películas, series y anime en latino hasta 1080p. No es addon
// Stremio. Sin cuenta ni clave. Cada título trae sus servidores por idioma (Latino / Subtitulado / Castellano);
// solo cuenta el LATINO (como NetMirror y VidRift: castellano no, subtitulado no).
//
// Cómo se llega al video (sin protección contra bots; probado el 12-11 con Interestelar):
//   1. TMDB /find (es-MX) → nombre en latino, año e imágenes del título (caché 30 días)
//   2. Buscador de GnulaHD (/?s=nombre) → tarjetas con año; la ficha se confirma porque usa las MISMAS imágenes de
//      TMDB (fondo o póster), así no se confunde con otro título del mismo nombre
//   3. La ficha: una película trae _gnrdPid/_gnrdTok; una serie trae TODOS sus episodios con data-id/data-t
//   4. /wp-json/gnrd/v1/player?id=…&t=… → { langs: [{ label, servers: [{ src }] }] } ofuscado (XOR con 4 bytes)
//   5. Servidores: Vidara (1080p; su enlace lleva la IP de quien lo pide → lo saca el TELÉFONO, Gnula.kt) y
//      Savefiles (720p; enlace "libre" i=0.0, vale 12 h desde cualquier red → lo puede sacar el Worker).
//
// Consumo (REGLA 1):
//   - Verificación (verify.js), solo si ninguna otra fuente confirmó el título: TMDB 1 + búsqueda 1 (2 si hay que
//     buscar por el nombre original) + ficha 1 + servidores 1 + enlace 1 + lista m3u8 1 = 6 subpeticiones la 1.ª
//     vez; con la ficha ya ubicada (caché), 4. 1 escritura de caché por título (dónde está en GnulaHD).
//   - Play: 0 subpeticiones si GnulaHD no lo tiene (caché). Si lo tiene, solo cuando le toca: ficha (en caché 1 día)
//     + servidores 1; para la app nueva (gn=1) nada más (Vidara/Savefiles los pide el teléfono: 1-2 peticiones);
//     para la app vieja, el Worker saca el de Savefiles (+2). 0 reproducciones de cuentas.
//   - Nunca se guarda su enlace (lleva token y vence: regla 12b). La web no lo usa (Savefiles sin CORS conocido:
//     pasaría por el proxy, caro, regla 13b).
import { normalize } from './text.js';
import { tmdbGet } from './catalog.js';

export const GNULA_ID = 'gnula';
const DAY = 86400000;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
const TIMEOUT = 8000;
const POOL = { id: GNULA_ID, name: 'GnulaHD', available: true };
const SRC = { id: GNULA_ID, available: true, limit() {}, recovered() {} };

async function get(url, referer, accept = 'text/html') {
  const res = await fetch(url, { headers: { 'User-Agent': UA, Referer: referer, Accept: accept, 'Accept-Language': 'es-419,es;q=0.9' }, signal: AbortSignal.timeout(TIMEOUT) });
  if (!res.ok) throw new Error(`HTTP ${res.status} en ${new URL(url).host}${res.headers.get('cf-mitigated') ? ' (desafío anti-bots)' : ''}`);
  return res.text();
}

// Últimos errores (para /v1/status): 1 lectura + 1 escritura por error, nada si funciona
const ERR_KEY = 'gnula:errors';
async function noteError(c, title, msg) {
  const prev = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  await c.cache.set(ERR_KEY, [{ at: new Date().toISOString(), title, error: String(msg).slice(0, 1500) }, ...prev].slice(0, 10), 7 * DAY);
}

// ---------- 1-2. Dónde está el título en GnulaHD ----------

// Nombre en latino, nombre original, año e imágenes de TMDB (1 subpetición, 30 días)
async function tmdbInfo(c, type, imdbId) {
  if (!c.cfg.tmdbKey) return null;
  return c.cache.swr(`gnula:tmdb2:${type}:${imdbId}`, 30 * DAY, async () => {
    const field = type === 'series' ? 'tv_results' : 'movie_results';
    const d = await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
    if (!d) throw new Error('TMDB no respondió'); // no se guarda como «no existe»
    const r = d[field]?.[0];
    if (!r) return null;
    const date = r.release_date || r.first_air_date || '';
    const img = (p) => (p ? p.replace(/^\//, '').replace(/\.\w+$/, '') : null);
    return { name: r.title || r.name || '', original: r.original_title || r.original_name || '', year: Number(date.slice(0, 4)) || null, images: [img(r.backdrop_path), img(r.poster_path)].filter(Boolean) };
  }, 60 * DAY);
}

// Tarjetas del buscador: { url, title, year, langs }
export function parseCards(html) {
  const out = [];
  for (const m of html.matchAll(/<a class="gnrd-card" href="([^"]+)" title="([^"]+)">([\s\S]*?)<\/a>/g)) {
    const year = Number(/<div class="gnrd-card-metaline">[\s\S]*?<span>((?:19|20)\d\d)<\/span>/.exec(m[3])?.[1]) || null;
    const langs = [...m[3].matchAll(/class="gnrd-lang"[^>]*>([^<]+)</g)].map((x) => x[1].trim().toUpperCase());
    out.push({ url: m[1], title: decode(m[2]), year, langs });
  }
  return out;
}

const decode = (s) => s.replace(/&amp;/g, '&').replace(/&#0?39;|&#8217;/g, "'").replace(/&quot;/g, '"').replace(/&#8211;/g, '–');

// Lo que sirve de la ficha: película { kind: 'movie', pid, tok } o serie { kind: 'series', eps: { "s:e": [id, t] } }
export function parsePage(html) {
  const pid = /_gnrdPid\s*=\s*(\d+)/.exec(html)?.[1];
  const tok = /_gnrdTok\s*=\s*"([^"]+)"/.exec(html)?.[1];
  const eps = {};
  for (const m of html.matchAll(/class="gnrd-epc"[^>]*>/g)) {
    const a = m[0];
    const id = /data-id="(\d+)"/.exec(a)?.[1];
    const t = /data-t="([^"]+)"/.exec(a)?.[1];
    const s = /data-s="(\d+)"/.exec(a)?.[1];
    const e = /data-e="(\d+)"/.exec(a)?.[1];
    if (id && t && s && e) eps[`${Number(s)}:${Number(e)}`] = [id, t];
  }
  if (Object.keys(eps).length) return { kind: 'series', eps };
  if (pid && tok) return { kind: 'movie', pid, tok };
  return null;
}

// Busca el título y confirma la ficha por sus imágenes de TMDB. Devuelve la dirección de la ficha o null.
// Caché: 30 días si se encontró, 3 días si no (los estrenos llegan después)
// (Si GnulaHD no responde, lanza: no se guarda nada y se sabrá la próxima vez)
const finding = new Map(); // une búsquedas simultáneas del mismo título
export async function gnulaFind(c, type, imdbId) {
  if (!c.cfg.gnulaEnabled || !/^tt\d+$/.test(imdbId)) return null;
  const key = `gnula:find4:${type}:${imdbId}`;
  const hit = await c.cache.get(key);
  if (hit) return hit.value?.url || null;
  if (!finding.has(key)) {
    finding.set(key, (async () => {
      let url;
      try {
        url = await search(c, type, imdbId);
      } catch (err) {
        // GnulaHD no respondió: se recuerda 1 h (sin reintentar en cada play) y se anota para /v1/status
        await Promise.all([c.cache.set(key, { url: null, error: err.message }, 3600000), noteError(c, `${type}:${imdbId}`, err.message)]).catch(() => {});
        throw err;
      }
      await c.cache.set(key, { url }, url ? 30 * DAY : 3 * DAY);
      return url;
    })().finally(() => finding.delete(key)));
  }
  return finding.get(key);
}

async function search(c, type, imdbId) {
  const t = await tmdbInfo(c, type, imdbId);
  if (!t?.name) return null;
  const base = c.cfg.gnulaUrl;
  const same = (a, b) => normalize(a) === normalize(b);
  const near = (y) => !t.year || !y || Math.abs(y - t.year) <= 1;
  const tried = new Set();
  const why = []; // por qué no se encontró (a /v1/status si el buscador respondió algo raro)
  for (const q of [t.name, t.original].filter((x, i, a) => x && a.indexOf(x) === i)) {
    const html = await get(`${base}/?s=${encodeURIComponent(q)}`, `${base}/`);
    const all = parseCards(html);
    if (!all.length) why.push(`«${q}»: 0 tarjetas en ${html.length} B: ${html.replace(/\s+/g, ' ').slice(html.length < 3000 ? 150 : 0, html.length < 3000 ? 1250 : 120)}`);
    const cards = all.filter((k) => near(k.year) && !tried.has(k.url));
    // Primero los de nombre igual; luego el resto (el buscador ya los ordena por parecido). Hasta 2 fichas
    cards.sort((a, b) => Number(same(b.title, t.name) || same(b.title, t.original)) - Number(same(a.title, t.name) || same(a.title, t.original)));
    for (const k of cards.slice(0, 2 - tried.size)) {
      tried.add(k.url);
      const html = await get(k.url, `${base}/`);
      const page = parsePage(html);
      if (!page || page.kind !== type) {
        why.push(`${k.url}: ficha ${page?.kind || 'sin datos'} (${html.length} B)`);
        continue;
      }
      const sameArt = t.images.some((img) => html.includes(img));
      if (sameArt || ((same(k.title, t.name) || same(k.title, t.original)) && k.year === t.year)) {
        // La ficha ya está bajada: queda en caché para pedir sus servidores sin volver a bajarla
        await c.cache.set(`gnula:page:${k.url}`, page, DAY, 7 * DAY).catch(() => {});
        return k.url;
      }
      why.push(`${k.url}: otras imágenes`);
    }
  }
  if (why.some((w) => /tarjetas|sin datos/.test(w))) await noteError(c, `${type}:${imdbId}`, `no encontrado: ${why.join(' | ')}`).catch(() => {});
  return null;
}

// ---------- 3-4. Servidores latinos de una película o un episodio ----------

const pageOf = (c, url) => c.cache.swr(`gnula:page:${url}`, DAY, async () => parsePage(await get(url, `${c.cfg.gnulaUrl}/`)), 7 * DAY);

export function unpack(p) {
  const b = atob(p);
  const k = [103, 78, 55, 100];
  const a = new Uint8Array(b.length);
  for (let i = 0; i < b.length; i++) a[i] = b.charCodeAt(i) ^ k[i & 3];
  return JSON.parse(new TextDecoder().decode(a));
}

// Servidores que sabemos abrir: [{ host: 'vidara'|'savefiles', code }] (Vidara primero: 1080p)
export function latinServers(data) {
  const out = [];
  for (const l of data?.langs || []) {
    if (!/latino|^lat$/i.test(`${l.label || ''}`.trim()) && l.flag !== 'MX') continue;
    for (const s of l.servers || []) {
      const src = String(s.src || '');
      const v = /\/\/(?:www\.)?vidar+a\.[a-z]+\/(?:e\/)?([A-Za-z0-9_-]+)/i.exec(src);
      const f = /\/\/(?:www\.)?savefiles\.[a-z]+\/(?:e\/)?([A-Za-z0-9_-]+)/i.exec(src);
      if (v) out.push({ host: 'vidara', code: v[1] });
      else if (f) out.push({ host: 'savefiles', code: f[1] });
    }
  }
  return out.sort((a, b) => Number(a.host !== 'vidara') - Number(b.host !== 'vidara'));
}

// Servidores latinos del título (id = tt… o tt…:temporada:episodio), o [] si no los tiene
async function servers(c, type, id) {
  const [titleId, season, episode] = id.split(':');
  const url = await gnulaFind(c, type, titleId);
  if (!url) return [];
  const page = await pageOf(c, url);
  let pid, tok;
  if (type === 'series') [pid, tok] = page?.eps?.[`${Number(season)}:${Number(episode)}`] || [];
  else ({ pid, tok } = page || {});
  if (!pid || !tok) return [];
  const j = JSON.parse(await get(`${c.cfg.gnulaUrl}/wp-json/gnrd/v1/player?id=${pid}&t=${encodeURIComponent(tok)}`, url, 'application/json'));
  return j?.p ? latinServers(unpack(j.p)) : [];
}

// ---------- 5. El enlace (desde el Worker: Savefiles, que no lleva la IP; Vidara solo para verificar) ----------

async function savefilesUrl(code) {
  const res = await fetch('https://savefiles.com/dl', {
    method: 'POST',
    headers: { 'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded', Referer: `https://savefiles.com/e/${code}`, Origin: 'https://savefiles.com' },
    body: `op=embed&file_code=${encodeURIComponent(code)}&auto=1&referer=${encodeURIComponent('https://ww3.gnulahd.nu/')}`,
    signal: AbortSignal.timeout(TIMEOUT),
  });
  if (!res.ok) throw new Error(`savefiles HTTP ${res.status}`);
  return /https?:\/\/[^\s"'<>]+\.m3u8[^\s"'<>]*/.exec(await res.text())?.[0] || null;
}

async function vidaraUrl(code) {
  const res = await fetch('https://vidara.to/api/stream', {
    method: 'POST',
    headers: { 'User-Agent': UA, 'Content-Type': 'application/json', Referer: `https://vidara.to/e/${code}`, Origin: 'https://vidara.to' },
    body: JSON.stringify({ filecode: code, device: 'desktop', codecs: ['h264', 'aac'] }),
    signal: AbortSignal.timeout(TIMEOUT),
  });
  if (!res.ok) throw new Error(`vidara HTTP ${res.status}`);
  return (await res.json())?.streaming_url || null;
}

const isPlaylist = async (url) => /^#EXTM3U/.test((await get(url, 'https://savefiles.com/', '*/*')).trimStart());

// ---------- Verificación (verify.js): 1 si tiene video latino, 0 si no, null si no se sabe ----------
export async function gnulaCheck(c, type, id) {
  if (!c.cfg.gnulaEnabled) return 0;
  try {
    const list = await servers(c, type, type === 'series' ? `${id}:1:1` : id);
    if (!list.length) return 0;
    // Un servidor basta: primero Savefiles (enlace libre), si no, Vidara (desde el Worker sirve para comprobar)
    for (const s of [...list].sort((a, b) => Number(b.host === 'savefiles') - Number(a.host === 'savefiles')).slice(0, 2)) {
      const url = await (s.host === 'savefiles' ? savefilesUrl(s.code) : vidaraUrl(s.code)).catch(() => null);
      if (url && (await isPlaylist(url).catch(() => false))) return 1;
    }
    return 0;
  } catch {
    return null; // GnulaHD no respondió: no se sabe
  }
}

// ---------- Play (streams.js) ----------

// Lo que ya falló en el play (por título, 30 min, en memoria): no se vuelve a probar en cada intento
const failed = new Map();
const FAIL_MS = 30 * 60000;

// Candidato barato: sin subpeticiones (solo la caché de dónde está). Los servidores se piden recién si le toca
// (gnulaResolve). gn = la app sabe sacar Vidara/Savefiles desde el teléfono (Gnula.kt). La web no.
export async function gnulaCandidate(c, type, id, { gn, web, priority }) {
  if (!c.cfg.gnulaEnabled || web) return [];
  if (Date.now() - (failed.get(`${type}:${id}`) || 0) < FAIL_MS) return [];
  const url = await gnulaFind(c, type, id.split(':')[0]).catch(() => null);
  if (!url) return [];
  return [{
    stream: { url, name: gn ? 'GnulaHD (latino, en el dispositivo)' : 'GnulaHD (latino)' },
    info: { quality: gn ? 1080 : 720, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: GNULA_ID,
    src: SRC,
    pool: POOL,
    priority,
    gnula: true,
    gnLazy: { type, id, gn: Boolean(gn) },
    check: { ok: true, checkedAt: Date.now(), finalUrl: url, contentType: 'application/vnd.apple.mpegurl' },
  }];
}

// Se resuelve el elegido: para la app nueva, la lista de servidores (Gnula.kt saca el enlace); para la app vieja,
// el enlace de Savefiles (libre). false si no hay video latino (se pasa a la siguiente opción)
export async function gnulaResolve(c, s) {
  const { type, id, gn } = s.gnLazy;
  const key = `${type}:${id}`;
  try {
    const list = await servers(c, type, id);
    if (gn && list.length) {
      s.gnExtract = { servers: list, ua: UA };
      return true;
    }
    for (const x of list.filter((x) => x.host === 'savefiles').slice(0, 2)) {
      const url = await savefilesUrl(x.code).catch(() => null);
      if (url) {
        s.check = { ok: true, checkedAt: Date.now(), finalUrl: url, contentType: 'application/vnd.apple.mpegurl' };
        s.headers = { Referer: `https://savefiles.com/e/${x.code}`, 'User-Agent': UA };
        return true;
      }
    }
  } catch (err) {
    console.log('[gnula] play', key, err.message);
    await noteError(c, key, err.message).catch(() => {});
  }
  if (failed.size > 2000) failed.clear();
  failed.set(key, Date.now());
  return false;
}

// ---------- /v1/status ----------
export async function gnulaStatus(c) {
  const on = Boolean(c.cfg.gnulaEnabled);
  const errors = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  return {
    id: GNULA_ID,
    name: 'GnulaHD (latino, hasta 1080p en la app)',
    available: on,
    accounts: [{
      account: 'GnulaHD (sin cuenta)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: !on ? 'apagada (GNULA_ENABLED)' : errors[0]?.error || null,
      host: c.cfg.gnulaUrl.replace(/^https?:\/\//, ''),
      recentErrors: errors,
    }],
  };
}
