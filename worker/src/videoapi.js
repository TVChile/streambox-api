// videoapi.la: fuente de video gratuita con embed (no es un addon Stremio).
// Usa ids de TMDB; el mapeo IMDb→TMDB se cachea en kv.
// Extrae la URL HLS (m3u8) del reproductor embebido sin ejecutar JS.
//
// Arquitectura del embed:
//   videoapi.la (redirect) → videoapp.zip/e/{type}/{tmdb_id} (embed HTML)
//     → vimeos.net/embed-{code}.html?cf={JWT} (reproductor JWPlayer con JS ofuscado)
//       → CDN HLS m3u8 (master playlist, tokens de ~12h)
//
// Coste por extracción: 2 subpeticiones (embed + reproductor) + 0 reproducciones.

import { latinTrailer, tmdbGet } from './catalog.js';

export function videoapiStatus(c) {
  return {
    id: 'videoapi.la',
    name: 'videoapi.la',
    available: c.cfg.videoapiEnabled,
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

// Desempaca el JS ofuscado (eval/function packer, base 36/62)
function unpack(html) {
  const m = html.match(
    /eval\(function\(p,a,c,k,e,d\)\{while\(c--\)if\(k\[c\]\)p=p\.replace\(new RegExp\('\\b'\+c\.toString\(a\)\+'\\b','g'\),k\[c\]\);return p\}\('((?:[^'\\]|\\.)*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:[^'\\]|\\.)*)'/s,
  );
  if (!m) return null;
  const [, p, aStr, cStr, kStr] = m;
  const a = parseInt(aStr);
  const words = kStr.split('|');
  let code = p;
  for (let i = parseInt(cStr) - 1; i >= 0; i--) {
    if (words[i]) code = code.replace(new RegExp('\\b' + i.toString(a) + '\\b', 'g'), words[i]);
  }
  return code;
}

// Extrae URLs de subtítulos del JS desempacado
function extractSubs(code) {
  const subs = [];
  const vttRe = /https?:\/\/[^\s"']+\.vtt/g;
  let m;
  while ((m = vttRe.exec(code))) {
    const url = m[0];
    const lang = /spanish|espanol|español|latino|spa/i.test(url) ? 'es'
      : /english|eng/i.test(url) ? 'en' : null;
    if (lang) subs.push({ url, lang });
  }
  return subs;
}

// Extrae la URL m3u8 y subtítulos del embed de videoapi.la
// Devuelve { url, subs: [{url, lang}] } o null
async function extractFromEmbed(type, { tmdb: tmdbId, kind }, season, episode) {
  const embedPath = type === 'movie'
    ? `/e/${kind === 'wwe' ? 'wwe' : 'movie'}/${tmdbId}`
    : `/e/${kind}/${tmdbId}/${season}/${episode}`;

  const embedRes = await fetch(`${EMBED_BASE}${embedPath}`, {
    headers: { 'User-Agent': UA, Referer: EMBED_REFERER },
    signal: AbortSignal.timeout(8000),
  });
  if (!embedRes.ok) return null;
  const embedHtml = await embedRes.text();

  // Buscar el iframe al reproductor (vimeos.net)
  const iframeSrc = embedHtml.match(/src="(https:\/\/vimeos\.net\/embed-[^"]+)"/)?.[1];
  if (!iframeSrc) return null;

  const playerRes = await fetch(iframeSrc, {
    headers: { 'User-Agent': UA, Referer: PLAYER_REFERER },
    signal: AbortSignal.timeout(8000),
  });
  if (!playerRes.ok) return null;
  const playerHtml = await playerRes.text();

  // Antes venía ofuscado (packer); ahora el reproductor trae los enlaces a la vista ("stream_urls"). Se aceptan los dos
  const code = unpack(playerHtml) || playerHtml.replace(/\\\//g, '/');

  const m3u8 = code.match(/https?:\/\/[^\s"']+\.m3u8[^\s"']*/)?.[0];
  if (!m3u8) return null;

  return { url: m3u8, subs: extractSubs(code) };
}

// ¿videoapi.la tiene este título y da video real? Extrae el m3u8 completo (2 subpeticiones) y comprueba
// que responde (1 más). Si no se puede extraer o el m3u8 no responde, devuelve false.
// Resultado cacheado 7 días (true) o 1 día (false).
export async function videoapiHas(c, type, id) {
  if (!c.cfg.videoapiEnabled) return false;
  const parts = id.split(':');
  const imdbId = parts[0];
  const streamId = type === 'series' ? `${imdbId}:1:1` : imdbId;

  const cacheKey = `videoapi-ok:${type}:${imdbId}`;
  const cached = await c.cache.get(cacheKey);
  if (cached) return cached.value;

  const result = await videoapiStream(c, type, streamId).catch(() => null);
  if (!result) {
    await c.cache.set(cacheKey, false, 86400000).catch(() => {});
    return false;
  }
  // No se prueba el m3u8: sirve para una sola petición (probarlo lo gastaría) y su CDN responde 403 a
  // Cloudflare. Que el reproductor entregue un enlace recién firmado basta.
  await c.cache.set(cacheKey, true, 7 * 86400000).catch(() => {});
  return true;
}

// Punto de entrada: dado un título (IMDb id), devuelve el stream de videoapi.la o null.
// No gasta reproducciones de ninguna cuenta. El enlace no se guarda: sirve para una sola petición.
export async function videoapiStream(c, type, id) {
  if (!c.cfg.videoapiEnabled) return null;

  // id de película: "tt1234567", de serie: "tt1234567:2:5"
  const parts = id.split(':');
  const imdbId = parts[0];
  const season = parts[1] || null;
  const episode = parts[2] || null;
  if (type === 'series' && (!season || !episode)) return null;

  // El enlace del m3u8 sirve para UNA sola petición (la 2.ª recibe 403, aunque sea a los segundos): nunca se
  // guarda ni se prueba desde aquí; cada play saca uno nuevo (2 subpeticiones) y lo entrega sin tocarlo, para
  // que la primera petición sea la del reproductor. Solo se recuerda que no lo tiene.
  const cacheKey = `videoapi:${type}:${id}`;
  const cached = await c.cache.get(cacheKey);
  if (cached && !cached.value) return null;

  const tmdb = await imdbToTmdb(c, type, imdbId);
  if (!tmdb) {
    await c.cache.set(cacheKey, null, 3600000).catch(() => {});
    return null;
  }

  try {
    const result = await extractFromEmbed(type, tmdb, season, episode);
    if (!result) {
      await c.cache.set(cacheKey, null, 1800000).catch(() => {});
      return null;
    }
    return result;
  } catch {
    return null;
  }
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

async function searchKinds(c, text, types) {
  const kinds = Object.keys(KINDS).filter((k) => types.includes(KINDS[k].type));
  const page = (kind, n) => viaSelf(c, { op: 'page', kind, page: n, search: text }, () => fetchKind(c, kind, { page: n, search: text })).catch(() => null);
  const first = await Promise.all(kinds.map((kind) => page(kind, 1)));
  let budget = SEARCH_MAX_PAGES - kinds.length;
  const rest = [];
  kinds.forEach((kind, i) => {
    for (let n = 2; n <= (first[i]?.pages || 1) && budget > 0; n++, budget--) rest.push(page(kind, n));
  });
  const all = [...first, ...(await Promise.all(rest))];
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
