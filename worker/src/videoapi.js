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

import { tmdbGet } from './catalog.js';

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

async function imdbToTmdb(c, type, imdbId) {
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
    ? `/e/movie/${tmdbId}`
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
  // Comprobar que el m3u8 responde (1 byte): un enlace caído no debe marcar el título como reproducible
  try {
    const res = await fetch(result.url, {
      headers: { 'User-Agent': UA, Range: 'bytes=0-0' },
      signal: AbortSignal.timeout(6000),
    });
    res.body?.cancel().catch(() => {});
    // Sus CDN (*.vimeos.zip, *.vimeos.net) responden 403 a todo lo que sale de Cloudflare, también con las
    // cabeceras del reproductor; el mismo enlace responde 200 desde fuera (no está atado a quien lo pidió), así
    // que el navegador sí lo reproduce. Un 403 a un enlace recién sacado del reproductor cuenta como bueno; un
    // servidor caído (5xx, 526) o un 404, no.
    const ok = res.status === 200 || res.status === 206 || res.status === 403;
    if (!ok) console.warn(`[videoapi] m3u8 HTTP ${res.status} ${new URL(result.url).host} (${type} ${imdbId})`);
    await c.cache.set(cacheKey, ok, ok ? 7 * 86400000 : 86400000).catch(() => {});
    return ok;
  } catch (err) {
    console.warn(`[videoapi] m3u8 ${err.message} ${new URL(result.url).host} (${type} ${imdbId})`);
    return false;
  }
}

// Punto de entrada: dado un título (IMDb id), devuelve el stream de videoapi.la o null.
// No gasta reproducciones de ninguna cuenta. Resultado cacheado 6h (el token del m3u8 dura ~12h).
export async function videoapiStream(c, type, id) {
  if (!c.cfg.videoapiEnabled) return null;

  // id de película: "tt1234567", de serie: "tt1234567:2:5"
  const parts = id.split(':');
  const imdbId = parts[0];
  const season = parts[1] || null;
  const episode = parts[2] || null;
  if (type === 'series' && (!season || !episode)) return null;

  const cacheKey = `videoapi:${type}:${id}`;
  const cached = await c.cache.get(cacheKey);
  if (cached) return cached.value || null;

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
    // El token del m3u8 dura ~12h; se cachea 6h para tener margen
    await c.cache.set(cacheKey, result, c.cfg.videoapiCacheTtl).catch(() => {});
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
const KINDS = { movie: { type: 'movie', title: 'Películas' }, tv: { type: 'series', title: 'Series' }, anime: { type: 'series', title: 'Anime' } };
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
        const ids = await tmdbGet(c, `/${kind === 'movie' ? 'movie' : 'tv'}/${i.tmdb}/external_ids`, {});
        if (!/^tt\d+$/.test(ids?.imdb_id || '')) return null; // sin IMDb no hay ficha
        // El anime va por /e/anime/ (no por /e/tv/): su ruta queda guardada para la verificación y el play
        if (kind === 'anime') await c.cache.set(mapKey(type, ids.imdb_id), { tmdb: i.tmdb, kind }, TMDB_MAP_MS).catch(() => {});
        return { type, id: ids.imdb_id, title: i.title, year: i.year || null, poster: poster(i.poster_url) };
      }),
    )
  ).filter(Boolean);
  return { items, hasMore: Boolean(data.pagination?.has_next) };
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
  if (body.op === 'page') return fetchKind(c, body.kind, { page: body.page });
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
export async function videoapiSearch(c, text, types, { limit = 4, timeoutMs = 3000 } = {}) {
  if (!c.cfg.videoapiEnabled || !c.cfg.tmdbKey) return [];
  const body = { op: 'search', text, types, limit, timeoutMs };
  return viaSelf(c, body, () => searchKinds(c, text, types, body));
}

async function searchKinds(c, text, types, { limit, timeoutMs }) {
  const kinds = Object.keys(KINDS).filter((k) => types.includes(KINDS[k].type));
  const found = await Promise.allSettled(kinds.map((kind) => fetchKind(c, kind, { search: text, limit, timeoutMs })));
  // De confianza, como Nuve+ (live.js los agrega y marca sin verificar)
  return found.flatMap((r) => (r.status === 'fulfilled' ? r.value.items.map((i) => ({ ...i, trusted: true })) : []));
}
