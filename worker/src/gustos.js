// El «gusto» de cada título en números, y cuánto le gustaría cada título del catálogo a un perfil (30-12, pedido del
// usuario: «que sea como Netflix o hasta mejor»). Explicado en PERFILES.md («El algoritmo, 5.ª versión»).
//
// rec/core.bin (scripts/rec-index.mjs, Pages) trae por cada título su vector de gusto (96 números sacados de 32 millones
// de notas de 200.000 personas: dos títulos con vectores parecidos les gustan a las mismas personas), sus 24 títulos más
// parecidos, géneros, países, año, nota y votos, y qué títulos calzan con cada fila por tema. Con eso, en memoria y sin
// leer D1, se le pone puntaje a TODO el catálogo para un perfil (antes solo a los ~300 que salían de unas consultas).
// Consumo: 1 subpetición a Pages cada 12 h por instancia (~5 MB, queda en memoria); 0 D1; ~2–5 ms por perfil, solo al
// rearmar su inicio (vio algo o cambió el día).
import { finder, scorer } from './kernel.js';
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
const NICHE_G = [GENRE_BITS.telenovela, GENRE_BITS.anime, GENRE_BITS.reality];
const VISIBLE = 1, KIDS = 2, ADULT = 4, TEEN = 16;

export const numOfKey = (k) => { const m = /^(movie|series):tt(\d{1,9})$/.exec(k); return m ? Number(m[2]) * 2 + (m[1] === 'series' ? 1 : 0) : 0; };
export const keyAt = (ix, i) => `${ix.ids[i] & 1 ? 'series' : 'movie'}:tt${String(ix.ids[i] >>> 1).padStart(7, '0')}`;

// El índice en memoria. ms: cuánto se espera como mucho (la búsqueda y las fichas no se detienen por él)
export async function recIndex(c, ms = 0) {
  const p = recFile(c, 'core.bin', (buf) => {
    const h = unbundle(buf);
    h.pos = finder(h);
    h.core = scorer(h);
    famous(h);
    h.themeAt = new Map(h.themes.map((id, k) => [id, k]));
    return h;
  });
  if (!(p instanceof Promise)) return p;
  if (!ms) return p;
  c.ctx?.waitUntil?.(p.catch(() => {}));
  return Promise.race([p, new Promise((r) => setTimeout(() => r(null), ms))]);
}
// Qué tan conocido es cada título, de 0 a 255 (31-12): votos de IMDb (todo el mundo, todos los años), Chile (cuánto se busca en
// Wikipedia desde Chile y el Top 10 de Netflix Chile), el público de hoy (Trakt) y de qué se habla en Chile estas semanas. Con solo los votos, Pasión de Gavilanes o
// 31 Minutos quedaban detrás de cientos de series que aquí nadie conoce
export function famous(ix, F = WEIGHTS.fama) {
  const f = ix.core.fama.v, { cl, hoy, ahora, votes, ids, n } = ix;
  if (!cl) { f.set(votes); return; } // índice de antes
  for (let i = 0; i < n; i++) { const w = F[ids[i] & 1], x = w[0] * votes[i] + w[1] * cl[i] + w[2] * hoy[i] + w[3] * ahora[i]; f[i] = x > 255 ? 255 : x; }
}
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
    const who = audience(ix, i);
    h.kid = who < 0;
    h.adult = who > 0;
  }
  return s;
}

// PUNTAJE DE TODO EL CATÁLOGO para un perfil. taste: lo de recomienda.js (tasteOf: temas, países, película o serie);
// seen: posiciones que no se recomiendan (vistas o descartadas). Devuelve { p: puntaje por posición (~0 a 1,3), has }
//   1) personas con sus mismos gustos (vector de gusto de lo que vio, lo reciente pesa más, lo que dejó resta)
//   2) votos de los parecidos: cada título que le gustó vota por sus 24 más parecidos; lo que varios votan sube
//   3) sus géneros y países, película o serie, y lo de adultos fuera de un perfil infantil
//   4) calidad (nota de IMDb «justa» según cuántos votos), que sea conocido, y un empujón a los estrenos
// Los pesos salieron de probar con personas de verdad que el modelo no vio (scripts/rec-modelo/evaluar.mjs)
export const WEIGHTS = { cf: 1.1, sv: 0.1, genre: 0.13, country: 0.16, qual: [0.3, 0.24], votes: [0.58, 0.42], cap: [60, 25], vcap: 14, neg: 0.45, guess: 1, vs: 0, kid: [0.45, 0.14, 0.06], kc: 0.5, casa: 1.5, vec: 8, fama: [[0.75, 0.3, 0.1, 0.15], [0.4, 0.35, 0.3, 0.2]], svs: 0, nicho: 1.6 };
export function scoreAll(ix, taste, seen, { now = Date.now(), year = new Date(now).getFullYear(), w: K0 = WEIGHTS, probe = -1, crowd = null } = {}) {
  const { n, d, t: T, ids, qual, votes, flags, k: K, sims, simw } = ix;
  const N = ix.core, U = new Float32Array(d), sv = N.sv.v.fill(0);
  let has = 0, used = 0, all = 0;
  const ng = new Float32Array(GENRES.length), nc = new Float32Array(COUNTRIES.length);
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
    if (w > 0) { has += w; all += w; for (const b of NICHE_G) if (ix.g[i] >>> b & 1) ng[b] += w; for (let b = 0; b < nc.length; b++) if (ix.co[i] >>> b & 1) nc[b] += w; }
  }
  for (let i = 0; i < n; i++) if (ids[i] & 1) sv[i] *= K0.svs; // en las series no ayuda (medido): 0
  const cf = N.dot(U); // cuánto calza cada título con la persona (0 si no ha visto nada: U es 0)
  // Las películas contra las películas y las series contra las series (sus números no se comparan entre sí)
  const cms = K0.cap.map((k, t) => Math.max(1e-6, N.nth(N.cf, k, t)));
  const vm = Math.max(1e-6, N.nth(N.sv, K0.vcap));
  // Un gusto marcado (teleseries, anime, series turcas o coreanas): lo que es casi todo lo que ve pesa de verdad. La gente de
  // las notas casi no ve teleseries: sin esto, a quien ve Betty la fea le salía Juego de Tronos
  const mark = (x) => K0.nicho * Math.max(0, x / (all + 1) - 0.2);
  const ga = GENRES.map((k, b) => taste.aff(k) + mark(ng[b]) / K0.genre), ca = COUNTRIES.map((k, b) => taste.aff(k) + mark(nc[b]) / K0.country);
  const tf = [0.72 + 0.56 * taste.movieShare, 0.72 + 0.56 * (1 - taste.movieShare)];
  const strong = Math.min(1, has / 2.5); // con poco visto, pesa más lo bueno y conocido
  const kq = K0.qual[0] + (K0.qual[1] - K0.qual[0]) * strong, kv = K0.votes[0] + (K0.votes[1] - K0.votes[0]) * strong;
  const kid = taste.kidness || 0;
  // La fórmula, título por título, está en scripts/rec-modelo/nucleo.c (score): cf y sv recortados, géneros y países, tipo,
  // calidad, conocido, +0,07 a los estrenos y, en un perfil infantil, lo de adultos abajo (la misma regla de `audience`)
  const P = N.score(ga, ca, [K0.cf, K0.guess, cms[0], cms[1], K0.sv, vm, strong, K0.genre, K0.country, tf[0], tf[1], kq, kv, K0.vs, year - 1880,
    kid ? 1 : 0, taste.kidsOnly ? 1 : 0, 1 << GENRE_BITS.infantiles, ADULT_G, 1 << GENRE_BITS.animadas, 1 << GENRE_BITS.anime,
    kid * K0.kid[0], kid * K0.kid[1], kid * K0.kid[2]]);
  // 5) lo que les gustó a otros hogares de la app (en un perfil de niños, no lo de adultos)
  if (crowd) for (const [i, v] of crowd) if (P[i] > -1) P[i] += K0.casa * v * (kid && audience(ix, i) > 0 ? (taste.kidsOnly ? 0 : 1 - K0.kc * kid) : 1);
  for (const i of seen) P[i] = -1;
  const parts = probe < 0 ? null : { cf: cf[probe] / cms[ids[probe] & 1], sv: sv[probe] / vm, q: kq * (qual[probe] / 255 - 0.45), v: kv * (N.fama.v[probe] / 255), chile: ix.cl?.[probe], hoy: ix.hoy?.[probe], tipo: tf[ids[probe] & 1], ninos: kid, publico: kid ? audience(ix, probe) : null, solo: !!taste.kidsOnly, gusto: flags[probe] & 8, fuerza: strong, total: P[probe] };
  return { p: P, has, used, U, parts };
}
// LO QUE LES GUSTÓ A LOS DEMÁS HOGARES DE LA APP (30-12): es la señal más cercana que hay (las notas de MovieLens y Amazon
// son de otro país y otros años). Un hogar = una familia (todos sus perfiles y sus equipos) o un equipo sin familia. Cuenta
// una película vista en un 60 %, una serie con 2 capítulos o más, o algo en Mi lista. Una vez al día para todos (kv), la
// cuenta la hace SQLite sobre los estados de los perfiles (una fila por perfil)
export async function homesTaste(c) {
  return c.cache.swr('casas:1', 24 * 3600 * 1000, async () => {
    const { results = [] } = await c.db.prepare(`SELECT COALESCE(f.family_id, d.family_id, p.profile_id) AS hh, p.profile_id AS pid, j.key AS k
      FROM fam_pstate p LEFT JOIN fam_profiles f ON f.id = p.profile_id LEFT JOIN fam_devices d ON p.profile_id = 'dev:' || d.id
      JOIN json_each(p.data, '$.hist') j
      WHERE json_extract(j.value, '$.neg') IS NULL AND (COALESCE(json_extract(j.value, '$.mc'), 0) >= 0.6 OR json_extract(j.value, '$.li') IS NOT NULL
        OR json_array_length(j.value, '$.es') >= 2 OR json_array_length(j.value, '$.ef') >= 1)`).all();
    const of = {}, homes = {};
    for (const r of results) { const n = numOfKey(r.k); of[r.pid] = r.hh; if (n) (homes[r.hh] ||= {})[n] = 1; }
    return { of, homes: Object.fromEntries(Object.entries(homes).map(([k, v]) => [k, Object.keys(v).map(Number)])) };
  }).catch((e) => { console.error('[rec] hogares', e.message); return null; });
}
// Para un perfil: posición → de 0 a 1, cuánto les gustó a los otros hogares; pesan más los que han visto lo mismo que él.
// Solo cuenta lo que vieron 2 hogares o más (uno solo no es tendencia y diría qué ve esa familia)
export function neighbours(ix, H, pid, taste, K0 = WEIGHTS) {
  if (!H || !K0.casa) return null;
  const mine = new Set(taste.scored.filter((x) => x.a > 0.5).map((x) => numOfKey(x.k)).filter(Boolean));
  const own = H.of[pid], got = new Map();
  let all = 0;
  for (const [hh, list] of Object.entries(H.homes)) {
    if (hh === own || hh === pid) continue;
    let both = 0;
    for (const n of list) if (mine.has(n)) both++;
    const w = 1 + (K0.vec * both) / Math.sqrt((mine.size + 2) * (list.length + 2));
    all += w;
    for (const n of list) { const i = ix.pos.get(n); if (i == null) continue; const e = got.get(i) || [0, 0]; e[0] += w; e[1]++; got.set(i, e); }
  }
  const out = new Map(), top = Math.log2(1 + all);
  for (const [i, [w, k]] of got) if (k >= 2) out.set(i, Math.log2(1 + w) / top);
  return out;
}
// El catálogo entero de mayor a menor puntaje
export const ranking = (ix, P) => ix.core.rank(P);
export const best = (ix, P, limit) => Array.from(ranking(ix, P).order.subarray(0, limit));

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
  const row = await c.db.prepare('SELECT profile_id, data FROM fam_pstate ORDER BY profile_id LIMIT 1 OFFSET ?').bind(n).first();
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
  ix.flags[i] |= VISIBLE; ix.core.flag(i, ix.flags[i]); // aunque hoy no se pueda ver, se mide igual
  const w = { ...WEIGHTS, ...weights }, H = await homesTaste(c), num = numOfKey(x.k), own = H?.of[row.profile_id];
  const crowd = neighbours(ix, H, row.profile_id, t2, w);
  if (weights?.fama) famous(ix, w.fama);
  const { p, parts } = scoreAll(ix, t2, seen, { w, probe: i, crowd });
  if (weights?.fama) famous(ix);
  if (parts && H) Object.assign(parts, { casa: crowd?.get(i) || 0, casas: Object.entries(H.homes).filter(([hh, l]) => hh !== own && l.includes(num)).length, hogares: Object.keys(H.homes).length });
  const best = Float32Array.from(p).sort().at(-100); // el puntaje del que queda en el lugar 100
  ix.flags[i] = was; ix.core.flag(i, was);
  let place = 1, pop = 1, of = 0, tp = 1, tpop = 1; // tp, tpop: entre los de su tipo (así se ven en las filas)
  for (let j = 0; j < ix.n; j++) if (p[j] > -1) { const own = (ix.ids[j] & 1) === (ix.ids[i] & 1); of++; if (p[j] > p[i]) { place++; if (own) tp++; } if (ix.votes[j] > ix.votes[i]) { pop++; if (own) tpop++; } }
  return { titulos: Object.keys(s.hist).length, gustan: liked.length, lugar: place, porPopular: pop, tipo: tp, tipoPopular: tpop, de: of, serie: x.k.startsWith('series:'), indice: ix.at, partes: Object.fromEntries(Object.entries(parts || {}).map(([k, v]) => [k, typeof v === 'number' ? Math.round(v * 1000) / 1000 : v])), puesto100: Math.round(best * 1000) / 1000 };
}
