// LatAnime (latanime.org), fuente de anime en latino (pedido del usuario 06-12, tras descartar Kawaii Animes por su
// candado nativo). LatAnime le responde 403 a Cloudflare (06-12), así que el Worker NO le pide nada: el índice
// (scripts/latanime-index.mjs, en GitHub al publicar la web) une cada página con IMDb y guarda, por capítulo, el código de
// su servidor Filemoon/Byse. Sale en Pages: latanime/<2 últimos dígitos del id>.json =
//   { "tt…": [[temporada, slug, desfase, capítulos, "t"|"m", "lat", [código por capítulo]]] }
// Filemoon (filemoon.sx/api/videos/<código>) entrega el video cifrado AES-256-GCM con la clave en key_parts; al
// descifrarlo sale un master.m3u8 1080p. El Worker lo hace SOLO para verificar (REGLA 2): esa dirección no sirve desde
// otra red (06-12: la lista del video da 404). A la app (hs=1) se le manda el código y lo abre ella desde la casa; la web
// no recibe LatAnime.
// Si LatAnime cae, sus videos siguen mientras Filemoon los tenga (REGLA 6).
//
// Consumo: play de la app 0 subpeticiones (índice en memoria; 1 a Pages por archivo cada 6 h por instancia); web nada;
// verificación 1 a Filemoon + hasta 3 a su CDN. Nunca se guarda su dirección (token que vence): noSave.
import { getDetails } from './catalog.js';
import { indexAddDue, indexAddStep, readAdd } from './animeav1.js';
import { lightCheck } from './health.js';

export const LATANIME_ID = 'latanime';
const FILEMOON = 'https://filemoon.sx';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: LATANIME_ID, name: 'LatAnime', available: true };
const SRC = { id: LATANIME_ID, available: true, limit() {}, recovered() {} };
let lastError = null;
const shards = new Map(); // '24' → { at, value }

// ---------- Resolución de Filemoon/Byse (estilo Worker: atob/crypto.subtle/fetch) ----------
function b64u(s) {
  s = (s || '').replace(/-/g, '+').replace(/_/g, '/');
  const bin = atob(s + '='.repeat((4 - (s.length % 4)) % 4));
  const a = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i);
  return a;
}

function concatBytes(arrays) {
  let len = 0;
  for (const a of arrays) len += a.length;
  const out = new Uint8Array(len);
  let o = 0;
  for (const a of arrays) { out.set(a, o); o += a.length; }
  return out;
}

// Byse / Filemoon-family: /api/videos/<code> → playback AES-256-GCM. Clave en key_parts; con version v se prueba
// [parts[v-1], parts[30-v]] y luego todas las partes concatenadas (rotación observada). Devuelve { url, referer }.
export async function resolveByse(embedUrl, timeoutMs = 12000) {
  const mm = /^(https?:\/\/[^/]+)\/e\/([a-z0-9]+)/i.exec(embedUrl);
  if (!mm) return null;
  const [, origin, code] = mm;
  const r = await fetch(`${origin}/api/videos/${code}`, {
    headers: { 'User-Agent': UA, Accept: 'application/json', Referer: `${origin}/e/${code}`, Origin: origin },
    signal: AbortSignal.timeout(timeoutMs),
  });
  if (!r.ok) return null;
  const data = await r.json();
  const pb = data && data.playback;
  if (!pb || !pb.iv || !pb.payload || !Array.isArray(pb.key_parts)) return null;
  const iv = b64u(pb.iv);
  const blob = b64u(pb.payload);
  const parts = pb.key_parts;
  const cands = [];
  const v = parseInt(pb.version, 10);
  if (Number.isFinite(v) && v >= 1 && v < 21 && parts.length > v - 1 && parts.length > 30 - v) cands.push([parts[v - 1], parts[30 - v]]);
  cands.push(parts);
  for (const sel of cands) {
    const keyBytes = concatBytes(sel.map(b64u));
    if (![16, 24, 32].includes(keyBytes.length)) continue;
    try {
      const key = await crypto.subtle.importKey('raw', keyBytes, 'AES-GCM', false, ['decrypt']);
      const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv }, key, blob);
      const info = JSON.parse(new TextDecoder().decode(plain).replace(/^﻿/, ''));
      const url = info && info.sources && info.sources[0] && info.sources[0].url;
      if (url) return { url, referer: `${origin}/` };
    } catch { /* prueba el siguiente candidato */ }
  }
  return null;
}

// ---------- Índice (Pages) ----------
async function shardFor(c, imdb) {
  const k = imdb.slice(-2);
  const m = shards.get(k);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.latanimeIndexUrl}/${k}.json`, { signal: AbortSignal.timeout(4000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    shards.set(k, { at: Date.now(), value });
    return value;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    if (m) shards.set(k, { at: Date.now() - 5 * 3600000, value: m.value }); // reintenta en 1 h
    return m?.value || {};
  }
}

// Qué slug y qué capítulo de LatAnime corresponden a este título (null si LatAnime no lo tiene). Mismo criterio de
// temporada/desfase/numeración absoluta que AnimeAV1. Entrada del índice: [temporada, slug, desfase, capítulos, tipo, idioma].
export async function latanimeTarget(c, type, id) {
  const imdb = id.split(':')[0];
  if (!/^tt\d+$/.test(imdb)) return null;
  return indexTarget(c, (await shardFor(c, imdb))[imdb], type, id);
}

// La entrada (y el capítulo dentro de ella) de una lista del índice para este título/episodio. La usan LatAnime y
// AnimeNeon (mismo formato: [temporada, slug, desfase, capítulos, tipo, idioma, [códigos]])
export async function indexTarget(c, list, type, id) {
  const [imdb, s, e] = id.split(':');
  if (!list?.length) return null;
  if (type === 'movie') {
    const m = list.find((x) => x[4] === 'm') || (list.length === 1 ? list[0] : null);
    return m ? { slug: m[1], ep: 1, lang: m[5] || 'lat', code: m[6]?.[0] || '' } : null;
  }
  const season = Number.isFinite(Number(s)) ? Number(s) : 1;
  const ep = Number(e) || 1;
  const tv = list.filter((x) => x[4] !== 'm');
  // El tramo de esta temporada que contiene el capítulo (temporadas partidas en dos y especiales tienen desfase)
  const inSeason = tv.filter((x) => x[0] === season).find((x) => ep > x[2] && (!x[3] || ep <= x[2] + x[3]));
  if (inSeason) return { slug: inSeason[1], ep: ep - inSeason[2], lang: inSeason[5] || 'lat', code: inSeason[6]?.[ep - inSeason[2] - 1] || '' };
  // Numeración seguida (One Piece, Naruto y toda página que junta temporadas): se cuentan los capítulos de las
  // temporadas anteriores en nuestra ficha (guardada; 0 subpeticiones casi siempre). Si pasa de los que tiene la página,
  // LatAnime no lo tiene (p. ej. una 2.ª temporada que aún no doblan)
  const abs = tv.find((x) => x[0] === -1);
  if (!abs || season < 1) return null;
  let n = ep;
  if (season > 1) {
    const d = await getDetails(c, 'series', imdb).catch(() => null);
    const before = (d?.seasons || []).filter((x) => x.number > 0 && x.number < season).reduce((k, x) => k + (x.episodes?.length || 0), 0);
    if (!before) return null;
    n = before + ep;
  }
  if (abs[3] && n > abs[3]) return null;
  return { slug: abs[1], ep: n, lang: abs[5] || 'lat', code: abs[6]?.[n - 1] || '' };
}

const langLabel = (lang) => (lang === 'cast' ? 'Castellano' : lang === 'sub' ? 'Subtitulado' : 'Latino');
const langCode = (lang) => (lang === 'sub' ? 'ja' : 'es');

// ---------- Play (streams.js) ----------
// hs: la app (1.9.333+, hs=1) abre los videos de Filemoon ella misma desde la casa («Filemoon guardado», con la ventana
// escondida de CineCalidad). Se le manda el código y no la dirección que sacó el Worker: esa dirección lleva datos de la
// red de quien la pidió (asn=) y puede no servir desde otra conexión. Así el play de la app no gasta la subpetición a
// Filemoon. La web y las apps viejas reciben la dirección sacada por el Worker.
export async function latanimeCandidates(c, type, id, { priority, hs = false, verifyOnly = false }) {
  if (!c.cfg.latanimeEnabled) return [];
  const t = await latanimeTarget(c, type, id);
  // El código de Filemoon viene en el índice (LatAnime le responde 403 a Cloudflare: el Worker no lee sus páginas)
  const code = t?.code;
  if (!code) return [];
  const subbed = t.lang === 'sub'; // subtitulado al final (streams.js), como AnimeAV1
  const info = { quality: 1080, codec: 'H264', hdr: 'SDR', languages: [langCode(t.lang)] };
  if (hs) {
    return [{
      stream: { url: `hoster:filemoon/${code}`, name: 'LatAnime (en el dispositivo)', title: langLabel(t.lang) },
      info, accountId: LATANIME_ID, src: SRC, pool: POOL, priority, noSave: true, subbed,
      hsExtract: { host: 'filemoon', code, origin: LATANIME_ID },
      // Lo comprueba la verificación del catálogo (latanimeCheck); aquí no se gasta nada más
      check: { ok: true, checkedAt: Date.now(), finalUrl: `hoster:filemoon/${code}`, contentType: 'application/vnd.apple.mpegurl' },
    }];
  }
  // Sin hs (la web y las apps viejas) no se ofrece: medido el 06-12, la dirección que saca el Worker trae la lista
  // principal desde otra red pero la del video da 404 siempre (va atada a quien la pidió). Solo sirve para verificar
  if (!verifyOnly) return [];
  const res = await resolveByse(`${FILEMOON}/e/${code}`, c.cfg.sourceTimeoutMs).catch((err) => { lastError = String(err.message || err).slice(0, 160); return null; });
  if (!res?.url) return [];
  return [{
    stream: { url: res.url, name: 'LatAnime', title: langLabel(t.lang), behaviorHints: { notWebReady: false }, headers: { Referer: res.referer, 'User-Agent': UA } },
    info, accountId: LATANIME_ID, src: SRC, pool: POOL, priority, noSave: true, subbed,
  }];
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function latanimeCheck(c, type, id) {
  if (!c.cfg.latanimeEnabled) return 0;
  let list;
  try {
    // Una serie sin capítulo: el 1.º de la primera página que tenga en el índice (puede ser solo la temporada 3)
    if (type === 'series' && !id.includes(':')) {
      // (el primer capítulo que tenga Filemoon)
      const entry = ((await shardFor(c, id))[id] || []).find((x) => x[4] !== 'm' && x[6]?.some(Boolean));
      if (!entry) return 0;
      const n = entry[6].findIndex(Boolean) + 1;
      id = entry[0] >= 0 ? `${id}:${entry[0]}:${entry[2] + n}` : `${id}:1:${n}`;
    }
    list = await latanimeCandidates(c, type, id, { priority: 0, verifyOnly: true });
  } catch {
    return null;
  }
  if (!list.length) return 0;
  // Medido el 06-12: su CDN responde 404 a los primeros pedidos de una lista y al rato la entrega (la arma al pedirla).
  // La misma dirección hasta 3 veces con 1,5 s entre medio; si no, «no se sabe» (Filemoon ya dijo que el video existe:
  // no se oculta el título por esto). Como mucho 4 subpeticiones
  let check;
  for (let i = 0; i < 3; i++) {
    if (i) await new Promise((r) => setTimeout(r, 1500));
    check = await lightCheck(c, list[0].stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
    if (check.ok) return 1;
  }
  return null;
}

// ---------- Diagnóstico: GET /v1/latanime?type=series&id=tt…:1:3 ----------
// code=<código>: resuelve ese video de Filemoon directo (para probar que Filemoon le responde al Worker)
export async function latanimeProbe(c, type, id, code = '') {
  const out = { type, id };
  try {
    out.target = id ? await latanimeTarget(c, type, id) : null;
    const k = code || out.target?.code;
    // La dirección entera: sirve para comprobar desde otra conexión que el video no va atado a la red del Worker
    if (k) out.video = await resolveByse(`${FILEMOON}/e/${k}`, 10000).then((x) => (x ? { ok: true, url: x.url, referer: x.referer } : { ok: false })).catch((e) => ({ error: String(e) }));
  } catch (err) {
    out.error = String(err.message || err);
  }
  out.lastError = lastError;
  return out;
}

// ---------- Cron: sumar al catálogo los animes del índice que aún no tenemos (igual que AnimeAV1) ----------
// Cada 24 h se lee latanime/all.json (1 subpetición) y se ve cuáles faltan en `titles` (~12 lecturas por índice, ~1.000
// filas una vez al día); de a 8 por vuelta, nombre y póster latinos de TMDB y se agregan. Entran ocultos hasta que la
// verificación (latanimeCheck) compruebe que dan video (REGLA 2). El trabajo va en /v1/internal/latanime.
const ADD_KEY = 'latanime:add';
export async function latanimeDue(c) {
  return Boolean(c.cfg.latanimeEnabled) && indexAddDue(c, ADD_KEY);
}
export async function latanimeStep(c) {
  if (!c.cfg.latanimeEnabled) return { skipped: 'apagada' };
  try {
    return await indexAddStep(c, ADD_KEY, c.cfg.latanimeIndexUrl);
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return { error: lastError };
  }
}

// ---------- /v1/status ----------
export async function latanimeStatus(c) {
  const on = Boolean(c.cfg.latanimeEnabled);
  return {
    id: LATANIME_ID,
    name: 'LatAnime (anime latino; Filemoon/Byse resuelto en el Worker)',
    available: on,
    accounts: [{
      account: 'LatAnime (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS: latanime)',
    }],
    catalog: on ? await readAdd(c, ADD_KEY).then((x) => ({ pending: x.pending.length, added: x.added, listAt: x.listAt ? new Date(x.listAt).toISOString() : null })).catch(() => null) : null,
  };
}
