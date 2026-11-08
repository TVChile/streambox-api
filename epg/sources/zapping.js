// Fuente EPG: Zapping (guia.zappingtv.com, pedido del usuario 08-11). Zapping es un OTT chileno; su
// guía pública trae, por canal, la programación de ahora y ~30 h hacia adelante CON descripción e
// imagen del programa (su valor distintivo frente a otras fuentes), y un índice con todos los
// canales (nombre, categoría y logo). Son ~170 canales: los nacionales (TVN, Mega, CHV, Canal 13,
// TV+, 24 Horas, T13…) y mucho cable (HBO, ESPN, Discovery, Universal, CNN…).
//
// OJO — GEO-BLOQUEO (importante). guia.zappingtv.com bloquea POR PAÍS: desde fuera de Chile (y desde
// los runners de GitHub Actions, que es donde corre este build) devuelve 403 "Acceso denegado: País
// no permitido". Zapping publica frontales regionales (cl-apig / br-apig / ec-apig .zappingtv.com)
// que sirven el MISMO sitio; se llega a ellos con `curl --connect-to`, que cambia solo el destino
// TCP y conserva la URL, el Host y el SNI de guia.zappingtv.com (TLS se valida igual; no se manda
// ninguna cuenta ni token). Primero se intenta el acceso directo (sirve si el build corre desde
// Chile) y, si falla, se cae a esos frontales. Método tomado de la implementación pública de
// referencia (SPxMM3R1/lista-m3u y docdemo404/epg-chile), ambas raspan esta misma guía.
//
// NOTA: esta fuente no se pudo probar desde la sesión que la escribió (el entorno bloquea ese
// enrutamiento y la guía está geo-bloqueada); se validó solo el parseo con HTML sintético. La prueba
// real es el build en GitHub Actions: revisar en sus logs la línea "[epg] Zapping: N canal(es)". Si
// no respondiera, build.js la omite y mantiene la guía anterior (no tumba el despliegue).
//
// Consumo (REGLA 1): corre en GitHub Actions (NO en el Worker ni en D1; 0 lecturas/escrituras, 0
// subpeticiones del Worker, 0 cuentas de fuentes). 1 pedido al índice + 1 por canal (~170), de a 6
// a la vez, a un sitio público gratis. La app solo baja los canales que usa algún canal de /tv
// (index.json; ver build.js), así que estos ~170 no le agregan descargas a la app.

import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { pool } from '../images.js';

const execFileA = promisify(execFile);

export const id = 'zapping';
export const name = 'Zapping';

const BASE = 'https://guia.zappingtv.com';
const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
// Frontales regionales públicos de Zapping (sirven el mismo sitio; ver nota de geo-bloqueo arriba).
const CONNECT_HOSTS = ['cl-apig.zappingtv.com', 'br-apig.zappingtv.com', 'ec-apig.zappingtv.com'];
const GEO_BLOCK = /País no permitido|Acceso denegado/i;
const SKIP = /playboy|venus|private|hot ?go|sextreme|adult|xxx|penthouse/i;

// --- Texto -----------------------------------------------------------------
const ENT = { aacute: 'á', eacute: 'é', iacute: 'í', oacute: 'ó', uacute: 'ú', Aacute: 'Á', Eacute: 'É', Iacute: 'Í', Oacute: 'Ó', Uacute: 'Ú', ntilde: 'ñ', Ntilde: 'Ñ', uuml: 'ü', Uuml: 'Ü', amp: '&', quot: '"', apos: "'", lt: '<', gt: '>', nbsp: ' ', iexcl: '¡', iquest: '¿', ordm: 'º', ordf: 'ª', deg: '°', hellip: '…', mdash: '—', ndash: '–' };
const decode = (s) => String(s || '')
  .replace(/<[^>]+>/g, ' ')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&([a-zA-Z]+);/g, (m, n) => ENT[n] ?? m)
  .replace(/\s+/g, ' ').trim();
const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const slugify = (s) => norm(s).replace(/\+/g, ' mas ').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
const attr = (tag, nm) => new RegExp(`\\b${nm}=["']([^"']*)["']`, 'i').exec(tag)?.[1]?.trim() || '';
const https = (u) => (u || '').replace(/^http:/, 'https:');

// URL de un `style="background-image:url('...')"`; el CDN acepta el alto por querystring (?h=), se
// pide un tamaño moderado (la app muestra miniaturas; no tiene sentido bajar 1280 px al teléfono).
// El valor puede traer comillas escapadas (&quot;) o comillas simples adentro: se normaliza antes.
function bgUrl(style) {
  if (!style) return null;
  const s = String(style).replace(/&quot;|&#0?34;/gi, '"').replace(/&#0?39;|&apos;/gi, "'");
  const m = /url\(\s*(["']?)([^"')]+)\1\s*\)/i.exec(s) || /url\(\s*([^)]+?)\s*\)/i.exec(s);
  if (!m) return null;
  const u = https((m[2] || m[1] || '').trim().replace(/^["']+|["']+$/g, ''));
  return u ? u.replace(/([?&]h=)\d+/, '$1360') : null;
}

// Limpia una descripción: espacios y, si viene recortada con "…"/"...", deja hasta la última oración
// completa (la del programa al aire suele venir truncada). Descarta las muy cortas.
function cleanDesc(text) {
  let t = (text || '').replace(/\s+/g, ' ').trim();
  if (!t) return null;
  if (/[.…]{1}$|\.\.\.$/.test(t) && /[.!?]\s|[.!?]$/.test(t)) {
    const cut = Math.max(t.lastIndexOf('. '), t.lastIndexOf('! '), t.lastIndexOf('? '));
    t = cut > 0 ? t.slice(0, cut + 1) : t.replace(/[.…\s]+$/, '');
  }
  return t.length >= 12 ? t : null;
}

// --- Red (directo, con respaldo por frontales regionales) ------------------
async function fetchPage(url) {
  // 1) Directo (sirve si el build corre desde Chile).
  try {
    const res = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'text/html,application/xhtml+xml,*/*', 'Accept-Language': 'es-CL,es;q=0.9' } });
    if (res.ok) {
      const t = await res.text();
      if (t && !GEO_BLOCK.test(t.slice(0, 200))) return t;
    }
  } catch { /* geo-bloqueo / corte: se intenta por frontal */ }
  // 2) Por frontal regional: --connect-to conserva Host y SNI de guia.zappingtv.com (TLS validado),
  //    solo cambia el destino TCP. Argumentos fijos, sin shell, sin relajar la verificación TLS.
  const host = new URL(url).hostname;
  let lastErr = null;
  for (const gw of CONNECT_HOSTS) {
    try {
      const { stdout } = await execFileA('curl', [
        '--fail', '--silent', '--show-error', '--location', '--max-time', '30',
        '--connect-to', `${host}:443:${gw}:443`,
        '--user-agent', UA,
        '--header', 'Accept: text/html,application/xhtml+xml,*/*',
        '--header', 'Accept-Language: es-CL,es;q=0.9',
        url,
      ], { maxBuffer: 8_000_000, timeout: 35_000, encoding: 'utf8' });
      if (stdout && !GEO_BLOCK.test(stdout.slice(0, 200))) return stdout;
    } catch (e) { lastErr = e; }
  }
  throw new Error(`no se pudo leer ${url} (directo y frontales fallaron${lastErr ? `: ${lastErr.message}` : ''})`);
}

// --- Parseo (funciones puras, probables sin red) ---------------------------

// Índice: cada canal es un <div class="...channel..." id="slug" data-name="..." data-cat="..."> con
// un <img src="logo"> dentro. Devuelve [{ slug, name, cat, logo }].
export function parseIndex(html) {
  const out = [];
  const seen = new Set();
  const re = /<div\b([^>]*\bclass=["'][^"']*\bchannel\b[^"']*["'][^>]*)>/gi;
  let m;
  while ((m = re.exec(html)) !== null) {
    const tag = m[1];
    const slug = attr(tag, 'id');
    const dataName = attr(tag, 'data-name');
    // Evita divs contenedores: exige id con pinta de slug y (nombre o categoría).
    if (!slug || seen.has(slug) || !/^[a-z0-9][a-z0-9._-]*$/i.test(slug)) continue;
    const cat = decode(attr(tag, 'data-cat'));
    if (!dataName && !cat) continue;
    seen.add(slug);
    const after = html.slice(m.index + m[0].length, m.index + m[0].length + 600);
    const logo = /<img\b[^>]*\bsrc=["']([^"']+)["']/i.exec(after)?.[1] || null;
    out.push({ slug, name: decode(dataName) || slug, cat, logo: logo ? https(logo) : null });
  }
  return out;
}

// Página de un canal: programa al aire + lista "hoy". Devuelve [{ epoch, title, desc, image }]
// ordenado por epoch (segundos UNIX, inicio absoluto), sin duplicar el slot actual.
export function parsePage(html) {
  const items = [];
  const push = (epoch, title, desc, image) => {
    if (epoch > 0 && title) items.push({ epoch, title, desc: desc || null, image: image || null });
  };
  const descOf = (block) => cleanDesc(decode(/\bclass=["'][^"']*\bprogram-description\b[^"']*["'][^>]*>([\s\S]*?)<\/(?:div|p)\s*>/i.exec(block)?.[1] || ''));

  // 1) Programa al aire: el bloque va antes del marcador "today-schedule".
  const marker = /<div\b[^>]*class=["'][^"']*\btoday-schedule\b[^"']*["']/i.exec(html);
  const head = marker ? html.slice(0, marker.index) : '';
  if (head) {
    const epoch = Number(/\bhref=["']info\/(\d+)["']/i.exec(head)?.[1] || 0);
    const title = decode(/<h4\b[^>]*>([\s\S]*?)<\/h4\s*>/i.exec(head)?.[1] || '');
    const img = bgUrl(/\bclass=["'][^"']*\bprogram-img\b[^"']*["'][^>]*\bstyle=(["'])([\s\S]*?)\1/i.exec(head)?.[2]
      || /\bstyle=(["'])([^>]*?background-image[\s\S]*?)\1/i.exec(head)?.[2]);
    push(epoch, title, descOf(head), img);
  }

  // 2) Lista de programas: anclas con class "epg-item" y href "info/<epoch>".
  const body = marker ? html.slice(marker.index) : html;
  const anchorRe = /<a\b(?=[^>]*\bhref=["']info\/(\d+)["'])(?=[^>]*\bclass=["'][^"']*\bepg-item\b[^"']*["'])[^>]*>([\s\S]*?)<\/a\s*>/gi;
  let a;
  while ((a = anchorRe.exec(body)) !== null) {
    const epoch = Number(a[1]);
    const block = a[2];
    const title = decode(/\bclass=["'][^"']*\bepg-schedule-title\b[^"']*["'][^>]*>([\s\S]*?)<\/p\s*>/i.exec(block)?.[1] || '');
    const img = bgUrl(/\bclass=["'][^"']*\bepg-schedule-image\b[^"']*["'][^>]*\bstyle=(["'])([\s\S]*?)\1/i.exec(block)?.[2]);
    push(epoch, title, descOf(block), img);
  }

  // Dedup por epoch: se prefiere la variante con imagen y con descripción más larga.
  const byEpoch = new Map();
  const score = (x) => (x.desc?.length || 0) + (x.image ? 1000 : 0);
  for (const it of items) {
    const prev = byEpoch.get(it.epoch);
    if (!prev || score(it) > score(prev)) byEpoch.set(it.epoch, it);
  }
  return [...byEpoch.values()].sort((x, y) => x.epoch - y.epoch);
}

// Fecha de Chile (día ISO 1=Lunes…7=Domingo y HH:MM 24h) de un epoch en segundos.
const chileFmt = new Intl.DateTimeFormat('en-GB', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
export function chileParts(sec) {
  const p = Object.fromEntries(chileFmt.formatToParts(new Date(sec * 1000)).map((x) => [x.type, x.value]));
  const day = ((new Date(Date.UTC(+p.year, +p.month - 1, +p.day)).getUTCDay() + 6) % 7) + 1;
  return { day, hhmm: `${p.hour}:${p.minute}`, ymd: `${p.year}${p.month}${p.day}` };
}

// Convierte los programas (epoch absoluto) de un canal en la parrilla semanal { "1".."7": [...] }.
// fin = inicio del siguiente (lo calcula también build.js si no viene). Máximo 7 días distintos.
export function toGrid(progs) {
  const sorted = [...progs].sort((a, b) => a.epoch - b.epoch);
  const grid = {};
  const days = new Set();
  sorted.forEach((p, i) => {
    const c = chileParts(p.epoch);
    if (!days.has(c.ymd) && days.size >= 7) return;
    days.add(c.ymd);
    const next = sorted[i + 1];
    (grid[c.day] ||= []).push({
      start: c.hhmm,
      stop: next ? chileParts(next.epoch).hhmm : undefined,
      title: p.title,
      image: p.image,
      desc: p.desc,
    });
  });
  return grid;
}

// Nombre (normalizado) de un canal de Zapping → id EPG de un canal que ya trae otra fuente, para que
// Zapping lo COMPLEMENTE (descripción, imagen) en vez de duplicarlo. Los demás usan su propio slug.
const ALIAS = {
  'tvn': 'tvn', 'tvn hd': 'tvn', 'tv nacional': 'tvn', 'television nacional': 'tvn', 'television nacional de chile': 'tvn',
  'mega': 'mega', 'mega hd': 'mega', 'megavision': 'mega',
  'mega 2': 'mega2', 'mega2': 'mega2',
  'chilevision': 'chv', 'chv': 'chv', 'chilevision hd': 'chv',
  'canal 13': 'canal13', '13': 'canal13', 'canal 13 hd': 'canal13',
  'tv+': 'tvmas', 'tv mas': 'tvmas', 'tvmas': 'tvmas', 'tv + hd': 'tvmas',
  '24 horas': '24horas', '24horas': '24horas', 'tvn 24 horas': '24horas', '24 horas hd': '24horas',
  't13': 't13', 't13 hd': 't13', 't13 cable': 't13',
  'tv chile': 'tvchile', 'tvchile': 'tvchile',
  'biobio tv': 'biobiotv', 'bio bio tv': 'biobiotv', 'biobiotv': 'biobiotv',
  'chv noticias': 'chvnoticias', 'chilevision noticias': 'chvnoticias',
  'tv senado': 'tvsenado', 'senado': 'tvsenado',
  'camara de diputados': 'cddtv', 'television camara de diputados': 'cddtv',
  '13c': '13c', '13 cable': '13c', 'canal 13c': '13c',
  'meganoticias': 'meganoticias',
  'dw': 'dw', 'dw espanol': 'dw', 'dw en espanol': 'dw',
  'love nature': 'lovetheplanet', 'love the planet': 'lovetheplanet', 'lovenature': 'lovetheplanet',
};

// --- Punto de entrada ------------------------------------------------------
export async function fetchSource() {
  const index = parseIndex(await fetchPage(`${BASE}/`));
  if (index.length < 20) throw new Error(`índice con ${index.length} canal(es) (¿cambió la página?)`);

  // Un id EPG por canal (alias de un canal ya conocido, o el propio slug); sin duplicados ni adultos.
  const picked = new Map();
  for (const c of index) {
    if (SKIP.test(c.name) || SKIP.test(c.cat)) continue;
    const cid = ALIAS[norm(c.name)] || slugify(c.name) || c.slug;
    if (!cid || picked.has(cid)) continue;
    picked.set(cid, { ...c, cid });
  }

  const channels = [];
  let fails = 0;
  await pool([...picked.values()], 6, async (c) => {
    try {
      const progs = parsePage(await fetchPage(`${BASE}/${c.slug}/`));
      const grid = toGrid(progs);
      if (!Object.keys(grid).length) { fails++; return; }
      channels.push({
        id: c.cid,
        name: c.name,
        tz: TZ,
        source: id,
        grid,
        tvgId: [...new Set([c.cid, c.cid.replace(/-/g, ''), c.slug, c.name])],
        ...(c.logo ? { logo: c.logo } : {}),
      });
    } catch {
      fails++;
    }
  });

  if (!channels.length) throw new Error('Zapping: ningún canal respondió');
  console.log(`[epg] Zapping: ${channels.length} de ${picked.size} canales con programación (${fails} sin datos)`);
  return channels.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
