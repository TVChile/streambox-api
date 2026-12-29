// archive.org como ÚLTIMA opción de servidor (pedido del usuario 14-12: «que no aporte contenido sino como una última
// opción de servidor»). No agrega títulos al catálogo ni entra a la verificación: solo se le pregunta cuando, al
// reproducir un título que ya existe, TODO lo demás falló (en el play va un lugar reservado al final de la lista y la
// búsqueda se hace recién cuando la app, la web o la LG llegan a él).
//
// Revisado el 14-12 desde la sesión: el video es un MP4/MKV directo (`/download/<item>/<archivo>`, redirige a su
// servidor ia*.us.archive.org), con rango y CORS abierto, sin cuenta ni token, ~110 Mb/s desde un servidor. Lo malo:
// su buscador trae casi siempre otra cosa con el mismo nombre (clips, reseñas, «redoblajes» de broma, mixes de DJ), y
// lo latino que hay lo suben usuarios. Por eso los filtros son estrictos y un video solo se acepta si:
//   - el nombre del título (latino u original) está entero en el nombre del ítem, sin palabras de clip/reseña/tráiler,
//     y con el año ±1 si el ítem trae año (películas);
//   - el ítem dice «latino» (nombre, descripción, temas o idioma) y no es castellano ni subtitulado;
//   - el archivo dura lo mismo que la película o el capítulo (±8 %, mínimo ±90 s; la duración de la ficha);
//   - pesa más de 300 MB (película) o 40 MB (capítulo; un anime de 24 min en archive.org pesa ~50 MB);
//   - en series, el nombre del archivo dice el capítulo (S01E03, 1x03, «Temporada 1 … Capítulo 3»…).
// Sin duración conocida no se acepta nada.
//
// No marca el título como reproducible (no aporta contenido: si solo archive.org lo tiene, la verificación igual lo
// oculta). Su enlace no va a saved_links (queda guardado aquí, 7 días).
//
// Consumo: 0 en casi todos los plays (el lugar reservado no le pide nada a nadie). Solo cuando se llega a él: 1 lectura
// de kv; la 1.ª vez por título/capítulo, 1 búsqueda + hasta 3 fichas de ítems (+1 a Cinemeta si la ficha no está
// guardada) y 1 escritura (7 días si lo tiene, 3 si no); después la comprobación de 1 byte del play.
import { tmdbInfo } from './gnula.js';
import { normKey } from './vercine.js';
import { cinemeta } from './catalog.js';
import { lightCheck } from './health.js';
import { ARCHIVE_FIXED } from './archive-fijos.js';

export const ARCHIVE_ID = 'archive';
const BASE = 'https://archive.org';
const DAY = 86400000;
const FOUND_MS = 7 * DAY;
const MISS_MS = 3 * DAY;
const POOL = { id: ARCHIVE_ID, name: 'archive.org', available: true };
const SRC = { id: ARCHIVE_ID, available: true, limit() {}, recovered() {} };
const VIDEO_EXT = /\.(mp4|m4v|mkv|webm)$/i;
// Lo que nunca es la película o el capítulo: clips, reseñas, aperturas de DVD, bromas
const JUNK = /\b(trailer|teaser|avance|opening|inicio de|intro|resumen|review|resena|analisis|loquendo|creepypasta|fandub|fan dub|redoblaje|parodia|grosero|making of|detras de camaras|behind the scenes|soundtrack|ost|karaoke|cancion|music video|videoclip|minimix|mix|reaccion|reaction|gameplay|curiosidades|teoria|explicacion|explicado|escena|scene|clip|promo|comercial|tributo|homenaje|meme|ytp)\b/;
const LATINO = /\b(latino|latam|latinoamerica|latinoamericano|lat|es 419|doblaje mexicano|doblaje latino)\b/;
const NOT_LATINO = /\b(castellano|espana|spain|subtitulad[oa]s?|subtitulos|sub espanol|vose|vos)\b/;

let lastError = null;
let lastOk = null;

const norm = (s) => normKey(Array.isArray(s) ? s.join(' ') : s);
const hasWords = (hay, needle) => Boolean(needle) && ` ${hay} `.includes(` ${needle} `);

// Duración de la ficha en segundos («2 h 25 min», «145 min», «22 min»)
export function runtimeSec(rt) {
  const s = String(rt || '').toLowerCase();
  const h = Number(/(\d+)\s*h/.exec(s)?.[1] || 0);
  const m = Number(/(\d+)\s*m/.exec(s)?.[1] || 0);
  return (h * 60 + m) * 60;
}

// Duración de un archivo según archive.org: segundos («5765.2») o «hh:mm:ss»
export function lengthSec(v) {
  if (v == null) return 0;
  const s = String(v).trim();
  if (/^\d+(\.\d+)?$/.test(s)) return Number(s);
  const p = s.split(':').map(Number);
  if (p.some((x) => !Number.isFinite(x))) return 0;
  return p.reduce((a, x) => a * 60 + x, 0);
}

export function sameLength(len, want) {
  if (!len || !want) return false;
  return Math.abs(len - want) <= Math.max(want * 0.08, 90);
}

// ¿El nombre del archivo es ese capítulo? (en el ítem de una temporada basta «Capítulo 3» si el ítem dice la temporada)
export function episodeMatch(fileName, itemTitle, season, episode) {
  const f = norm(fileName);
  const it = norm(itemTitle);
  const s = `0*${season}`;
  const e = `0*${episode}`;
  const strict = [
    new RegExp(`(^| )s${s} ?e${e}( |$)`),
    new RegExp(`(^| )s${s}e${e}( |$)`),
    new RegExp(`(^| )${s}x${e}( |$)`),
    new RegExp(`(^| )(t|temp|temporada|season)\\s?${s} (\\D+ )?(e|ep|episodio|episode|cap|capitulo|chapter)\\s?${e}( |$)`),
  ];
  if (strict.some((r) => r.test(f))) return true;
  const loose = new RegExp(`(^| )(e|ep|episodio|episode|cap|capitulo|chapter)\\s?${e}( |$)`);
  if (!loose.test(f)) return false;
  const seasonInItem = new RegExp(`(^| )(t|temp|temporada|season|s)\\s?${s}( |$)`).test(it);
  const otherSeason = /(^| )(temporada|season) ?\d+( |$)/.test(it);
  return seasonInItem || (season === 1 && !otherSeason);
}

// ¿Este ítem puede ser el título? (por nombre, año, latino y sin palabras de clip)
export function itemFits(doc, names, year, type) {
  const t = norm(doc.title);
  if (!t || JUNK.test(t)) return false;
  if (!names.some((n) => hasWords(t, n))) return false;
  if (type === 'movie' && year) {
    const years = [Number(doc.year) || null, ...(t.match(/\b(19|20)\d\d\b/g) || []).map(Number)].filter(Boolean);
    if (years.length && !years.some((y) => Math.abs(y - year) <= 1)) return false;
  }
  return true;
}

export function latinoOk(meta) {
  const txt = norm([meta?.title, meta?.subject, meta?.language, String(meta?.description || '').slice(0, 1500)].flat().filter(Boolean));
  const title = norm(meta?.title);
  if (!LATINO.test(txt)) return false;
  // Castellano o subtitulado: solo si el nombre del ítem dice «latino» de forma explícita
  if (NOT_LATINO.test(txt) && !LATINO.test(title)) return false;
  return true;
}

// El mejor archivo del ítem que cumple la duración, el peso y (en series) el capítulo
export function pickFile(files, { want, type, season, episode, itemTitle }) {
  const minSize = type === 'movie' ? 300e6 : 40e6;
  const ok = (files || []).filter((f) => VIDEO_EXT.test(f.name || '')
    && Number(f.size) >= minSize
    && sameLength(lengthSec(f.length), want)
    && (type === 'movie' || episodeMatch(f.name.split('/').pop(), itemTitle, season, episode))
    && !JUNK.test(norm(f.name)));
  if (!ok.length) return null;
  // Un original de más de 10 Mb/s (Shrek 2: 9,7 GB, 14 Mb/s) se traba en casi cualquier casa: ahí gana la copia
  // liviana que hace archive.org (.ia.mp4, H.264 ~800 kb/s)
  const heavy = (f) => (Number(f.size) * 8) / lengthSec(f.length) > 10e6;
  const score = (f) => (heavy(f) ? -4 : 0) + (/\.mp4$/i.test(f.name) ? 2 : 0) + (f.source === 'original' ? 1 : 0) + (Number(f.height) || 0) / 10000;
  return ok.sort((a, b) => score(b) - score(a) || Number(b.size) - Number(a.size))[0];
}

const fileUrl = (item, name) => `${BASE}/download/${encodeURIComponent(item)}/${name.split('/').map(encodeURIComponent).join('/')}`;

async function getJson(url) {
  const r = await fetch(url, { headers: { Accept: 'application/json' }, signal: AbortSignal.timeout(6000) });
  if (!r.ok) throw new Error(`archive.org HTTP ${r.status}`);
  return r.json();
}

async function wantedSeconds(c, type, imdb) {
  const meta = await c.cache.get(`meta:es5:${type}:${imdb}`).catch(() => null);
  let sec = runtimeSec(meta?.value?.runtime);
  if (!sec) sec = runtimeSec((await cinemeta(c, type, imdb))?.runtime);
  return sec;
}

// Busca de verdad: { item, file, height } | null (no lo tiene) | lanza (no se sabe)
async function lookup(c, type, imdb, season, episode) {
  const info = await tmdbInfo(c, type, imdb).catch(() => null);
  if (!info) return null;
  const names = [...new Set([norm(info.name), norm(info.original)].filter((n) => n && n.length >= 2))];
  if (!names.length) return null;
  const want = await wantedSeconds(c, type, imdb);
  if (!want) return null; // sin duración no se puede comprobar que sea el título: nada
  const titles = names.map((n) => `title:("${n.replace(/"/g, '')}")`).join(' OR ');
  const q = `mediatype:movies AND (${titles}) AND (latino OR latam OR "español latino")`;
  const params = new URLSearchParams({ q, rows: '15', output: 'json' });
  for (const f of ['identifier', 'title', 'year', 'item_size']) params.append('fl[]', f);
  params.append('sort[]', 'downloads desc');
  const docs = (await getJson(`${BASE}/advancedsearch.php?${params}`))?.response?.docs || [];
  const fits = docs.filter((d) => itemFits(d, names, info.year, type)).slice(0, 3);
  for (const d of fits) {
    const m = await getJson(`${BASE}/metadata/${encodeURIComponent(d.identifier)}`).catch(() => null);
    if (!m?.metadata || m.is_dark || !latinoOk(m.metadata)) continue;
    const file = pickFile(m.files, { want, type, season, episode, itemTitle: m.metadata.title || d.title });
    if (file) return { item: d.identifier, file: file.name, height: Number(file.height) || 0, mp4: /\.mp4$/i.test(file.name), derivative: file.source !== 'original' };
  }
  return null;
}

async function find(c, type, id) {
  const [imdb, s, e] = id.split(':');
  if (!/^tt\d+$/.test(imdb) || (type === 'series' && !(Number(s) >= 1 && Number(e) >= 1))) return null;
  const key = `archive:${type}:${id}`;
  const saved = await c.cache.get(key).catch(() => null);
  if (saved && Date.now() < saved.fresh) return saved.value?.item ? saved.value : null;
  try {
    const hit = await lookup(c, type, imdb, Number(s), Number(e));
    lastError = null;
    if (hit) lastOk = new Date().toISOString();
    await c.cache.set(key, hit || {}, hit ? FOUND_MS : MISS_MS, hit ? 30 * DAY : MISS_MS).catch(() => {});
    return hit;
  } catch (err) {
    lastError = String(err?.message || err).slice(0, 160);
    return saved?.value?.item ? saved.value : null;
  }
}

// ---------- Lista fija (29-12, pedido del usuario: «no quiero que queden como Mi fuente, sino como archive.org») ----------
// Títulos completos en archive.org, elegidos a mano (archive-fijos.js): no pasan por el buscador ni sus filtros (El Chavo
// animado no dice «latino», dura menos que la ficha y va numerado de corrido). Van como una fuente normal al reproducir
// y SÍ cuentan para mostrar el título (se comprueba 1 byte, REGLA 2). 0 subpeticiones y 0 D1 para saber si lo tiene
const fixedPath = (type, id) => {
  const [imdb, s, e] = String(id).split(':');
  return ARCHIVE_FIXED[imdb]?.[type === 'movie' ? 'movie' : `${Number(s)}:${Number(e)}`] || null;
};

// archive.org a ratos tarda varios segundos en contestar y el play lo daba por caído («no hay enlace»): se espera 3 s y,
// si no contesta, el video se entrega igual (ya está revisado); solo se descarta si dice que no existe (401/403/404/410)
export async function archiveFixed(c, type, id, { priority = 0 } = {}) {
  const path = c.cfg.archiveEnabled ? fixedPath(type, id) : null;
  if (!path) return [];
  const url = `${BASE}/download/${path}`;
  const r = await Promise.race([
    lightCheck(c, { url }).catch((e) => ({ ok: false, reason: e?.message })),
    new Promise((ok) => setTimeout(() => ok({ ok: false, reason: 'demora' }), 3000)),
  ]);
  if (!r.ok && /HTTP (401|403|404|410)/.test(r.reason || '')) return [];
  if (!r.ok) lastError = String(r.reason || 'sin respuesta').slice(0, 160);
  return [{
    check: { ...(r.ok ? r : { ok: true, finalUrl: url, contentType: 'video/mp4' }), checkedAt: Date.now() },
    stream: { url, name: 'archive.org', title: 'Latino' },
    info: { quality: null, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: ARCHIVE_ID, src: SRC, pool: POOL, priority,
    noSave: true, // la dirección ya está en la lista
  }];
}

// Verificación (verify.js): 1 = da video, 0 = no está en la lista, null = no se supo
export async function archiveFixedCheck(c, type, id) {
  const eps = c.cfg.archiveEnabled ? ARCHIVE_FIXED[id] : null;
  const path = eps && (type === 'movie' ? eps.movie : Object.values(eps)[0]);
  if (!path) return 0;
  const check = await lightCheck(c, { url: `${BASE}/download/${path}` }).catch((e) => ({ ok: false, error: true, reason: e?.message }));
  if (check.ok) return 1;
  return check.error || /HTTP (403|429|5\d\d)/.test(check.reason || '') ? null : 0;
}

// ---------- Play (streams.js) ----------
// El lugar reservado al final de la lista: no le pide nada a nadie. Si el cliente llega a él, streams.js llama a
// archiveCandidates y elige de verdad
export function archivePlaceholder() {
  return {
    arPending: true,
    stream: { url: `${BASE}/`, name: 'archive.org (pendiente)' },
    info: { quality: 0, codec: null, hdr: 'SDR', languages: ['es'] },
    accountId: ARCHIVE_ID, src: SRC, pool: POOL, priority: 999, last: true, archive: true,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${BASE}/`, contentType: 'text/html' },
  };
}

export async function archiveCandidates(c, type, id) {
  if (!c.cfg.archiveEnabled) return [];
  const hit = await find(c, type, id);
  if (!hit) return [];
  return [{
    stream: { url: fileUrl(hit.item, hit.file), name: 'archive.org', title: 'Latino' },
    info: { quality: hit.height || null, codec: hit.mp4 && hit.derivative ? 'H264' : null, hdr: 'SDR', languages: ['es'] },
    accountId: ARCHIVE_ID,
    src: SRC,
    pool: POOL,
    priority: 999,
    archive: true, // no marca el título como reproducible (no aporta contenido)
    noSave: true, // queda guardado aquí (kv archive:<tipo>:<id>)
  }];
}

// ---------- Diagnóstico: /v1/archive?type=movie&id=tt… (la búsqueda + 1 byte; no guarda nada nuevo si ya estaba) ----------
export async function archiveProbe(c, type, id) {
  const out = { type, id };
  try {
    const fixed = await archiveFixed(c, type, id);
    const list = fixed.length ? fixed : await archiveCandidates(c, type, id);
    out.url = list[0]?.stream.url || null;
    if (out.url) out.check = await lightCheck(c, list[0].stream).catch((e) => ({ error: String(e?.message || e) }));
  } catch (err) {
    out.error = String(err?.message || err);
  }
  out.lastError = lastError;
  return out;
}

// ---------- /v1/status ----------
export function archiveStatus(c) {
  const on = Boolean(c.cfg.archiveEnabled);
  return {
    id: ARCHIVE_ID,
    name: 'archive.org (última opción al reproducir; no aporta títulos)',
    available: on,
    accounts: [{
      account: 'archive.org (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: 'archive.org',
    }],
  };
}
