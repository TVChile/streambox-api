// Índice de gustos y de significado de TODO el catálogo (30-12, pedido del usuario: «dedícate a full a mejorar el
// algoritmo de recomendaciones, que sea como Netflix o hasta mejor, tanto en feed como en búsqueda»). Lo leen gustos.js
// (inicio de cada perfil, «Porque viste…», sugerencias) y semantico.js (buscar por de qué trata). Explicado en PERFILES.md.
//
// Sale en Pages (0 Worker, 0 D1 al leerlo), todo en binario para que el Worker lo use sin convertir nada:
//   rec/core.bin  por título: id, año, géneros, países, nota, votos, duración, su VECTOR DE GUSTO (96 números) y sus 24
//                 títulos más parecidos; y qué títulos calzan con cada fila por tema (daily.js y mas.js)
//   rec/sem.bin   por título: su VECTOR DE SIGNIFICADO (128 números: de qué trata)
//   rec/w/NN.bin  por palabra: su significado y qué títulos la traen, repartido en 64 archivos (la búsqueda baja solo los de
//                 lo escrito)
//   rec/proj.bin  para pasar lo escrito, leído por el modelo grande, a los 128 números de los títulos
//   rec/info.json cuántos hay y cuándo se armó
//
// De dónde sale (scripts/rec-datos, hechos una vez desde una sesión con scripts/rec-modelo):
//   - gusto: 32 millones de notas de 200.000 personas (MovieLens 32M) → qué películas les gustan a las mismas personas.
//     Lo que no está ahí (series, estrenos, lo latino) se ubica por de qué trata + lo que TMDB recomienda junto a eso.
//   - significado: bge-m3 (multilingüe) sobre título, géneros, etiquetas, sinopsis y personas de cada título.
// Aquí, cada día: se baja el catálogo de la API (/v1/rec/dump), se ubican los títulos nuevos (con la tabla de palabras: no
// hace falta ningún modelo), se suman las notas y votos de IMDb (archivo público) y se arma todo de nuevo.
// Consumo: 1 vez cada ~20 h: ~80 peticiones a la API (~120.000 filas leídas de D1, cada ~3 días: el catálogo bajado se guarda, savedCatalog), 1 archivo de IMDb (8 MB); GitHub ~1 min.
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { gunzipSync, gzipSync } from 'node:zlib';
import { createHash } from 'node:crypto';
import { availableParallelism } from 'node:os';
import { isMainThread, Worker, workerData } from 'node:worker_threads';
import { DatabaseSync } from 'node:sqlite';
import { THEMES, themeQuery } from '../worker/src/daily.js';
import { MORE } from '../worker/src/mas.js';
import { plusIds } from '../worker/src/paises.js';
import { featuresOf, featuresOfTags } from '../worker/src/recomienda.js';
import { GENRE_BITS, COUNTRY_BITS } from '../worker/src/gustos.js';
import { instance } from '../worker/src/kernel.js';
import { stem, stems, textVector, WORD_SHARDS, wordShard } from '../worker/src/semantico.js';
import { normalize } from '../worker/src/text.js';
import { chileNow } from './chile.mjs';

const DATOS = new URL('./rec-datos/', import.meta.url).pathname;
const D = 96, S = 128, K = 24;
const EVERY = 20 * 3600 * 1000;
const DUMP_EVERY = 68 * 3600 * 1000; // el catálogo, cada ~3 días (31-12, el usuario: «igual es mucho 120.000 diarias»): ~40.000 lecturas al día
const DUMP_V = 1; // subirlo si /v1/rec/dump entrega datos nuevos que el índice necesita ya (si no, llegan con el próximo catálogo)
const RETRY = 3 * 3600 * 1000; // si el catálogo no se pudo bajar, no se insiste antes de esto
const JUNTOS = (process.env.JUNTOS || '0.6,0.2').split(',').map(Number); // cuánto suma «lo ven las mismas personas» a los parecidos: series, películas

// ---------- Lectura ----------
// Las candidatas de TMDB llegan en dos listas (ids y cuáles son de la saga): «tt1* tt2 tt3» (* = saga)
export const withCands = ({ cs, ...r }) => ({ ...r, c: Array.isArray(r.c) ? r.c.map((id, i) => (id ? id + (cs?.[i] ? '*' : '') : '')).filter(Boolean).join(' ') : r.c });
// El catálogo se le pide a la API UNA vez cada ~3 días; el índice se sigue armando a diario con él y con las notas de IMDb y
// lo que se ve en Chile de hoy (tampoco se vuelve a pedir si cambió su código o sus datos): el 30 y 31-12 se armó 6 veces en 7 horas y las lecturas gratis de D1 del día se acabaron
export async function savedCatalog(saved, base, key, load = dumpCatalog) {
  const file = `${saved}/catalogo.json.gz`, failF = `${saved}/catalogo-falla.txt`;
  let had = null;
  try { had = JSON.parse(gunzipSync(readFileSync(file)).toString('utf8')); } catch { /* no hay */ }
  if (had && had.v === DUMP_V && Date.now() - had.at < DUMP_EVERY) { console.log(`[rec] catálogo guardado de ${new Date(had.at).toISOString()}: ${had.rows.length} títulos`); return had.rows; }
  let failed = 0;
  try { failed = Number(readFileSync(failF, 'utf8')) || 0; } catch { /* no falló */ }
  // 31-12: sin catálogo nuevo (la base sin lecturas o falló hace poco) se arma igual con el guardado, aunque sea viejo:
  // así la copia del buscador para cuando la base cae (buscar.json) sale igual
  const old = (why) => { if (!had?.rows?.length) throw new Error(why); console.warn(`[rec] ${why}: se usa el catálogo guardado de ${new Date(had.at).toISOString()}`); return had.rows; };
  if (Date.now() - failed < RETRY) return old('el catálogo no se pudo bajar hace poco');
  try {
    const rows = await load(base, key);
    if (rows.length < 15000 || rows.filter((r) => r.ok === 1).length < 8000) throw new Error(`catálogo incompleto (${rows.length})`);
    writeFileSync(file, gzipSync(JSON.stringify({ v: DUMP_V, at: Date.now(), rows })));
    rmSync(failF, { force: true });
    return rows;
  } catch (e) { writeFileSync(failF, String(Date.now())); return old(`el catálogo no se pudo bajar (${e.message})`); }
}
export async function dumpCatalog(base, key, log = console.log) {
  const cuts = [0, 5e9, 1.5e10, 5e10, 1.2e11, 9e15]; // por popularidad (va en el rowid): 5 recorridos a la vez
  const rows = new Map();
  await Promise.all(cuts.slice(1).map(async (end, i) => {
    let after = cuts[i];
    for (;;) {
      let j = null;
      for (let k = 0; k < 5 && !j?.rows; k++) {
        if (k) await new Promise((r) => setTimeout(r, 1500 * k));
        j = await fetch(`${base}/v1/rec/dump?after=${after}&limit=400`, { headers: { 'x-api-key': key }, signal: AbortSignal.timeout(40000) }).then((r) => (r.ok ? r.json() : null)).catch(() => null);
      }
      if (!j?.rows) throw new Error(`catálogo: no respondió desde ${after}`);
      for (const r of j.rows) rows.set(`${r.t}:${r.id}`, withCands(r));
      after = j.last;
      if (!j.n || j.n < 400 || after >= end) break;
    }
  }));
  log(`[rec] catálogo: ${rows.size} títulos`);
  return [...rows.values()];
}
async function imdbRatings(want, saved) {
  try {
    const r = await fetch('https://datasets.imdbws.com/title.ratings.tsv.gz', { signal: AbortSignal.timeout(60000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const out = new Map();
    for (const line of gunzipSync(Buffer.from(await r.arrayBuffer())).toString('latin1').split('\n')) {
      const [id, avg, votes] = line.split('\t');
      if (want.has(id)) out.set(id, [Number(avg), Number(votes)]);
    }
    writeFileSync(saved, JSON.stringify([...out]));
    return out;
  } catch (e) {
    console.warn('[rec] notas de IMDb: se usan las guardadas:', e.message);
    return new Map(existsSync(saved) ? JSON.parse(readFileSync(saved, 'utf8')) : []);
  }
}
// Vectores guardados: ids (uint32: número de IMDb × 2 + 1 si es serie) y números de 8 bits
function readVecs(file, dim) {
  if (!existsSync(file)) return { map: new Map(), v: new Int8Array(0) };
  const b = readFileSync(file);
  const n = b.readUInt32LE(0);
  const map = new Map();
  for (let i = 0; i < n; i++) map.set(b.readUInt32LE(8 + i * 4), i);
  return { map, v: new Int8Array(b.buffer, b.byteOffset + 8 + n * 4, n * dim) };
}
// fama.bin: qué tan conocido es en Chile (Wikipedia y Netflix de Chile) y para el público de hoy (Trakt), de 0 a 255 cada uno
function readFama(file) {
  const m = new Map();
  if (!existsSync(file)) return m;
  const b = readFileSync(file), n = b.readUInt32LE(0);
  for (let i = 0; i < n; i++) m.set(b.readUInt32LE(8 + i * 4), [b[8 + n * 4 + i * 2], b[9 + n * 4 + i * 2]]);
  return m;
}
// juntos.bin: de cada título, los que más ven las mismas personas (Trakt) y cuánto (0 a 1)
function readTogether(file) {
  const m = new Map();
  if (!existsSync(file)) return m;
  const b = readFileSync(file), n = b.readUInt32LE(0), k = b.readUInt32LE(4), at = 8 + n * 4, aw = at + n * k * 4;
  for (let i = 0; i < n; i++) m.set(b.readUInt32LE(8 + i * 4), Array.from({ length: k }, (_, j) => [b.readUInt32LE(at + (i * k + j) * 4), b[aw + i * k + j] / 255]));
  return m;
}
export const numOf = (t, id) => (/^tt\d{1,9}$/.test(id) ? Number(id.slice(2)) * 2 + (t === 'series' ? 1 : 0) : 0);

// ---------- Texto de un título (el mismo que leyó el modelo) ----------
export function docOf(r, extra = {}) {
  const names = [...new Set([r.dt || r.n, ...String(r.names || '').split(' | ')].filter(Boolean))].slice(0, 4).join(' / ');
  const tags = [...new Set([...(r.g?.length ? r.g : extra.g || []), ...String(r.tags || '').split(' | ')].filter(Boolean))].slice(0, 14).join(', ');
  const people = [...new Set([...(r.dir || []), ...(r.cr || []), ...(r.cast || []), ...(extra.dir || []), ...(extra.cast || [])])].slice(0, 6).join(', ');
  return `${r.t === 'series' ? 'Serie' : 'Película'}: ${names}${r.y ? ` (${r.y})` : ''}. ${tags}. ${String(r.ov || extra.ov || '').slice(0, 600)} ${people ? `Con ${people}.` : ''}`.slice(0, 1100);
}

const norm1 = (a) => { let s = 0; for (const x of a) s += x * x; s = Math.sqrt(s) || 1; for (let i = 0; i < a.length; i++) a[i] /= s; return a; };

// ---------- Armado ----------
export async function build(rows, ratings, { datos = DATOS, log = console.log, quick = false, now = new Map() } = {}) {
  const t0 = Date.now();
  // Lo de Cinemeta para los que aún no tienen su ficha armada en la API (sinopsis en inglés, géneros, duración y reparto)
  const cine = existsSync(`${datos}cinemeta.json.gz`) ? JSON.parse(gunzipSync(readFileSync(`${datos}cinemeta.json.gz`))) : {};
  for (const r of rows) {
    const x = !r.ov && cine[`${r.t}:${r.id}`];
    if (x) { r.ov = x[0]; if (!r.g?.length) r.g = x[1]; r.rt ||= x[2]; if (!r.cast?.length) r.cast = x[3]; }
  }
  // Las etiquetas que la gente les puso en MovieLens, en español («barco hundido», «bucle de tiempo»): para buscar por palabras
  const told = existsSync(`${datos}etiquetas.json.gz`) ? JSON.parse(gunzipSync(readFileSync(`${datos}etiquetas.json.gz`))) : {};
  rows = rows.filter((r) => numOf(r.t, r.id) && (r.n || r.dt)).sort((a, b) => (b.pop || 0) - (a.pop || 0));
  const N = rows.length;
  if (N > 65000) throw new Error('demasiados títulos para el índice'); // los parecidos van en 16 bits
  const idx = new Map(rows.map((r, i) => [numOf(r.t, r.id), i]));
  const year = new Date().getFullYear();

  // Significado: el del modelo si está; si es un título nuevo, el promedio de sus palabras
  const sem = readVecs(`${datos}sem.bin`, S), words = loadWords(`${datos}words.bin`);
  // El largo de cada vector de gusto (cuánta gente y qué tan clara): negativo = viene de Amazon (series y películas que
  // MovieLens no tiene), donde el largo depende de cuánto se vendió: en las series se junta con el de los que tienen votos parecidos
  const tasteLen = new Float32Array(readFileSync(`${datos}taste_len.bin`).buffer.slice(0));
  const taste = readVecs(`${datos}taste.bin`, D), guess = readVecs(`${datos}guess.bin`, D);
  const W = new Float32Array(readFileSync(`${datos}map.bin`).buffer.slice(0)); // significado (128) + 1 → gusto (96)
  const V = new Float32Array(N * S), T = new Float32Array(N * D);
  const src = new Uint8Array(N); // 2 = gusto de personas de verdad, 1 = ubicado por significado, 0 = sin texto
  let fresh = 0, cf = 0;
  const own = new Float32Array(N); // largo propio (tasteLen)
  // Un texto leído por palabras cae siempre cerca de un mismo punto (y ese título saldría en todas las búsquedas): se resta
  // ese punto, medido con títulos que ya leyó el modelo
  const mid = new Float32Array(S), known = rows.filter((r) => sem.map.has(numOf(r.t, r.id))).slice(0, 800);
  for (const r of known) { const v = textVector(docOf(r), (w) => words.get(w)); if (v) for (let d = 0; d < S; d++) mid[d] += v[d] / known.length; }
  for (let i = 0; i < N; i++) {
    const r = rows[i], num = numOf(r.t, r.id);
    const s = sem.map.get(num);
    let v = new Float32Array(S);
    if (s != null) for (let d = 0; d < S; d++) v[d] = sem.v[s * S + d];
    else { v = textVector(docOf(r), (w) => words.get(w))?.map((x, d) => x - mid[d]) || v; fresh++; }
    V.set(norm1(v), i * S);
    const t = taste.map.get(num);
    const tv = T.subarray(i * D, i * D + D);
    if (t != null) { for (let d = 0; d < D; d++) tv[d] = taste.v[t * D + d]; fit(T, i, D, Math.abs(tasteLen[t])); src[i] = 2; own[i] = tasteLen[t]; cf++; }
    else if (guess.map.has(num)) { const p = guess.map.get(num) * D; for (let d = 0; d < D; d++) tv[d] = guess.v[p + d]; src[i] = 1; } else {
      for (let d = 0; d < D; d++) { let x = W[S * D + d]; for (let q = 0; q < S; q++) x += V[i * S + q] * W[q * D + d]; tv[d] = x; }
      src[i] = 1;
    }
  }
  log(`[rec] ${N} títulos: ${cf} con vector de gusto guardado, ${fresh} nuevos por sus palabras`);

  // Géneros y países (los de la ficha; si no hay, las etiquetas de Wikidata), nota, votos, duración
  const g = new Uint32Array(N), co = new Uint16Array(N), yr = new Uint8Array(N), rate = new Uint8Array(N), votes = new Uint8Array(N), mins = new Uint8Array(N), qual = new Uint8Array(N), flags = new Uint8Array(N), cl = new Uint8Array(N), hoy = new Uint8Array(N), ahora = new Uint8Array(N);
  const fama = readFama(`${datos}fama.bin`);
  for (let i = 0; i < N; i++) {
    const r = rows[i];
    const a = featuresOf({ genres: r.g, countries: r.co }), b = featuresOfTags(r.tags, '');
    const gs = new Set(a.g.length ? a.g : b.g);
    for (const k of ['anime', 'telenovela', 'reality', 'western', 'documentales']) if (b.g.includes(k)) gs.add(k);
    if (gs.has('anime')) gs.add('animadas');
    for (const k of gs) if (GENRE_BITS[k] != null) g[i] |= 1 << GENRE_BITS[k];
    for (const k of new Set([...a.co.filter((x) => r.la !== 'Inglés' || x === 'india'), ...b.co])) if (COUNTRY_BITS[k] != null) co[i] |= 1 << COUNTRY_BITS[k];
    yr[i] = r.y ? Math.max(1, Math.min(255, r.y - 1880)) : 0;
    const [avg, n] = ratings.get(r.id) || [r.r || 0, r.r ? 500 : 0];
    [cl[i], hoy[i]] = fama.get(numOf(r.t, r.id)) || [0, 0];
    ahora[i] = now.get(numOf(r.t, r.id)) || 0;
    cl[i] = Math.max(cl[i], 0.85 * ahora[i]); // un éxito de estas semanas también es conocido
    rate[i] = Math.round(avg * 10);
    votes[i] = Math.min(255, Math.round(Math.log2(1 + n) * 12));
    // Nota «justa» (como IMDb: con pocos votos se acerca al promedio 6,3)
    const m = r.t === 'series' ? 1500 : 4000;
    const wr = n ? (n * avg + m * 6.3) / (n + m) : 5.6;
    qual[i] = Math.max(0, Math.min(255, Math.round(((wr - 4) / 5.2) * 255)));
    const rt = /(\d+)\s*h/.exec(r.rt || ''), mi = /(\d+)\s*m/.exec(r.rt || '') || (!rt && /(\d+)/.exec(r.rt || ''));
    mins[i] = Math.min(255, Math.round(((rt ? rt[1] * 60 : 0) + (mi ? Number(mi[1]) : 0)) / 2));
    const age = Number(/\+(\d+)/.exec(r.age || '')?.[1] || 0);
    flags[i] = (r.ok === 1 && !(r.y > year) ? 1 : 0) | (r.age === 'TE' || (age && age <= 7) ? 2 : 0) | (age >= 16 ? 4 : 0) | (age >= 9 && age < 16 ? 16 : 0) | (src[i] === 2 ? 8 : 0);
  }

  // Los vecinos que da TMDB («la gente que vio esto también vio») y las sagas
  const nb = rows.map((r) => String(r.c || '').split(' ').filter(Boolean).map((x, j) => ({ j: idx.get(numOf(r.t, x.replace('*', ''))), saga: x.endsWith('*'), p: j })).filter((x) => x.j != null));
  // Lo ubicado por significado se acerca un poco a sus vecinos de TMDB (los que tienen gusto de personas de verdad pesan
  // más), y su largo es el de los títulos con votos parecidos (medido en frío, sin sus notas: acierta 0,37; con sus notas
  // 0,53; solo por conocidos 0,21; al azar 0,02)
  const byType = [0, 1].map((k) => medianNorm(T, own.map((x, i) => ((rows[i].t === 'series' ? 1 : 0) === k ? x : 0)), votes, D)); // cada tipo con los suyos
  const target = (i) => byType[rows[i].t === 'series' ? 1 : 0](votes[i]);
  for (let i = 0; i < N; i++) if (own[i] < 0 && rows[i].t === 'series') fit(T, i, D, Math.sqrt(-own[i] * target(i)));
  for (let i = 0; i < N; i++) if (src[i] !== 2) fit(T, i, D, target(i));
  for (let turn = 0; turn < 1; turn++) {
    const next = T.slice();
    for (let i = 0; i < N; i++) {
      if (src[i] === 2 || nb[i].length < 3) continue;
      const m = new Float32Array(D);
      let w = 0;
      for (const x of nb[i]) { const q = (src[x.j] === 2 ? 1 : 0.45) / (1 + 0.08 * x.p); const nn = len(T, x.j, D); for (let d = 0; d < D; d++) m[d] += (q * T[x.j * D + d]) / nn; w += q; }
      const me = len(T, i, D);
      for (let d = 0; d < D; d++) next[i * D + d] = 0.7 * (T[i * D + d] / me) + 0.3 * (m[d] / w);
      fit(next, i, D, target(i));
    }
    T.set(next);
  }

  // Sagas: las películas unidas por las colecciones de TMDB (de cualquiera de sus partes), con el mismo número
  const up = Int32Array.from({ length: N }, (_, i) => i);
  const root = (i) => { while (up[i] !== i) i = up[i] = up[up[i]]; return i; };
  nb.forEach((l, i) => l.forEach((x) => { if (x.saga) up[root(i)] = root(x.j); }));
  const size = new Map(); for (let i = 0; i < N; i++) size.set(root(i), (size.get(root(i)) || 0) + 1);
  const num = new Map(), saga = new Uint16Array(N);
  for (let i = 0; i < N; i++) { const a = root(i); if (size.get(a) < 2) continue; if (!num.has(a)) num.set(a, num.size + 1); saga[i] = num.get(a); }

  // Los 24 más parecidos de cada título (solo los que se pueden ver): gusto + significado + TMDB + misma saga, con más
  // peso para los conocidos y buenos. De a bloques, solo multiplicaciones
  // Se reparte entre los procesadores: son ~150.000 millones de multiplicaciones (~10 s)
  const Tn = share(T); for (let i = 0; i < N; i++) fit(Tn, i, D, 1);
  const vis = []; for (let i = 0; i < N; i++) if (flags[i] & 1) vis.push(i);
  const M = vis.length;
  const nbFlat = nb.map((l) => l.map((x) => [x.j, x.saga ? 0.7 : 0.26 / (1 + 0.05 * x.p)]));
  // Lo que ven las mismas personas pesa más que nada en las series (de qué tratan solo dice el tema, no si gustan igual)
  const together = readTogether(`${datos}juntos.bin`);
  for (let i = 0; i < N; i++) for (const [x, w] of together.get(numOf(rows[i].t, rows[i].id)) || []) { const j = idx.get(x); if (j != null) nbFlat[i].push([j, w * (rows[i].t === 'series' ? JUNTOS[0] : JUNTOS[1])]); }
  const data = { N, M, vis: share(Int32Array.from(vis)), Tn, V: share(V), Tv: share(pack(Tn, vis, D)), Vv: share(pack(V, vis, S)), g: share(g), co: share(co), yr: share(yr), qual: share(qual), votes: share(votes), flags: share(flags), src: share(src), series: share(Uint8Array.from(rows, (r) => (r.t === 'series' ? 1 : 0))), nb: nbFlat, sims: share(new Uint16Array(N * K).fill(65535)), simw: share(new Uint8Array(N * K)) };
  const threads = Math.max(1, Math.min(4, availableParallelism()));
  if (!quick) await Promise.all(Array.from({ length: threads }, (_, k) => new Promise((ok, bad) => {
    const w = new Worker(new URL(import.meta.url), { workerData: { rec: data, k, of: threads } });
    w.on('error', bad); w.on('exit', (code) => (code ? bad(new Error(`parecidos: ${code}`)) : ok()));
  })));
  const { sims, simw } = data;
  log(`[rec] parecidos listos (${((Date.now() - t0) / 1000) | 0} s)`);

  // Qué títulos calzan con cada fila por tema: las mismas consultas del buscador, en una base local
  const db = new DatabaseSync(':memory:');
  db.exec("CREATE VIRTUAL TABLE search_fts USING fts5(names, people, tags, type UNINDEXED, id UNINDEXED, year UNINDEXED, tokenize = 'unicode61 remove_diacritics 2'); BEGIN");
  const ins = db.prepare('INSERT INTO search_fts (rowid, names, people, tags, type, id, year) VALUES (?, ?, ?, ?, ?, ?, ?)');
  rows.forEach((r, i) => { if (flags[i] & 1) ins.run(i + 1, r.names || '', [r.people, ...(r.cast || []), ...(r.dir || [])].filter(Boolean).join(' | '), r.tags || (r.g || []).map(normalize).join(' | '), r.t, r.id, r.y || 0); });
  db.exec('COMMIT');
  const themes = [], lists = [], at = new Map(rows.flatMap((r, i) => (r.t === 'movie' ? [[r.id, i]] : [])));
  const seenT = new Set();
  for (const t of [...THEMES, ...MORE]) {
    if (seenT.has(t.id)) continue;
    seenT.add(t.id);
    const q = themeQuery(t);
    let got = [];
    try { got = db.prepare(`SELECT f.rowid AS i FROM search_fts f WHERE search_fts MATCH ?${q.extra} ORDER BY f.rowid LIMIT 1200`).all(q.match, ...q.bind).map((x) => Number(x.i) - 1); } catch (e) { log(`[rec] tema ${t.id}: ${e.message}`); }
    const plus = t.type === 'movie' ? plusIds(t.id).map((id) => at.get(id)).filter((i) => i != null && flags[i] & 1) : []; // coproducciones, Óscar
    if (plus.length) got = [...new Set([...plus, ...got])];
    themes.push(t.id); lists.push(got);
  }
  db.close();

  // ---------- Escritura ----------
  const ids = new Uint32Array(rows.map((r) => numOf(r.t, r.id)));
  // A 8 bits, cada tipo con su escala (los largos de las series son más chicos y con la de las películas perdían detalle; el
  // puntaje compara películas con películas y series con series)
  const top = [[], []]; for (let i = 0; i < N; i++) { let m = 0; for (let d = i * D; d < i * D + D; d++) m = Math.max(m, Math.abs(T[d])); top[ids[i] & 1].push(m); }
  const scale = top.map((l) => (l.length ? l.sort((a, b) => b - a)[Math.min(3, l.length - 1)] : 1) / 127);
  const T8 = new Int8Array(N * D); for (let i = 0; i < T.length; i++) T8[i] = Math.max(-127, Math.min(127, Math.round(T[i] / scale[ids[(i / D) | 0] & 1])));
  const V8 = new Int8Array(N * S); for (let i = 0; i < V.length; i++) V8[i] = Math.max(-127, Math.min(127, Math.round(V[i] * 400)));
  const off = new Uint32Array(themes.length + 1); lists.forEach((l, k) => { off[k + 1] = off[k] + l.length; });
  const flat = new Uint16Array(off[themes.length]); lists.forEach((l, k) => flat.set(l, off[k]));
  const head = { v: 1, at: new Date().toISOString(), n: N, d: D, k: K, themes };
  // Para encontrar un título por su número sin armar nada al leer (kernel.js, finder)
  const byId = Array.from(ids, (x, i) => [x, i]).sort((a, b) => a[0] - b[0]), sid = Uint32Array.from(byId, (x) => x[0]), spos = Uint16Array.from(byId, (x) => x[1]);
  const core = bundle(head, { ids, sid, spos, g, off, co, saga, sims, flat, yr, rate, votes, cl, hoy, ahora, mins, qual, flags, simw, t: T8 });
  const pj = new Float32Array(readFileSync(`${datos}proj.bin`).buffer.slice(0));
  const cw = pj.slice(1024 + 1024 * S, 1024 + 1024 * S + S); // el centro de lo que se escribe (semantico.js)
  const semb = bundle({ v: 1, at: head.at, n: N, s: S }, { ids, sid, spos, v: V8, flags, votes, cw });
  // Para leer lo escrito con el modelo grande (semantico.js, modelVector): su centro (1.024) y sus 128 ejes
  const proj = bundle({ v: 1 }, { mu: pj.subarray(0, 1024), p: pj.subarray(1024, 1024 + 1024 * S), cm: pj.subarray(1024 + 1024 * S + S) });
  return { core, proj, sem: semb, said: saidFile(datos, rows, told), shards: wordShards(words, rows, ids, told), info: { at: head.at, titulos: N, visibles: M, conGusto: cf, nuevos: fresh, temas: themes.length, kb: [core.length >> 10, semb.length >> 10], s: (Date.now() - t0) / 1000 | 0 }, rows, sims, simw, idx };
}

const len = (A, i, d) => { let s = 0; for (let q = i * d; q < i * d + d; q++) s += A[q] * A[q]; return Math.sqrt(s) || 1; };
const fit = (A, i, d, to) => { const k = to / len(A, i, d); for (let q = i * d; q < i * d + d; q++) A[q] *= k; };
// Largo que le toca a un título ubicado por significado: el de los que tienen gusto de verdad con votos parecidos
function medianNorm(T, own, votes, d) {
  const b = Array.from({ length: 16 }, () => []);
  for (let i = 0; i < own.length; i++) if (own[i] > 0) b[votes[i] >> 4].push(len(T, i, d));
  let last = 1;
  const m = b.map((l) => (l.length >= 8 ? (last = l.sort((x, y) => x - y)[l.length >> 1]) : null));
  for (let i = m.length - 1, nx = last; i >= 0; i--) { if (m[i] == null) m[i] = nx; else nx = m[i]; }
  return (v) => 0.92 * m[v >> 4];
}
const pack = (A, list, d) => { const o = new Float32Array(list.length * d); list.forEach((i, a) => o.set(A.subarray(i * d, i * d + d), a * d)); return o; };
// Las multiplicaciones van en WebAssembly con 16 números a la vez (worker/src/nucleo.wasm, el mismo núcleo de la API) y en enteros de 8 bits: en
// GitHub (2 procesadores) son segundos en vez de ~8 min. out[a] = (sumar ? out[a] : 0) + w · (q × fila a)
const Q8 = 200; // los vectores de largo 1 pasan a enteros × 200
const toQ8 = (A, out, at) => { for (let i = 0; i < A.length; i++) out[at + i] = Math.max(-127, Math.min(127, Math.round(A[i] * Q8))); };
const share = (a) => { const o = new a.constructor(new SharedArrayBuffer(a.byteLength)); o.set(a); return o; };
// La parte de un procesador: los parecidos de los títulos k, k + of, k + 2·of…
function simsPart({ N, M, vis, Tn, V, Tv, Vv, g, co, yr, qual, votes, flags, src, series, nb, sims, simw }, k0, of) {
  const posv = new Int32Array(N).fill(-1); vis.forEach((i, a) => { posv[i] = a; });
  const prior = new Float32Array(M); for (let a = 0; a < M; a++) prior[a] = 0.05 * (qual[vis[a]] / 255) + 0.05 * (votes[vis[a]] / 255);
  const { memory, alloc, dots } = instance();
  const atQ = alloc(Math.max(D, S)), atT = alloc(M * D), atV = alloc(M * S), atOut = alloc(M * 4);
  const mem = new Int8Array(memory.buffer);
  toQ8(Tv, mem, atT); toQ8(Vv, mem, atV);
  const sc = new Float32Array(memory.buffer, atOut, M);
  for (let i = k0; i < N; i += of) {
    if (!(flags[i] & 1) && votes[i] < 108) continue; // oculto y casi sin votos: nadie parte de ahí
    const wt = src[i] === 2 ? 0.5 : 0.34, ws = src[i] === 2 ? 0.34 : 0.5;
    toQ8(Tn.subarray(i * D, i * D + D), mem, atQ); dots(atQ, atT, M, D, atOut, wt / (Q8 * Q8), 0);
    toQ8(V.subarray(i * S, i * S + S), mem, atQ); dots(atQ, atV, M, S, atOut, ws / (Q8 * Q8), 1);
    for (let a = 0; a < M; a++) {
      const j = vis[a];
      let x = sc[a] + prior[a];
      if (series[j] !== series[i]) x -= 0.09; // después de una película, sobre todo películas
      if (((g[i] ^ g[j]) >>> GENRE_BITS.animadas) & 1) x -= 0.1; // animado con animado
      if (((g[i] ^ g[j]) >>> GENRE_BITS.telenovela) & 1) x -= 0.12; // teleserie con teleserie
      if (co[i] && series[i]) x += co[i] & co[j] ? 0.14 : 0; // las turcas con las turcas, las coreanas con las coreanas
      const dy = Math.abs((yr[i] || 120) - (yr[j] || 120)); if (dy > 25) x -= 0.03;
      sc[a] = x;
    }
    for (const [j, w] of nb[i]) if (posv[j] >= 0) sc[posv[j]] += w;
    if (posv[i] >= 0) sc[posv[i]] = -9;
    topK(sc, M, K, (a, k, s0) => { sims[i * K + k] = vis[a]; simw[i * K + k] = Math.max(1, Math.min(255, Math.round(s0 * 170))); });
  }
}
function topK(sc, M, k, put) {
  const h = []; // [puntaje, posición], ordenado de menor a mayor
  for (let a = 0; a < M; a++) {
    const s = sc[a];
    if (h.length === k && s <= h[0][0]) continue;
    let p = 0; while (p < h.length && h[p][0] < s) p++;
    h.splice(p, 0, [s, a]); if (h.length > k) h.shift();
  }
  h.reverse().forEach(([s, a], n) => put(a, n, s));
}
// Un archivo: [largo del encabezado][JSON: qué trae y dónde][listas de números alineadas a 4 bytes]
export function bundle(head, arrays) {
  let at = 0;
  const parts = Object.entries(arrays).map(([k, a]) => { const p = [k, a.constructor.name, at, a.length]; at += Math.ceil(a.byteLength / 4) * 4; return p; });
  let json = Buffer.from(JSON.stringify({ ...head, parts }));
  json = Buffer.concat([json, Buffer.alloc((4 - (json.length % 4)) % 4, 32)]);
  const out = Buffer.alloc(4 + json.length + at);
  out.writeUInt32LE(json.length, 0); json.copy(out, 4);
  Object.values(arrays).forEach((a, i) => Buffer.from(a.buffer, a.byteOffset, a.byteLength).copy(out, 4 + json.length + parts[i][2]));
  return out;
}
// words.bin: [n][palabras separadas por \n, con su largo][n × 128]
export function loadWords(file) {
  const b = readFileSync(file);
  const n = b.readUInt32LE(0), l = b.readUInt32LE(4);
  const list = b.subarray(8, 8 + l).toString('utf8').split('\n');
  const v = new Int8Array(b.buffer, b.byteOffset + 8 + l, n * S);
  const pos = new Map(list.map((w, i) => [w, i]));
  return { list, v, get: (w) => { const i = pos.get(w); return i == null ? null : v.subarray(i * S, i * S + S); } };
}
// Las palabras repartidas en archivos por su raíz: el vector de cada palabra y, por raíz, los títulos que la traen (nombre,
// etiquetas y sinopsis) con su peso (BM25: cuántas veces y qué tan largo es el texto)
function wordShards(words, rows, ids, told) {
  const by = Array.from({ length: WORD_SHARDS }, () => []);
  words.list.forEach((w, i) => by[wordShard(stem(w))].push(i));
  const docs = rows.map((r) => stems(`${docOf(r).split(' Con ')[0]} ${(told[`${r.t}:${r.id}`] || '').replaceAll('|', ' ')}`));
  const mean = docs.reduce((n, d) => n + d.length, 0) / docs.length;
  const posts = new Map();
  docs.forEach((d, i) => {
    const m = new Map();
    for (const w of d) m.set(w, (m.get(w) || 0) + 1);
    for (const [w, n] of m) { if (!posts.has(w)) posts.set(w, []); posts.get(w).push([i, n / (n + 1.2 * (0.4 + (0.6 * d.length) / mean))]); }
  });
  // Los temas: una etiqueta entera que llevan 12 títulos o más («zombies», «viaje en el tiempo»), por sus raíces
  const count = new Map(), temas = Array.from({ length: WORD_SHARDS }, () => ({}));
  const who = new Set(rows.flatMap((r) => [...String(r.people || '').split(' | '), ...(r.cast || []), ...(r.dir || [])]).map(normalize)); // «tom hanks» no es un tema
  for (const x of Object.values(told)) for (const k of new Set(x.split('|').filter((t) => !who.has(normalize(t))).map((t) => [...new Set(stems(t))].join(' ')))) if (k) count.set(k, (count.get(k) || 0) + 1);
  for (const [k, n] of count) if (n >= 12) temas[wordShard(k.split(' ')[0])][k] = n;
  const roots = Array.from({ length: WORD_SHARDS }, () => []);
  for (const [w, l] of posts) if (l.length < rows.length * 0.2) roots[wordShard(w)].push([w, l]); // lo que traen todos no dice nada
  return by.map((l, k) => {
    const v = new Int8Array(l.length * S), n = roots[k].reduce((x, r) => x + r[1].length, 0);
    l.forEach((i, j) => v.set(words.v.subarray(i * S, i * S + S), j * S));
    const off = new Uint32Array(roots[k].length + 1), pi = new Uint32Array(n), pw = new Uint8Array(n);
    let at = 0;
    roots[k].forEach(([, list], j) => { for (const [i, x] of list) { pi[at] = ids[i]; pw[at++] = Math.max(1, Math.round(x * 255)); } off[j + 1] = at; });
    return bundle({ words: l.map((i) => words.list[i]).join(' '), stems: roots[k].map((r) => r[0]).join(' '), temas: temas[k] }, { off, ids: pi, w: pw, v });
  });
}

// Cómo lo diría la gente (scripts/rec-datos/frases.txt, a mano: «0120338 un barco enorme choca con un iceberg / …», con una s
// si es serie): las raíces de cada frase y cuánto dice cada raíz (las que traen pocos títulos dicen más)
function saidFile(datos, rows, told) {
  const list = [];
  for (const l of readFileSync(`${datos}frases.txt`, 'utf8').split('\n')) {
    const x = /^(\d{7,8})(s?) (.+)$/.exec(l.trim());
    if (x) for (const t of x[3].split(' / ')) { const r = [...new Set(stems(t))]; if (r.length) list.push([Number(x[1]) * 2 + (x[2] ? 1 : 0), r.join(' ')]); }
  }
  const use = new Set(list.flatMap((x) => x[1].split(' '))), df = new Map();
  for (const r of rows) for (const w of new Set(stems(`${docOf(r).split(' Con ')[0]} ${(told[`${r.t}:${r.id}`] || '').replaceAll('|', ' ')}`))) if (use.has(w)) df.set(w, (df.get(w) || 0) + 1);
  const idf = Object.fromEntries([...use].map((w) => [w, Math.round(100 * Math.min(6, Math.log(1 + (rows.length + 0.5) / ((df.get(w) || 0) + 0.5)))) / 100]));
  return Buffer.from(JSON.stringify({ idf, list }));
}

// Copia del buscador para cuando D1 no responde (31-12, worker/src/search.js: offlineQuery): lo que se puede ver, de lo
// más conocido a lo menos (rows ya viene así), con nombres, personas y etiquetas normalizados como en search_fts.
// Dos textos (una línea por título) para que el Worker lo lea de una vez y busque con indexOf
export function searchCopy(rows) {
  const year = new Date().getFullYear();
  const clean = (s) => String(s || '').replace(/[\t\n\r]+/g, ' ');
  const field = (list) => list.filter(Boolean).map((x) => normalize(String(x))).filter(Boolean).join(' | ');
  const hay = [], meta = [];
  for (const r of rows) {
    if (r.ok !== 1 || r.y > year || !/^tt\d+$/.test(r.id)) continue;
    const names = r.names ? clean(r.names) : field([r.n, r.dt]);
    const people = field([...String(r.people || '').split(' | '), ...(r.cast || []), ...(r.dir || [])]);
    const tags = r.tags ? clean(r.tags) : field(r.g || []);
    hay.push(`${names}\t${people}\t${tags}`);
    meta.push(`${r.t}\t${r.id}\t${clean(r.n || r.dt)}\t${r.y || ''}\t${r.pop || 0}`);
  }
  return JSON.stringify({ at: Date.now(), hay: hay.join('\n'), meta: meta.join('\n') });
}

// Huella de lo que arma el índice (datos y este archivo): si cambia, se arma de nuevo aunque el guardado sea de hoy
export function recSig() {
  const h = createHash('sha1');
  for (const f of readdirSync(DATOS).sort()) h.update(f).update(readFileSync(DATOS + f));
  return h.update(readFileSync(new URL('./chile.mjs', import.meta.url))).update(readFileSync(new URL(import.meta.url))).digest('hex').slice(0, 12);
}
export const recStale = (info) => { try { return JSON.parse(readFileSync(info, 'utf8')).sig !== recSig(); } catch { return true; } };
export async function buildRecIndex(out, saved, base, key) {
  mkdirSync(saved, { recursive: true });
  const infoF = `${out}/rec/info.json`;
  const old = existsSync(infoF) ? JSON.parse(readFileSync(infoF, 'utf8')) : null;
  if (old && old.sig === recSig() && Date.now() - Date.parse(old.at) < EVERY && !process.env.REC_FORCE) return console.log(`[rec] al día (${old.at})`);
  const rows = await savedCatalog(saved, base, key);
  const ratings = await imdbRatings(new Set(rows.map((r) => r.id)), `${saved}/ratings.json`);
  const now = await chileNow(saved, DATOS, new Set(rows.map((r) => numOf(r.t, r.id))), `${out}/top10/cl.json`).catch((e) => { console.warn('[chile] sin lo de ahora:', e.message); return new Map(); });
  const r = await build(rows, ratings, { now });
  const dir = `${out}/rec`;
  rmSync(dir, { recursive: true, force: true }); mkdirSync(`${dir}/w`, { recursive: true });
  writeFileSync(`${dir}/core.bin`, r.core); writeFileSync(`${dir}/sem.bin`, r.sem); writeFileSync(`${dir}/proj.bin`, r.proj); writeFileSync(`${dir}/frases.json`, r.said);
  r.shards.forEach((b, i) => writeFileSync(`${dir}/w/${String(i).padStart(2, '0')}.bin`, b));
  writeFileSync(`${dir}/buscar.json`, searchCopy(r.rows));
  writeFileSync(infoF, JSON.stringify({ ...r.info, sig: recSig() }));
  console.log('[rec]', JSON.stringify(r.info));
}

if (!isMainThread && workerData?.rec) simsPart(workerData.rec, workerData.k, workerData.of);
else if (isMainThread && process.argv[1]?.endsWith('rec-index.mjs')) await buildRecIndex(process.argv[2] || 'public/app', process.argv[3] || '.home-copias/rec', process.env.WEB_API_BASE, process.env.WEB_API_KEY);
