// Numeración de capítulos: la de la API (Cinemeta/IMDb) → la de TMDB.
// 12-12, el usuario: «hay muchos errores en casi todas las series de capítulos que no corresponden, ej. en Futurama el
// capítulo "Robots y abejas" es en realidad "Diferencias irreconciliables"… pasa con todas las fuentes».
//
// La API numera los capítulos como Cinemeta/IMDb: es lo que guarda la app («Continuar viendo», Mi fuente) y lo que usan
// los addons de Stremio (Nuve+, Peerflix, NoTorrent) y GnulaHD. Pero TMDB —de donde salen los nombres latinos— y las
// fuentes que se buscan por TMDB (AllCalidad, videoapi.la, VidRift, MovieDays, FuegoCine, LaMovie, NasriPlay) a veces
// numeran DISTINTO: Futurama en IMDb tiene 14 temporadas (la 6 son las 4 películas, la 7 es 2010…) y en TMDB la 6 es
// 2010-2011 con 26 capítulos; One Piece en TMDB va por arcos numerados de corrido. Antes se juntaba por el número: el
// T7:E1 de IMDb («Renacimiento») salía con el nombre del T7:E1 de TMDB («Robots y abejas») y esas fuentes entregaban otro
// capítulo.
//
// Aquí se arma, para cada serie, qué capítulo de TMDB es cada capítulo de la API:
//   1. la imagen de Cinemeta: episodes.metahub.space/<id>/<t>/<c>/ apunta a la imagen de TMDB de ESE capítulo (cuando
//      Cinemeta conoce el equivalente: Futurama), si la fecha no la contradice;
//   2. el mismo número, si la fecha de emisión coincide (±2 días);
//   3. la FECHA de emisión (±1 día; si varios salieron el mismo día, en orden);
//   4. el mismo número si no hay fechas para comparar y nadie más lo tomó.
// Si la serie numera igual (casi todas), el mapa queda vacío. Se arma al armar la ficha (catalog.js; lo de TMDB ya se
// pide para los nombres, +1–3 subpeticiones solo en series que numeran distinto) y se guarda para siempre en kv
// `epmap:<id>` con SOLO lo que cambia. Al reproducir: 1 lectura (casi siempre de memoria), 0 subpeticiones.

const DAY_MS = 86400000;
export const EPMAP_V = 1; // versión del mapa en la ficha (catalog.js la rearma una vez si es de antes)
const THUMB = /episodes\.metahub\.space\/tt\d+\/(\d+)\/(\d+)\//;

const dayOf = (s) => {
  const t = Date.parse(String(s || '').slice(0, 10));
  return Number.isFinite(t) ? Math.round(t / DAY_MS) : NaN;
};
const k = (s, e) => `${s}:${e}`;

/**
 * Qué capítulo de TMDB es cada capítulo de Cinemeta.
 * @param videos [{ season, episode, released, thumbnail }] (los de la API, temporada > 0)
 * @param tmdb Map 't:c' → { air_date } con los capítulos de TMDB que se conocen (puede incluir la temporada 0)
 * @returns Map 't:c' (API) → [t, c] de TMDB, o 0 = no tiene equivalente seguro (ese número en TMDB es OTRO capítulo)
 */
export function buildEpisodeMap(videos, tmdb) {
  const eps = (videos || []).filter((v) => v.season > 0 && v.episode > 0)
    .sort((a, b) => a.season - b.season || a.episode - b.episode);
  const tday = new Map();
  for (const [key, t] of tmdb || []) tday.set(key, dayOf(t?.air_date));
  const agree = (v, key) => {
    const a = dayOf(v.released);
    const b = tday.get(key);
    if (!Number.isFinite(a) || !Number.isFinite(b)) return null;
    return Math.abs(a - b) <= 2;
  };
  const out = new Map();
  const taken = new Set();
  const claim = (v, key) => {
    if (taken.has(key)) return false;
    taken.add(key);
    const [s, e] = key.split(':').map(Number);
    out.set(k(v.season, v.episode), [s, e]);
    return true;
  };
  // 1 y 2: la imagen de Cinemeta (si no la contradice la fecha) y el mismo número con la misma fecha
  const rest = [];
  for (const v of eps) {
    const own = k(v.season, v.episode);
    const m = THUMB.exec(v.thumbnail || '');
    const t = m ? k(Number(m[1]), Number(m[2])) : null;
    if (t && t !== own && tday.has(t) && agree(v, t) !== false && claim(v, t)) continue;
    if (tday.has(own) && agree(v, own) === true && claim(v, own)) continue;
    rest.push(v);
  }
  // 3: por la fecha de emisión (los de temporadas normales primero; los especiales, la temporada 0, al final)
  const byDay = new Map();
  for (const [key, d] of tday) {
    if (!Number.isFinite(d)) continue;
    if (!byDay.has(d)) byDay.set(d, []);
    byDay.get(d).push(key);
  }
  const order = (a, b) => {
    const [as, ae] = a.split(':').map(Number);
    const [bs, be] = b.split(':').map(Number);
    return (as === 0) - (bs === 0) || as - bs || ae - be;
  };
  const rest2 = [];
  for (const v of rest) {
    const d = dayOf(v.released);
    let pick = null;
    if (Number.isFinite(d)) {
      for (const gap of [0, 1, -1]) {
        const free = (byDay.get(d + gap) || []).filter((key) => !taken.has(key)).sort(order);
        if (free.length) { pick = free[0]; break; }
      }
    }
    if (pick && claim(v, pick)) continue;
    rest2.push(v);
  }
  // 4: el mismo número si no hay fecha que lo contradiga y nadie lo tomó. Si ese número en TMDB ya es otro capítulo,
  // no hay equivalente seguro (0): mejor no ofrecer esas fuentes que entregar otro capítulo
  for (const v of rest2) {
    const own = k(v.season, v.episode);
    if (tday.has(own) && agree(v, own) !== false && claim(v, own)) continue;
    if (taken.has(own)) out.set(own, 0);
  }
  return out;
}

/** Solo lo que cambia respecto de la numeración de la API (lo que se guarda). */
export function mapDiff(map) {
  const diff = {};
  for (const [key, to] of map || []) {
    if (to === 0) diff[key] = 0;
    else if (Array.isArray(to) && k(to[0], to[1]) !== key) diff[key] = to;
  }
  return diff;
}

// ---------- Guardado y uso al reproducir ----------
const KEY = (imdb) => `epmap:${imdb}`;
const FOREVER = 100 * 365 * DAY_MS;
const noMap = new Map(); // series sin mapa guardado todavía (no se relee D1 en cada play: 60 s)

/** Guarda el mapa de una serie (1 lectura; 1 escritura solo si cambió). */
export async function saveEpisodeMap(c, imdb, diff) {
  if (!/^tt\d+$/.test(imdb)) return;
  noMap.delete(imdb);
  const cur = (await c.cache.get(KEY(imdb)).catch(() => null))?.value;
  if (cur && JSON.stringify(cur.m || {}) === JSON.stringify(diff)) return;
  // at: desde cuándo vale este mapa (hosters.js descarta los videos de Vimeos guardados antes con el número de TMDB)
  // (la del 1.er mapa: que después se sumen capítulos nuevos no vuelve a descartar lo bueno)
  const at = cur?.at && cur.v === EPMAP_V ? cur.at : Date.now();
  await c.cache.set(KEY(imdb), { v: EPMAP_V, m: diff, at }, FOREVER, FOREVER).catch(() => {});
  // Cambió la numeración de una serie que numera distinto: los equipos borran su ficha guardada (con los nombres
  // viejos) y lo que tenían guardado para reproducir (enlaces y fuentes de esos capítulos)
  if (Object.keys(diff).length || Object.keys(cur?.m || {}).length) await markRenumbered(c, imdb).catch(() => {});
}

// ---------- Aviso a los equipos (12-12) ----------
// El usuario vio «Robots y abejas» en T7:E1 (la lista vieja guardada en su equipo) y al tocarlo salió otra cosa. Las
// series a las que les cambió la numeración van en /v1/edits (edits.js) por 60 días: la app ya borra su ficha guardada
// y, desde la 1.9.433, también el enlace bueno, el plan y la fuente recordada de esa serie. Consumo: 1 lectura y 2
// escrituras por serie, solo cuando su mapa cambia (pocas veces en la vida de una serie)
export const RECENT_KEY = 'epmap:recent';
const RECENT_KEEP = 60 * DAY_MS;
export async function markRenumbered(c, imdb, at = Date.now()) {
  const row = await c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(RECENT_KEY).first('value').catch(() => null);
  const cur = row ? JSON.parse(row) : {};
  for (const [id, t] of Object.entries(cur)) if (at - t > RECENT_KEEP) delete cur[id];
  cur[imdb] = at;
  await c.db.batch([
    c.db.prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)').bind(RECENT_KEY, JSON.stringify(cur), at + FOREVER, at + FOREVER),
    c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('editsv', ?)").bind(String(at)),
  ]);
}

async function savedMap(c, imdb) {
  const miss = noMap.get(imdb);
  if (miss && Date.now() - miss < 60000) return null;
  const saved = (await c.cache.get(KEY(imdb)).catch(() => null))?.value;
  if (!saved) {
    if (noMap.size > 5000) noMap.clear();
    noMap.set(imdb, Date.now());
    return null;
  }
  return saved;
}
const episodeMap = async (c, imdb) => (await savedMap(c, imdb))?.m || null;

/**
 * El capítulo `tt…:t:c` (numeración de la API) en la numeración de TMDB, para las fuentes que se buscan por TMDB.
 * Devuelve { season, episode } (el mismo si la serie numera igual o aún no tiene mapa) o null si en TMDB no hay un
 * equivalente seguro (esa fuente no se ofrece: entregaría otro capítulo).
 */
export async function tmdbEpisode(c, id) {
  const [imdb, s, e] = String(id).split(':');
  const season = Number(s);
  const episode = Number(e);
  if (!/^tt\d+$/.test(imdb) || !(season > 0)) return { season, episode };
  const m = await episodeMap(c, imdb);
  const to = m?.[k(season, episode)];
  if (to === 0) return null;
  return Array.isArray(to) ? { season: to[0], episode: to[1], mapped: true } : { season, episode };
}

/** El id `tt…:t:c` con la numeración de TMDB (para claves de caché de esas fuentes), o null sin equivalente. */
export async function tmdbEpisodeId(c, id) {
  const [imdb] = String(id).split(':');
  const t = await tmdbEpisode(c, id);
  return t ? `${imdb}:${t.season}:${t.episode}` : null;
}

/**
 * Si este capítulo se numera distinto en TMDB, desde cuándo se sabe (lo guardado antes con el número de TMDB, p. ej. un
 * video de Vimeos de AllCalidad o videoapi.la, era de OTRO capítulo). 0 si numera igual o aún no hay mapa.
 */
export async function renumberedSince(c, id) {
  const [imdb, s, e] = String(id).split(':');
  if (!/^tt\d+$/.test(imdb) || !e) return 0;
  const saved = await savedMap(c, imdb);
  const to = saved?.m?.[k(Number(s), Number(e))];
  return to === 0 || Array.isArray(to) ? saved.at || Date.now() : 0;
}

/**
 * 12-12 (el usuario: «en Robots y abejas muestra Futurama: La gran película de Bender»): el capítulo se numera distinto
 * en TMDB (o no tiene equivalente). Ahí los videos guardados en Vimeos por el número de TMDB (videoapi.la, AllCalidad y
 * LaMovie en línea comparten los MISMOS archivos) no son confiables: en Futurama metieron en los lugares de TMDB un
 * paquete con la película de Bender partida en 16 y los capítulos en otro orden (su «6×1» es la película, su «7×1» es
 * «Diferencias irreconciliables», con repetidos y faltantes). Esas fuentes no se ofrecen en estos capítulos.
 */
export async function renumbered(c, id) {
  return (await renumberedSince(c, id)) > 0;
}

/**
 * El capítulo es en TMDB un especial (temporada 0), p. ej. las 4 películas de Futurama que la API pone en su T6. Las
 * fuentes que siguen la numeración de la API con paquetes propios (GnulaHD) ahí tienen otra cosa: las películas
 * partidas en 16 (su 6×2 es la 2.ª parte de la 1.ª película, no la 2.ª película).
 */
export async function tmdbSpecial(c, id) {
  const [imdb, s, e] = String(id).split(':');
  if (!/^tt\d+$/.test(imdb) || !e) return false;
  const to = (await episodeMap(c, imdb))?.[k(Number(s), Number(e))];
  return Array.isArray(to) && to[0] === 0;
}

/** [id, temporada, capítulo] con la numeración de TMDB (películas: tal cual), o null si no hay equivalente seguro. */
export async function tmdbParts(c, type, id) {
  const parts = String(id).split(':');
  if (type !== 'series' || parts.length < 3) return parts;
  const t = await tmdbEpisode(c, id);
  return t ? [parts[0], String(t.season), String(t.episode)] : null;
}
