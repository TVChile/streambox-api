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
import { hydrate, numOfKey, recIndex, similarTo } from './gustos.js';
import { toItems } from './daily.js';
import { onlyTrusted, unreleased } from './verify.js';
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
const REL_V = 2; // 2 (14-12): ordenadas por parecido (similarity); las de antes se rearman una vez
const MIN_OUT = 12;
const imdbOf = new Map(); // `${type}:${tmdbId}` → tt… (o '' si no tiene)

// Candidatas de TMDB en orden (saga primero), sin repetir ni el propio título.
// 14-12 (pedido del usuario: sugerencias «igual que Netflix»): ya no van en el orden en que llegan, sino por cuánto se
// parecen de verdad al título, como el «Más títulos similares» de Netflix (todo sale de la MISMA respuesta de TMDB: 0
// subpeticiones):
//   - lo que TMDB recomienda (lo que ve la gente que vio este título) pesa más que lo «parecido»; si está en las dos
//     listas, más todavía;
//   - mismos géneros (cuántos comparten), mismo idioma original (un dorama sugiere doramas) y buena nota con votos;
//   - lo que no calza con el público del título va atrás: dibujos animados después de una serie de adultos, terror o
//     crimen después de una infantil.
const KIDS_G = new Set([16, 10751, 10762]); // animación, familia, infantil (TV)
const ADULT_G = new Set([27, 80, 53, 10752, 10768]); // terror, crimen, suspenso, bélica (cine y TV)
export function similarity(src, r, inRec, inSim) {
  const sg = new Set((src?.genres || []).map((g) => g.id).filter(Boolean));
  const cg = r.genre_ids || (r.genres || []).map((g) => g.id) || [];
  let v = 0;
  if (inRec >= 0) v += 1 / (1 + 0.08 * inRec);
  if (inSim >= 0) v += 0.55 / (1 + 0.08 * inSim);
  if (inRec >= 0 && inSim >= 0) v += 0.3;
  if (sg.size && cg.length) {
    const shared = cg.filter((g) => sg.has(g)).length;
    v += 0.8 * (shared / new Set([...sg, ...cg]).size);
  }
  const lang = src?.original_language;
  if (lang && r.original_language === lang) v += lang === 'en' ? 0.1 : 0.35;
  if ((r.vote_count || 0) >= 50) v += Math.max(-0.2, Math.min(0.3, 0.15 * (((r.vote_average || 0) - 6) / 2) * 2));
  const kidsSrc = [...sg].some((g) => KIDS_G.has(g)) && ![...sg].some((g) => ADULT_G.has(g));
  const animSrc = sg.has(16);
  const candKids = cg.some((g) => g === 10751 || g === 10762) || (cg.includes(16) && !cg.some((g) => ADULT_G.has(g)));
  if (kidsSrc && cg.some((g) => ADULT_G.has(g))) v *= 0.3;
  else if (!kidsSrc && sg.size && candKids) v *= 0.5;
  else if (!animSrc && sg.size && cg.includes(16)) v *= 0.6;
  return v;
}
export function relatedCandidates(data, type, collectionParts = []) {
  const self = data?.id;
  const seen = new Set([self]);
  const out = [];
  const make = (r, saga = false) => ({
    saga, // 14-12: de la misma saga (colección de TMDB): el algoritmo de perfiles arma «Sigue la saga» (recomienda.js)
    tmdb: r.id,
    title: r.title || r.name || '',
    year: Number(String(r.release_date || r.first_air_date || '').slice(0, 4)) || null,
    poster: r.poster_path ? `https://image.tmdb.org/t/p/w342${r.poster_path}` : null,
  });
  // La saga primero, por fecha de estreno
  [...collectionParts].sort((a, b) => String(a.release_date || '9999').localeCompare(String(b.release_date || '9999'))).forEach((r) => {
    if (r?.id && !seen.has(r.id) && out.length < MAX_CANDS) { seen.add(r.id); out.push(make(r, true)); }
  });
  // Después, recomendadas y parecidas juntas, por parecido
  const rec = data?.recommendations?.results || [];
  const sim = data?.similar?.results || [];
  const recIdx = new Map(rec.map((r, i) => [r?.id, i]));
  const simIdx = new Map(sim.map((r, i) => [r?.id, i]));
  const pool = new Map();
  for (const r of [...rec, ...sim]) if (r?.id && !seen.has(r.id) && !pool.has(r.id)) pool.set(r.id, r);
  const ranked = [...pool.values()]
    .map((r) => ({ r, v: similarity(data, r, recIdx.has(r.id) ? recIdx.get(r.id) : -1, simIdx.has(r.id) ? simIdx.get(r.id) : -1) }))
    .sort((a, b) => b.v - a.v);
  for (const { r } of ranked) {
    if (out.length >= MAX_CANDS) break;
    seen.add(r.id);
    out.push(make(r));
  }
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
      return { id: k, type, title: t.title || r.title, year: t.year || r.year || null, poster: t.poster || r.poster || null, ...(t.saga ? { saga: 1 } : {}) };
    });
  }
  // 22-11, el usuario: «un título SIEMPRE tiene que tener sugerencias». Si TMDB no dio suficientes que estén en el
  // catálogo, se completa con lo más popular de sus mismos géneros (el buscador por tema, search_fts: 1–2 consultas)
  if (list.length < MIN_OUT) list = list.concat(await byGenre(c, type, id, data, list)).slice(0, MAX_OUT);
  // 22-11 (el usuario: «¿por qué Moana no sugiere Moana 2? ¿y Moana live action?»: estaban en el catálogo, pero las
  // sugerencias de Moana se armaron antes de que esas dos se pudieran ver y quedaron así). Se guardan TAMBIÉN todas las
  // candidatas de TMDB (`cands`, en su orden: saga primero), aunque hoy no se puedan ver: al rearmar la ficha (cada 6 h)
  // las que ya se pueden ver entran solas (`refreshRelated`, la misma 1 lectura de antes)
  const all = [...byId.entries()].map(([k, t]) => ({ id: k, type, title: t.title, year: t.year || null, poster: t.poster || null, ...(t.saga ? { saga: 1 } : {}) }));
  await c.cache.set(`related3:${type}:${id}`, { list, cands: all, v: REL_V }, REFRESH, FOREVER);
  return list;
}

// Lo ya guardado (1 lectura); null si nunca se armó o venció (entonces se arma de fondo)
export async function savedRelated(c, type, id) {
  const e = await c.cache.get(`related3:${type}:${id}`).catch(() => null);
  if (!e) return null;
  const v = e.value || [];
  // Guardadas antes del 22-11: solo la lista (sin candidatas) → se rearman de fondo
  if (Array.isArray(v)) return { list: v, cands: null, stale: true };
  // Armadas con el orden de antes (sin `v`): se rearman de fondo la próxima vez que se arme la ficha (una vez)
  return { list: v.list || [], cands: v.cands || null, stale: Date.now() > e.fresh || v.v !== REL_V };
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
  const home = (await c.cache.get('home6:20').catch(() => null))?.value || [];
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

// Al rearmar la ficha (cada 6 h): las candidatas de TMDB que hoy se pueden ver, en su orden (saga primero), y después lo
// que completó por género; nunca las que no se pueden ver (REGLA 2). 1 lectura por clave (≤ 38 filas)
export async function refreshRelated(c, type, rel) {
  if (!rel?.cands) return playableOnly(c, type, rel?.list || []);
  const inCands = new Set(rel.cands.map((x) => x.id));
  const all = [...rel.cands, ...rel.list.filter((x) => !inCands.has(x.id))];
  if (!all.length) return [];
  const { results } = await c.db
    .prepare(`SELECT id, title, year, poster FROM titles WHERE type = ? AND id IN (${all.map(() => '?').join(',')}) AND ok = 1`)
    .bind(type, ...all.map((x) => x.id))
    .all()
    .catch(() => ({ results: null }));
  if (!results) return rel.list;
  const ok = new Map(results.map((r) => [r.id, r]));
  return all.filter((x) => ok.has(x.id)).slice(0, MAX_OUT).map((x) => {
    const r = ok.get(x.id);
    return { id: x.id, type, title: x.title || r.title, year: x.year || r.year || null, poster: x.poster || r.poster || null, ...(x.saga ? { saga: 1 } : {}) };
  });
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

// 30-12: las sugerencias salen del índice de gustos (gustos.js): los 24 más parecidos de cada título por lo que les gusta a
// las mismas personas, de qué trata, lo que recomienda TMDB y su saga, ya solo con lo que se puede ver. Antes dos tercios
// del catálogo no tenía sugerencias de TMDB guardadas y se rellenaban con lo popular de su género (o la ficha esperaba a
// armarlas). Varias a la vez con UNA consulta por clave primaria (≤ 24 filas por título); 20 min en memoria. Devuelve
// Map «tipo:id» → lista (la saga primero, por año). Sin el índice (o un título que aún no está), lo de siempre
const ixMemo = new Map();
export async function indexRelated(c, keys, waitMs = 500) {
  const out = new Map(), need = [];
  for (const k of keys) { const m = ixMemo.get(k); if (m && Date.now() - m.at < 20 * 60000) out.set(k, m.v); else need.push(k); }
  if (!need.length) return out;
  const ix = await recIndex(c, waitMs);
  if (!ix) return out;
  const lists = need.map((k) => [k, ix.pos.get(numOfKey(k))]).filter(([, i]) => i != null).map(([k, i]) => {
    const l = similarTo(ix, i).map(([j]) => j);
    const g = ix.saga?.[i];
    const saga = g ? l.filter((j) => ix.saga[j] === g).sort((a, b) => (ix.yr[a] || 255) - (ix.yr[b] || 255)) : [];
    return [k, [...saga, ...l.filter((j) => !saga.includes(j))], saga.length];
  });
  const data = await hydrate(c, ix, lists.flatMap(([, l]) => l), { onlyTrusted, unreleased });
  if (ixMemo.size > 600) ixMemo.clear();
  for (const [k, l, n] of lists) {
    const v = l.map((j, p) => { const d = data.get(j) && toItems([data.get(j)])[0]; return d && (p < n ? { ...d, saga: 1 } : d); }).filter(Boolean).slice(0, MAX_OUT);
    if (v.length >= 8) { ixMemo.set(k, { at: Date.now(), v }); out.set(k, v); }
  }
  return out;
}
