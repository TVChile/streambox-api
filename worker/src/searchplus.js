// La búsqueda como la de Netflix (14-12, pedido del usuario: «mejora a full el algoritmo… de búsqueda… que sea igual al
// de Netflix»). Sobre lo que ya hace /v1/search (índice, búsqueda en vivo, corrección, sagas en orden):
//  1) TÍTULOS RELACIONADOS: si lo buscado es un título y el primer resultado calza de verdad («shrek», «breaking bad»),
//     después de los que calzan van sus sugerencias (las de la ficha: saga, lo que ve la gente que vio ese título;
//     related.js, ya guardadas para cada título), como el «Explora títulos relacionados con…» de Netflix. Van marcadas
//     `rel: 1` (la app 1.9.449+ las deja después de lo que encontraron las fuentes).
//  2) BÚSQUEDA DE UN TEMA ORDENADA POR GUSTOS: «terror», «comedia», «tom cruise»… con el perfil (o el equipo) que busca
//     (`p` + X-Dev, como el inicio): primero lo que más calza con lo que le gusta (géneros, país, personas), sin quitar
//     nada. Lo buscado por un título no se reordena (manda el parecido del nombre).
// Consumo: 1) 1 lectura de kv (con memoria) solo si el primer resultado calza de verdad; 2) solo en búsquedas de un tema
// con perfil: 1–2 lecturas (equipo y estado del perfil). 0 subpeticiones.
import { matchScore } from './live.js';
import { playable } from './verify.js';
import { tasteOf, tagsScore } from './recomienda.js';
import { deviceOf, profileFor, readState } from './familias.js';
import { normalize } from './text.js';

const REL_MAX = 12;

export async function relatedTail(c, queries, results, disabled) {
  const q = (queries || []).filter(Boolean);
  const nq = normalize(q[0] || '');
  if (!results?.length || nq.length < 4) return results;
  const first = results[0];
  if (!/^tt\d+$/.test(first.id || '')) return results;
  const names = [first.title, ...(first._names ? String(first._names).split(' | ') : [])].filter(Boolean);
  const s = Math.max(0, ...names.map((n) => matchScore(q, n)));
  if (s < (nq.length >= 6 ? 80 : 90)) return results; // «sh» o «brea»: todavía no es un título
  const v = await c.cache.get(`related3:${first.type}:${first.id}`).catch(() => null);
  const list = (Array.isArray(v?.value) ? v.value : v?.value?.list) || [];
  if (!list.length) return results;
  const have = new Set(results.map((r) => `${r.type}:${r.id}`));
  const cand = list.filter((i) => i?.id && i.poster && !have.has(`${i.type}:${i.id}`)).slice(0, REL_MAX + 6);
  const ok = await playable(c, cand, disabled).catch(() => []);
  return [...results, ...ok.slice(0, REL_MAX).map((i) => ({ id: i.id, type: i.type, title: i.title, year: i.year || null, poster: i.poster, rel: 1 }))];
}

// Búsqueda de un tema con perfil: lo que más calza con sus gustos, primero (sin quitar nada)
// 15-12 (el usuario con foto: buscó «malcolm» y «Malcolm el de en medio» salía entre los últimos): «malcolm» también es
// un actor (Malcolm McDowell) y la búsqueda contaba como «de tema»: los gustos movían también los títulos que se llaman
// así. Ahora lo que calza por el nombre (`queries`, matchScore ≥ 60) se queda adelante en su orden y solo lo demás se
// ordena por gustos.
export async function tasteOrder(c, req, pid, ticket, results, queries = []) {
  if (!pid || !results?.length) return results;
  const qs = (queries || []).filter(Boolean);
  if (qs.length) {
    const byName = (r) => [r.title, ...(r._names ? String(r._names).split(' | ') : [])].filter(Boolean).some((n) => matchScore(qs, n) >= 60);
    const head = results.filter(byName);
    if (head.length) {
      const rest = await tasteOrder(c, req, pid, ticket, results.filter((r) => !byName(r)));
      return [...head, ...rest];
    }
  }
  const dev = await deviceOf(c, req).catch(() => null);
  const prof = dev ? await profileFor(c, dev, pid, ticket).catch(() => null) : null;
  if (!prof || prof.locked) return results;
  const { s } = await readState(c, prof.id).catch(() => ({ s: null }));
  if (!s) return results;
  const t = tasteOf(s);
  if (t.strength < 0.15) return results;
  const scored = results.map((r, i) => {
    const cs = r._tags || r._people ? tagsScore(t, r._tags, r._people) : null;
    return { r, v: i - (cs == null ? 0 : 5 * cs) };
  });
  return scored.sort((a, b) => a.v - b.v).map((x) => x.r);
}
