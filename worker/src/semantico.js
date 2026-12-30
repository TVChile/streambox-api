// Buscar por DE QUÉ TRATA (30-12, pedido del usuario: «mejorar a full… tanto en feed como en búsqueda»): «la del barco
// que se hunde», «un robot solitario que limpia la tierra», «serie de un profesor que hace drogas». Cada título tiene un
// vector de significado (rec/sem.bin, scripts/rec-index.mjs) y cada palabra también (rec/w/NN.bin): lo escrito es la
// suma de sus palabras y se compara con todos los títulos. Sin inteligencia artificial en vivo (la cuota gratis del día
// se acaba seguido): las palabras se entrenaron una vez para apuntar a lo mismo que el modelo grande (PERFILES.md).
// Consumo: 1 subpetición a Pages por archivo cada 12 h por instancia (rec/sem.bin ~4 MB y, por búsqueda nueva, 1–6 de
// palabras de ~100 KB); 0 D1 salvo comprobar qué se puede ver (REGLA 2). ~2–4 ms de cálculo.
import { normalize } from './text.js';

export const SDIM = 128;
export const WORD_SHARDS = 64;
export function wordShard(w) {
  let h = 2166136261;
  for (let i = 0; i < w.length; i++) h = Math.imul(h ^ w.charCodeAt(i), 16777619);
  return (h >>> 0) % WORD_SHARDS;
}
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
export function parseWords(buf) {
  const h = new DataView(buf);
  const n = h.getUint32(0, true), l = h.getUint32(4, true);
  const list = new TextDecoder().decode(new Uint8Array(buf, 8, l)).split('\n');
  const v = new Int8Array(buf, 8 + l, n * SDIM);
  return new Map(list.map((w, i) => [w, v.subarray(i * SDIM, i * SDIM + SDIM)]));
}

const qMemo = new Map();
export async function queryVector(c, q) {
  const words = [...new Set(normalize(q).split(' ').filter(Boolean))].slice(0, 14);
  if (!words.length) return null;
  const key = words.join(' ');
  if (qMemo.has(key)) return qMemo.get(key);
  const need = [...new Set(words.map(wordShard))];
  const got = await Promise.all(need.map((s) => recFile(c, `w/${String(s).padStart(2, '0')}.bin`, parseWords)));
  if (got.some((x) => !x)) return null;
  const by = new Map(need.map((s, i) => [s, got[i]]));
  const v = textVector(q, (w) => by.get(wordShard(w))?.get(w));
  if (qMemo.size > 200) qMemo.delete(qMemo.keys().next().value);
  qMemo.set(key, v);
  return v;
}

// Los títulos que más se parecen a lo escrito: [{ num, s }] (num = número de IMDb × 2 + 1 si es serie), s de 0 a 1.
// type: solo ese tipo; keep(i): filtro extra (género, años…) sobre la posición en el índice
export async function semanticTop(c, q, { type, limit = 40, skip } = {}) {
  const [sem, v] = await Promise.all([recFile(c, 'sem.bin', unbundle), queryVector(c, q)]);
  if (!sem || !v) return [];
  const top = [];
  const { ids, flags, qual, v: V } = sem;
  // Los números guardados van en 8 bits: ÷ 400 los devuelve a largo 1
  for (let i = 0, p = 0; i < sem.n; i++, p += SDIM) {
    if (!(flags[i] & 1) || (type && (ids[i] & 1) !== (type === 'series' ? 1 : 0)) || skip?.has(ids[i])) continue;
    let s = 0;
    for (let d = 0; d < SDIM; d += 4) s += v[d] * V[p + d] + v[d + 1] * V[p + d + 1] + v[d + 2] * V[p + d + 2] + v[d + 3] * V[p + d + 3];
    s = s / 400 + 0.06 * (qual[i] / 255);
    if (top.length === limit && s <= top[0].s) continue;
    let k = 0; while (k < top.length && top[k].s < s) k++;
    top.splice(k, 0, { num: ids[i], s }); if (top.length > limit) top.shift();
  }
  return top.reverse();
}
export const keyOfNum = (n) => `${n & 1 ? 'series' : 'movie'}:tt${String(n >>> 1).padStart(7, '0')}`;
