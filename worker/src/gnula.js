// GnulaHD (ww3.gnulahd.nu), pedido del usuario 12-11: películas, series y anime en latino hasta 1080p. No es addon
// Stremio. Sin cuenta ni clave. Cada título trae sus servidores por idioma; solo cuenta el LATINO.
//
// El Worker NO le pide nada a GnulaHD (0 subpeticiones): a las peticiones que salen de Cloudflare les responde una
// página «mira el contenido en el sitio oficial» que redirige a la portada (protección contra sitios espejo,
// comprobado el 12-11 desde la API publicada). No se salta: lo hace la APP desde la casa al tocar Reproducir
// (Gnula.kt, gn=1), como una persona que entra al sitio. El Worker solo manda lo que sabe de TMDB (caché de 30
// días) para que la app encuentre el título y lo confirme por sus imágenes:
//   { base, type, name, original, year, images, season?, episode? }
// En el teléfono, por play: búsqueda 1 (2 si hace falta el nombre original) + ficha 1-2 + servidores 1 + enlace 1
// (Vidara 1080p, que va atado a la IP del equipo; si falla, Savefiles 720p).
//
// Como VidRift: no agrega títulos al catálogo (no se puede verificar desde el servidor: REGLA 2), solo es una opción
// más al reproducir lo que ya existe. Nunca se guarda su enlace (lleva token). La web no la usa.
import { tmdbGet } from './catalog.js';
import { tmdbSpecial } from './epmap.js';

export const GNULA_ID = 'gnula';
const DAY = 86400000;
const POOL = { id: GNULA_ID, name: 'GnulaHD', available: true };
const SRC = { id: GNULA_ID, available: true, limit() {}, recovered() {} };

// 29-12 (el usuario con fotos de «La Bamba»: «¿hay 2 iguales?»): la versión nueva, anunciada y sin fecha de estreno, salía
// con el video de la de 1987: sin año, las fuentes que se buscan por nombre aceptaban cualquiera del mismo nombre. Lo que
// TMDB tiene sin fecha no se busca por nombre (como si no estuviera): no se puede saber si el video es de ese título
export const released = (t) => (t?.year ? t : null);

// Nombre en latino, nombre original, año e imágenes de TMDB (1 subpetición a TMDB la 1.ª vez; 30 días en caché)
export async function tmdbInfo(c, type, imdbId) {
  if (!c.cfg.tmdbKey || !/^tt\d+$/.test(imdbId)) return null;
  return released(await c.cache.swr(`gnula:tmdb3:${type}:${imdbId}`, 30 * DAY, async () => {
    const field = type === 'series' ? 'tv_results' : 'movie_results';
    const d = await tmdbGet(c, `/find/${imdbId}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
    if (!d) throw new Error('TMDB no respondió'); // no se guarda como «no existe»
    const r = d[field]?.[0];
    if (!r) return null;
    const date = r.release_date || r.first_air_date || '';
    const img = (p) => (p ? p.replace(/^\//, '').replace(/\.\w+$/, '') : null);
    return { name: r.title || r.name || '', original: r.original_title || r.original_name || '', year: Number(date.slice(0, 4)) || null, lang: r.original_language || null, images: [img(r.backdrop_path), img(r.poster_path)].filter(Boolean) };
  }, 60 * DAY));
}

// ---------- Play (streams.js) ----------
// Solo para la app que sabe sacarlo (gn=1). 0 subpeticiones a GnulaHD; TMDB casi siempre de la caché
export async function gnulaCandidate(c, type, id, { gn, priority }) {
  if (!c.cfg.gnulaEnabled || !gn) return [];
  const [titleId, season, episode] = id.split(':');
  // 12-12: un capítulo que en TMDB es un especial (las películas de Futurama en su T6) GnulaHD lo tiene partido en otro
  // orden (16 partes): su número ahí es otra cosa. No se ofrece (0–1 lectura, casi siempre de memoria)
  if (type === 'series' && (await tmdbSpecial(c, id))) return [];
  const t = await tmdbInfo(c, type, titleId).catch(() => null);
  if (!t?.name) return [];
  const extract = {
    base: c.cfg.gnulaUrl,
    type,
    name: t.name,
    original: t.original,
    year: t.year,
    images: t.images,
    lang: t.lang || null, // 28-12: idioma original (para saber si un video sin nombre de audio está en inglés)
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
  };
  return [{
    stream: { url: `${c.cfg.gnulaUrl}/`, name: 'GnulaHD (latino, en el dispositivo)' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: GNULA_ID,
    src: SRC,
    pool: POOL,
    priority,
    gnula: true,
    gnExtract: extract,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${c.cfg.gnulaUrl}/`, contentType: 'application/vnd.apple.mpegurl' },
  }];
}

// ---------- Por qué falló en el teléfono (gnerr; se ve en /v1/status sin preguntarle al usuario) ----------
// 1 lectura + 1 escritura por fallo; nada si funciona
const ERR_KEY = 'gnula:errors';
export async function gnulaReport(c, type, id, msg) {
  const prev = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  await c.cache.set(ERR_KEY, [{ at: new Date().toISOString(), title: `${type}:${id}`, error: String(msg).slice(0, 300) }, ...prev].slice(0, 15), 7 * DAY);
}

// ---------- /v1/status ----------
export async function gnulaStatus(c) {
  const on = Boolean(c.cfg.gnulaEnabled);
  const errors = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  return {
    id: GNULA_ID,
    name: 'GnulaHD (latino hasta 1080p, solo app de Android)',
    available: on,
    accounts: [{
      account: 'GnulaHD (sin cuenta)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: !on ? 'apagada (GNULA_ENABLED)' : errors[0]?.error || null,
      host: c.cfg.gnulaUrl.replace(/^https?:\/\//, ''),
      recentErrors: errors,
    }],
  };
}
