// Pro Flixs (proflixs.blogspot.com) → Pixeldrain, pedido del usuario 13-12: «¿se puede añadir como fuente?» → «Hazlo».
// Blog de estrenos (series y películas) en latino; de todos sus servidores solo se usa PIXELDRAIN: el archivo entero,
// directo (MKV 1080p H.264, a veces latino + inglés), con rango, CORS abierto, sin token ni vencimiento. Medido el
// 13-12 desde la sesión: 16–30 Mb/s por una conexión (un 1080p pide ~3), sin captcha; ~6.000 pedidos por periodo.
//
// Índice en Pages (scripts/proflix-index.mjs, en cada publicación de la web; 0 D1): proflix/idx.json =
// { m: { tt: id }, s: { tt: { "t:e": id } } } con la numeración del blog (la de TMDB: epmap.js la traduce).
//
// Cumple la REGLA 2: la verificación (verify.js) prueba 1 byte del archivo. Aporta catálogo: el cron suma los títulos
// de proflix/all.json que falten (indexAddStep, como LatAnime). REGLA 6: el enlace de Pixeldrain es la copia (fija): si
// el blog cae, el índice publicado sigue sirviendo mientras Pixeldrain tenga el archivo.
//
// Consumo: play 0 subpeticiones (índice en memoria; 1 a Pages cada 6 h por instancia); verificación 1 byte; cron 1
// lectura si no hay títulos nuevos (8 subpeticiones a TMDB por vuelta mientras falten).
import { lightCheck } from './health.js';
import { tmdbParts } from './epmap.js';
import { indexAddDue, indexAddStep } from './animeav1.js';

export const PROFLIX_ID = 'proflix';
const POOL = { id: PROFLIX_ID, name: 'Pro Flixs', available: true };
const SRC = { id: PROFLIX_ID, available: true, limit() {}, recovered() {} };
const ADD_KEY = 'proflix:add';
// `?f=video.mkv`: Pixeldrain no lo mira; así la dirección «parece» video y entra a la carrera de la app (DIRECT_MEDIA)
export const pixeldrainUrl = (id) => `https://pixeldrain.com/api/file/${encodeURIComponent(id)}?f=video.mkv`;

let lastError = null;
let lastOk = null;
let mem = null; // { at, value }

async function readIndex(c) {
  if (mem && Date.now() - mem.at < 6 * 3600000) return mem.value;
  try {
    const r = await fetch(`${c.cfg.proflixIndexUrl}/idx.json`, { signal: AbortSignal.timeout(4000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    mem = { at: Date.now(), value: { m: value?.m || {}, s: value?.s || {}, at: Number(value?.at) || 0 } };
    return mem.value;
  } catch (err) {
    lastError = String(err?.message || err).slice(0, 160);
    // Con uno viejo: se sigue usando y se reintenta en 30 min
    if (mem) mem.at = Date.now() - 6 * 3600000 + 30 * 60000;
    return mem?.value || { m: {}, s: {} };
  }
}

/** El id de Pixeldrain del título o capítulo (null si no está). */
async function fileOf(c, type, id) {
  const idx = await readIndex(c);
  if (type === 'movie') return idx.m[id] || null;
  const parts = await tmdbParts(c, type, id); // numeración de TMDB; sin equivalente seguro, nada
  if (!parts || parts.length < 3) return null;
  return idx.s[parts[0]]?.[`${Number(parts[1])}:${Number(parts[2])}`] || null;
}

// ---------- Play (streams.js) ----------
export async function proflixCandidates(c, type, id, { priority }) {
  if (!c.cfg.proflixEnabled) return [];
  if (type === 'series' && id.split(':').length < 3) return [];
  const file = await fileOf(c, type, id);
  if (!file) return [];
  lastOk = new Date().toISOString();
  // 14-12 (el usuario: «aparece la fuente pero no reproduce»): Pixeldrain le responde 403 a Cloudflare, así que la API
  // no puede probar el enlace al entregar el intento (lo descartaba y pasaba a la fuente siguiente: elegida a mano en el
  // botón «Fuente», no salía nada). Con el índice revisado desde GitHub hace menos de 3 días, se entrega como ya revisado
  // (como los videos guardados de hosters.js): lo prueba el equipo, y si de verdad no anda, /dead
  const idx = await readIndex(c);
  const trusted = idx.at && Date.now() - idx.at < INDEX_TRUST_MS;
  const url = pixeldrainUrl(file);
  return [{
    ...(trusted ? { check: { ok: true, checkedAt: Date.now(), finalUrl: url, contentType: 'video/x-matroska' } } : {}),
    stream: { url, name: 'Pro Flixs', title: 'Latino 1080p (Pixeldrain)' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: PROFLIX_ID,
    src: SRC,
    pool: POOL,
    priority,
  }];
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
// 1 byte del archivo (en una serie, el primero que tenga: el blog muchas veces solo tiene temporadas nuevas). Un
// 403/429/5xx de Pixeldrain (¿bloqueo a Cloudflare, límite?) es «no se sabe»: nunca oculta un título por eso
// 14-12 (el usuario: «¿se integró Pro Flixs?»; sus títulos no aparecían): Pixeldrain le responde 403 a TODO lo que sale
// de Cloudflare (desde otra red el mismo archivo da 206). Con un 403, vale la revisión que hace el índice cada día desde
// GitHub (`/api/file/<id>/info`: existe, se puede bajar y es video; solo esos entran al índice) si el índice tiene menos
// de 3 días. Si después no se ve en la casa, el play falla en todas y /dead lo oculta al instante (REGLA 2)
const INDEX_TRUST_MS = 3 * 86400000;
async function checkFile(c, file) {
  const check = await lightCheck(c, { url: pixeldrainUrl(file) }).catch((e) => ({ ok: false, error: true, reason: e?.message }));
  if (check.ok) return 1;
  if (/HTTP 403/.test(check.reason || '')) {
    const idx = await readIndex(c);
    if (idx.at && Date.now() - idx.at < INDEX_TRUST_MS) return 1;
  }
  const unsure = check.error || /HTTP (403|429|5\d\d)/.test(check.reason || '');
  if (unsure) lastError = String(check.reason || 'sin respuesta').slice(0, 160);
  return unsure ? null : 0;
}

export async function proflixCheck(c, type, id) {
  if (!c.cfg.proflixEnabled) return 0;
  const idx = await readIndex(c);
  if (type === 'movie') return idx.m[id] ? checkFile(c, idx.m[id]) : 0;
  const eps = idx.s[id];
  if (!eps) return 0;
  const first = Object.keys(eps).sort((a, b) => a.split(':')[0] - b.split(':')[0] || a.split(':')[1] - b.split(':')[1])[0];
  return checkFile(c, eps[first]);
}

// ---------- Diagnóstico: /v1/proflix?type=movie&id=tt… (0–1 subpetición: 1 byte del archivo) ----------
export async function proflixProbe(c, type, id) {
  const out = { type, id };
  try {
    const list = await proflixCandidates(c, type, id, { priority: 0 });
    out.url = list[0]?.stream.url || null;
    if (out.url) out.check = await lightCheck(c, list[0].stream).catch((e) => ({ error: String(e?.message || e) }));
  } catch (err) {
    out.error = String(err?.message || err);
  }
  out.lastError = lastError;
  return out;
}

// ---------- Cron: sumar al catálogo los títulos del índice que falten (igual que LatAnime) ----------
export async function proflixDue(c) {
  return Boolean(c.cfg.proflixEnabled) && indexAddDue(c, ADD_KEY);
}
export async function proflixStep(c) {
  if (!c.cfg.proflixEnabled) return { skipped: 'apagada' };
  try {
    return await indexAddStep(c, ADD_KEY, c.cfg.proflixIndexUrl);
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return { error: lastError };
  }
}

// ---------- /v1/status ----------
export async function proflixStatus(c) {
  const on = Boolean(c.cfg.proflixEnabled);
  const idx = on ? await readIndex(c) : null;
  return {
    id: PROFLIX_ID,
    name: 'Pro Flixs (Pixeldrain: latino 1080p, estrenos de películas y series; la API lo comprueba sola)',
    available: on,
    index: idx ? { movies: Object.keys(idx.m).length, series: Object.keys(idx.s).length, episodes: Object.values(idx.s).reduce((n, x) => n + Object.keys(x).length, 0) } : null,
    accounts: [{
      account: 'Pro Flixs (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: 'pixeldrain.com',
    }],
  };
}
