// Datos para armar el índice de recomendaciones y de búsqueda por significado (30-12, pedido del usuario: «dedícate a
// full a mejorar el algoritmo de recomendaciones, que sea como Netflix o hasta mejor, tanto en feed como en búsqueda»).
// El índice (scripts/rec-index.mjs → Pages `rec/`) se arma fuera del Worker; aquí solo están las dos cosas que necesita:
//   GET  /v1/rec/dump?after=<rowid>  el catálogo por páginas (título, etiquetas, personas, sinopsis, nota, sugerencias
//        de TMDB). El JSON lo arma D1 (json_group_array): el Worker no lo lee, solo lo pasa.
//   POST /v1/rec/embed {texts:[…]}   el «significado» de cada texto en números (Workers AI, bge-m3, multilingüe), en
//        enteros de 8 bits y base64. El mismo modelo se usa en la búsqueda (semantic.js) para lo que se escribe.
// Consumo: dump, cada ~3 días, ~4 filas por título (≈120.000 lecturas, ≈40.000 al día; medido con el contador de D1). El 30 y 31-12 gastó
// ~1,5 millones CADA vuelta y agotó las lecturas del día (toda la API caída hasta la medianoche UTC), por dos cosas que
// no hay que volver a hacer: 1) D1 manda los números con decimales y FTS5 solo usa como límite un rowid ENTERO: sin el
// CAST, cada página volvía a leer el índice desde el comienzo; 2) json_each cuenta una fila leída por cada elemento (las
// 20 candidatas de cada título): se sacan por su lugar con json_extract. Embed, solo títulos nuevos (≈0,13 neuronas cada
// uno; el catálogo entero, una vez, ≈4.000 de las 10.000 gratis del día).
import { aiOff, aiPauseIf } from './translate.js';

export const EMBED_MODEL = '@cf/baai/bge-m3';
export const DIMS = 1024;

// Las 20 candidatas de TMDB de un título (MAX_CANDS en related.js), por su lugar: 0 filas leídas (D1: 32 argumentos máx.)
const CANDS = (f) => `json(json_extract(r.value, ${Array.from({ length: 20 }, (_, i) => `'$.cands[${i}].${f}'`).join(', ')}))`;

export async function recDump(c, after, limit = 400) {
  const r = await c.db.prepare(`SELECT json_group_array(json(x.j)) AS rows, max(x.rowid) AS last, count(*) AS n FROM (
    SELECT f.rowid AS rowid, json_object('t', f.type, 'id', f.id, 'n', t.title, 'y', t.year, 'ok', t.ok, 'ck', t.checked, 'pop', f.pop,
      'names', f.names, 'people', f.people, 'tags', f.tags,
      'ov', json_extract(m.value, '$.overview'), 'g', json(coalesce(json_extract(m.value, '$.genres'), '[]')), 'r', json_extract(m.value, '$.rating'),
      'rt', json_extract(m.value, '$.runtime'), 'age', json_extract(m.value, '$.age'), 'co', json(coalesce(json_extract(m.value, '$.countries'), '[]')),
      'la', json_extract(m.value, '$.language'), 'dt', json_extract(m.value, '$.title'),
      'cast', json(coalesce(json_extract(m.value, '$.cast'), '[]')), 'dir', json(coalesce(json_extract(m.value, '$.directors'), '[]')),
      'cr', json(coalesce(json_extract(m.value, '$.creators'), '[]')), 'rel', json_extract(m.value, '$.released'),
      'c', ${CANDS('id')}, 'cs', ${CANDS('saga')}) AS j
    FROM search_fts f
    LEFT JOIN titles t ON t.type = f.type AND t.id = f.id
    LEFT JOIN kv m ON m.key = 'meta:es5:' || f.type || ':' || f.id
    LEFT JOIN kv r ON r.key = 'related3:' || f.type || ':' || f.id AND json_type(r.value) = 'object'
    WHERE f.rowid > CAST(? AS INTEGER) ORDER BY f.rowid LIMIT ?) x`)
    .bind(after, limit).first();
  return `{"n":${r?.n || 0},"last":${r?.last ?? 'null'},"rows":${r?.rows || '[]'}}`;
}

// Vector del modelo (números con coma) → enteros de 8 bits en base64 (1.024 bytes). Ya viene con largo 1: ×127 y tope
export function toInt8(v) {
  const out = new Int8Array(v.length);
  let max = 1e-6;
  for (const x of v) { const a = x < 0 ? -x : x; if (a > max) max = a; }
  const k = 127 / max;
  for (let i = 0; i < v.length; i++) out[i] = Math.round(v[i] * k);
  return out;
}
const b64 = (u8) => { let s = ''; for (let i = 0; i < u8.length; i++) s += String.fromCharCode(u8[i] & 255); return btoa(s); };

export async function embed(c, texts) {
  if (!c.env.AI || await aiOff(c)) return null;
  try {
    const r = await c.env.AI.run(EMBED_MODEL, { text: texts });
    return Array.isArray(r?.data) && r.data.length === texts.length ? r.data : null;
  } catch (e) { await aiPauseIf(c, e); throw e; }
}

export async function recEmbed(c, body) {
  const texts = (Array.isArray(body?.texts) ? body.texts : []).slice(0, 24).map((t) => String(t || '').slice(0, 1200) || '-');
  if (!texts.length) return { v: [] };
  const v = await embed(c, texts).catch((e) => ({ error: String(e?.message || e).slice(0, 200) }));
  if (!v || v.error) return { v: null, error: v?.error || 'pausa' };
  return { dims: v[0].length, v: v.map((x) => b64(toInt8(x))) };
}
