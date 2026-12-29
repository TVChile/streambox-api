// LaMovie (lamovie.org), pedido del usuario 15-11: trae torrents «Latino/Inglés Dual 1080p» por título (API
// /wp-api/v1/player?postId=<id>&demo=0; `downloads` con `language: "Latino/Inglés Dual 1080p"` y `provider: "utorrent"`
// → magnet). Solo para la app de Android (`lm=1`), que lo reproduce con Peerflix (Torrent.kt). El Worker NO le pide
// nada a LaMovie (0 subpeticiones): manda en el play los datos de TMDB para que la app arme el slug y busque:
//   { base, type, name, original, year, season?, episode? }
//
// No agrega títulos al catálogo (no se puede verificar un torrent con 1 byte desde el servidor: REGLA 2). Es una
// opción más al reproducir, justo antes de Peerflix (otra fuente de torrents). Si no trae dual, la app pasa sola a
// la siguiente. Nunca se guarda su enlace (los magnets llevan trackers que cambian).
import { tmdbGet, getDetails } from './catalog.js';
import { hosterItem, reportEmbeds } from './hosters.js';
import { tmdbEpisode } from './epmap.js';
import { released } from './gnula.js';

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
  return released(await c.cache.swr(`lamovie:tmdb:${type}:${imdbId}`, 30 * DAY, async () => {
    const field = type === 'series' ? 'tv_results' : 'movie_results';
    const d = await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
    if (!d) throw new Error('TMDB no respondió');
    const r = d[field]?.[0];
    if (!r) return null;
    const date = r.release_date || r.first_air_date || '';
    return { id: r.id, name: r.title || r.name || '', original: r.original_title || r.original_name || '', year: Number(date.slice(0, 4)) || null };
  }, 60 * DAY));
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

// Un capítulo de LaMovie por temporada y número. La lista de cada temporada (capítulo → id, hasta 3 páginas de 200:
// TMDB tiene temporadas de ~200 capítulos) se guarda 1 día (06-12: la 1.ª vez de cada capítulo tardaba más de lo que
// espera el play y la app se quedaba solo con el torrent). Así un capítulo nuevo de la misma temporada solo pide su
// reproductor
async function lmEpisode(c, base, postId, season, episode) {
  const map = await c.cache.swr(`lamovie:eps:${postId}:${season}`, DAY, async () => {
    const out = {};
    for (let page = 1; page <= 3; page++) {
      const d = await lmGet(c, `${base}/wp-api/v1/single/episodes/list?_id=${postId}&season=${season}&page=${page}&postsPerPage=200`);
      for (const x of d?.data?.posts || d?.data?.episodes || []) {
        if (Number(x.season_number ?? season) === Number(season) && x._id > 0) out[Number(x.episode_number ?? x.episodeNumber)] = x._id;
      }
      if (!(d?.data?.pagination?.last_page > page)) break;
    }
    return out;
  }, 7 * DAY);
  const id = map?.[Number(episode)];
  return id ? { _id: id } : null;
}

// Nuestro capítulo (temporada/episodio de la ficha) → el de TMDB que salió ese mismo día (±1 día por la zona horaria).
// Consumo: la ficha casi siempre guardada (0); 1 consulta a TMDB por serie y 1 por temporada, guardadas 7 días
const dayOf = (s) => Math.floor(Date.parse(String(s || '').slice(0, 10) + 'T00:00:00Z') / DAY);
async function tmdbEpisodeFor(c, imdb, t, season, episode) {
  const d = await getDetails(c, 'series', imdb);
  const ours = d?.seasons?.find((x) => x.number === Number(season))?.episodes?.find((x) => Number(x.episode) === Number(episode));
  const day = dayOf(ours?.released);
  if (!Number.isFinite(day)) return null;
  let id = t.id;
  if (!id) id = (await tmdbGet(c, `/find/${imdb}`, { external_source: 'imdb_id' }))?.tv_results?.[0]?.id;
  if (!id) return null;
  const show = await c.cache.swr(`lamovie:tmdbshow:${id}`, 7 * DAY, async () => {
    const r = await tmdbGet(c, `/tv/${id}`, {});
    if (!r) throw new Error('TMDB no respondió');
    return (r.seasons || []).filter((x) => x.season_number > 0 && x.air_date).map((x) => [x.season_number, x.air_date]);
  }, 30 * DAY);
  // La temporada de TMDB que empezó antes (o ese mismo día) de nuestro capítulo; si no está ahí, la anterior
  const cands = (show || []).filter(([, a]) => dayOf(a) <= day + 1).sort((a, b) => dayOf(b[1]) - dayOf(a[1])).slice(0, 2);
  for (const [n] of cands) {
    const eps = await c.cache.swr(`lamovie:tmdbseason:${id}:${n}`, 7 * DAY, async () => {
      const r = await tmdbGet(c, `/tv/${id}/season/${n}`, {});
      if (!r) throw new Error('TMDB no respondió');
      return (r.episodes || []).filter((x) => x.air_date).map((x) => [x.episode_number, x.air_date]);
    }, 30 * DAY);
    let best = null;
    for (const [num, a] of eps || []) {
      const gap = Math.abs(dayOf(a) - day);
      if (gap <= 1 && (!best || gap < best.gap)) best = { gap, num };
    }
    if (best) return { season: n, episode: best.num };
  }
  return null;
}

// season/episode: con la numeración de TMDB (la de LaMovie, epmap.js). byDate: si el mapa no lo ubicó, se puede buscar
// por la fecha de emisión (abajo)
async function lamovieMagnet(c, type, t, season, episode, imdb, byDate = true) {
  const base = c.cfg.lamovieUrl.replace(/\/$/, '');
  // El título en LaMovie (su id) se guarda 7 días: los capítulos de una serie no repiten la búsqueda
  const post = await c.cache.swr(`lamovie:post:${type}:${imdb || t.name}`, 7 * DAY, async () => {
    let failed = false;
    for (const q of [...new Set([t.name, t.original].filter(Boolean))].slice(0, 2)) {
      const d = await lmGet(c, `${base}/wp-api/v1/search?postType=any&q=${encodeURIComponent(q)}&postsPerPage=12`).catch(() => { failed = true; return null; });
      const p = pickPost(d?.data?.posts, type, t);
      if (p) return { _id: p._id };
    }
    if (failed) throw new Error('LaMovie no respondió'); // una caída no se guarda como «no lo tiene»
    return { none: true };
  }, 30 * DAY);
  if (!post || post.none) return { none: 'no lo tiene' };
  let playerId = post._id;
  if (type === 'series') {
    let e = await lmEpisode(c, base, post._id, season, episode);
    // 06-12 (el usuario: «no carga los capítulos de One Piece que están en LaMovie»): LaMovie copia las temporadas de
    // TMDB, y en el anime largo TMDB numera los capítulos DE CORRIDO (One Piece: la temporada 22 empieza en el 1089),
    // mientras nuestra ficha (Cinemeta/TheTVDB) tiene otras temporadas numeradas desde 1. Si no calza directo, se busca
    // por la FECHA de emisión: la de nuestra ficha → el capítulo de TMDB de ese día → el mismo en LaMovie
    if (!e && imdb && byDate) {
      const m = await tmdbEpisodeFor(c, imdb, t, season, episode).catch(() => null);
      if (m) e = await lmEpisode(c, base, post._id, m.season, m.episode);
    }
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
  const [titleId, s0, e0] = id.split(':');
  // 12-12 (el usuario: «hay muchos errores en casi todas las series de capítulos que no corresponden»): LaMovie copia
  // la numeración de TMDB, que a veces no es la de la API (epmap.js): se le pide el capítulo con la de TMDB, y la clave
  // guardada va con esa numeración. Sin equivalente seguro, no se ofrece (entregaría otro capítulo)
  const te = type === 'series' ? await tmdbEpisode(c, id) : null;
  if (type === 'series' && !te) return [];
  const season = te ? te.season : s0;
  const episode = te ? te.episode : e0;
  const t = await tmdbInfo(c, type, titleId).catch(() => null);
  if (!t?.name) return [];
  // No hace esperar al play: como mucho 0,8 s; si no alcanzó, termina de fondo (queda para el próximo) y esta vez
  // lo busca el teléfono como antes
  // mag2 (06-12): guarda también los códigos de Vimeos (las de «mag:» no los tenían)
  const key = type === 'series' ? `lamovie:mag4:series:${titleId}:${season}:${episode}` : `lamovie:mag4:${type}:${id}`;
  const job = c.cache.swr(key, 12 * 3600000, () => lamovieMagnet(c, type, t, season, episode, titleId, !te?.mapped), 2 * DAY).catch(() => null);
  // Los códigos de Vimeos quedan guardados en el título (REGLA 6), también si llegaron tarde para este play.
  // reportEmbeds no escribe si ya estaban (1 lectura)
  c.ctx.waitUntil(job.then((f) => (f?.vimeos?.length && !te?.mapped ? reportEmbeds(c, type, id, { found: f.vimeos.map((code) => ({ h: 'vimeos', c: code })) }) : null)).catch(() => {}));
  // Capítulos: hasta 2,5 s (la 1.ª vez puede tener que buscarlo por fecha en TMDB; el teléfono no sabe hacerlo). Las
  // demás fuentes se buscan a la vez, así que solo se nota si LaMovie es lo único que lo tiene
  const found = await Promise.race([job, new Promise((r) => setTimeout(() => r(null), type === 'series' ? 2500 : 800))]);
  if (found?.none) return []; // la API ya vio que LaMovie no lo tiene: el teléfono no pregunta
  // En línea (Vimeos), solo para la app que sabe abrirlo (hs=1)
  // Con su propio id (06-12, el usuario: «no aparece como fuente», modo prueba): con el de Vimeos guardado se juntaba
  // con el mismo video guardado de videoapi.la y en la lista de fuentes LaMovie no salía
  // 12-12: en un capítulo renumerado (te.mapped) sus videos en línea son los mismos archivos de Vimeos de videoapi.la,
  // desordenados ahí (Futurama: su 7×1 es «Diferencias irreconciliables»): no se ofrecen; el torrent sí
  const online = hs && !te?.mapped ? (found?.vimeos || []).map((code) => hosterItem('vimeos', code, onlinePriority ?? priority, 'LaMovie'))
    .filter(Boolean).map((it) => ({ ...it, pool: { ...it.pool, id: LAMOVIE_ONLINE_ID }, accountId: LAMOVIE_ONLINE_ID, src: { ...it.src, id: LAMOVIE_ONLINE_ID } })) : [];
  // Japonés con subtítulos: al final de todo (streams.js mueve los `subbed` al final) y la app llama a su audio
  // «Japonés (idioma original)» por el nombre de la fuente. Nunca le gana a una opción en latino
  if (hs && !te?.mapped) for (const code of found?.jasub || []) {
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
