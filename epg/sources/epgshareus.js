// Fuente EPG: EPGShare de Estados Unidos (09-12, pedido del usuario: Sony Cine no tenía programación; «ahora están
// dando Juegos del destino (1999)»). El canal de /tv es «Cine Sony», el canal de películas en español de Sony para
// EE. UU. (lo transmite KlowdTV): ninguna guía de Chile lo trae. El archivo US2 de epgshare01.online (XMLTV, datos
// de Gracenote) sí: horario exacto, sinopsis en español, año e imagen ancha de cada película.
//
// Solo se toman los canales de FILES (el archivo trae cientos de EE. UU.). Los títulos vienen en INGLÉS («Random
// Hearts»): se pasan al nombre latino de TMDB por la API (/v1/resolve, nombre + año → «Juegos del destino»; guardado
// 90 días en la API para todos). Si TMDB no lo conoce, queda el de la guía.
//
// Consumo (REGLA 1): corre en GitHub Actions; 1 descarga de ~6,5 MB (US2) + ~55 MB (US_LOCALS1) por vuelta y 1 petición a la API por cada 6
// títulos (casi siempre ya guardados en la API: 1 lectura de D1 cada uno). 0 en la app.

import { createGunzip } from 'node:zlib';
import { Readable } from 'node:stream';

export const id = 'epgshareus';
export const name = 'EPGShare EE. UU.';

const BASE = 'https://epgshare01.online/epgshare01/epg_ripper_';
const WEB_URL = process.env.WEB_URL || 'https://tvchile.pages.dev';
const TZ = 'America/Santiago';
const DAYS_KEPT = 4;

// Archivo de epgshare → (id XMLTV → canal de la guía; movies: los títulos son películas y se pasan a latino).
// US_LOCALS1 (09-12, pedido del usuario: «busca para Telemundo Puerto Rico»): las estaciones locales de EE. UU.
// y sus territorios; WKAQ es Telemundo Puerto Rico (horario, sinopsis e imagen de cada programa). Ese archivo pesa
// ~55 MB comprimido y ~555 MB sin comprimir: por eso se lee en trozos (no cabe entero en un texto de Node).
const FILES = {
  US2: { 'Sony.Cine.us2': { id: 'cine-sony', name: 'Cine Sony', movies: true } },
  US_LOCALS1: { 'WKAQ-DT.us_locals1': { id: 'telemundo-puerto-rico', name: 'Telemundo Puerto Rico' } },
};

const decode = (s) => String(s || '')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();

function toMs(t) {
  const m = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?\s*([+-])(\d{2})(\d{2})$/.exec(String(t || '').trim());
  if (!m) return NaN;
  const off = (m[7] === '-' ? -1 : 1) * (Number(m[8]) * 60 + Number(m[9]));
  return Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +(m[6] || 0)) - off * 60000;
}
const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}`, date: `${p.year}-${p.month}-${p.day}` };
}

async function apiConfig() {
  let base = process.env.WEB_API_BASE; let key = process.env.WEB_API_KEY;
  if (!base) {
    const cfg = await (await fetch(`${WEB_URL}/config.js`)).text();
    base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
    key ||= /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1];
  }
  return base ? { base: base.replace(/\/$/, ''), key: key || '' } : null;
}

// «Random Hearts» (1999) → «Juegos del destino». De a 6 (TMDB frena si se le piden muchas juntas); si la API falla,
// quedan los nombres en inglés.
async function latinTitles(items) {
  const out = new Map();
  const api = await apiConfig().catch(() => null);
  if (!api || !items.length) return out;
  for (let i = 0; i < items.length; i += 6) {
    const part = items.slice(i, i + 6);
    try {
      const r = await fetch(`${api.base}/v1/resolve${api.key ? `?key=${encodeURIComponent(api.key)}` : ''}`, {
        method: 'POST', headers: { 'content-type': 'application/json', origin: 'https://tvchile.pages.dev' },
        body: JSON.stringify({ items: part.map((p) => ({ name: p.title, year: p.year, type: 'movie' })) }),
        signal: AbortSignal.timeout(30000),
      });
      if (!r.ok) break;
      const res = (await r.json()).results || [];
      part.forEach((p, j) => { if (res[j]?.title) out.set(`${p.title}|${p.year}`, res[j].title); });
    } catch { break; }
  }
  return out;
}

// Lee un archivo .xml.gz de a trozos y entrega solo el texto de los <programme> de los canales pedidos
async function programmes(file, ids, onProg) {
  const res = await fetch(`${BASE}${file}.xml.gz`, { headers: { 'User-Agent': 'epg-build' } });
  if (!res.ok) throw new Error(`${file}: HTTP ${res.status}`);
  const gz = Readable.fromWeb(res.body).pipe(createGunzip());
  gz.setEncoding('utf8');
  const marks = [...ids].map((x) => `channel="${x}"`);
  let rest = '';
  for await (const chunk of gz) {
    rest += chunk;
    let end;
    while ((end = rest.indexOf('</programme>')) >= 0) {
      const piece = rest.slice(0, end);
      rest = rest.slice(end + 12);
      if (!marks.some((m) => piece.includes(m))) continue;
      const st = piece.lastIndexOf('<programme');
      if (st >= 0) onProg(piece.slice(st));
    }
    // Lo que queda sin cerrar no puede ser más que un programa: se recorta para no juntar megas
    if (rest.length > 200000) rest = rest.slice(rest.lastIndexOf('<programme') >= 0 ? rest.lastIndexOf('<programme') : rest.length - 1000);
  }
}

export async function fetchSource() {
  const chans = new Map();
  for (const want of Object.values(FILES)) for (const [xid, c] of Object.entries(want)) chans.set(xid, { ...c, grid: {}, n: 0 });
  const today = local(Date.now()).date;
  const to = Date.now() + DAYS_KEPT * 86400000;
  const add = (text) => {
    const m = /<programme\s([^>]*)>([\s\S]*)/.exec(text);
    if (!m) return;
    const at = m[1];
    const ch = chans.get(/channel="([^"]+)"/.exec(at)?.[1]);
    if (!ch) return;
    const s = toMs(/start="([^"]+)"/.exec(at)?.[1]); const e = toMs(/stop="([^"]+)"/.exec(at)?.[1]);
    if (!(s < to) || !(e > s)) return;
    const b = local(s); const f = local(e);
    if (b.date < today && (f.date < today || f.hm === '00:00')) return;
    const body = m[2];
    const title = decode(/<title[^>]*>([\s\S]*?)<\/title>/.exec(body)?.[1]);
    if (!title) return;
    const desc = decode(/<desc[^>]*>([\s\S]*?)<\/desc>/.exec(body)?.[1]) || null;
    const year = Number(/<date>(\d{4})/.exec(body)?.[1]) || null;
    // Las imágenes de Gracenote vienen por http; responden igual por https (la app no carga http)
    const img = decode(/<icon src="([^"]+)"/.exec(body)?.[1]).replace(/^http:\/\//, 'https://') || null;
    (ch.grid[b.day] ||= []).push({ start: b.hm, stop: f.hm, title, desc, image: img, _year: year });
    ch.n++;
  };
  // En estos archivos el canal va ANTES que start/stop: se leen los atributos en cualquier orden
  for (const [file, want] of Object.entries(FILES)) {
    try { await programmes(file, new Set(Object.keys(want)), add); } catch (e) { console.error(`[epg] EPGShare EE. UU.: ${e.message}`); }
  }

  // Nombres latinos de las películas (cada título + año una vez)
  const ask = new Map();
  for (const ch of chans.values()) {
    if (!ch.movies) continue;
    for (const p of Object.values(ch.grid).flat()) if (p._year) ask.set(`${p.title}|${p._year}`, { title: p.title, year: p._year });
  }
  const names = await latinTitles([...ask.values()]);

  const out = [];
  for (const [xid, ch] of chans) {
    if (!ch.n) continue;
    for (const p of Object.values(ch.grid).flat()) {
      const es = p._year && names.get(`${p.title}|${p._year}`);
      if (es) p.title = es;
      delete p._year;
    }
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid: ch.grid, tvgId: [ch.id, ch.id.replace(/-/g, ''), xid, ch.name] });
  }
  if (!out.length) throw new Error('sin programas (¿cambió el archivo?)');
  console.log(`[epg] EPGShare EE. UU.: ${out.length} canal(es), ${names.size} de ${ask.size} títulos en latino`);
  return out;
}
