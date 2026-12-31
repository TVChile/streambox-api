// El cálculo pesado de las recomendaciones y la búsqueda, en un núcleo compilado (nucleo.wasm, hecho desde
// scripts/rec-modelo/nucleo.c). 30-12: el plan gratis de Cloudflare corta la respuesta que gasta mucho procesador, y en
// JavaScript una instancia recién despertada tardaba 15 a 40 ms en ponerle puntaje a ~31.000 títulos; así, ~1 ms.
// Cloudflare no deja compilar en vivo: index.js importa el archivo ya compilado y lo entrega con setKernel. En Node
// (scripts y pruebas) se lee del disco.
let compiled = null;
export const setKernel = (m) => { compiled = m instanceof Uint8Array ? new WebAssembly.Module(m) : m; };
export function instance() {
  if (!compiled) compiled = new WebAssembly.Module(globalThis.process.getBuiltinModule('fs').readFileSync(new URL('./nucleo.wasm', import.meta.url)));
  return new WebAssembly.Instance(compiled, {}).exports;
}

// Un índice (core.bin o sem.bin) dentro del núcleo. rows: n filas de d números de 8 bits
export function engine(h, rows, d) {
  const x = instance(), n = h.n;
  const put = (a) => { const at = x.alloc(a.byteLength); new Uint8Array(x.memory.buffer).set(new Uint8Array(a.buffer, a.byteOffset, a.byteLength), at); return at; };
  const room = (Type, len) => { const at = x.alloc(len * Type.BYTES_PER_ELEMENT); return { at, get v() { return new Type(x.memory.buffer, at, len); } }; };
  const kinds = new Uint8Array(n);
  for (let i = 0; i < n; i++) kinds[i] = h.ids[i] & 1;
  const M = { rows: put(rows), kinds: put(kinds), flags: put(h.flags), votes: put(h.votes) };
  const q = room(Int8Array, d), out = room(Float32Array, n);
  // v (d números) × todas las filas. La lista se reusa en la llamada siguiente
  const dot = (v) => {
    let max = 1e-9;
    for (let i = 0; i < d; i++) max = Math.max(max, Math.abs(v[i]));
    const w = q.v;
    for (let i = 0; i < d; i++) w[i] = Math.round((v[i] * 127) / max);
    x.dots(q.at, M.rows, n, d, out.at, max / 127, 0);
    return out.v;
  };
  return { x, n, M, put, room, dot, out };
}

// Lo que usa gustos.js: puntaje de todo el catálogo y orden de mayor a menor
export function scorer(h) {
  const e = engine(h, h.t, h.d), { x, n, M, put, room } = e;
  const G = put(h.g), CO = put(h.co), YR = put(h.yr), Q = put(h.qual), fama = room(Uint8Array, n);
  fama.v.set(h.votes);
  const sv = room(Float32Array, n), P = room(Float32Array, n), ga = room(Float32Array, 32), ca = room(Float32Array, 16), K = room(Float32Array, 24);
  const lists = h.themes.length, LIM = 44, off = put(h.off), flat = put(h.flat), tops = room(Uint16Array, lists * LIM), many = room(Uint16Array, lists);
  const order = room(Uint16Array, n), place = room(Uint16Array, n), at = room(Uint32Array, 65538);
  return {
    dot: e.dot,
    fama, // qué tan conocido es cada título (gustos.js, famous): 0 a 255
    cf: e.out,
    sv,
    nth: (list, k, kind = 2) => x.nth(list.at, M.flags, M.kinds, n, k, kind),
    flag: (i, f) => { new Uint8Array(x.memory.buffer, M.flags, n)[i] = f; }, // solo para medir (evalProfile)
    score(g, c, params) {
      ga.v.fill(0); ga.v.set(g); ca.v.fill(0); ca.v.set(c); K.v.set(params);
      x.score(n, e.out.at, sv.at, G, CO, YR, Q, fama.at, M.flags, M.kinds, ga.at, ca.at, K.at, P.at);
      return P.v.slice();
    },
    // azar: suma de 0 a amp a cada uno, siempre el mismo con la misma semilla
    noise(list, seed, amp) { P.v.set(list); x.noise(P.at, n, seed, amp); return P.v.slice(); },
    rank(list) {
      P.v.set(list);
      const k = x.rank(P.at, n, order.at, place.at, at.at);
      return { order: order.v.slice(0, k), rank: place.v.slice() };
    },
    // Los 44 mejores de cada fila por tema, justo después de `rank`: (número de fila) → posiciones
    themeTops() {
      x.tops(lists, off, flat, place.at, order.at, LIM, tops.at, many.at);
      const all = tops.v.slice(), k = many.v.slice();
      return (t) => Array.from(all.subarray(t * LIM, t * LIM + k[t]));
    },
  };
}

// Lo que usa semantico.js: los que mejor calzan con lo escrito
export function matcher(h, d) {
  const e = engine(h, h.v, d), { x, n, M, room } = e;
  const bm = room(Float32Array, n), idx = room(Uint16Array, 128), S = room(Float32Array, 128), C = room(Float32Array, 128);
  return {
    dot: e.dot,
    match: (i) => e.out.v[i] / 400 + 0.3 * bm.v[i], // cuánto calza uno, justo después de `top`
    top(v, words, { kind = 2, cap = 9, known = 0.45, limit = 40 }) {
      e.dot(v); bm.v.set(words);
      const k = x.semtop(n, e.out.at, bm.at, M.votes, M.flags, M.kinds, kind, cap, known, Math.min(limit, 128), idx.at, S.at, C.at);
      const i = idx.v, s = S.v, m = C.v;
      return Array.from({ length: k }, (_, j) => ({ num: h.ids[i[j]], s: s[j], m: m[j] }));
    },
  };
}

// Dónde está cada título: sid (números ordenados) y spos (su lugar), listos en el archivo: no hay que armar nada al leerlo
export function finder(h) {
  if (!h.sid) { const m = new Map(); for (let i = 0; i < h.n; i++) m.set(h.ids[i], i); return m; } // índice de antes
  const { sid, spos } = h;
  const get = (x) => {
    let a = 0, b = sid.length - 1;
    while (a <= b) { const k = (a + b) >> 1; if (sid[k] === x) return spos[k]; if (sid[k] < x) a = k + 1; else b = k - 1; }
    return undefined;
  };
  return { get, has: (x) => get(x) !== undefined };
}
