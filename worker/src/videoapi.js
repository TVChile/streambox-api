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
    name: 'videoapi.la',
    available: c.cfg.videoapiEnabled,
    accounts: [{ account: 'videoapi.la (embed gratuito)', loaded: true, paused: false, pausedForSeconds: 0, available: c.cfg.videoapiEnabled }],
  };
}

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36';
const EMBED_BASE = 'https://videoapp.zip';
const EMBED_REFERER = 'https://videoapi.la/';
const PLAYER_REFERER = 'https://videoapp.zip/';

// IMDb → TMDB id (cacheado en kv, 30 días: el mapeo no cambia)
async function imdbToTmdb(c, type, imdbId) {
  if (!/^tt\d+$/.test(imdbId)) return null;
  const key = `tmdb:${type}:${imdbId}`;
  const cached = await c.cache.get(key);
  if (cached) return cached.value;
  if (!c.cfg.tmdbKey) return null;
  const field = type === 'movie' ? 'movie_results' : 'tv_results';
  const data = await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id' });
  const tmdbId = data?.[field]?.[0]?.id || null;
  await c.cache.set(key, tmdbId, tmdbId ? 30 * 86400000 : 3600000).catch(() => {});
  return tmdbId;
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
async function extractFromEmbed(type, tmdbId, season, episode) {
  const embedType = type === 'movie' ? 'movie' : 'tv';
  const embedPath = type === 'movie'
    ? `/e/${embedType}/${tmdbId}`
    : `/e/${embedType}/${tmdbId}/${season}/${episode}`;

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

  const code = unpack(playerHtml);
  if (!code) return null;

  const m3u8 = code.match(/https?:\/\/[^\s"']+\.m3u8[^\s"']*/)?.[0];
  if (!m3u8) return null;

  return { url: m3u8, subs: extractSubs(code) };
}

// Verificación ligera: ¿videoapi.la tiene este título? Solo 1 subpetición (el embed), sin extraer el m3u8.
// Devuelve true/false. Resultado cacheado 7 días (el catálogo de videoapi.la no cambia a cada rato).
export async function videoapiHas(c, type, id) {
  if (!c.cfg.videoapiEnabled) return false;
  const parts = id.split(':');
  const imdbId = parts[0];
  const season = parts[1] || (type === 'series' ? '1' : null);
  const episode = parts[2] || (type === 'series' ? '1' : null);

  const cacheKey = `videoapi-has:${type}:${imdbId}`;
  const cached = await c.cache.get(cacheKey);
  if (cached) return cached.value;

  const tmdbId = await imdbToTmdb(c, type, imdbId);
  if (!tmdbId) {
    await c.cache.set(cacheKey, false, 86400000).catch(() => {});
    return false;
  }

  try {
    const embedType = type === 'movie' ? 'movie' : 'tv';
    const embedPath = type === 'movie'
      ? `/e/${embedType}/${tmdbId}`
      : `/e/${embedType}/${tmdbId}/${season}/${episode}`;
    const res = await fetch(`${EMBED_BASE}${embedPath}`, {
      headers: { 'User-Agent': UA, Referer: EMBED_REFERER },
      signal: AbortSignal.timeout(6000),
    });
    if (!res.ok) {
      await c.cache.set(cacheKey, false, 86400000).catch(() => {});
      return false;
    }
    const html = await res.text();
    const has = /src="https:\/\/vimeos\.net\/embed-/.test(html);
    await c.cache.set(cacheKey, has, has ? 7 * 86400000 : 86400000).catch(() => {});
    return has;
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

  const tmdbId = await imdbToTmdb(c, type, imdbId);
  if (!tmdbId) {
    await c.cache.set(cacheKey, null, 3600000).catch(() => {});
    return null;
  }

  try {
    const result = await extractFromEmbed(type, tmdbId, season, episode);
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
