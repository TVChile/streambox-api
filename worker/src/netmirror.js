// NetMirror (espejo de Netflix, no es addon Stremio, sin cuenta ni límite de reproducciones).
// Usa la API /newtv/ que no necesita el pase (cookie t_hash_t). La URL de la API se resuelve
// dinámicamente desde uno de los dominios de descubrimiento (/checknewtv.php → token_hash en base64).
// Solo español latino: un título cuenta solo si su m3u8 trae una pista de audio "spa".
// Play: el m3u8 maestro. Su CDN exige Referer (el player.php lo dice) y Cookie hd=on (1080p).
// La web necesita la extensión (regla declarativeNetRequest); sin ella, la pide.
// No se guarda ningún enlace (saved_links): el m3u8 lleva token.

import { cinemeta, tmdbGet } from './catalog.js';
import { normalize } from './text.js';

export const NETMIRROR_ID = 'netmirror';
const DAY = 86400000;
const now = () => Math.floor(Date.now() / 1000);
const cdnBase = (c) => c.cfg.netmirrorUrl;

// NetMirror bloquea por un rato cuando recibe muchas peticiones seguidas desde una IP y, en vez del video o del
// JSON, devuelve una página "Too Many Requests / STOP Abuse / Netmirror.app". Eso NO es "no lo tiene": es
// "ocupado, esperar unos minutos". Este texto nunca aparece en una respuesta real, así que sirve para detectarlo.
const RATE_LIMITED = /too many requests|stop abuse|netmirror\.app/i;
class NetMirrorBusy extends Error {}
// Tras un bloqueo no se le pide nada por un rato (se levanta solo): así no seguimos disparando el límite y no
// gastamos peticiones en vano (REGLA 1/11). En memoria de la instancia: corta la ráfaga del cron sin leer D1.
const BLOCK_PAUSE_MS = 10 * 60000;
let blockedUntil = 0;
const nmBlocked = () => Date.now() < blockedUntil;
function markBusy() {
  blockedUntil = Date.now() + BLOCK_PAUSE_MS;
  throw new NetMirrorBusy('NetMirror ocupado (límite de peticiones)');
}

// NetMirror responde 403 a todo lo que sale de Cloudflare (registros del 15-11: cada play y cada verificación);
// desde una casa sí responde. Tras un 403 el Worker no le pide nada por 6 h y el play se lo pasa a la app, que lo
// saca desde el teléfono (appCandidate). Así no se gastan subpeticiones en vano (REGLA 1): 1 escritura cada 6 h.
class NetMirrorCfBlocked extends Error {}
const CF_BLOCK_KEY = 'netmirror:cfblock';
const CF_BLOCK_MS = 6 * 3600000;
let cfBlock = { checkedAt: 0, until: 0 };
async function cfBlocked(c) {
  if (cfBlock.until > Date.now()) return true;
  if (Date.now() - cfBlock.checkedAt < 5 * 60000) return false;
  cfBlock.checkedAt = Date.now();
  cfBlock.until = (await c.cache.get(CF_BLOCK_KEY).catch(() => null))?.value?.until || 0;
  return cfBlock.until > Date.now();
}
function markCfBlocked(c) {
  const fresh = cfBlock.until <= Date.now();
  cfBlock = { checkedAt: Date.now(), until: Date.now() + CF_BLOCK_MS };
  if (fresh) c.ctx?.waitUntil?.(c.cache.set(CF_BLOCK_KEY, { until: cfBlock.until }, CF_BLOCK_MS).catch(() => {}));
  throw new NetMirrorCfBlocked('NetMirror HTTP 403 (bloquea a Cloudflare: lo saca la app)');
}

// ---------- Cabeceras y dominios de la API /newtv/ ----------

const NEWTV_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0 /OS.GatuNewTV v1.0';
const NEWTV_BASE_HEADERS = {
  'Cache-Control': 'no-cache, no-store, must-revalidate',
  Pragma: 'no-cache',
  Expires: '0',
  'X-Requested-With': 'NetmirrorNewTV v1.0',
  'User-Agent': NEWTV_UA,
  Accept: 'application/json, text/plain, */*',
  Ott: 'nf',
};

// Dominios de descubrimiento (base64): cada uno tiene /checknewtv.php que devuelve { token_hash }
// con la URL real de la API en base64. Si uno no responde se prueba el siguiente.
const NEWTV_DOMAINS = [
  'aHR0cHM6Ly9tb2JpbGVkZXRlY3RzLmNvbQ==',
  'aHR0cHM6Ly9tb2JpbGVkZXRlY3QuYXBw',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LmFydA==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LmNj',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LmNsaWNr',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0Lmluaw==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LmxpdmU=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LnBybw==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LnNob3A=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LnNpdGU=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LnNwYWNl',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LnN0b3Jl',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0LnZpcA==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0Lndpa2k=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0Lnh5eg==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5hcnQ=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5jYw==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbmZv',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbms=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5saXZl',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5wcm8=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5zdG9yZQ==',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy50b3A=',
  'aHR0cHM6Ly9tb2JpZGV0ZWN0cy54eXo=',
];

// ---------- Desde dónde se le habla ----------
// Todo lo que se le pide a NetMirror (resolución, API, m3u8) sale del Durable Object NetMirrorProxy
// (este de Norteamérica, locationHint "enam") para que su CDN no rechace por región.
// Sin el binding NETMIRROR_PROXY (pruebas locales), directo.
export class NetMirrorProxy {
  async fetch(req) {
    if (req.method !== 'POST') return new Response('Solo POST', { status: 405 });
    const { url, method = 'GET', headers = {}, body, redirect = 'follow', timeoutMs = 6000 } = await req.json();
    if (!/^https:\/\//.test(url)) return new Response('URL inválida', { status: 400 });
    const res = await fetch(url, { method, headers, body, redirect, signal: AbortSignal.timeout(timeoutMs) });
    const out = new Headers();
    for (const h of ['content-type', 'location']) if (res.headers.get(h)) out.set(h, res.headers.get(h));
    for (const ck of res.headers.getSetCookie?.() || []) out.append('set-cookie', ck);
    return new Response(res.body, { status: res.status, headers: out });
  }
}

function nmFetch(c, url, { timeoutMs = 6000, ...init } = {}) {
  const ns = c.env?.NETMIRROR_PROXY;
  if (!ns) return fetch(url, { ...init, signal: AbortSignal.timeout(timeoutMs) });
  const stub = ns.get(ns.idFromName('netmirror'), { locationHint: 'enam' });
  return stub.fetch('https://netmirror/', {
    method: 'POST',
    body: JSON.stringify({ url, ...init, timeoutMs }),
    redirect: 'manual',
    signal: AbortSignal.timeout(timeoutMs + 3000),
  });
}

// ---------- Resolución de la URL de la API /newtv/ ----------

const NEWTV_KEY = 'netmirror:newtv:base';
const NEWTV_TTL = 6 * 3600000;
let newTvMemo = { at: 0, value: null };

async function resolveNewTvUrl(c) {
  if (Date.now() - newTvMemo.at < 3600000 && newTvMemo.value) return newTvMemo.value;
  const row = await c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(NEWTV_KEY).first().catch(() => null);
  if (row) {
    const saved = JSON.parse(row.value);
    if (Date.now() - saved.at < NEWTV_TTL) {
      newTvMemo = { at: Date.now(), value: saved.url };
      return saved.url;
    }
  }
  const url = await discoverNewTvUrl(c);
  newTvMemo = { at: Date.now(), value: url };
  await c.cache.set(NEWTV_KEY, { url, at: Date.now() }, NEWTV_TTL);
  return url;
}

async function discoverNewTvUrl(c) {
  for (const encoded of NEWTV_DOMAINS) {
    const domain = atob(encoded);
    try {
      const res = await nmFetch(c, `${domain}/checknewtv.php`, {
        headers: { ...NEWTV_BASE_HEADERS },
        timeoutMs: 5000,
      });
      if (!res.ok) continue;
      const data = await res.json();
      if (!data?.token_hash) continue;
      return atob(data.token_hash).replace(/\/+$/, '');
    } catch { /* siguiente dominio */ }
  }
  throw new Error('no se pudo resolver la URL de la API NewTV');
}

// ---------- Peticiones a la API /newtv/ ----------

async function api(c, path, extraHeaders = {}) {
  const apiBase = await resolveNewTvUrl(c);
  const res = await nmFetch(c, `${apiBase}${path}`, {
    headers: { ...NEWTV_BASE_HEADERS, ...extraHeaders },
  });
  if (res.status === 403) markCfBlocked(c);
  if (!res.ok) throw new Error(`NetMirror HTTP ${res.status}`);
  const text = await res.text();
  if (RATE_LIMITED.test(text)) markBusy();
  return JSON.parse(text);
}

// ---------- Cron: refresca la URL de la API ----------

export async function netmirrorStep(c) {
  if (!c.cfg.netmirrorEnabled) return { skipped: 'apagada' };
  try {
    const url = await discoverNewTvUrl(c);
    newTvMemo = { at: Date.now(), value: url };
    await c.cache.set(NEWTV_KEY, { url, at: Date.now() }, NEWTV_TTL);
    return { apiUrl: url };
  } catch (err) {
    return { error: err.message };
  }
}

// Por qué falló NetMirror en el teléfono (nmerr del play). Solo los fallos reales: "no lo tiene", "sin audio
// latino" o "sin el episodio" no son fallas (la app pasa sola a la siguiente fuente). 1 escritura por fallo real.
const ERR_KEY = 'netmirror:apperrors';
const NOT_A_FAILURE = /no lo tiene|no tiene el episodio|sin audio latino|sin video/i;
export async function netmirrorReport(c, type, id, msg) {
  if (NOT_A_FAILURE.test(String(msg))) return;
  const prev = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  await c.cache.set(ERR_KEY, [{ at: new Date().toISOString(), title: `${type}:${id}`, error: String(msg).slice(0, 300) }, ...prev].slice(0, 15), 7 * DAY);
}

export async function netmirrorStatus(c) {
  let apiUrl = null;
  try { apiUrl = await resolveNewTvUrl(c); } catch { /* sin URL resuelta */ }
  const errors = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  return {
    id: NETMIRROR_ID,
    name: 'NetMirror (solo latino)',
    available: c.cfg.netmirrorEnabled && Boolean(apiUrl),
    accounts: [{
      account: 'NetMirror (sin cuenta)',
      loaded: Boolean(apiUrl),
      paused: false,
      pausedForSeconds: 0,
      available: c.cfg.netmirrorEnabled && Boolean(apiUrl),
      lastError: !c.cfg.netmirrorEnabled ? 'apagada (NETMIRROR_ENABLED)' : !apiUrl ? 'sin URL de la API resuelta' : errors[0]?.error || null,
      apiUrl,
      // Bloquea a Cloudflare: el Worker no le pregunta y lo saca la app desde el teléfono (Netflix y Prime)
      blockedForServer: await cfBlocked(c),
      firstOnPlay: Boolean(c.cfg.netmirrorFirst),
      // Fallos reales en el teléfono (no cuenta "no lo tiene" ni "sin latino"): nmerr del play
      recentErrors: errors,
    }],
  };
}

// ---------- Búsqueda y fichas ----------

const yearOf = (m) => Number(String(m?.year || m?.releaseInfo || '').slice(0, 4)) || null;

// IMDb → { id (main_id para player), seasons: [{ n, id }] } de NetMirror, o null
// Busca primero con el nombre en inglés (Cinemeta) y, si no encuentra coincidencia exacta,
// con el nombre en español latino (TMDB, 1 subpetición extra solo cuando hace falta).
// Si aun así no hay coincidencia exacta, acepta el primer resultado que coincida en tipo y año.
async function lookup(c, type, imdbId) {
  return c.cache.swr(`netmirror:id:${type}:${imdbId}`, 7 * DAY, async () => {
    const meta = await cinemeta(c, type, imdbId);
    if (!meta?.name) throw new Error('sin ficha en Cinemeta');
    const nameEn = normalize(meta.name);
    const year = yearOf(meta);
    // Nombres con los que buscar: el de Cinemeta (inglés) y, si existe, el de TMDB (español latino)
    const names = [meta.name];
    const tmdbField = type === 'movie' ? 'movie_results' : 'tv_results';
    const tmdb = c.cfg.tmdbKey ? await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang || 'es-MX' }).catch(() => null) : null;
    const tmdbName = tmdb?.[tmdbField]?.[0]?.[type === 'movie' ? 'title' : 'name'];
    if (tmdbName && normalize(tmdbName) !== nameEn) names.push(tmdbName);
    const allNorm = new Set(names.map(normalize));
    // Buscar con cada nombre; juntar los resultados sin repetidos
    const seen = new Set();
    const results = [];
    for (const q of names) {
      const found = await api(c, `/newtv/search.php?s=${encodeURIComponent(q)}`);
      for (const r of found.searchResult || []) {
        if (seen.has(r.id)) continue;
        seen.add(r.id);
        results.push(r);
      }
    }
    // Primero los que coinciden exactamente en nombre (inglés o español); luego los demás
    const exact = results.filter((r) => allNorm.has(normalize(r.t)));
    const rest = results.filter((r) => !allNorm.has(normalize(r.t)));
    // Pocos candidatos para no gastar peticiones (REGLA 1): los de nombre exacto van primero, así casi siempre
    // el correcto está entre los 2 primeros; el filtro por tipo y año de abajo descarta los que no son.
    const candidates = [...exact, ...rest].slice(0, 2);
    for (const r of candidates) {
      const post = await api(c, `/newtv/post.php?id=${encodeURIComponent(r.id)}`, { Lastep: '', Usertoken: '' });
      const series = post.type === 't' || (post.episodes || []).some(Boolean);
      if (series !== (type === 'series')) continue;
      if (year && Math.abs((Number(post.year) || 0) - year) > 1) continue;
      const playId = String(post.main_id || r.id);
      return {
        id: playId,
        searchId: String(r.id),
        title: post.title || meta.name,
        // post.season[].s llega como "Season 1 (8 EP)" (antes era "1"): se saca el primer número de la cadena.
        seasons: series ? (post.season || []).map((s) => ({ n: Number((String(s.s || '').match(/\d+/) || [])[0]) || 0, id: String(s.id) })) : [],
      };
    }
    return null;
  }, 30 * DAY);
}

// Episodios de una temporada: número → id de NetMirror
async function episodeId(c, show, season, episode) {
  const sid = show.seasons.find((s) => s.n === season)?.id;
  if (!sid) return null;
  const eps = await c.cache.swr(`netmirror:eps:${show.id}:${season}`, 7 * DAY, async () => {
    const out = {};
    for (let page = 1; page <= 5; page++) {
      const d = await api(c, `/newtv/episodes.php?id=${sid}&page=${page}`);
      for (const e of d.episodes || []) if (e?.id) out[Number(String(e.ep).replace(/\D/g, ''))] = String(e.id);
      if (!d.nextPageShow) break;
    }
    return out;
  }, 30 * DAY);
  return eps[episode] || null;
}

// ---------- Video ----------

const attr = (line, name) => new RegExp(`${name}="([^"]*)"`).exec(line)?.[1] || '';
// Castellano: el idioma `eu_spa`/`es-ES` ya queda fuera por el filtro de lang; además, por si vinieran como `spa`,
// se descarta el nombre que lo diga ("European Spanish", "Castilian", "Castellano", "España"). Antes el regex
// incluía "spain", que es subcadena de "Spanish" y rechazaba la pista latina ("5. Spanish").
const isLatino = (t) => /^(spa|es-419|es-mx|es-la)$/i.test(t.lang) && !/european|castil|españa/i.test(t.name);

// Pide el m3u8 a player.php y revisa las pistas de audio y subtítulos
async function master(c, nmId) {
  const player = await api(c, `/newtv/player.php?id=${encodeURIComponent(nmId)}`, { Usertoken: '' });
  // La API /newtv/ devuelve status "otp" (no "ok") junto con un video_link válido: basta con que haya enlace
  // (el m3u8 y el filtro de latino, más abajo, comprueban que el video responde de verdad).
  if (!player.video_link) return null;
  const url = player.video_link;
  const referer = player.referer || `${cdnBase(c)}/`;
  const res = await nmFetch(c, url, { headers: { 'User-Agent': NEWTV_UA, Referer: referer, Cookie: 'hd=on' } });
  if (res.status === 403) markCfBlocked(c);
  if (!res.ok) throw new Error(`m3u8 HTTP ${res.status}`);
  const text = await res.text();
  if (RATE_LIMITED.test(text)) markBusy();
  if (!text.startsWith('#EXTM3U')) throw new Error('m3u8 inválido');
  const lines = text.split('\n');
  const media = lines.filter((l) => l.startsWith('#EXT-X-MEDIA:'));
  const audio = media.filter((l) => /TYPE=AUDIO/.test(l)).map((l) => ({ lang: attr(l, 'LANGUAGE'), name: attr(l, 'NAME') }));
  const subtitles = media.filter((l) => /TYPE=SUBTITLES/.test(l)).map((l) => ({ lang: attr(l, 'LANGUAGE'), name: attr(l, 'NAME'), codec: 'webvtt' }));
  const quality = Math.max(0, ...lines.map((l) => Number(/RESOLUTION=\d+x(\d+)/.exec(l)?.[1]) || 0));
  return { url, audio, subtitles, quality, referer };
}

// El video de una película o episodio con audio latino, o null. Error (red): se lanza
async function latinoVideo(c, type, id, why = []) {
  if (!c.cfg.netmirrorEnabled) return why.push('apagada'), null;
  // En pausa por un bloqueo reciente: no se le pide nada (se trata como "ocupado", no como caído)
  if (nmBlocked()) throw new NetMirrorBusy('NetMirror en pausa (bloqueo reciente)');
  // Bloquea a Cloudflare: ni se le pregunta (0 subpeticiones); el play se lo pasa a la app
  if (await cfBlocked(c)) throw new NetMirrorCfBlocked('bloquea a Cloudflare: lo saca la app');
  const [imdbId, season, episode] = id.split(':');
  if (!/^tt\d+$/.test(imdbId)) return why.push('sin IMDb'), null;
  const show = await lookup(c, type, imdbId);
  if (!show) return why.push('no está en NetMirror'), null;
  const nmId = type === 'series' ? await episodeId(c, show, Number(season), Number(episode)) : show.id;
  if (!nmId) return why.push(`sin el episodio (NetMirror ${show.id})`), null;
  const m = await master(c, nmId);
  if (!m) return why.push(`player sin video (${nmId})`), null;
  const latino = m.audio.findIndex(isLatino);
  if (latino < 0) return why.push(`sin latino: ${m.audio.map((t) => t.lang).join(',')}`), null;
  return { ...m, latino };
}

const logMiss = (c, what, id, reason) => console.log('[netmirror]', what, id, c.colo || '', reason);

// ---------- Verificación (verify.js) y play (streams.js) ----------

export async function netmirrorCheck(c, type, id) {
  const why = [];
  try {
    if (await latinoVideo(c, type, type === 'series' ? `${id}:1:1` : id, why)) return 1;
    if (why[0] !== 'apagada') logMiss(c, 'verificación', id, why.join('; '));
    return 0;
  } catch (err) {
    // 22-11 (el usuario: «no debe aparecer ningún título que las fuentes no tengan», tras «Sheriff Country»): NetMirror
    // bloquea a Cloudflare desde el 24-10, así que aquí SIEMPRE daba «no se sabe» (null) y con eso la verificación nunca
    // podía concluir «no»: un título cuya fuente murió seguía visible hasta 10 días. Bloqueada = no lo confirma (0). La
    // app igual le pregunta a NetMirror desde la casa al reproducir y al buscar
    if (err instanceof NetMirrorCfBlocked) return 0;
    logMiss(c, 'verificación', id, `error: ${err.message}`);
    return null;
  }
}

// Cabeceras para el reproductor: el Referer que dice el player y hd=on para el 1080p
export const netmirrorHeaders = (c) => ({ Referer: `${cdnBase(c)}/`, Cookie: 'hd=on' });
function buildHeaders(referer) { return { Referer: referer, Cookie: 'hd=on' }; }

export async function netmirrorCandidate(c, type, id, { web, ext, priority, app }) {
  const why = [];
  let unknown = false;
  let cfBlockedNow = false;
  const v = await latinoVideo(c, type, id, why).catch((err) => ((unknown = true), (cfBlockedNow = err instanceof NetMirrorCfBlocked), why.push(`error: ${err.message}`), null));
  if (!v) {
    if (why[0] !== 'sin IMDb' && why[0] !== 'apagada' && !cfBlockedNow) logMiss(c, 'play', id, why.join('; '));
    const extract = unknown && app && !web ? await appCandidate(c, type, id, priority).catch(() => null) : null;
    return { items: [], unknown, extract };
  }
  const headers = buildHeaders(v.referer);
  const audio = v.audio.map((t, i) => ({ lang: i === v.latino ? 'es-419' : t.lang, title: t.name, default: i === v.latino }));
  const subs = (v.subtitles || []).map((t) => ({ lang: t.lang, name: t.name, codec: t.codec || 'webvtt' }));
  return { items: [{
    stream: { url: v.url, name: 'NetMirror HLS' },
    info: { quality: v.quality, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: NETMIRROR_ID,
    src: { id: NETMIRROR_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NETMIRROR_ID, name: 'NetMirror', available: true },
    priority,
    headers,
    needsExtension: true,
    last: Boolean(web && !ext),
    check: { ok: true, checkedAt: Date.now(), finalUrl: v.url, contentType: 'application/vnd.apple.mpegurl', media: { audio, subtitles: subs } },
  }], unknown: false };
}

// ---------- En el teléfono (app de Android) ----------
// Lo que la app necesita para sacar el video ella misma con la API /newtv/: la URL de la API resuelta,
// el título (nombre en inglés y año, de Cinemeta), y el id si ya se buscó antes.
async function appCandidate(c, type, id, priority) {
  if (!c.cfg.netmirrorEnabled) return null;
  const [imdbId, season, episode] = id.split(':');
  if (!/^tt\d+$/.test(imdbId)) return null;
  const saved = await c.cache.get(`netmirror:id:${type}:${imdbId}`).catch(() => null);
  if (saved && !saved.value) return null;
  const show = saved?.value || null;
  const meta = show ? null : await cinemeta(c, type, imdbId);
  if (!show && !meta?.name) return null;
  let epId = null;
  if (show && type === 'series') epId = (await c.cache.get(`netmirror:eps:${show.id}:${season}`).catch(() => null))?.value?.[Number(episode)] || null;
  let newTvBase = null;
  try { newTvBase = await resolveNewTvUrl(c); } catch { /* la app resuelve sola */ }
  const info = {
    base: cdnBase(c),
    newTvBase,
    type,
    imdb: imdbId,
    name: show?.title || meta.name,
    year: show ? null : yearOf(meta),
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
    ...(show ? { id: show.id, seasons: show.seasons } : {}),
    ...(epId ? { episodeId: epId } : {}),
  };
  return {
    stream: { url: `${cdnBase(c)}/`, name: 'NetMirror HLS (en el teléfono)' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: NETMIRROR_ID,
    src: { id: NETMIRROR_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NETMIRROR_ID, name: 'NetMirror', available: true },
    priority,
    nmExtract: info,
    known: Boolean(show),
    last: !show,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${cdnBase(c)}/`, contentType: 'application/vnd.apple.mpegurl' },
  };
}
