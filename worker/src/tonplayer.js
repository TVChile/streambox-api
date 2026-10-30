// TONPlayer (tonplayer.space): API de servidores multi-idioma por TMDB ID. Sin API key, sin cuenta.
// /api/movie/{tmdb} y /api/tv/{tmdb}/{season}/{episode} devuelven servidores con idioma, calidad y un
// token JWT que codifica la URL del embed. /api/resolve?token=... devuelve la URL del embed (iframe).
//
// El Worker SÍ alcanza la API de TONPlayer (responde a Cloudflare), así que pre-filtra los servidores
// latinos y pasa la lista al dispositivo para que resuelva el embed y saque el m3u8.
// Sin clave ni límite de peticiones: se puede llamar en cada play sin costo.

import { tmdbGet } from './catalog.js';

export const TONPLAYER_ID = 'tonplayer';
const DAY = 86400000;
const API = 'https://player.tonplayer.space';

// ---------- Resolver IMDb -> TMDB ----------
async function toTmdb(c, type, titleId) {
  const va = /^va-(?:movie|tv)-(\d+)$/.exec(titleId);
  if (va) return va[1];
  if (!/^tt\d+$/.test(titleId) || !c.cfg.tmdbKey) return null;
  return c.cache.swr(`tonplayer:tmdb:${type}:${titleId}`, 30 * DAY, async () => {
    const field = type === 'series' ? 'tv_results' : 'movie_results';
    const d = await tmdbGet(c, `/find/${titleId}`, { external_source: 'imdb_id' });
    return d?.[field]?.[0]?.id ? String(d[field][0].id) : null;
  }, 60 * DAY);
}

// ---------- Pedir servidores a TONPlayer ----------
async function fetchServers(c, type, tmdb, season, episode) {
  const path = type === 'series' ? `/api/tv/${tmdb}/${season}/${episode}` : `/api/movie/${tmdb}`;
  const res = await fetch(`${API}${path}`, {
    headers: { Accept: 'application/json', Referer: `${API}/` },
    signal: AbortSignal.timeout(c.cfg.sourceTimeoutMs),
  });
  if (!res.ok) return null;
  const data = await res.json();
  if (!data?.success || !Array.isArray(data.servers)) return null;
  return data.servers;
}

// ---------- Play (streams.js) ----------
export async function tonplayerCandidate(c, type, id, { priority }) {
  if (!c.cfg.tonplayerEnabled) return [];
  const [titleId, season, episode] = id.split(':');
  const tmdb = await toTmdb(c, type, titleId).catch(() => null);
  if (!tmdb) return [];

  const servers = await fetchServers(c, type, tmdb, season, episode).catch(() => null);
  if (!servers?.length) return [];

  // Solo latinos (el usuario quiere contenido en español)
  const latino = servers.filter((s) => /latino/i.test(s.idioma));
  if (!latino.length) return [];

  const extract = {
    api: API,
    type,
    tmdb,
    servers: latino.map((s) => ({ id: s.id, servidor: s.servidor, calidad: s.calidad, token: s.token })),
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
  };
  return [{
    stream: { url: `${API}/`, name: 'TONPlayer (en el dispositivo)' },
    info: { quality: qualityFromServers(latino), codec: null, hdr: 'SDR', languages: ['es'] },
    accountId: TONPLAYER_ID,
    src: { id: TONPLAYER_ID, available: true, limit() {}, recovered() {} },
    pool: { id: TONPLAYER_ID, name: 'TONPlayer', available: true },
    priority,
    last: true,
    tpExtract: extract,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${API}/`, contentType: 'application/vnd.apple.mpegurl' },
  }];
}

function qualityFromServers(servers) {
  let best = 0;
  for (const s of servers) {
    const q = /1080/i.test(s.calidad) ? 1080 : /720/i.test(s.calidad) ? 720 : /480/i.test(s.calidad) ? 480 : 0;
    if (q > best) best = q;
  }
  return best;
}

// ---------- /v1/status ----------
export function tonplayerStatus(c) {
  const on = Boolean(c.cfg.tonplayerEnabled);
  return {
    id: TONPLAYER_ID,
    name: 'TONPlayer (solo latino, en el dispositivo)',
    available: on,
    accounts: [{
      account: 'TONPlayer (sin clave)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: !on ? 'apagada (TONPLAYER_ENABLED)' : null,
    }],
  };
}
