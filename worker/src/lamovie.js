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
import { hosterItem, reportEmbeds } from './hosters.js';

export const LAMOVIE_ID = 'lamovie';
export const LAMOVIE_ONLINE_ID = 'lamovie.online';
const DAY = 86400000;
// «LaMovie (torrent)» (06-12, el usuario: «aparecen 2»): el video en línea de Vimeos se llama «LaMovie» y antes el torrent
// tenía el mismo nombre, así que en la lista de fuentes salían dos «LaMovie» iguales
const POOL = { id: LAMOVIE_ID, name: 'LaMovie (torrent)', available: true };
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
// 06-12 (pedido del usuario: «sí, hazlo»): LaMovie trae además servidores EN LÍNEA en latino («embeds»). Son Vimeos
// (el servidor de videoapi.la: vimeos.net/embed-<código>.html), que la app ya sabe abrir solo con su código
// («Vimeos guardado», hosters.js). Se usan esos códigos: opción para ver al instante en vez de torrent, y quedan
// guardados para siempre en el título (REGLA 6: si LaMovie cae, el video sigue mientras Vimeos viva)
const VIMEOS = /vimeos\.[a-z]+\/(?:embed-|e\/)([A-Za-z0-9]+)/i;
const LATINO = /latino/i;
const NOT_LATINO = /castellano|espa[ñn]a|subt[ií]tul|\bsub\b|vose|ingl[eé]s|japon/i;
// Anime solo en japonés con subtítulos («Japonés - Subtítulos Latino»): opción al final, como AnimeNeon (no se guarda)
const JA_SUB = /japon[eé]s.*subt[ií]tul|subt[ií]tul.*japon/i;
const slugify = (s) => String(s).toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '')
  .replace(/[^a-z0-9\s-]/g, ' ').trim().replace(/\s+/g, '-').replace(/-+/g, '-').replace(/^-|-$/g, '');

async function lmGet(c, url) {
  const r = await fetch(url, { headers: { 'User-Agent': 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36', Referer: `${c.cfg.lamovieUrl.replace(/\/$/, '')}/`, Accept: 'application/json' }, signal: AbortSignal.timeout(4000) });
  if (r.status !== 200) throw new Error(`LaMovie HTTP ${r.status}`);
  return r.json();
}

// 06-12 (el usuario: «no me aparece LaMovie y tiene muchas series y películas, incluido One Piece»): antes se adivinaba
// la dirección (slug) con el nombre y se pedía /single/series, que NO existe (LaMovie usa «tvshows» para series y
// «animes» para anime): ninguna serie funcionó nunca, y las películas con nombre distinto en LaMovie («One Piece:
// Estampida») tampoco. Ahora se usa su buscador (1 pedido, trae el tipo, el nombre latino, el original y el año) y se
// elige el que calza por nombre y año ±1. La lista de capítulos viene en `data.posts` (antes se leía `episodes`).
const norm = (s) => String(s || '').toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '')
  .replace(/\(\s*(19|20)\d\d\s*\)\s*$/, '').replace(/[^a-z0-9]+/g, ' ').trim();
const TYPES = { movie: ['movies'], series: ['tvshows', 'animes'] };

export function pickPost(posts, type, t) {
  const names = [t.name, t.original].map(norm).filter(Boolean);
  const ok = (posts || []).filter((p) => TYPES[type].includes(p?.type) && p?._id > 0);
  const year = (p) => Number(String(p.release_date || '').slice(0, 4)) || Number(/\((\d{4})\)\s*$/.exec(p.title || '')?.[1]) || null;
  const yearOk = (p) => !t.year || !year(p) || Math.abs(year(p) - t.year) <= 1;
  return ok.find((p) => yearOk(p) && (names.includes(norm(p.title)) || names.includes(norm(p.original_title)))) || null;
}

async function lamovieMagnet(c, type, t, season, episode) {
  const base = c.cfg.lamovieUrl.replace(/\/$/, '');
  let post = null;
  for (const q of [...new Set([t.name, t.original].filter(Boolean))].slice(0, 2)) {
    const d = await lmGet(c, `${base}/wp-api/v1/search?postType=any&q=${encodeURIComponent(q)}&postsPerPage=12`).catch(() => null);
    post = pickPost(d?.data?.posts, type, t);
    if (post) break;
  }
  if (!post) return { none: 'no lo tiene' };
  let playerId = post._id;
  if (type === 'series') {
    const d = await lmGet(c, `${base}/wp-api/v1/single/episodes/list?_id=${post._id}&season=${season}&page=1&postsPerPage=200`);
    const list = d?.data?.posts || d?.data?.episodes || [];
    const e = list.find((x) => Number(x.episode_number ?? x.episodeNumber) === Number(episode) && Number(x.season_number ?? season) === Number(season));
    if (!(e?._id > 0)) return { none: 'no tiene ese episodio' };
    playerId = e._id;
  }
  const p = await lmGet(c, `${base}/wp-api/v1/player?postId=${playerId}&demo=0`);
  const vimeos = [];
  const jasub = [];
  for (const e of p?.data?.embeds || []) {
    const lang = `${e.language || ''} ${e.legacyLanguageLabel || ''} ${e.lang || ''}`;
    const code = VIMEOS.exec(String(e.url || ''))?.[1];
    if (code && LATINO.test(lang) && !NOT_LATINO.test(lang) && !vimeos.includes(code)) vimeos.push(code);
    else if (code && JA_SUB.test(lang) && !jasub.includes(code)) jasub.push(code);
  }
  const out = { ...(vimeos.length ? { vimeos: vimeos.slice(0, 3) } : {}), ...(jasub.length ? { jasub: jasub.slice(0, 2) } : {}) };
  for (const d of p?.data?.downloads || []) {
    const lang = `${d.language || ''} ${d.legacyLanguageLabel || ''}`;
    const url = String(d.url || '').trim();
    if (DUAL.test(lang) && /utorrent/i.test(d.provider || '') && MAGNET.test(url)) return { ...out, magnet: url, title: `${d.quality || '1080p'} · ${lang.trim()}` };
  }
  return vimeos.length || jasub.length ? out : { none: 'sin torrent dual latino ni servidor en línea' };
}

// ---------- Play (streams.js) ----------
// Solo para la app que sabe sacarlo (lm=1). TMDB casi siempre de la caché; el magnet lo busca la API (arriba)
export async function lamovieCandidate(c, type, id, { lm, hs, priority, onlinePriority }) {
  if (!c.cfg.lamovieEnabled || !lm) return [];
  const [titleId, season, episode] = id.split(':');
  const t = await tmdbInfo(c, type, titleId).catch(() => null);
  if (!t?.name) return [];
  // No hace esperar al play: como mucho 0,8 s; si no alcanzó, termina de fondo (queda para el próximo) y esta vez
  // lo busca el teléfono como antes
  // mag2 (06-12): guarda también los códigos de Vimeos (las de «mag:» no los tenían)
  const job = c.cache.swr(`lamovie:mag3:${type}:${id}`, 12 * 3600000, () => lamovieMagnet(c, type, t, season, episode), 2 * DAY).catch(() => null);
  // Los códigos de Vimeos quedan guardados en el título (REGLA 6), también si llegaron tarde para este play.
  // reportEmbeds no escribe si ya estaban (1 lectura)
  c.ctx.waitUntil(job.then((f) => (f?.vimeos?.length ? reportEmbeds(c, type, id, { found: f.vimeos.map((code) => ({ h: 'vimeos', c: code })) }) : null)).catch(() => {}));
  const found = await Promise.race([job, new Promise((r) => setTimeout(() => r(null), 800))]);
  if (found?.none) return []; // la API ya vio que LaMovie no lo tiene: el teléfono no pregunta
  // En línea (Vimeos), solo para la app que sabe abrirlo (hs=1)
  // Con su propio id (06-12, el usuario: «no aparece como fuente», modo prueba): con el de Vimeos guardado se juntaba
  // con el mismo video guardado de videoapi.la y en la lista de fuentes LaMovie no salía
  const online = hs ? (found?.vimeos || []).map((code) => hosterItem('vimeos', code, onlinePriority ?? priority, 'LaMovie'))
    .filter(Boolean).map((it) => ({ ...it, pool: { ...it.pool, id: LAMOVIE_ONLINE_ID }, accountId: LAMOVIE_ONLINE_ID, src: { ...it.src, id: LAMOVIE_ONLINE_ID } })) : [];
  // Japonés con subtítulos: al final de todo (streams.js mueve los `subbed` al final) y la app llama a su audio
  // «Japonés (idioma original)» por el nombre de la fuente. Nunca le gana a una opción en latino
  if (hs) for (const code of found?.jasub || []) {
    const it = hosterItem('vimeos', code, priority, 'LaMovie (japonés)');
    if (it) online.push({ ...it, subbed: true, lmSub: true, info: { ...it.info, languages: ['ja'] }, pool: { ...it.pool, id: 'lamovie.ja' }, accountId: 'lamovie.ja', noSave: true });
  }
  // Ya se sabe que no trae torrent dual (solo en línea): no se ofrece el torrent ni el teléfono lo busca
  if (found && !found.magnet) return online;
  const extract = {
    base: c.cfg.lamovieUrl,
    type,
    name: t.name,
    original: t.original,
    year: t.year,
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
    ...(found?.magnet ? { magnet: found.magnet, title: found.title } : {}),
  };
  return [...online, {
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
    name: 'LaMovie (torrents dual latino+inglés 1080p y en línea por Vimeos, solo app de Android)',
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
