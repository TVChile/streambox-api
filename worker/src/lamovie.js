// LaMovie (lamovie.org), pedido del usuario 15-11: trae torrents «Latino/Inglés Dual 1080p» por título (API
// /wp-api/v1/player?postId=<id>&demo=0; `downloads` con `language: "Latino/Inglés Dual 1080p"` y `provider: "utorrent"`
// → magnet). Solo para la app de Android (`lm=1`), que lo reproduce con Peerflix (Torrent.kt). El Worker NO le pide
// nada a LaMovie (0 subpeticiones): manda en el play los datos de TMDB para que la app arme el slug y busque:
//   { base, type, name, original, year, season?, episode? }
//
// No agrega títulos al catálogo (no se puede verificar un torrent con 1 byte desde el servidor: REGLA 2). Es una
// opción más al reproducir, justo antes de Peerflix (otra fuente de torrents). Si no trae dual, la app pasa sola a
// la siguiente. Nunca se guarda su enlace (los magnets llevan trackers que cambian).
import { tmdbGet } from './catalog.js';

export const LAMOVIE_ID = 'lamovie';
const DAY = 86400000;
const POOL = { id: LAMOVIE_ID, name: 'LaMovie', available: true };
const SRC = { id: LAMOVIE_ID, available: true, limit() {}, recovered() {} };

// Nombre en latino, nombre original y año de TMDB (misma caché que GnulaHD: 30 días; casi siempre ya cacheado)
async function tmdbInfo(c, type, imdbId) {
  if (!c.cfg.tmdbKey || !/^tt\d+$/.test(imdbId)) return null;
  return c.cache.swr(`lamovie:tmdb:${type}:${imdbId}`, 30 * DAY, async () => {
    const field = type === 'series' ? 'tv_results' : 'movie_results';
    const d = await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
    if (!d) throw new Error('TMDB no respondió');
    const r = d[field]?.[0];
    if (!r) return null;
    const date = r.release_date || r.first_air_date || '';
    return { name: r.title || r.name || '', original: r.original_title || r.original_name || '', year: Number(date.slice(0, 4)) || null };
  }, 60 * DAY);
}

// ---------- Play (streams.js) ----------
// Solo para la app que sabe sacarlo (lm=1). 0 subpeticiones a LaMovie; TMDB casi siempre de la caché
export async function lamovieCandidate(c, type, id, { lm, priority }) {
  if (!c.cfg.lamovieEnabled || !lm) return [];
  const [titleId, season, episode] = id.split(':');
  const t = await tmdbInfo(c, type, titleId).catch(() => null);
  if (!t?.name) return [];
  const extract = {
    base: c.cfg.lamovieUrl,
    type,
    name: t.name,
    original: t.original,
    year: t.year,
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
  };
  return [{
    stream: { url: `${c.cfg.lamovieUrl}/`, name: 'LaMovie (torrent dual, en el dispositivo)' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es', 'en'] },
    accountId: LAMOVIE_ID,
    src: SRC,
    pool: POOL,
    priority,
    lamovie: true,
    lmExtract: extract,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${c.cfg.lamovieUrl}/`, contentType: 'application/x-bittorrent' },
  }];
}

// ---------- Por qué falló en el teléfono (lmerr; se ve en /v1/status sin preguntarle al usuario) ----------
const ERR_KEY = 'lamovie:errors';
const NOT_A_FAILURE = /no lo tiene|sin dual|sin torrent|sin latino/i;
export async function lamovieReport(c, type, id, msg) {
  if (NOT_A_FAILURE.test(String(msg))) return;
  const prev = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  await c.cache.set(ERR_KEY, [{ at: new Date().toISOString(), title: `${type}:${id}`, error: String(msg).slice(0, 300) }, ...prev].slice(0, 15), 7 * DAY);
}

// ---------- /v1/status ----------
export async function lamovieStatus(c) {
  const on = Boolean(c.cfg.lamovieEnabled);
  const errors = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  return {
    id: LAMOVIE_ID,
    name: 'LaMovie (torrents dual latino+inglés 1080p, solo app de Android)',
    available: on,
    accounts: [{
      account: 'LaMovie (sin cuenta)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: !on ? 'apagada (LAMOVIE_ENABLED)' : errors[0]?.error || null,
      host: c.cfg.lamovieUrl.replace(/^https?:\/\//, ''),
      recentErrors: errors,
    }],
  };
}
