// El «gusto» de cada título en números, y cuánto le gustaría cada título del catálogo a un perfil (30-12, pedido del
// usuario: «que sea como Netflix o hasta mejor»). Explicado en PERFILES.md («El algoritmo, 5.ª versión»).
//
// rec/core.bin (scripts/rec-index.mjs, Pages) trae por cada título su vector de gusto (96 números sacados de 32 millones
// de notas de 200.000 personas: dos títulos con vectores parecidos les gustan a las mismas personas), sus 24 títulos más
// parecidos, géneros, países, año, nota y votos, y qué títulos calzan con cada fila por tema. Con eso, en memoria y sin
// leer D1, se le pone puntaje a TODO el catálogo para un perfil (antes solo a los ~300 que salían de unas consultas).
// Consumo: 1 subpetición a Pages cada 12 h por instancia (~5 MB, queda en memoria); 0 D1; ~5–8 ms por perfil, solo al
// rearmar su inicio (vio algo o cambió el día).
import { recFile, unbundle } from './semantico.js';

export const GENRE_BITS = {
  accion: 0, aventura: 1, animadas: 2, comedia: 3, crimen: 4, documentales: 5, drama: 6, infantiles: 7, fantasia: 8, historia: 9,
  terror: 10, musicales: 11, misterio: 12, romance: 13, scifi: 14, suspenso: 15, belicas: 16, western: 17, reality: 18, telenovela: 19, anime: 20,
};
export const COUNTRY_BITS = { mexico: 0, corea: 1, japon: 2, turquia: 3, espana: 4, colombia: 5, argentina: 6, chile: 7, india: 8 };
const GENRES = Object.keys(GENRE_BITS), COUNTRIES = Object.keys(COUNTRY_BITS);
export const bitsOf = (mask, names) => { const o = []; for (let i = 0; mask; i++, mask >>>= 1) if (mask & 1) o.push(names[i]); return o; };
export const genresOf = (ix, i) => bitsOf(ix.g[i], GENRES);
export const countriesOf = (ix, i) => bitsOf(ix.co[i], COUNTRIES);
const VISIBLE = 1, KIDS = 2, ADULT = 4, TEEN = 16;

export const numOfKey = (k) => { const m = /^(movie|series):tt(\d{1,9})$/.exec(k); return m ? Number(m[2]) * 2 + (m[1] === 'series' ? 1 : 0) : 0; };
export const keyAt = (ix, i) => `${ix.ids[i] & 1 ? 'series' : 'movie'}:tt${String(ix.ids[i] >>> 1).padStart(7, '0')}`;

// El índice en memoria. ms: cuánto se espera como mucho (la búsqueda y las fichas no se detienen por él)
export async function recIndex(c, ms = 0) {
  const p = recFile(c, 'core.bin', (buf) => {
    const h = unbundle(buf);
    h.pos = new Map();
    for (let i = 0; i < h.n; i++) h.pos.set(h.ids[i], i);
    h.themeAt = new Map(h.themes.map((id, k) => [id, k]));
    return h;
  });
  if (!(p instanceof Promise)) return p;
  if (!ms) return p;
  c.ctx?.waitUntil?.(p.catch(() => {}));
  return Promise.race([p, new Promise((r) => setTimeout(() => r(null), ms))]);
}
// Los títulos de una fila por tema (posiciones, los más populares primero)
export const themeList = (ix, id) => { const k = ix.themeAt.get(id); return k == null ? null : ix.flat.subarray(ix.off[k], ix.off[k + 1]); };
// Los más parecidos a un título: [[posición, 0 a 1], …]
export function similarTo(ix, i) {
  const o = [];
  for (let k = i * ix.k; k < i * ix.k + ix.k; k++) if (ix.sims[k] < ix.n) o.push([ix.sims[k], ix.simw[k] / 255]);
  return o;
}
export function likeness(ix, a, b) {
  const T = ix.t, d = ix.d;
  let s = 0, x = 0, y = 0;
  for (let k = 0, p = a * d, q = b * d; k < d; k++, p++, q++) { s += T[p] * T[q]; x += T[p] * T[p]; y += T[q] * T[q]; }
  return s / (Math.sqrt(x * y) || 1);
}

// Para quién es: −1 niños, 1 adultos, 0 para todos o no se sabe. Manda la edad de la ficha; si no hay, los géneros
const ADULT_G = (1 << GENRE_BITS.terror) | (1 << GENRE_BITS.suspenso) | (1 << GENRE_BITS.crimen) | (1 << GENRE_BITS.belicas);
export function audience(ix, i) {
  const f = ix.flags[i], g = ix.g[i];
  if (f & ADULT) return 1;
  if (f & KIDS) return -1;
  if (f & TEEN) return 0; // Los Simpson, Harry Potter: ni de niños chicos ni de adultos
  if (g & (1 << GENRE_BITS.infantiles)) return -1;
  if (g & ADULT_G) return 1;
  // Una película animada casi siempre es para niños; una serie animada sin género infantil, muchas veces no
  return g & (1 << GENRE_BITS.animadas) && !(g & (1 << GENRE_BITS.anime)) && !(ix.ids[i] & 1) ? -1 : 0;
}

// Lo que el historial no sabe de un título (dos tercios no tenía ficha guardada al verlo) lo pone el índice: géneros,
// países y si es de niños. Solo en memoria, no se guarda
export function withFeatures(ix, s) {
  for (const [k, h] of Object.entries(s.hist || {})) {
    const i = ix.pos.get(numOfKey(k));
    if (i == null) continue;
    if (!h.g?.length) h.g = genresOf(ix, i);
    if (!h.co) h.co = countriesOf(ix, i);
    h.kid = audience(ix, i) < 0;
  }
  return s;
}

// El n-ésimo valor más alto (para poner dos puntajes distintos en la misma escala)
function nth(list, n) { const a = Float32Array.from(list).sort(); return a[Math.max(0, a.length - n)] || 0; }

// PUNTAJE DE TODO EL CATÁLOGO para un perfil. taste: lo de recomienda.js (tasteOf: temas, países, película o serie);
// seen: posiciones que no se recomiendan (vistas o descartadas). Devuelve { p: puntaje por posición (~0 a 1,3), has }
//   1) personas con sus mismos gustos (vector de gusto de lo que vio, lo reciente pesa más, lo que dejó resta)
//   2) votos de los parecidos: cada título que le gustó vota por sus 24 más parecidos; lo que varios votan sube
//   3) sus géneros y países, película o serie, y lo de adultos fuera de un perfil infantil
//   4) calidad (nota de IMDb «justa» según cuántos votos), que sea conocido, y un empujón a los estrenos
// Los pesos salieron de probar con personas de verdad que el modelo no vio (scripts/rec-modelo/evaluar.mjs)
export const WEIGHTS = { cf: 1.1, sv: 0.2, genre: 0.13, country: 0.16, qual: [0.3, 0.24], votes: [0.58, 0.42], cap: 60, vcap: 14, neg: 0.45, guess: 1, per: 0, vs: 0 };
export function scoreAll(ix, taste, seen, { now = Date.now(), year = new Date(now).getFullYear(), w: K0 = WEIGHTS } = {}) {
  const { n, d, t: T, ids, g, co, yr, qual, votes, flags, k: K, sims, simw } = ix;
  const U = new Float32Array(d);
  const sv = new Float32Array(n);
  let has = 0, used = 0;
  for (const x of [...taste.scored].sort((a, b) => Math.abs(b.w) - Math.abs(a.w))) {
    const i = ix.pos.get(numOfKey(x.k));
    if (i == null || used >= 80) continue;
    used++;
    // Recencia suave: lo de las últimas semanas manda, pero lo que le encantó hace meses sigue contando
    const w = x.w >= 0 ? 0.55 * x.w + 0.45 * Math.max(0, x.recent) : K0.neg * x.w;
    let s = 0;
    for (let k = 0, p = i * d; k < d; k++, p++) s += T[p] * T[p];
    s = Math.sqrt(s) || 1;
    for (let k = 0, p = i * d; k < d; k++, p++) U[k] += (w * T[p]) / s;
    for (let k = i * K; k < i * K + K; k++) if (sims[k] < n) sv[sims[k]] += (w * simw[k]) / 255;
    if (w > 0) has += w;
  }
  const cf = new Float32Array(n);
  if (has > 0) {
    for (let i = 0, p = 0; i < n; i++, p += d) {
      if (!(flags[i] & VISIBLE)) continue;
      let s = 0;
      for (let k = 0; k < d; k += 4) s += U[k] * T[p + k] + U[k + 1] * T[p + k + 1] + U[k + 2] * T[p + k + 2] + U[k + 3] * T[p + k + 3];
      cf[i] = s;
    }
  }
  // per: cada tipo contra los suyos (las series casi no tienen notas de personas y su puntaje de gusto es más bajo)
  const top = (t) => { const o = new Float32Array(n); for (let i = 0; i < n; i++) if ((ids[i] & 1) === t) o[i] = cf[i]; return Math.max(1e-6, nth(o, K0.cap)); };
  const all = Math.max(1e-6, nth(cf, K0.cap)), cms = K0.per ? [top(0), top(1)].map((x) => K0.per * x + (1 - K0.per) * all) : [all, all];
  const vm = Math.max(1e-6, nth(sv, K0.vcap));
  const ga = GENRES.map((k) => taste.aff(k)), ca = COUNTRIES.map((k) => taste.aff(k));
  const gm = new Map();
  const genreScore = (m) => {
    let v = gm.get(m);
    if (v === undefined) { let s = 0, c = 0; for (let b = 0, x = m; x; b++, x >>>= 1) if (x & 1) { s += ga[b]; c++; } gm.set(m, (v = c ? s / Math.sqrt(c) : 0)); }
    return v;
  };
  const tf = [0.72 + 0.56 * taste.movieShare, 0.72 + 0.56 * (1 - taste.movieShare)];
  const strong = Math.min(1, has / 2.5); // con poco visto, pesa más lo bueno y conocido
  const kq = K0.qual[0] + (K0.qual[1] - K0.qual[0]) * strong, kv = K0.votes[0] + (K0.votes[1] - K0.votes[0]) * strong;
  const P = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    if (!(flags[i] & VISIBLE) || seen.has(i)) { P[i] = -1; continue; }
    let v = K0.cf * (flags[i] & 8 ? 1 : K0.guess) * Math.max(-0.4, Math.min(1.25, cf[i] / cms[ids[i] & 1])) + K0.sv * Math.max(-0.5, Math.min(1.2, sv[i] / vm));
    let c = 0;
    for (let b = 0, x = co[i]; x; b++, x >>>= 1) if (x & 1) c = Math.max(c, ca[b]);
    v = strong * v + K0.genre * genreScore(g[i]) + K0.country * c;
    if (v > 0) v *= tf[ids[i] & 1];
    v += kq * (qual[i] / 255 - 0.45) + (kv + (ids[i] & 1 ? K0.vs : 0)) * (votes[i] / 255);
    const age = year - 1880 - yr[i];
    if (yr[i] && age <= 1) v += 0.07;
    if (taste.kids) { const a = audience(ix, i); if (a > 0) v -= taste.kidsOnly ? 9 : 0.7; else if (a < 0) v += 0.14; else v -= taste.kidsOnly ? 0.4 : 0.1; }
    P[i] = v;
  }
  return { p: P, has, used, U };
}

// Todo el catálogo visible de mayor a menor puntaje (posiciones) y el lugar de cada título. Con listas de números de
// tamaño fijo: ordenar 22.000 títulos toma ~2 ms (con funciones de comparar eran ~15 por cada orden)
export function ranking(P) {
  let n = 0;
  const key = new Float64Array(P.length);
  // puntaje (en millonésimas, al revés) y posición en un solo número
  for (let i = 0; i < P.length; i++) if (P[i] > -1) key[n++] = Math.round((8 - P[i]) * 1e6) * 65536 + i;
  const k = key.subarray(0, n).sort();
  const order = new Uint16Array(n), rank = new Uint16Array(P.length).fill(65535);
  for (let j = 0; j < n; j++) { const i = k[j] % 65536; order[j] = i; rank[i] = j; }
  return { order, rank };
}
// Los `limit` mejores de una lista de posiciones, según el lugar de cada una
export function bestOf(R, list, limit) {
  const a = new Uint16Array(list.length);
  let n = 0;
  for (let j = 0; j < list.length; j++) { const q = R.rank[list[j]]; if (q < 65535) a[n++] = q; }
  const o = a.subarray(0, n).sort().subarray(0, limit), out = new Array(o.length);
  for (let j = 0; j < o.length; j++) out[j] = R.order[o[j]];
  return out;
}
export const best = (P, list, limit) => { const R = ranking(P); return list ? bestOf(R, list, limit) : Array.from(R.order.subarray(0, limit)); };

// Los datos para mostrar (nombre, póster) de estas posiciones, solo de lo que se puede ver AHORA (REGLA 2): 1 consulta
// por clave primaria. Devuelve Map posición → { id, type, title, year, poster }
export async function hydrate(c, ix, list, { disabled, onlyTrusted, unreleased } = {}) {
  const uniq = [...new Set(list)];
  if (!uniq.length) return new Map();
  const hidden = c.cfg.hiddenTitles || [];
  const noTrust = disabled?.size && c.cfg.quickCheckAddons.every((id) => disabled.has(id));
  const { results = [] } = await c.db.prepare(`SELECT j.key AS n, t.type AS type, t.id AS id, t.title AS title, t.year AS year, t.poster AS poster, t.checked AS checked
    FROM json_each(?) j CROSS JOIN titles t ON t.type = json_extract(j.value, '$[0]') AND t.id = json_extract(j.value, '$[1]') WHERE t.ok = 1`)
    .bind(JSON.stringify(uniq.map((i) => keyAt(ix, i).split(':')))).all();
  const out = new Map();
  for (const r of results) {
    if (!r.poster || hidden.includes(r.id) || (noTrust && onlyTrusted?.(r.checked)) || unreleased?.(r)) continue;
    out.set(uniq[r.n], { id: r.id, type: r.type, title: r.title, year: r.year || null, poster: r.poster });
  }
  return out;
}

// Prueba del algoritmo con los perfiles de verdad SIN mostrar nada de nadie (30-12): se le esconde a un perfil uno de los
// títulos que le gustaron y se mira en qué lugar lo pone el puntaje con lo demás que vio. Devuelve solo números (lugar
// con el algoritmo y lugar por popularidad, de cuántos). GET /v1/rec/eval?p=<n.º de perfil>&k=<n.º de título>
export async function evalProfile(c, n, k, tasteOf, weights = null) {
  const ix = await recIndex(c);
  if (!ix) return { error: 'sin índice' };
  const row = await c.db.prepare('SELECT data FROM fam_pstate ORDER BY profile_id LIMIT 1 OFFSET ?').bind(n).first();
  if (!row) return { fin: true };
  const s = JSON.parse(row.data);
  s.hist ||= {}; s.cw ||= []; s.list ||= []; s.q ||= [];
  const t = tasteOf(withFeatures(ix, s));
  const liked = t.scored.filter((x) => x.a > 0.5 && ix.pos.has(numOfKey(x.k))).sort((a, b) => b.recent - a.recent);
  const x = liked[k];
  if (!x) return { titulos: Object.keys(s.hist).length, gustan: liked.length };
  const hist = { ...s.hist };
  delete hist[x.k];
  const t2 = tasteOf({ ...s, hist, cw: s.cw.filter((y) => y.k !== x.k) });
  const i = ix.pos.get(numOfKey(x.k));
  const seen = new Set(Object.keys(hist).map((q) => ix.pos.get(numOfKey(q))).filter((q) => q != null));
  const was = ix.flags[i];
  ix.flags[i] |= VISIBLE; // aunque hoy no se pueda ver, se mide igual
  const { p } = scoreAll(ix, t2, seen, weights ? { w: { ...WEIGHTS, ...weights } } : {});
  ix.flags[i] = was;
  let place = 1, pop = 1, of = 0, tp = 1, tpop = 1; // tp, tpop: entre los de su tipo (así se ven en las filas)
  for (let j = 0; j < ix.n; j++) if (p[j] > -1) { const own = (ix.ids[j] & 1) === (ix.ids[i] & 1); of++; if (p[j] > p[i]) { place++; if (own) tp++; } if (ix.votes[j] > ix.votes[i]) { pop++; if (own) tpop++; } }
  return { titulos: Object.keys(s.hist).length, gustan: liked.length, lugar: place, porPopular: pop, tipo: tp, tipoPopular: tpop, de: of, serie: x.k.startsWith('series:') };
}
