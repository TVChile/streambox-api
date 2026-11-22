// videoapi.la: fuente de video gratuita con embed (no es un addon Stremio). Usa ids de TMDB.
//   - Catálogo y búsqueda en vivo (su API pública), con ids de IMDb cuando existen (o "va-<tipo>-<tmdb>").
//   - Play: el enlace DIRECTO (m3u8) sacado de su reproductor, para el reproductor de la web (nunca iframe).
//     Su reproductor entrega a veces enlaces atados al agente (User-Agent) con que se abrió (i=0.3: con otro, 403 en el
//     navegador) y a veces libres (i=0.0: funcionan desde cualquier red). Se pide de nuevo hasta tener uno libre.
//     Su CDN responde 403 a Cloudflare: el Worker no puede verificar el video; lo prueba el navegador.
// Nunca gasta reproducciones de ninguna cuenta.

import { latinTrailer, tmdbGet } from './catalog.js';

// 22-11 (el usuario: «Eres mi sangre no reproduce, ¿entonces por qué aparece?»): videoapi.la se cayó (su servidor de
// reproductores, videoapp.zip, no contestaba y su catálogo daba 502) y sus filas se seguían mostrando desde lo guardado,
// porque por la excepción de la REGLA 2 no se verifican título por título. Ahora el cron revisa en cada vuelta si su
// servidor contesta (1 subpetición chica); con 2 vueltas seguidas sin contestar queda «caída»: sus filas y resultados de
// búsqueda no se muestran y el play no la ofrece, hasta la primera vuelta en que vuelva a contestar.
// Consumo: 1 subpetición por vuelta del cron; 1 escritura solo cuando cambia el estado (o suma una falla);
// las peticiones leen el estado de memoria (1 lectura de kv por instancia cada 60 s).
const HEALTH_KEY = 'videoapi:health';
const HEALTH_FAILS = 2;
let healthMemo = { at: 0, down: false };

export async function videoapiDown(c) {
  if (!c.cfg.videoapiEnabled) return false;
  const now = Date.now();
  if (now - healthMemo.at < 60_000) return healthMemo.down;
  const h = await c.cache.get(HEALTH_KEY).catch(() => null);
  healthMemo = { at: now, down: Boolean(h?.down) };
  return healthMemo.down;
}

export async function videoapiHealthStep(c) {
  if (!c.cfg.videoapiEnabled) return { skipped: 'apagada' };
  let up = false;
  let why = '';
  try {
    const res = await fetch(`${EMBED_BASE}/`, { headers: { 'User-Agent': UA, Referer: EMBED_REFERER }, signal: AbortSignal.timeout(6000) });
    up = res.status < 500; // cualquier respuesta de su servidor (también 404) = contesta; 5xx/52x = caído
    why = String(res.status);
    res.body?.cancel?.();
  } catch (err) {
    why = err.name === 'TimeoutError' ? 'sin respuesta en 6 s' : err.message;
  }
  const prev = (await c.cache.get(HEALTH_KEY).catch(() => null)) || { down: false, fails: 0 };
  const next = up ? { down: false, fails: 0 } : { down: prev.down || prev.fails + 1 >= HEALTH_FAILS, fails: prev.fails + 1, why, since: prev.since || Date.now() };
  if (next.down !== prev.down || next.fails !== prev.fails) {
    await c.cache.set(HEALTH_KEY, next, 3650 * 86400000).catch(() => {});
    healthMemo = { at: Date.now(), down: next.down };
  }
  return { up, why, down: next.down, fails: next.fails, changed: next.down !== prev.down };
}

export function videoapiStatus(c) {
  return {
    id: 'videoapi.la',
    name: 'videoapi.la',
    down: healthMemo.down,
    available: c.cfg.videoapiEnabled && !healthMemo.down,
    accounts: [{ account: 'videoapi.la (embed gratuito)', loaded: true, paused: false, pausedForSeconds: 0, available: c.cfg.videoapiEnabled }],
  };
}

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36';
const EMBED_BASE = 'https://videoapp.zip';
const EMBED_REFERER = 'https://videoapi.la/';
const PLAYER_REFERER = 'https://videoapp.zip/';

// IMDb → TMDB id (cacheado en kv, 30 días: el mapeo no cambia). Devuelve { tmdb, kind }: kind es la ruta del
// embed ("movie", "tv" o "anime": el anime no funciona por /e/tv/). El catálogo en vivo (fetchKind) lo deja
// guardado para el anime, así la verificación y el play usan su ruta.
const TMDB_MAP_MS = 30 * 86400000;
const mapKey = (type, imdbId) => `tmdb:${type}:${imdbId}`;
const asMap = (type, v) => (v == null ? null : typeof v === 'object' ? v : { tmdb: v, kind: type === 'movie' ? 'movie' : 'tv' });

// Títulos de videoapi.la sin id de IMDb (WWE, novelas, mucho anime): id propio "va-<tipo>-<tmdb>"
// (ej. va-wwe-1005578). Con él se arman la ficha (TMDB + episodios de videoapi.la) y el play, sin IMDb.
const VA_ID = /^va-(movie|tv|anime|novel|wwe)-(\d+)$/;
export const isVideoapiId = (id) => VA_ID.test(String(id).split(':')[0]);
const vaId = (kind, tmdb) => `va-${kind}-${tmdb}`;

async function imdbToTmdb(c, type, imdbId) {
  const va = VA_ID.exec(imdbId);
  if (va) return { tmdb: Number(va[2]), kind: va[1] };
  if (!/^tt\d+$/.test(imdbId)) return null;
  const key = mapKey(type, imdbId);
  const cached = await c.cache.get(key);
  if (cached) return asMap(type, cached.value);
  if (!c.cfg.tmdbKey) return null;
  const field = type === 'movie' ? 'movie_results' : 'tv_results';
  const data = await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id' });
  const tmdbId = data?.[field]?.[0]?.id || null;
  await c.cache.set(key, tmdbId, tmdbId ? TMDB_MAP_MS : 3600000).catch(() => {});
  return asMap(type, tmdbId);
}

// ¿videoapi.la tiene este título? Su página de embed trae el reproductor (1 subpetición). Resultado
// cacheado 7 días (sí) o 1 día (no).
export async function videoapiHas(c, type, id) {
  if (!c.cfg.videoapiEnabled) return false;
  const parts = id.split(':');
  const imdbId = parts[0];
  const streamId = type === 'series' ? `${imdbId}:1:1` : imdbId;

  const cacheKey = `videoapi-ok:${type}:${imdbId}`;
  const cached = await c.cache.get(cacheKey);
  if (cached) return cached.value;

  const result = await videoapiEmbed(c, type, streamId).catch(() => null);
  if (!result) {
    await c.cache.set(cacheKey, false, 86400000).catch(() => {});
    return false;
  }
  await c.cache.set(cacheKey, true, 7 * 86400000).catch(() => {});
  return true;
}

// ---------- Catálogo y búsqueda, en vivo (como Stremio) ----------
// videoapi.la publica su catálogo (/api/v1/public/catalog: 24 por página, lo más nuevo primero, con buscador)
// con ids de TMDB. Se le pide cada página al abrirla (caché de CATALOG_TTL) y cada búsqueda en el momento; los
// títulos se pasan a IMDb (1 consulta a TMDB por título, en paralelo) para usar las fichas de siempre. No se
// copia nada a D1: lo que se muestra se verifica al momento (REGLA 2, index.js / live.js) y solo entonces
// entra al catálogo.
const CATALOG_URL = 'https://videoapi.la/api/v1/public/catalog';
// Tipos de videoapi -> tipo de la API (novelas y WWE: pocos y sin ficha en Cinemeta; se dejan fuera)
const KINDS = {
  movie: { type: 'movie', title: 'Películas' },
  tv: { type: 'series', title: 'Series' },
  anime: { type: 'series', title: 'Anime' },
  novel: { type: 'series', title: 'Novelas' },
  wwe: { type: 'movie', title: 'WWE' },
};
const poster = (url) => url?.replace(/\/t\/p\/w\d+\//, '/t/p/w342/') || null;

export const isVideoapiCatalog = (id) => id.startsWith('videoapi~');

export function videoapiCatalogs(c) {
  if (!c.cfg.videoapiEnabled || !c.cfg.tmdbKey) return [];
  return Object.entries(KINDS).map(([kind, k]) => ({ id: `videoapi~${kind}`, type: k.type, title: `${k.title} (videoapi.la)` }));
}

// Una página de videoapi.la con ids de IMDb. limit: cuántos se pasan a IMDb (en la búsqueda, pocos)
async function fetchKind(c, kind, { page = 1, search = '', limit = 24, timeoutMs = 8000 } = {}) {
  const url = `${CATALOG_URL}?type=${kind}&page=${page}&order=recent${search ? `&search=${encodeURIComponent(search)}` : ''}`;
  const res = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(timeoutMs) });
  if (!res.ok) throw new Error(`videoapi.la HTTP ${res.status}`);
  const data = await res.json();
  const { type } = KINDS[kind];
  const items = (
    await Promise.all(
      (data.items || []).filter((i) => i.tmdb && i.title).slice(0, limit).map(async (i) => {
        const ids = await tmdbGet(c, `/${type === 'movie' ? 'movie' : 'tv'}/${i.tmdb}/external_ids`, {});
        const imdb = /^tt\d+$/.test(ids?.imdb_id || '') ? ids.imdb_id : null;
        // Con IMDb se junta con las demás fuentes; sin IMDb, id propio (ficha desde TMDB y videoapi.la)
        if (!imdb) return { type, id: vaId(kind, i.tmdb), title: i.title, year: i.year || null, poster: poster(i.poster_url) };
        // Anime, novelas y WWE no van por /e/movie/ ni /e/tv/: su ruta queda guardada para el play
        if (kind !== 'movie' && kind !== 'tv') await c.cache.set(mapKey(type, imdb), { tmdb: i.tmdb, kind }, TMDB_MAP_MS).catch(() => {});
        return { type, id: imdb, title: i.title, year: i.year || null, poster: poster(i.poster_url) };
      }),
    )
  ).filter(Boolean);
  return { items, hasMore: Boolean(data.pagination?.has_next), pages: Number(data.pagination?.total_pages) || 1 };
}

// Pedir una página o buscar cuesta hasta 25 subpeticiones (videoapi + TMDB): se hace en una llamada del Worker
// a sí mismo (SELF, gratis, con su propio cupo de 50), así el inicio (3 filas) o una búsqueda no se acercan al
// tope. Sin el binding, aquí mismo.
async function viaSelf(c, body, local) {
  const self = c.env.SELF;
  const secret = c.env.INTERNAL_KEY;
  if (!self || !secret) return local();
  const res = await self.fetch('https://self/v1/internal/videoapi', {
    method: 'POST',
    headers: { 'x-internal-key': secret, 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

// La llamada interna (index.js): hace el trabajo con el cupo de esta invocación
export async function videoapiInternal(c, body) {
  if (body.op === 'page') return fetchKind(c, body.kind, { page: body.page, search: body.search || '' });
  if (body.op === 'search') return searchKinds(c, body.text, body.types, body);
  throw new Error('op desconocida');
}

// Página del catálogo (filas e inicio). En caché: la 1.ª vez, 1 llamada interna; después, nada
export async function videoapiCatalogPage(c, catalogId, page = 1) {
  const kind = catalogId.slice('videoapi~'.length);
  if (!KINDS[kind] || !c.cfg.videoapiEnabled || !c.cfg.tmdbKey) return null;
  page = Math.max(1, page);
  // Si videoapi.la no responde, la fila sale vacía (no se guarda: se vuelve a pedir la próxima vez)
  const r = await c.cache
    .swr(`vacat:${kind}:${page}`, c.cfg.catalogTtl, () => viaSelf(c, { op: 'page', kind, page }, () => fetchKind(c, kind, { page })))
    .catch(() => ({ items: [], hasMore: false }));
  return { id: catalogId, page, hasMore: r.hasMore, items: r.items };
}

// Búsqueda en vivo (live.js): los primeros de cada tipo pedido (1 llamada interna)
// Búsqueda: TODOS los resultados de cada tipo (todas sus páginas de 24). Va entera en 1 llamada interna, y
// dentro cada página en su propia llamada (1 a videoapi + hasta 24 a TMDB, con su cupo): primero la 1.ª de cada
// tipo (dice cuántas páginas hay) y luego las demás a la vez, hasta SEARCH_MAX_PAGES (~1.000 resultados).
// Las búsquedas recientes quedan en memoria (gratis): la misma no vuelve a preguntar en 30 min.
const SEARCH_MAX_PAGES = 44; // llamadas por búsqueda (bajo el tope de 50 subpeticiones de esa invocación)
const searchMemo = new Map();
const SEARCH_MEMO_MS = 30 * 60 * 1000;
export async function videoapiSearch(c, text, types) {
  if (!c.cfg.videoapiEnabled || !c.cfg.tmdbKey) return [];
  const key = `${types.join(',')}|${String(text).trim().toLowerCase()}`;
  const hit = searchMemo.get(key);
  if (hit && Date.now() - hit.at < SEARCH_MEMO_MS) return hit.items;
  const items = await viaSelf(c, { op: 'search', text, types }, () => searchKinds(c, text, types));
  if (searchMemo.size > 300) searchMemo.delete(searchMemo.keys().next().value);
  searchMemo.set(key, { at: Date.now(), items });
  return items;
}

// Buscar el nombre de una categoría trae la categoría entera (su buscador solo mira el título: "WWE" no
// encontraba "WrestleMania XL Sunday"). Páginas de 24: WWE ~1, novelas ~2; anime, solo las más nuevas
const KIND_WORDS = [
  { kind: 'wwe', re: /\b(wwe|wrestlemania|lucha libre|smackdown|summerslam|royal rumble)\b/, pages: 3 },
  { kind: 'novel', re: /\b(novelas?|telenovelas?)\b/, pages: 4 },
  { kind: 'anime', re: /\banimes?\b/, pages: 3 },
];

async function searchKinds(c, text, types) {
  const kinds = Object.keys(KINDS).filter((k) => types.includes(KINDS[k].type));
  const page = (kind, n, q = text) => viaSelf(c, { op: 'page', kind, page: n, search: q }, () => fetchKind(c, kind, { page: n, search: q })).catch(() => null);
  const norm = String(text).toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
  const whole = KIND_WORDS.filter((w) => kinds.includes(w.kind) && w.re.test(norm));
  const wholeP = whole.flatMap((w) => Array.from({ length: w.pages }, (_, i) => page(w.kind, i + 1, '')));
  const first = await Promise.all(kinds.map((kind) => page(kind, 1)));
  let budget = SEARCH_MAX_PAGES - kinds.length - wholeP.length;
  const rest = [];
  kinds.forEach((kind, i) => {
    for (let n = 2; n <= (first[i]?.pages || 1) && budget > 0; n++, budget--) rest.push(page(kind, n));
  });
  const all = [...first, ...(await Promise.all(rest)), ...(await Promise.all(wholeP))];
  // De confianza, como Nuve+ (index.js los muestra sin verificar)
  return all.flatMap((r) => r?.items || []).map((i) => ({ ...i, trusted: true }));
}

// ---------- Fichas de los títulos sin IMDb (id "va-…") ----------
// Película/WWE: 1 consulta a TMDB (datos en latino + tráiler). Serie/novela/anime: 1 a TMDB + 1 a videoapi.la
// (los episodios que tiene). Queda en la caché de fichas (META_TTL, 6 h) como las demás.
const EPISODES_URL = 'https://videoapi.la/api/v1/public/catalog/episodes';
const img = (path, size) => (path ? `https://image.tmdb.org/t/p/${size}${path}` : null);

export async function videoapiDetails(c, type, id) {
  const [, kind, tmdb] = VA_ID.exec(id) || [];
  if (!kind) return null;
  const tmdbType = type === 'movie' ? 'movie' : 'tv';
  const [t, eps] = await Promise.all([
    c.cfg.tmdbKey ? tmdbGet(c, `/${tmdbType}/${tmdb}`, { language: c.cfg.tmdbLang, append_to_response: 'videos', include_video_language: 'es' }) : null,
    type === 'series'
      ? fetch(`${EPISODES_URL}?type=${kind}&tmdb=${tmdb}`, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(8000) })
          .then((r) => (r.ok ? r.json() : null))
          .catch(() => null)
      : null,
  ]);
  if (!t && !eps) throw new Error('no encontrado'); // no se guarda en caché
  const details = {
    id,
    type,
    title: t?.title || t?.name || eps?.title || '',
    year: Number(String(t?.release_date || t?.first_air_date || '').slice(0, 4)) || null,
    poster: img(t?.poster_path, 'w342') || eps?.poster_url || null,
    backdrop: img(t?.backdrop_path, 'w1280'),
    logo: null,
    overview: t?.overview || null,
    genres: (t?.genres || []).map((g) => g.name),
    rating: t?.vote_average ? Math.round(t.vote_average * 10) / 10 : null,
    runtime: t?.runtime ? `${t.runtime} min` : null,
    cast: [],
    directors: [],
    trailer: latinTrailer(t?.videos),
  };
  if (type === 'series') {
    // Solo los episodios que videoapi.la tiene (los que se pueden reproducir)
    details.seasons = (eps?.seasons || [])
      .map((s) => ({
        number: Number(s.season ?? s.season_number ?? s.episodes?.[0]?.season),
        episodes: (s.episodes || []).map((e) => ({
          season: e.season,
          episode: e.episode,
          title: e.title || `Episodio ${e.episode}`,
          overview: e.overview || null,
          thumbnail: e.still_url || null,
          released: e.air_date || null,
        })),
      }))
      .filter((s) => s.number > 0 && s.episodes.length)
      .sort((a, b) => a.number - b.number);
  }
  return details;
}

// ---------- Play: el enlace directo (m3u8) para el reproductor de la web ----------
const ALT_KINDS = { movie: ['wwe'], series: ['anime', 'novel'] };
const embedPathOf = (type, { tmdb, kind }, season, episode) =>
  type === 'movie' ? `/e/${kind === 'wwe' ? 'wwe' : 'movie'}/${tmdb}` : `/e/${kind}/${tmdb}/${season}/${episode}`;
// Servidores de su CDN con el certificado vencido: el navegador los rechaza (Cloudflare: 526)
const BAD_HOSTS = /^p3\.vimeos\.zip$/;
const PLAYER_TRIES = 4; // pedidos a su reproductor hasta tener un enlace libre (i=0.0) en un servidor sano
const FREE_LINK = /[?&]i=0\.0(&|$)/;

// Desempaca el JS ofuscado (eval/function packer), por si el reproductor vuelve a venir así
function unpack(html) {
  const m = html.match(
    /eval\(function\(p,a,c,k,e,d\)\{while\(c--\)if\(k\[c\]\)p=p\.replace\(new RegExp\('\\b'\+c\.toString\(a\)\+'\\b','g'\),k\[c\]\);return p\}\('((?:[^'\\]|\\.)*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:[^'\\]|\\.)*)'/s,
  );
  if (!m) return null;
  const [, p, aStr, cStr, kStr] = m;
  const a = parseInt(aStr);
  const words = kStr.split('|');
  let code = p;
  for (let i = parseInt(cStr) - 1; i >= 0; i--) if (words[i]) code = code.replace(new RegExp('\\b' + i.toString(a) + '\\b', 'g'), words[i]);
  return code;
}

// Página del embed (1 subpetición): la dirección de su reproductor, o null si no lo tiene
async function playerUrl(path) {
  const res = await fetch(`${EMBED_BASE}${path}`, { headers: { 'User-Agent': UA, Referer: EMBED_REFERER }, signal: AbortSignal.timeout(6000) });
  if (!res.ok) return null;
  return (await res.text()).match(/src="(https:\/\/vimeos\.net\/embed-[^"]+)"/)?.[1] || null;
}

// ¿Lo tiene? (verificación, filas): solo la página del embed, 1 subpetición. El "no" se recuerda 30 min
// Dónde está su página de embed, SIN pedirle nada a videoapi.la (solo la caché: el "no" guardado y el IMDb → TMDB).
// La usa la carrera de la app (1.9.203): el teléfono abre esa página y su reproductor por su cuenta, a la vez que las
// demás fuentes. null = no lo tiene (o no se sabe a qué TMDB corresponde)
export async function videoapiTarget(c, type, id) {
  if (!c.cfg.videoapiEnabled || (await videoapiDown(c))) return null; // caída: no se ofrece (la app no espera su tiempo)
  const [imdbId, season = null, episode = null] = id.split(':');
  if (type === 'series' && (!season || !episode)) return null;
  if (await c.cache.get(`videoapi:${type}:${id}`)) return null; // ya se sabe que no lo tiene (solo se guarda el "no")
  const tmdb = await imdbToTmdb(c, type, imdbId);
  return tmdb ? { tmdb, embed: `${EMBED_BASE}${embedPathOf(type, tmdb, season, episode)}`, referer: EMBED_REFERER } : null;
}

// target: lo que ya calculó videoapiTarget (así no se lee dos veces la caché)
export async function videoapiEmbed(c, type, id, target) {
  if (!c.cfg.videoapiEnabled || (await videoapiDown(c))) return null;
  const [imdbId, season = null, episode = null] = id.split(':');
  if (type === 'series' && (!season || !episode)) return null;
  const cacheKey = `videoapi:${type}:${id}`;
  if (target === undefined) target = await videoapiTarget(c, type, id);
  let tmdb = target?.tmdb || null;
  if (!target && (await c.cache.get(cacheKey))) return null;
  let player = tmdb && (await playerUrl(embedPathOf(type, tmdb, season, episode)).catch(() => undefined));
  // WWE, anime y novelas no están en /e/movie/ ni /e/tv/: si el título no se vio antes en su fila (que deja
  // guardada la ruta), se prueban esas rutas antes de decir que no lo tiene (1-2 subpeticiones más, solo así).
  // Sin esto la verificación marcaba como caídos los WWE, novelas y animes con id de IMDb.
  if (player === null && tmdb && !VA_ID.test(imdbId) && (tmdb.kind === 'movie' || tmdb.kind === 'tv')) {
    for (const kind of ALT_KINDS[type] || []) {
      const alt = { tmdb: tmdb.tmdb, kind };
      const p = await playerUrl(embedPathOf(type, alt, season, episode)).catch(() => undefined);
      if (p === null) continue;
      player = p; // o undefined: error de red, no se concluye nada
      if (p) {
        tmdb = alt;
        await c.cache.set(mapKey(type, imdbId), alt, TMDB_MAP_MS).catch(() => {});
      }
      break;
    }
  }
  if (player === null || !tmdb) {
    await c.cache.set(cacheKey, 'no', 1800000).catch(() => {});
    return null;
  }
  return player ? { player, tmdb } : null;
}

// Play: el enlace directo. Se pide su reproductor hasta PLAYER_TRIES veces hasta que entregue uno libre (i=0.0)
// en un servidor con certificado válido. Hasta 1 + 4 subpeticiones; nunca se guarda (se pide nuevo en cada play).
// Si solo entrega enlaces atados (muchos títulos: siempre i=0.3), devuelve { player }: la extensión de la web lo
// abre desde el navegador del usuario (con su IP) y saca ahí el enlace (extension/).
export async function videoapiStream(c, type, id, target) {
  const found = await videoapiEmbed(c, type, id, target);
  if (!found) return null;
  for (let i = 0; i < PLAYER_TRIES; i++) {
    const res = await fetch(found.player, { headers: { 'User-Agent': UA, Referer: PLAYER_REFERER }, signal: AbortSignal.timeout(6000) }).catch(() => null);
    if (!res?.ok) continue;
    const html = await res.text();
    const code = unpack(html) || html.replace(/\\\//g, '/');
    const url = code.match(/https?:\/\/[^\s"']+\.m3u8[^\s"']*/)?.[0];
    if (!url) return null;
    if (FREE_LINK.test(url) && !BAD_HOSTS.test(new URL(url).host)) return { url, player: found.player };
  }
  return { player: found.player }; // solo enlaces atados: los saca la extensión desde el navegador
}
