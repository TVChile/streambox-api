// VerCineCalidad (www.vercinecalidad.one), pedido del usuario 05-12: «¿y https://www.vercinecalidad.one/?» → «hazlo».
// Distinto del CineCalidad de cinecalidad.js (cinecalidad.my + Filemoon). Sitio latino con ~14.700 películas y ~750
// series, todo guardado en el servidor UFOLoad (iframe.andromedans.live): su reproductor trae la lista HLS YA LISTA
// dentro de la página (datos de Nuxt, sin desafío ni «captcha»), 1080p/720p/480p/360p H.264 con audio español + inglés
// en el mismo video (los archivos son de «LatTeam»). Medido el 05-12 desde la sesión: un trozo de 5 s de 1080p baja en
// ~2,2 s por una sola conexión; la lista responde sin Referer y con cualquier agente. La dirección vence en ~6 h.
//
// Pasos (todo desde el Worker, sin la app):
//   1. qué página del sitio es el título: índice por NOMBRE + año en Pages (scripts/vercine-index.mjs, las páginas del
//      sitio no traen IMDb ni TMDB) contra el nombre latino y el original de TMDB (tmdbInfo, la caché de GnulaHD).
//      Guardado para siempre (kv `vcine:t:`); «no está» 2 días.
//   2. el código de UFOLoad: película → el de la sección «Audio Latino» de su página; capítulo → `<página>/<t>-temporada-
//      <e>-episodio`, `playlist_lang.links.latino`. Guardado PARA SIEMPRE (kv `vcine:c:`): REGLA 6, si el sitio cae los
//      videos se siguen viendo mientras UFOLoad viva (los pasos 1 y 2 ya no hacen falta).
//   3. la lista HLS: la página del reproductor de UFOLoad (en memoria 1 h por instancia).
// Cumple la REGLA 2: la verificación (verify.js) llega hasta la lista HLS, como FuegoCine. No agrega títulos nuevos al
// catálogo (solo confirma los que ya están). Nunca se guarda su enlace (vence).
//
// Consumo: por título, la 1.ª vez 1–2 subpeticiones a Pages (índice, memoria 6 h) + 1 a la página del sitio + 1 a
// UFOLoad; después solo 1 a UFOLoad cada hora por instancia. 1–2 lecturas de kv por play; 1–2 escrituras la 1.ª vez.
import { tmdbInfo } from './gnula.js';
import { lightCheck } from './health.js';

export const VERCINE_ID = 'vercine';
const UFO = 'https://iframe.andromedans.live';
const DAY = 86400000;
const KEEP = 3650 * DAY;
const MISS = 2 * DAY;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: VERCINE_ID, name: 'VerCineCalidad', available: true };
const SRC = { id: VERCINE_ID, available: true, limit() {}, recovered() {} };

let lastError = null;
let lastOk = null;
const shards = new Map(); // letra → { at, value }
const masters = new Map(); // código → { at, url }

// Igual que normKey de scripts/vercine-index.mjs (los dos deben dar lo mismo)
export function normKey(s) {
  return String(s || '')
    .replace(/&#0?39;|&apos;|&#x27;/gi, "'").replace(/&amp;/gi, '&').replace(/&quot;/gi, '"')
    .normalize('NFD').replace(/[̀-ͯ]/g, '')
    .toLowerCase().replace(/&/g, ' y ').replace(/['’`´]/g, '').replace(/[^a-z0-9]+/g, ' ').trim();
}
const shardOf = (key) => (/^[a-z0-9]/.test(key) ? key[0] : '_');
const fail = (err) => { lastError = String(err?.message || err).slice(0, 160); };

async function shard(c, letter) {
  const m = shards.get(letter);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.vercineIndexUrl}/${letter}.json`, { signal: AbortSignal.timeout(4000) });
    if (r.status === 404) {
      shards.set(letter, { at: Date.now(), value: {} });
      return {};
    }
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    shards.set(letter, { at: Date.now(), value });
    return value;
  } catch (err) {
    fail(err);
    if (m) shards.set(letter, { at: Date.now() - 5 * 3600000, value: m.value }); // reintenta en 1 h
    return m?.value || {};
  }
}

/** De las entradas del índice [[año, ruta, "m"|"s"]], la del tipo pedido con el año más cercano (±1). */
export function pickEntry(list, kind, year) {
  let best = null;
  for (const [y, path, t] of list || []) {
    if (t !== kind) continue;
    const d = year && y ? Math.abs(y - year) : 0;
    if (d > 1) continue;
    if (!best || d < best.d) best = { d, path };
  }
  return best?.path || null;
}

// Paso 1: la página del título en el sitio (o null)
async function pageOf(c, type, titleId) {
  const k = `vcine:t:${type}:${titleId}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.path || Date.now() < saved.fresh)) return saved.value?.path || null;
  const t = await tmdbInfo(c, type, titleId);
  if (!t?.name) return null;
  const kind = type === 'series' ? 's' : 'm';
  let path = null;
  for (const name of [...new Set([normKey(t.name), normKey(t.original)])].filter(Boolean)) {
    path = pickEntry((await shard(c, shardOf(name)))[name], kind, t.year);
    if (path) break;
  }
  await c.cache.set(k, { path }, path ? KEEP : MISS, path ? KEEP : MISS).catch(() => {});
  return path;
}

async function site(c, path) {
  const r = await fetch(`${c.cfg.vercineUrl}${path}`, { headers: { 'User-Agent': UA, Accept: 'text/html' }, signal: AbortSignal.timeout(6000) });
  if (r.status === 404) return '';
  if (!r.ok) throw new Error(`VerCineCalidad HTTP ${r.status}`);
  return r.text();
}

/** Película: el código de UFOLoad de la sección «Audio Latino» (no el subtitulado). */
export function movieCode(html) {
  const at = html.search(/>\s*Audio Latino\s*</i);
  if (at < 0) return null;
  const end = html.indexOf('</aside>', at);
  const part = html.slice(at, end > 0 ? end : at + 4000);
  return /andromedans\.live\/e\/([A-Za-z0-9]+)/.exec(part)?.[1] || null;
}

/** Capítulo: `var playlist_lang = {"links":{"latino":"<código>",…}}`. */
export function episodeCode(html) {
  const m = /var playlist_lang\s*=\s*(\{.*?\});/.exec(html);
  if (!m) return null;
  try {
    const code = JSON.parse(m[1])?.links?.latino;
    return typeof code === 'string' && /^[A-Za-z0-9]{4,40}$/.test(code) ? code : null;
  } catch {
    return null;
  }
}

// Paso 2: el código de UFOLoad del título o capítulo (guardado para siempre: REGLA 6)
async function codeOf(c, type, id) {
  const k = `vcine:c:${type}:${id}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.code || Date.now() < saved.fresh)) return saved.value?.code || null;
  const [titleId, season, episode] = id.split(':');
  const path = await pageOf(c, type, titleId);
  let code = null;
  if (path) {
    const html = await site(c, type === 'series' ? `${path}/${Number(season)}-temporada-${Number(episode)}-episodio` : path);
    code = html ? (type === 'series' ? episodeCode(html) : movieCode(html)) : null;
  }
  // Un título que está en el índice pero sin ese capítulo: «no está» 2 días (puede subirse después)
  await c.cache.set(k, { code }, code ? KEEP : MISS, code ? KEEP : MISS).catch(() => {});
  return code;
}

/** La lista HLS dentro de la página del reproductor de UFOLoad (datos de Nuxt). */
export function masterOf(html) {
  const m = /"(https:(?:\\u002F|\/){2}stream\.[^"]+?(?:\\u002F|\/)master\.m3u8[^"]*)"/.exec(html);
  return m ? m[1].replace(/\\u002F/g, '/') : null;
}

// Paso 3: la lista HLS (vence en ~6 h: en memoria 1 h)
async function masterFor(c, code) {
  const m = masters.get(code);
  if (m && Date.now() - m.at < 3600000) return m.url;
  const r = await fetch(`${UFO}/e/${code}`, { headers: { 'User-Agent': UA, Referer: `${c.cfg.vercineUrl}/` }, signal: AbortSignal.timeout(6000) });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`UFOLoad HTTP ${r.status}`);
  const url = masterOf(await r.text());
  if (url) {
    if (masters.size > 300) masters.clear();
    masters.set(code, { at: Date.now(), url });
  }
  return url;
}

// ---------- Play (streams.js) ----------
export async function vercineCandidates(c, type, id, { priority }) {
  if (!c.cfg.vercineEnabled) return [];
  if (type === 'series' && id.split(':').length < 3) return [];
  try {
    const code = await codeOf(c, type, id);
    if (!code) return [];
    const url = await masterFor(c, code);
    if (!url) return [];
    lastOk = new Date().toISOString();
    return [{
      stream: { url, name: 'VerCineCalidad', title: 'Latino + inglés 1080p (UFOLoad)' },
      info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es', 'en'] },
      accountId: VERCINE_ID,
      src: SRC,
      pool: POOL,
      priority,
      noSave: true,
    }];
  } catch (err) {
    fail(err);
    throw err;
  }
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function vercineCheck(c, type, id) {
  if (!c.cfg.vercineEnabled) return 0;
  let list;
  try {
    list = await vercineCandidates(c, type, type === 'series' ? `${id}:1:1` : id, { priority: 0 });
  } catch {
    return null;
  }
  for (const s of list) {
    const check = await lightCheck(c, s.stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
    if (check.ok) return 1;
    if (check.error) return null;
  }
  return 0;
}

// ---------- /v1/status ----------
export function vercineStatus(c) {
  const on = Boolean(c.cfg.vercineEnabled);
  return {
    id: VERCINE_ID,
    name: 'VerCineCalidad (UFOLoad: latino + inglés 1080p, películas y series; la API lo comprueba sola)',
    available: on,
    index: c.cfg.vercineIndexUrl,
    accounts: [{
      account: 'VerCineCalidad (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: c.cfg.vercineUrl.replace(/^https?:\/\//, ''),
    }],
  };
}
