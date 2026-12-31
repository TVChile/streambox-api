// Buscar por DE QUÉ TRATA (30-12, pedido del usuario: «mejorar a full… tanto en feed como en búsqueda»): «la del barco
// que se hunde», «un robot solitario que limpia la tierra», «serie de un profesor que hace drogas». Se juntan tres cosas:
//  1) SIGNIFICADO: cada título tiene un vector (rec/sem.bin, scripts/rec-index.mjs: su sinopsis y las etiquetas que miles
//     de personas les pusieron a las películas) y cada palabra también (rec/w/NN.bin); lo escrito es la suma de sus palabras.
//  2) PALABRAS: qué títulos las traen en el nombre, las etiquetas o la sinopsis, por su raíz («hunde» = «hundirse»), y
//     cuánto pesa cada una (BM25, lo de los buscadores de siempre); va en el mismo archivo de la palabra.
//  3) CONOCIDOS: quien describe una película casi siempre describe una famosa.
// Medido con 50 descripciones (scripts/rec-modelo/queries.json): ver PERFILES.md.
// Lo escrito lo lee el modelo grande (bge-m3 en Workers AI, ~0,01 neuronas por búsqueda) si hay cupo y contesta en
// AI_WAIT; si no, la tabla de palabras, entrenada una vez para apuntar a lo mismo: la búsqueda nunca depende del cupo.
// Consumo: 1 subpetición a Pages por archivo cada 12 h por instancia (rec/sem.bin ~4 MB y, por búsqueda nueva, 1–6 de
// palabras de ~200 KB); 0 D1 salvo comprobar qué se puede ver (REGLA 2). ~2–4 ms de cálculo.
import { normalize, STOP } from './text.js';
import { embed } from './recdata.js';
import { finder, matcher } from './kernel.js';

export const SDIM = 128;
export const WORD_SHARDS = 64;
export function wordShard(w) {
  let h = 2166136261;
  for (let i = 0; i < w.length; i++) h = Math.imul(h ^ w.charCodeAt(i), 16777619);
  return (h >>> 0) % WORD_SHARDS;
}
// La raíz de una palabra, a la rápida («hunde», «hundio» → «hund»; «fantasmas» → «fantasm»). Vale también para el inglés
const ENDS = 'amientos imientos amiento imiento aciones adores adoras ancias acion ancia mente idades adora idad iendo ieron antes ando ador ados adas idos idas ante aron aban ado ada ido ida aba ian ia ar er ir es os as an en a e o s'.split(' ');
export function stem(w) {
  if (w.length < 5) return w.length === 4 && /[sao]$/.test(w) ? w.slice(0, 3) : w;
  for (const x of ENDS) if (w.length - x.length >= 4 && w.endsWith(x)) return w.slice(0, -x.length);
  return w;
}
// Palabras de aquí que las sinopsis no usan: se agregan las que sí (lo escrito no cambia para lo demás)
const LOCAL = Object.fromEntries(`chancho cerdo;chanchito cerdito cerdo;chanchos cerdos;polola novia;pololo novio;pololos novios;guagua bebe;guaguas bebes;auto coche carro;autos coches carros;micro autobus;bus autobus;paco policia;pacos policias
cabro chico joven;cabros chicos jovenes;pega trabajo;plata dinero;arranca escapa huye;arrancan escapan huyen;arrancarse escapar;llorar triste conmovedora tristeza;reir comedia divertida;pillar atrapar;pilla atrapa;bacan genial;curado borracho;matrimonio boda casamiento
pieza habitacion;celular telefono;computador computadora ordenador;colegio escuela;liceo secundaria escuela;mechon universitario;monos caricaturas animados;guason joker;chuky chucky;marciano extraterrestre;marcianos extraterrestres;ladrones ladron robo atraco;viejito anciano;viejo anciano;poseida posesion demoniaca exorcismo;poseido posesion demoniaca exorcismo;futbol soccer`
  .split(/[;\n]/).map((x) => { const [a, ...b] = x.trim().split(' '); return [a, b.join(' ')]; }));
export const widen = (q) => { const w = normalize(q).split(' '); return [q, ...new Set(w.map((x) => LOCAL[x]).filter(Boolean))].join(' '); };
const EMPTY = new Set([...STOP, ...'pelicula peliculas peli serie series esa ese donde hay no hace cuando es son era fue le les me mi hasta muy mas como movie'.split(' ')]);
export const stems = (text) => normalize(text).split(' ').filter((w) => w && !EMPTY.has(w)).map(stem);
// Lo escrito → vector: suma de sus palabras distintas (cuánto pesa cada una lo aprendió la tabla). null si no conoce ninguna
export function textVector(text, get) {
  const v = new Float32Array(SDIM);
  let n = 0;
  for (const w of new Set(normalize(text).split(' '))) {
    const x = w && get(w);
    if (!x) continue;
    n++;
    for (let d = 0; d < SDIM; d++) v[d] += x[d];
  }
  if (!n) return null;
  let s = 0;
  for (const x of v) s += x * x;
  s = Math.sqrt(s) || 1;
  for (let d = 0; d < SDIM; d++) v[d] /= s;
  v.words = n;
  return v;
}

const HOURS = 3600 * 1000;
const files = new Map(); // archivo → { at, p, v }
// Un archivo del índice (Pages), en memoria 12 h; si no se puede renovar, sigue el que había
export async function recFile(c, name, parse) {
  const f = files.get(name);
  if (f?.v && Date.now() - f.at < 12 * HOURS) return f.v;
  if (f?.p) return f.v || f.p;
  if (f && !f.v && Date.now() - f.at < 60000) return null; // recién falló
  const p = fetch(`${c.cfg.recUrl}/${name}`, { signal: AbortSignal.timeout(8000) })
    .then(async (r) => {
      if (!r.ok || (r.headers.get('content-type') || '').includes('html')) throw new Error(`HTTP ${r.status}`);
      const v = parse(await r.arrayBuffer());
      files.set(name, { at: Date.now(), v });
      return v;
    })
    .catch((e) => { console.error('[rec]', name, e.message); files.set(name, { at: f?.v ? Date.now() - 11 * HOURS : Date.now(), v: f?.v || null }); return f?.v || null; });
  files.set(name, { at: Date.now(), v: f?.v || null, p });
  return f?.v || p;
}
// [largo][encabezado JSON con las partes][listas de números]: se usan tal cual, sin convertir
export function unbundle(buf) {
  const n = new DataView(buf).getUint32(0, true);
  const head = JSON.parse(new TextDecoder().decode(new Uint8Array(buf, 4, n)));
  const types = { Uint32Array, Uint16Array, Uint8Array, Int8Array, Float32Array };
  for (const [k, type, at, len] of head.parts) head[k] = new types[type](buf, 4 + n + at, len);
  return head;
}
// Un archivo de palabras: { get(palabra) → su vector, titles(raíz) → [ids, pesos] de los títulos que la traen }
export function parseWords(buf) {
  const h = unbundle(buf);
  const words = new Map(h.words.split(' ').map((w, i) => [w, i])), roots = new Map(h.stems.split(' ').map((w, i) => [w, i]));
  return {
    get: (w) => { const i = words.get(w); return i == null ? null : h.v.subarray(i * SDIM, i * SDIM + SDIM); },
    tema: (k) => h.temas[k] || 0,
    titles: (r) => { const i = roots.get(r); return i == null ? null : [h.ids.subarray(h.off[i], h.off[i + 1]), h.w.subarray(h.off[i], h.off[i + 1])]; },
  };
}

const AI_WAIT = 450;
// Lo que lee el modelo grande (1.024 números) pasado a los 128 de los títulos (rec/proj.bin: el centro y los ejes)
async function modelVector(c, q) {
  if (!c.env?.AI) return null;
  const [pr, r] = await Promise.all([recFile(c, 'proj.bin', unbundle), embed(c, [q]).catch(() => null)]);
  const x = r?.[0];
  if (!pr || x?.length !== pr.mu.length) return null;
  const v = new Float32Array(SDIM);
  let s = 0;
  for (let i = 0; i < x.length; i++) { const a = x[i] - pr.mu[i]; for (let d = 0, k = i * SDIM; d < SDIM; d++) v[d] += a * pr.p[k + d]; }
  for (const y of v) s += y * y;
  s = Math.sqrt(s) || 1;
  for (let d = 0; d < SDIM; d++) v[d] = v[d] / s - pr.cm[d]; // menos el centro de lo que se escribe (modelo.py)
  return v;
}

const qMemo = new Map();
// Lo escrito → { v: su vector, roots: [[ids, pesos] | null por cada raíz] }
export async function queryOf(c, q0) {
  const q = widen(q0);
  const words = [...new Set(normalize(q).split(' ').filter(Boolean))].slice(0, 18);
  if (!words.length) return null;
  const key = words.join(' ');
  if (qMemo.has(key)) return qMemo.get(key);
  const shard = (w) => wordShard(stem(w)); // una palabra y su raíz van en el mismo archivo
  const need = [...new Set(words.map(shard))];
  const late = new Promise((r) => setTimeout(r, AI_WAIT, null));
  const [big, ...got] = await Promise.all([Promise.race([modelVector(c, q), late]), ...need.map((s) => recFile(c, `w/${String(s).padStart(2, '0')}.bin`, parseWords))]);
  if (got.some((x) => !x)) return null;
  const by = new Map(need.map((s, i) => [s, got[i]]));
  const names = [...new Set(stems(words.join(' ')))];
  const out = { names, ai: !!big, v: big || textVector(q, (w) => by.get(shard(w))?.get(w)), roots: names.map((r) => by.get(wordShard(r))?.titles(r) || null) };
  if (qMemo.size > 200) qMemo.delete(qMemo.keys().next().value);
  qMemo.set(key, out);
  return out;
}

// Cuánto calza cada título con las palabras, de 0 a 1 (1 = las trae todas). Una palabra que nadie trae resta lo suyo
const TF = 2.2;
function wordMatch(sem, roots) {
  const out = new Float32Array(sem.n);
  let all = 0;
  for (const r of roots) {
    const df = r ? r[0].length : 0;
    const idf = r ? Math.log(1 + (sem.n - df + 0.5) / (df + 0.5)) : 6;
    all += idf;
    for (let k = 0; k < df; k++) { const i = sem.pos.get(r[0][k]); if (i != null) out[i] += (idf * TF * r[1][k]) / 255; }
  }
  if (all) for (let i = 0; i < out.length; i++) out[i] /= all;
  return out;
}

// ¿Lo escrito es un tema («zombies», «viajes en el tiempo», «películas de navidad»)? Cuántos títulos llevan esa etiqueta
export async function topicSize(c, q) {
  const own = [...new Set(stems(q))];
  if (!own.length || own.length > 4) return 0;
  const tries = [own.join(' '), ...(own.length === 1 ? stems(widen(normalize(q).split(' ').pop())).slice(1) : [])];
  let n = 0;
  for (const k of tries) { const w = await recFile(c, `w/${String(wordShard(k.split(' ')[0])).padStart(2, '0')}.bin`, parseWords); n = Math.max(n, w?.tema(k) || 0); }
  return n;
}

const parseSem = (buf) => { const h = unbundle(buf); h.pos = finder(h); h.core = matcher(h, SDIM); return h; };
export const prepare = (c, q) => Promise.all([recFile(c, 'sem.bin', parseSem), queryOf(c, q)]);
// Cuánto calza con lo escrito cada título, por su número (sin contar lo conocido): para ordenar una lista ya hecha
export async function meaningOf(c, q) {
  const [sem, x] = await prepare(c, q);
  if (!sem || !x?.v) return null;
  const v = centered(sem, x), bm = wordMatch(sem, x.roots);
  const cos = sem.core.dot(v).slice();
  return (num) => { const i = sem.pos.get(num); return i == null ? 0 : cos[i] / 400 + 0.3 * bm[i]; };
}
// Lo leído con la tabla de palabras: menos su centro (lo del modelo ya viene así)
const centered = (sem, x) => (x.ai ? x.v : x.v.map((y, d) => y - sem.cw[d]));
// CÓMO LO DIRÍA LA GENTE (30-12): frases escritas a mano para lo más conocido («un barco enorme choca con un iceberg y se
// hunde» → Titanic; scripts/rec-datos/frases.txt → rec/frases.json). Así funciona aunque se acabe el cupo del modelo grande.
// Devuelve posición → 0 a 1: cuánto se parecen lo escrito y su mejor frase (raíces en común, las raras pesan más)
async function saidLike(c, sem, names) {
  const F = await recFile(c, 'frases.json', (buf) => { const h = JSON.parse(new TextDecoder().decode(buf)); return { idf: h.idf, list: h.list.map(([num, t]) => { const r = t.split(' '); return [num, r, r.reduce((x, w) => x + (h.idf[w] || 6) ** 2, 0)]; }) }; });
  const out = new Map();
  if (!F || !names?.length) return out;
  const Q = new Set(names), q2 = names.reduce((x, w) => x + (F.idf[w] || 6) ** 2, 0);
  for (const [num, r, r2] of F.list) {
    let same = 0;
    for (const w of r) if (Q.has(w)) same += (F.idf[w] || 6) ** 2;
    const v = same / Math.sqrt(q2 * r2);
    if (v < 0.4) continue;
    const i = sem.pos.get(num);
    if (i != null && v > (out.get(i) || 0)) out.set(i, v);
  }
  return out;
}
// Los títulos que mejor calzan con lo escrito: [{ num, s, m }] (num = número de IMDb × 2 + 1 si es serie; m = cuánto calza
// sin contar lo conocido que es). type: solo ese tipo; known: cuánto pesa lo conocido; cap: tope a cuánto suma calzar
export async function semanticTop(c, q, { type, limit = 40, known = 0.45, cap = 9 } = {}) {
  const [sem, x] = await prepare(c, q);
  if (!sem || !x?.v) return [];
  const v = centered(sem, x), kind = type ? (type === 'series' ? 1 : 0) : 2;
  // Las frases primero: entre top y match no se puede esperar nada (otra búsqueda usaría la misma memoria del núcleo)
  const said = await saidLike(c, sem, x.names);
  const top = sem.core.top(v, wordMatch(sem, x.roots), { kind, cap, known, limit });
  if (!said.size) return top;
  const by = new Map(top.map((t) => [t.num, t]));
  for (const [i, w] of said) {
    const num = sem.ids[i];
    if (!(sem.flags[i] & 1) || (kind < 2 && (num & 1) !== kind)) continue;
    const m0 = sem.core.match(i), m = m0 + 0.6 * w;
    by.set(num, { num, m, m0, s: Math.min(m, cap + 0.6 * w) + (known * sem.votes[i]) / 255 });
  }
  return [...by.values()].sort((a, b) => b.s - a.s).slice(0, limit);
}
export const keyOfNum = (n) => `${n & 1 ? 'series' : 'movie'}:tt${String(n >>> 1).padStart(7, '0')}`;
