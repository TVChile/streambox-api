// NasriPlay (nsrplay.space): API de "embeds" multi-fuente por TMDB ID. No es addon Stremio.
// Con la API Key (secreto NASRIPLAY_KEY) su endpoint /api/v1/embed/sources devuelve una lista de servidores,
// cada uno con el idioma y, los de vimeos, un enlace m3u8 directo (directUrl). Solo se usan los latinos.
// Sus enlaces de vimeos son libres (i=0.0): reproducen directo en la web y la app, sin extensión ni extracción.
// Llevan token con vencimiento (12 h): NUNCA se guardan (REGLA 12b); se piden de nuevo en cada play.
// Límite de la clave: 20 peticiones/minuto -> solo se usa al reproducir (1 por play), nunca en verificación
// masiva. Si avisa el límite (429 o casi sin cupo), se pausa un rato y no se le pide nada (REGLA 1/11/12).

import { tmdbGet } from './catalog.js';

export const NASRIPLAY_ID = 'nasriplay';
const DAY = 86400000;
const API = 'https://nsrplay.space';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36';
const FREE_LINK = /[?&]i=0\.0(?:&|$)/; // enlace de vimeos libre (no atado al agente): reproduce desde cualquier red
const LATINO = /latino/i; // la API rotula "Latino" / "Español Latino"
const URL_TTL = 30 * 60000; // se reutiliza el enlace resuelto 30 min (el token dura 12 h): menos peticiones

// Pausa por límite de la clave (como NetMirror/Nuve+): si avisa, no se le pide nada por un rato (se levanta solo)
class NasriPlayBusy extends Error {}
let blockedUntil = 0;
const npBlocked = () => Date.now() < blockedUntil;

// ---------- Resolver IMDb -> TMDB ----------
// Los ids propios de videoapi (va-movie-123 / va-tv-123) ya traen el tmdb. Los IMDb (tt...) se convierten con
// TMDB /find (cacheado 30 días: una vez por título).
async function toTmdb(c, type, titleId) {
  const va = /^va-(?:movie|tv)-(\d+)$/.exec(titleId);
  if (va) return va[1];
  if (!/^tt\d+$/.test(titleId) || !c.cfg.tmdbKey) return null;
  return c.cache.swr(`nasriplay:tmdb:${type}:${titleId}`, 30 * DAY, async () => {
    const field = type === 'series' ? 'tv_results' : 'movie_results';
    const d = await tmdbGet(c, `/find/${titleId}`, { external_source: 'imdb_id' });
    return d?.[field]?.[0]?.id ? String(d[field][0].id) : null;
  }, 60 * DAY);
}

// ---------- Fuentes ----------
async function fetchSources(c, type, tmdbId, season, episode) {
  if (npBlocked()) throw new NasriPlayBusy('NasriPlay en pausa (límite reciente)');
  const path = type === 'series'
    ? `/api/v1/embed/sources/tv/${tmdbId}/${season}/${episode}`
    : `/api/v1/embed/sources/movie/${tmdbId}`;
  const res = await fetch(`${API}${path}`, {
    headers: { 'X-API-Key': c.cfg.nasriplayKey, 'User-Agent': UA, Accept: 'application/json' },
    signal: AbortSignal.timeout(8000),
  });
  if (res.status === 429) {
    const reset = Number(res.headers.get('ratelimit-reset')) || 60;
    blockedUntil = Date.now() + reset * 1000;
    throw new NasriPlayBusy('NasriPlay: límite de peticiones');
  }
  if (!res.ok) throw new Error(`NasriPlay HTTP ${res.status}`);
  // Respetar el límite: si casi no queda cupo, pausar hasta que se reinicie la ventana (RATE_LIMIT_RESERVE)
  const rem = Number(res.headers.get('ratelimit-remaining'));
  const reset = Number(res.headers.get('ratelimit-reset')) || 60;
  if (Number.isFinite(rem) && rem <= 1) blockedUntil = Date.now() + reset * 1000;
  const data = await res.json();
  return data?.success ? data.servers || [] : [];
}

// El mejor enlace m3u8 directo en latino (prefiere los libres i=0.0), o null
function latinoDirect(servers) {
  const latino = servers.filter((s) => s.directUrl && LATINO.test(s.language || ''));
  return (latino.find((s) => FREE_LINK.test(s.directUrl)) || latino[0])?.directUrl || null;
}

// Enlace de play para un título (cacheado 30 min). Lanza NasriPlayBusy si está en pausa.
async function resolveUrl(c, type, titleId, season, episode) {
  const tmdbId = await toTmdb(c, type, titleId);
  if (!tmdbId) return null;
  const key = `nasriplay:url:${type}:${titleId}${type === 'series' ? `:${season}:${episode}` : ''}`;
  return c.cache.swr(key, URL_TTL, async () => {
    const servers = await fetchSources(c, type, tmdbId, season, episode);
    return latinoDirect(servers);
  }, URL_TTL);
}

// ---------- Play (streams.js) ----------
// Candidato de reproducción: enlace m3u8 directo en latino. Va después de las fuentes configuradas y, como es un
// scraper no oficial, nunca le gana a otra fuente (last). Su CDN (vimeos) responde 403 a Cloudflare: no se
// verifica aquí; el enlace es libre (i=0.0) y lo reproduce el cliente. Si no reproduce, la web/app avisa /dead.
export async function nasriplayCandidate(c, type, id, { priority }) {
  if (!c.cfg.nasriplayEnabled || !c.cfg.nasriplayKey) return [];
  const [titleId, season, episode] = id.split(':');
  const url = await resolveUrl(c, type, titleId, season, episode).catch(() => null);
  if (!url) return [];
  return [{
    stream: { url, name: 'NasriPlay HLS' },
    info: { quality: 0, codec: null, hdr: 'SDR', languages: ['es'] },
    accountId: NASRIPLAY_ID,
    src: { id: NASRIPLAY_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NASRIPLAY_ID, name: 'NasriPlay', available: true },
    priority,
    last: true,
    check: { ok: true, checkedAt: Date.now(), finalUrl: url, contentType: 'application/vnd.apple.mpegurl' },
  }];
}

// ---------- /v1/status ----------
export function nasriplayStatus(c) {
  const paused = npBlocked();
  const on = Boolean(c.cfg.nasriplayEnabled && c.cfg.nasriplayKey);
  return {
    id: NASRIPLAY_ID,
    name: 'NasriPlay (solo latino)',
    available: on && !paused,
    accounts: [{
      account: 'NasriPlay (API key)',
      loaded: Boolean(c.cfg.nasriplayKey),
      paused,
      pausedForSeconds: paused ? Math.ceil((blockedUntil - Date.now()) / 1000) : 0,
      available: on && !paused,
      lastError: !c.cfg.nasriplayEnabled
        ? 'apagada (NASRIPLAY_ENABLED)'
        : !c.cfg.nasriplayKey
        ? 'sin API key (NASRIPLAY_KEY)'
        : paused
        ? 'en pausa (límite de peticiones)'
        : null,
    }],
  };
}
