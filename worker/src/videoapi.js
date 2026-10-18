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

import { inCatalog, tmdbGet } from './catalog.js';
import { verifyMany } from './verify.js';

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
// embed ("movie", "tv" o "anime": el anime no funciona por /e/tv/). El catálogo (videoapiCatalogStep) lo deja
// guardado al agregar cada título, así la verificación y el play no le preguntan a TMDB.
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

  const cacheKey = `videoapi-has:${type}:${imdbId}`;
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
    const ok = res.status === 200 || res.status === 206;
    await c.cache.set(cacheKey, ok, ok ? 7 * 86400000 : 86400000).catch(() => {});
    return ok;
  } catch {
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

// ---------- Catálogo (lo recorre el cron, de a una página) ----------
// videoapi.la publica su catálogo (/api/v1/public/catalog, 24 títulos por página, lo más nuevo primero) con ids
// de TMDB. Cada título se pasa a IMDb (1 consulta a TMDB) y, si aún no está en el catálogo, se verifica
// (verify.js: el video tiene que responder, REGLA 2); solo entra si se puede reproducir.
//   - Primera pasada: todas las páginas de películas, series y anime (~420 páginas: ~35 h a 1 cada 5 min).
//   - Después, cada CATALOG_REFRESH_MS se miran solo las páginas con títulos nuevos (casi siempre 1).
// Coste por vuelta: 1 página de videoapi + hasta 24 consultas a TMDB + 1 lectura por clave + ~6 llamadas de
// verificación (cada una con su cupo); escrituras solo por títulos nuevos que funcionan (+1 por el mapeo) y 1
// del estado. Nunca gasta reproducciones.
const CATALOG_URL = 'http://127.0.0.1:8803/catalog';
const CATALOG_REFRESH_MS = 6 * 3600 * 1000;
// Tipos de videoapi -> tipo de la API (novelas y WWE: pocos y sin ficha en Cinemeta; se dejan fuera)
const LISTS = [
  { kind: 'movie', type: 'movie' },
  { kind: 'tv', type: 'series' },
  { kind: 'anime', type: 'series' },
];
const poster = (url) => url?.replace(/\/t\/p\/w\d+\//, '/t/p/w342/') || null;

export async function videoapiCatalogStep(c, state) {
  const { db, cfg } = c;
  if (!cfg.videoapiEnabled || !cfg.tmdbKey) return { skipped: 'desactivado' };
  const d = state.videoapi_catalog ? JSON.parse(state.videoapi_catalog) : {}; // { [kind]: { page, mark, top, at } }
  // La lista que toca: la que está a mitad de pasada o la que lleva más tiempo sin revisar
  const due = LISTS.map((l) => ({ ...l, s: d[l.kind] || { page: 1, mark: '' } }))
    .filter((l) => l.s.page > 1 || Date.now() - (l.s.at || 0) >= CATALOG_REFRESH_MS)
    .sort((a, b) => (a.s.at || 0) - (b.s.at || 0))[0];
  if (!due) return { skipped: 'catálogo al día' };
  const { kind, type, s } = due;

  let data;
  try {
    const url = `${CATALOG_URL}?type=${kind}&page=${s.page}&order=recent`;
    const res = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(8000) });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    data = await res.json();
  } catch (err) {
    await saveCatalog(db, { ...d, [kind]: { ...s, at: Date.now() } }); // se reintenta en la próxima vuelta
    return { error: `videoapi.la: ${err.message}` };
  }
  const list = data.items || [];
  // Lo más nuevo primero: al llegar a lo que ya se revisó (mark) la pasada termina
  const fresh = list.filter((i) => i.tmdb && String(i.created_at || '') > s.mark);
  const top = s.page === 1 ? String(list[0]?.created_at || s.mark) : s.top;
  const finished = !data.pagination?.has_next || fresh.length < list.length;

  // TMDB -> IMDb (en paralelo). Los que no tienen id de IMDb no se pueden mostrar (fichas de Cinemeta)
  const mapped = (
    await Promise.all(
      fresh.map(async (i) => {
        const ids = await tmdbGet(c, `/${kind === 'movie' ? 'movie' : 'tv'}/${i.tmdb}/external_ids`, {});
        return /^tt\d+$/.test(ids?.imdb_id || '')
          ? { type, id: ids.imdb_id, title: i.title, year: i.year || null, poster: poster(i.poster_url), tmdb: i.tmdb }
          : null;
      }),
    )
  ).filter(Boolean);
  const known = new Set((await inCatalog(db, type, mapped)).map((i) => i.id));
  const todo = mapped.filter((i) => !known.has(i.id));
  // El mapeo queda guardado (la verificación y el play no le preguntan a TMDB; el anime necesita su ruta)
  await Promise.all(todo.map((i) => c.cache.set(mapKey(type, i.id), { tmdb: i.tmdb, kind }, TMDB_MAP_MS).catch(() => {})));
  const verified = await verifyMany(c, todo); // verify.js agrega al catálogo los que funcionan
  const added = todo.filter((i) => verified.get(`${i.type}:${i.id}`) === 1).length;

  const next = finished ? { page: 1, mark: top, at: Date.now() } : { page: s.page + 1, mark: s.mark, top, at: Date.now() };
  await saveCatalog(db, { ...d, [kind]: next });
  return { lista: kind, pagina: s.page, revisados: list.length, nuevos: todo.length, agregados: added, terminada: finished };
}

const saveCatalog = (db, d) => db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('videoapi_catalog', ?)").bind(JSON.stringify(d)).run();
