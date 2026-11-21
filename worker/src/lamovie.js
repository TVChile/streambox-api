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

// ---------- Buscado desde la API (21-11, pedido del usuario: «hay fuentes que pueden funcionar desde la API»;
// probado: LaMovie sí le responde a Cloudflare) ----------
// La API busca el magnet dual y lo manda listo: el teléfono se ahorra 2-4 pedidos. Mismo flujo que LaMovie.kt.
// Se guarda 12 h por título/episodio (el magnet o «no lo tiene»); si LaMovie no contesta en 0,8 s, el teléfono lo busca
// como antes. Consumo: 2-4 subpeticiones la 1.ª vez por título/episodio cada 12 h; 1 lectura de D1 por play.
const DUAL = /dual|latino\s*\/\s*ingl[eé]s/i;
const MAGNET = /^magnet:\?xt=urn:btih:[0-9a-f]{40}/i;
const slugify = (s) => String(s).toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '')
  .replace(/[^a-z0-9\s-]/g, ' ').trim().replace(/\s+/g, '-').replace(/-+/g, '-').replace(/^-|-$/g, '');

async function lmGet(c, url) {
  const r = await fetch(url, { headers: { 'User-Agent': 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36', Referer: `${c.cfg.lamovieUrl.replace(/\/$/, '')}/`, Accept: 'application/json' }, signal: AbortSignal.timeout(4000) });
  if (r.status !== 200) throw new Error(`LaMovie HTTP ${r.status}`);
  return r.json();
}

async function lamovieMagnet(c, type, t, season, episode) {
  const base = c.cfg.lamovieUrl.replace(/\/$/, '');
  const postType = type === 'series' ? 'series' : 'movies';
  const slugs = [];
  for (const q of [t.name, t.original].filter(Boolean)) {
    const s = slugify(q);
    if (t.year) slugs.push(`${s}-${t.year}`);
    slugs.push(s);
  }
  let postId = null;
  for (const slug of [...new Set(slugs)].slice(0, 3)) {
    const d = await lmGet(c, `${base}/wp-api/v1/single/${postType}?slug=${encodeURIComponent(slug)}&postType=${postType}`).catch(() => null);
    if (d?.data?._id > 0) { postId = d.data._id; break; }
  }
  if (!postId) return { none: 'no lo tiene' };
  let playerId = postId;
  if (type === 'series') {
    const d = await lmGet(c, `${base}/wp-api/v1/single/episodes/list?_id=${postId}&season=${season}&page=1&postsPerPage=50`);
    const e = (d?.data?.episodes || []).find((x) => Number(x.episodeNumber ?? x.episode_number) === Number(episode));
    if (!(e?._id > 0)) return { none: 'no tiene ese episodio' };
    playerId = e._id;
  }
  const p = await lmGet(c, `${base}/wp-api/v1/player?postId=${playerId}&demo=0`);
  for (const d of p?.data?.downloads || []) {
    const lang = `${d.language || ''} ${d.legacyLanguageLabel || ''}`;
    const url = String(d.url || '').trim();
    if (DUAL.test(lang) && /utorrent/i.test(d.provider || '') && MAGNET.test(url)) return { magnet: url, title: `${d.quality || '1080p'} · ${lang.trim()}` };
  }
  return { none: 'sin torrent dual latino' };
}

// ---------- Play (streams.js) ----------
// Solo para la app que sabe sacarlo (lm=1). TMDB casi siempre de la caché; el magnet lo busca la API (arriba)
export async function lamovieCandidate(c, type, id, { lm, priority }) {
  if (!c.cfg.lamovieEnabled || !lm) return [];
  const [titleId, season, episode] = id.split(':');
  const t = await tmdbInfo(c, type, titleId).catch(() => null);
  if (!t?.name) return [];
  // No hace esperar al play: como mucho 0,8 s; si no alcanzó, termina de fondo (queda para el próximo) y esta vez
  // lo busca el teléfono como antes
  const job = c.cache.swr(`lamovie:mag:${type}:${id}`, 12 * 3600000, () => lamovieMagnet(c, type, t, season, episode), 2 * DAY).catch(() => null);
  c.ctx.waitUntil(job);
  const found = await Promise.race([job, new Promise((r) => setTimeout(() => r(null), 800))]);
  if (found?.none) return []; // la API ya vio que LaMovie no lo tiene: el teléfono no pregunta
  const extract = {
    base: c.cfg.lamovieUrl,
    type,
    name: t.name,
    original: t.original,
    year: t.year,
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
    ...(found?.magnet ? { magnet: found.magnet, title: found.title } : {}),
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
