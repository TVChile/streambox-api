// Sugerencias de verdad para una ficha (22-11, pedido del usuario: «las sugerencias son siempre las mismas y nada que
// ver con el título: no son secuelas, ni precuelas, del mismo estudio, ni del mismo género»). Antes la app las sacaba
// de las filas del inicio. Ahora la API arma la lista con TMDB, en este orden:
//   1) la SAGA (secuelas y precuelas: la colección de TMDB, por fecha de estreno), solo películas;
//   2) las RECOMENDACIONES de TMDB (mismo estudio, género, palabras clave, lo que ve la gente que vio esta);
//   3) las PARECIDAS de TMDB (género y palabras clave) para completar.
// Cada una se pasa a IMDb (external_ids de TMDB, en memoria) y solo quedan las que están en el catálogo y se pueden
// reproducir (titles.ok = 1: REGLA 2). La ficha trae `related` [{id, type, title, year, poster}].
//
// Consumo: recomendaciones y parecidas vienen en la MISMA consulta a TMDB de la ficha (append_to_response: 0
// subpeticiones nuevas). Aparte, una vez por título (se guarda para siempre y se rearma de fondo cada 30 días) (no demora la ficha): la colección (1, solo
// películas que la tienen) + external_ids de hasta 30 candidatas (las ya conocidas, de memoria) + 1 lectura de D1
// (por clave primaria) + 1 escritura (kv `related:<tipo>:<id>`). Al armar cada ficha: 1 lectura de esa kv.
import { applyRelated, tmdbGet } from './catalog.js';
import { toTmdb } from './nasriplay.js';
import { search } from './search.js';

const DAY = 24 * 3600 * 1000;
// Para siempre (22-11, el usuario: «¿7 días? mejor para siempre»): la lista nunca se borra; a los 30 días se rearma de
// fondo (el cron o al rearmar la ficha) para sumar lo que entró después al catálogo, sin que nadie espere
const REFRESH = 30 * DAY;
const FOREVER = 100 * 365 * DAY;
const MAX_CANDS = 20; // 20 + colección + ficha de TMDB + toTmdb = 23 subpeticiones como mucho (cabe junto a la ficha)
const MAX_OUT = 18;
const MIN_OUT = 12;
const imdbOf = new Map(); // `${type}:${tmdbId}` → tt… (o '' si no tiene)

// Candidatas de TMDB en orden (saga primero), sin repetir ni el propio título
export function relatedCandidates(data, type, collectionParts = []) {
  const self = data?.id;
  const seen = new Set([self]);
  const out = [];
  const push = (r) => {
    if (!r?.id || seen.has(r.id) || out.length >= MAX_CANDS) return;
    seen.add(r.id);
    out.push({
      tmdb: r.id,
      title: r.title || r.name || '',
      year: Number(String(r.release_date || r.first_air_date || '').slice(0, 4)) || null,
      poster: r.poster_path ? `https://image.tmdb.org/t/p/w342${r.poster_path}` : null,
    });
  };
  [...collectionParts].sort((a, b) => String(a.release_date || '9999').localeCompare(String(b.release_date || '9999'))).forEach(push);
  for (const r of data?.recommendations?.results || []) push(r);
  for (const r of data?.similar?.results || []) push(r);
  return out;
}

async function toImdb(c, type, tmdb) {
  const k = `${type}:${tmdb}`;
  if (imdbOf.has(k)) return imdbOf.get(k);
  const d = await tmdbGet(c, `/${type === 'series' ? 'tv' : 'movie'}/${tmdb}/external_ids`, {}).catch(() => null);
  const id = /^tt\d+$/.test(d?.imdb_id || '') ? d.imdb_id : '';
  if (d) { imdbOf.set(k, id); if (imdbOf.size > 5000) imdbOf.delete(imdbOf.keys().next().value); }
  return id;
}

// Arma y guarda la lista (de fondo). `data` = la respuesta de TMDB de la ficha (con recommendations y similar).
// Si ya se está armando en esta instancia, se espera esa (la ficha y GET …/related a la vez no la arman dos veces)
const inflight = new Map();
export function computeRelated(c, type, id, data) {
  const k = `${type}:${id}`;
  if (!inflight.has(k)) inflight.set(k, build(c, type, id, data).finally(() => inflight.delete(k)));
  return inflight.get(k);
}
async function build(c, type, id, data) {
  let parts = [];
  const col = type === 'movie' ? data?.belongs_to_collection?.id : null;
  if (col) parts = (await tmdbGet(c, `/collection/${col}`, { language: c.cfg.tmdbLang }).catch(() => null))?.parts || [];
  if (!data?.recommendations && data?.id) {
    // Serie larga: no cupieron en la consulta de la ficha (1 subpetición, de fondo)
    const kind = type === 'series' ? 'tv' : 'movie';
    const r = await tmdbGet(c, `/${kind}/${data.id}/recommendations`, { language: c.cfg.tmdbLang }).catch(() => null);
    data = { ...data, recommendations: r || { results: [] } };
  }
  const cands = relatedCandidates(data, type, parts);
  const ids = await Promise.all(cands.map((x) => toImdb(c, type, x.tmdb).catch(() => '')));
  const byId = new Map();
  cands.forEach((x, i) => { if (ids[i] && ids[i] !== id && !byId.has(ids[i])) byId.set(ids[i], x); });
  let list = [];
  if (byId.size) {
    const keys = [...byId.keys()];
    const { results = [] } = await c.db
      .prepare(`SELECT id, title, year, poster FROM titles WHERE type = ? AND id IN (${keys.map(() => '?').join(',')}) AND ok = 1`)
      .bind(type, ...keys)
      .all()
      .catch(() => ({ results: [] }));
    const ok = new Map(results.map((r) => [r.id, r]));
    // En el orden de TMDB (saga, recomendadas, parecidas); nombre y póster en latino de TMDB, si no los del catálogo
    list = keys.filter((k) => ok.has(k)).slice(0, MAX_OUT).map((k) => {
      const t = byId.get(k);
      const r = ok.get(k);
      return { id: k, type, title: t.title || r.title, year: t.year || r.year || null, poster: t.poster || r.poster || null };
    });
  }
  // 22-11, el usuario: «un título SIEMPRE tiene que tener sugerencias». Si TMDB no dio suficientes que estén en el
  // catálogo, se completa con lo más popular de sus mismos géneros (el buscador por tema, search_fts: 1–2 consultas)
  if (list.length < MIN_OUT) list = list.concat(await byGenre(c, type, id, data, list)).slice(0, MAX_OUT);
  await c.cache.set(`related3:${type}:${id}`, list, REFRESH, FOREVER);
  return list;
}

// Lo ya guardado (1 lectura); null si nunca se armó o venció (entonces se arma de fondo)
export async function savedRelated(c, type, id) {
  const e = await c.cache.get(`related3:${type}:${id}`).catch(() => null);
  if (!e) return null;
  return { list: e.value || [], stale: Date.now() > e.fresh };
}

// GET /v1/<movies|series>/<id>/related: para la app cuando la ficha llegó sin `related` (ficha guardada de antes o
// recién armada). Lo guardado sale al instante; si no hay, se arma en el momento (1 consulta a TMDB + las de arriba,
// una vez por título; se guarda para siempre) y se pone también en la ficha guardada
export async function relatedFor(c, type, id, genres = []) {
  if (!/^tt\d+$/.test(id)) return [];
  const saved = await savedRelated(c, type, id);
  if (saved && !saved.stale) return saved.list;
  if (saved && c.ctx?.waitUntil) {
    c.ctx.waitUntil(fresh(c, type, id).catch(() => {}));
    return saved.list;
  }
  const list = await fresh(c, type, id).catch(() => []);
  if (list.length) return list;
  // TMDB no respondió: sus géneros (de la ficha) y, si tampoco, lo del inicio. Nunca vacío (no se guarda: se reintenta)
  const g = await byGenre(c, type, id, { genres: genres.map((name) => ({ name })) }, []).catch(() => []);
  return g.length ? g.slice(0, MAX_OUT) : fromHome(c, type, id);
}

// Último recurso: del mismo tipo, de las filas del inicio (1 lectura de kv)
async function fromHome(c, type, id) {
  const home = (await c.cache.get('home4:20').catch(() => null))?.value || [];
  const seen = new Set([id]);
  const out = [];
  for (const r of home) for (const i of r.items || []) {
    if (i.type !== type || seen.has(i.id) || !i.poster) continue;
    seen.add(i.id); out.push({ id: i.id, type, title: i.title, year: i.year || null, poster: i.poster });
  }
  return out.slice(0, MAX_OUT);
}
async function fresh(c, type, id) {
  const inside = inflight.get(`${type}:${id}`);
  if (inside) return inside;
  const tmdb = await toTmdb(c, type, id).catch(() => null);
  if (!tmdb) return [];
  const data = await tmdbGet(c, `/${type === 'series' ? 'tv' : 'movie'}/${tmdb}`, { language: c.cfg.tmdbLang, append_to_response: 'recommendations,similar' });
  if (!data) return [];
  const list = await computeRelated(c, type, id, data);
  if (c.ctx?.waitUntil) c.ctx.waitUntil(applyRelated(c, type, id, list).catch(() => {}));
  else await applyRelated(c, type, id, list).catch(() => {});
  return list;
}

// Del mismo género, lo más popular del catálogo que se puede ver (REGLA 2), sin repetir lo que ya está
async function byGenre(c, type, id, data, have) {
  const genres = (data?.genres || []).map((g) => g?.name).filter(Boolean).slice(0, 2);
  const skip = new Set([id, ...have.map((x) => x.id)]);
  const found = [];
  for (const g of genres) {
    const { results = [] } = await search(c, g, { type, limit: 40 }).catch(() => ({}));
    for (const r of results) if (/^tt\d+$/.test(r.id) && !skip.has(r.id)) { skip.add(r.id); found.push(r); }
    if (found.length >= MAX_OUT) break;
  }
  if (!found.length) return [];
  const keys = found.slice(0, 60).map((r) => r.id);
  const { results = [] } = await c.db
    .prepare(`SELECT id FROM titles WHERE type = ? AND id IN (${keys.map(() => '?').join(',')}) AND ok = 1`)
    .bind(type, ...keys)
    .all()
    .catch(() => ({ results: [] }));
  const ok = new Set(results.map((r) => r.id));
  return found.filter((r) => ok.has(r.id)).map((r) => ({ id: r.id, type, title: r.title, year: r.year || null, poster: r.poster || null }));
}

// ---------- Cron: sugerencias listas de antemano (22-11, el usuario: «esto lo debe tener ya listo la API, el esfuerzo
// de la app debe ser nulo») ----------
// Primero los títulos de las filas del inicio (se repasan cada 6 h), después todo el catálogo en orden (type, id). Por
// vuelta: se mira si ya hay lista vigente (1 lectura por título, hasta RELATED_LOOK) y se arma UNA que falte (≤ 23
// subpeticiones). Estado propio 'related' (1 escritura por vuelta, solo si avanzó).
const RELATED_LOOK = 8;
export async function relatedStep(c, state) {
  if (!c.cfg.tmdbKey) return { skipped: 'sin TMDB' };
  const st = state.related ? JSON.parse(state.related) : {};
  st.home ||= []; st.homeAt ||= 0; st.cursor ||= '';
  if (Date.now() - st.homeAt > 6 * 3600 * 1000) {
    const home = (await c.cache.get('home4:20').catch(() => null))?.value || [];
    st.home = [...new Set(home.flatMap((r) => (r.items || []).filter((i) => /^tt\d+$/.test(i.id)).map((i) => `${i.type}:${i.id}`)))];
    st.homeAt = Date.now();
  }
  const look = st.home.splice(0, RELATED_LOOK);
  if (look.length < RELATED_LOOK) {
    // titles es WITHOUT ROWID: se recorre por su clave (type, id)
    const [ct, ci] = st.cursor ? String(st.cursor).split('|') : ['', ''];
    const { results = [] } = await c.db
      .prepare("SELECT type, id FROM titles WHERE (type, id) > (?, ?) AND ok = 1 ORDER BY type, id LIMIT ?")
      .bind(ct, ci, RELATED_LOOK - look.length)
      .all()
      .catch(() => ({ results: [] }));
    for (const r of results) { st.cursor = `${r.type}|${r.id}`; if (/^tt\d+$/.test(r.id)) look.push(`${r.type}:${r.id}`); }
    if (!results.length) st.cursor = ''; // vuelta completa: se empieza de nuevo (las vencidas se rearman)
  }
  let built = null;
  for (let i = 0; i < look.length; i++) {
    const [type, id] = look[i].split(':');
    const saved = await savedRelated(c, type, id);
    if (saved && !saved.stale) continue;
    const list = await fresh(c, type, id).catch(() => null);
    built = { id, n: list?.length ?? null };
    st.home.unshift(...look.slice(i + 1).filter((k) => st.home.length < 2000 && !st.home.includes(k))); // lo no mirado, para la próxima
    break;
  }
  if (!look.length) return { skipped: 'nada que armar' };
  st.at = Date.now(); // turno rotativo del cron (index.js)
  await c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('related', ?)").bind(JSON.stringify(st)).run();
  return built ? { armada: built } : { revisadas: look.length };
}

// REGLA 2: al rearmar la ficha (cada 6 h) se quitan las que dejaron de poder verse. 1 lectura por clave (≤ 18 filas)
export async function playableOnly(c, type, list) {
  if (!list?.length) return list || [];
  const { results } = await c.db
    .prepare(`SELECT id FROM titles WHERE type = ? AND id IN (${list.map(() => '?').join(',')}) AND ok = 1`)
    .bind(type, ...list.map((x) => x.id))
    .all()
    .catch(() => ({ results: null }));
  if (!results) return list;
  const ok = new Set(results.map((r) => r.id));
  return list.filter((x) => ok.has(x.id));
}
