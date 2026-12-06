// Enriquecimiento del índice de búsqueda (lo hace el cron, una sola vez por título).
//
// Por cada título nuevo se piden a Wikidata, en lotes de WIKIDATA_BATCH títulos por consulta:
//   - títulos alternativos en español e inglés ("El padrino" ↔ "The Godfather")
//   - reparto famoso, dirección y creadores
//   - géneros, saga, idioma, país, estudio y cadena ("terror", "marvel", "pixar", "coreano", "netflix")
//   - popularidad (nº de Wikipedias que tienen artículo del título)
// Con eso se escribe UNA fila en search_fts por título y se añaden al vocabulario (para corregir
// errores) solo las palabras nuevas. Coste: 1 subpetición cada 100 títulos nuevos, ~3 filas escritas
// por título; poca CPU por tanda (límite gratuito: 10 ms), el resto lo hace D1 con SQL.
import { normalize, phon } from './text.js';

const WIKIDATA_BATCH = 100;
const MAX_FAILS = 3; // tras 3 cron seguidos sin Wikidata, se indexa con lo que hay (el título)

// Popularidad codificada en el rowid: así `ORDER BY rowid DESC LIMIT n` devuelve primero
// lo más popular sin leer todas las coincidencias.
const POP_SHIFT = 1e10;
const POP_MAX = 99999;

const SPARQL = `SELECT DISTINCT ?imdb ?k ?v WHERE {
  VALUES ?imdb { %IDS% }
  ?item wdt:P345 ?imdb .
  {
    ?item wikibase:sitelinks ?n . BIND("p" AS ?k) BIND(STR(?n) AS ?v)
  } UNION {
    ?item rdfs:label|skos:altLabel ?l . FILTER(LANG(?l) IN ("es", "es-419", "en", "mul")) BIND("t" AS ?k) BIND(STR(?l) AS ?v)
  } UNION {
    ?item wdt:P170 ?x . ?x rdfs:label ?l . FILTER(LANG(?l) IN ("mul", "en")) BIND("c" AS ?k) BIND(STR(?l) AS ?v)
  } UNION {
    ?item wdt:P57 ?x . ?x wikibase:sitelinks ?xn . FILTER(?xn >= 3) ?x rdfs:label ?l . FILTER(LANG(?l) IN ("mul", "en")) BIND("c" AS ?k) BIND(STR(?l) AS ?v)
  } UNION {
    ?item wdt:P161 ?x . ?x wikibase:sitelinks ?xn . FILTER(?xn >= 10) ?x rdfs:label ?l . FILTER(LANG(?l) IN ("mul", "en")) BIND("c" AS ?k) BIND(STR(?l) AS ?v)
  } UNION {
    ?item wdt:P136|wdt:P179|wdt:P364|wdt:P495 ?x . ?x rdfs:label ?l . FILTER(LANG(?l) IN ("es", "en")) BIND("g" AS ?k) BIND(STR(?l) AS ?v)
  } UNION {
    ?item wdt:P272|wdt:P449 ?x . ?x wikibase:sitelinks ?xn . FILTER(?xn >= 20) ?x rdfs:label ?l . FILTER(LANG(?l) IN ("mul", "en")) BIND("g" AS ?k) BIND(STR(?l) AS ?v)
  }
}`;

const VOCAB_SQL = `INSERT OR REPLACE INTO state (key, value) SELECT 'vocab',
  (SELECT group_concat(term, ' ') FROM (SELECT term FROM vocab ORDER BY term)) || char(10) ||
  (SELECT group_concat(k, ' ') FROM (SELECT ph || '!' || term AS k FROM vocab ORDER BY k))`;

// 06-12: rearmar el vocabulario lee la tabla `vocab` entera DOS veces (~100.000 filas). Se rearmaba cada vez que la
// cola quedaba vacía y, con las fuentes de anime sumando títulos de a pocos, eso pasó 70 veces en un día (7,1 millones
// de filas leídas: se pasó el límite diario de D1 y la API quedó caída). Ahora como mucho cada 12 h: si toca antes,
// queda pendiente (`vocab_dirty`) y lo hace `vocabStep` en una vuelta posterior. Las palabras nuevas tardan hasta
// 12 h en servir para corregir lo escrito (la búsqueda normal las encuentra al tiro). Consumo: ≤ 2 rearmados al día.
const VOCAB_EVERY_MS = 12 * 60 * 60 * 1000;
const vocabDue = (state) => Date.now() - Number(state.vocab_at || 0) > VOCAB_EVERY_MS;
const vocabStmts = (db) => [
  db.prepare(VOCAB_SQL),
  db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('vocab_at', ?)").bind(String(Date.now())),
  db.prepare("DELETE FROM state WHERE key = 'vocab_dirty'"),
];

// Vocabulario pendiente (la cola se vació hace poco): se rearma cuando pasaron 12 h desde el anterior. 0 lecturas si no
export async function vocabStep(c, state) {
  if (!state.vocab_dirty || !vocabDue(state)) return false;
  await c.db.batch(vocabStmts(c.db));
  return true;
}

// Palabras de relleno en las etiquetas de género/saga ("película de terror" → "terror")
const GENERIC = new Set(
  'film films pelicula peliculas cine cinematografica cinematografico serie series television televisiva televisivo tv program programa genre genero obra de del la el los las y and of the in en'.split(' '),
);

// CSV de Wikidata: "imdb,k,v". Solo el valor puede llevar comillas o comas.
function parseCsv(text) {
  const rows = [];
  for (const line of text.split('\n').slice(1)) {
    const a = line.indexOf(',');
    const b = line.indexOf(',', a + 1);
    if (b < 0) continue;
    let v = line.slice(b + 1).replace(/\r$/, '');
    if (v[0] === '"') v = v.slice(1, -1).replace(/""/g, '"');
    rows.push([line.slice(0, a), line.slice(a + 1, b), v]);
  }
  return rows;
}

async function wikidata(cfg, ids) {
  const res = await fetch(cfg.wikidataUrl, {
    method: 'POST',
    headers: {
      Accept: 'text/csv',
      'Content-Type': 'application/x-www-form-urlencoded',
      'User-Agent': 'StreamBoxSearchIndex/1.0 (cron; batched title enrichment)',
    },
    body: `query=${encodeURIComponent(SPARQL.replace('%IDS%', ids.map((id) => `"${id}"`).join(' ')))}`,
    signal: AbortSignal.timeout(30000),
  });
  if (!res.ok) throw new Error(`Wikidata HTTP ${res.status}`);
  const info = new Map();
  for (const [id, k, v] of parseCsv(await res.text())) {
    if (!v) continue;
    if (!info.has(id)) info.set(id, { pop: 0, t: [], c: [], g: [] });
    const e = info.get(id);
    if (k === 'p') e.pop = Math.max(e.pop, Number(v) || 0);
    else e[k]?.push(v);
  }
  return info;
}

const uniq = (list, max) => [...new Set(list.filter(Boolean))].slice(0, max).join(' | ');

// Actores, géneros, países y estudios se repiten mucho entre títulos: se normalizan una vez (ahorra CPU)
const seen = new Map();
function cached(kind, text, fn) {
  const key = kind + text;
  let v = seen.get(key);
  if (v === undefined) {
    if (seen.size > 20000) seen.clear();
    seen.set(key, (v = fn(text)));
  }
  return v;
}
const tagText = (g) =>
  normalize(g)
    .split(' ')
    .filter((w) => !GENERIC.has(w))
    .join(' ');

// Fila del buscador. Sin datos de Wikidata es la fila básica: solo el título, popularidad 0.
// Se escribe al entrar el título al catálogo, para que se pueda buscar desde el primer momento;
// enrichStep la reemplaza después por la completa.
export function searchRow(db, row, d = buildDoc(row)) {
  return db
    .prepare(
      'INSERT OR REPLACE INTO search_fts (rowid, names, people, tags, type, id, title, year, poster, pop) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)',
    )
    .bind(d.rowid, d.names, d.people, d.tags, row.type, row.id, row.title, row.year, row.poster, d.pop);
}

function buildDoc(row, e = {}) {
  const raw = [row.title, ...(e.t || [])];
  // "Spider-Man" se indexa también como "spiderman" (y "X-Men" como "xmen")
  const names = raw.flatMap((n) => [normalize(n), n.includes('-') ? normalize(n.replace(/-/g, '')) : '']);
  const tags = (e.g || []).map((g) => cached('g', g, tagText));
  const pop = Math.min(POP_MAX, e.pop || 0);
  return {
    rowid: pop * POP_SHIFT + localId(row.type, row.id),
    names: uniq(names, 30),
    people: uniq((e.c || []).map((p) => cached('c', p, normalize)), 40),
    tags: uniq(tags, 30),
    pop,
  };
}

// Identificador numérico estable por título (parte baja del rowid)
function localId(type, id) {
  const m = /^tt(\d{1,9})$/.exec(id);
  if (m) return Number(m[1]) * 2 + (type === 'series' ? 1 : 0);
  let h = 2166136261; // FNV-1a para ids que no son de IMDb
  for (const ch of `${type}:${id}`) h = Math.imul(h ^ ch.charCodeAt(0), 16777619) >>> 0;
  return 4e9 + h;
}

export async function enrichStep(c, state) {
  const { db, cfg } = c;
  const { results: rows } = await db
    .prepare(
      `SELECT q.type, q.id, t.title, t.year, t.poster FROM enrich_queue q
       LEFT JOIN titles t ON t.type = q.type AND t.id = q.id
       ORDER BY q.type DESC, q.id DESC LIMIT ?`, // series y títulos recientes primero
    )
    .bind(cfg.enrichPerRun)
    .all();
  if (!rows.length) {
    await db.prepare("DELETE FROM state WHERE key IN ('enrich', 'enrich_fail')").run();
    return { enriched: 0, pending: false };
  }

  // Wikidata (si falla, se reintenta en el próximo cron; tras MAX_FAILS se indexa sin datos extra)
  const info = new Map();
  const fails = Number(state.enrich_fail || 0);
  if (cfg.wikidataUrl && fails < MAX_FAILS) {
    const ids = rows.filter((r) => /^tt\d+$/.test(r.id)).map((r) => r.id);
    try {
      for (let i = 0; i < ids.length; i += WIKIDATA_BATCH) {
        for (const [id, e] of await wikidata(cfg, ids.slice(i, i + WIKIDATA_BATCH))) info.set(id, e);
      }
    } catch (err) {
      await db.batch([
        db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('enrich_fail', ?)").bind(String(fails + 1)),
        db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('enrich', '1')"),
      ]);
      return { error: err.message, fails: fails + 1 };
    }
  }

  const docs = rows.filter((r) => r.title).map((r) => ({ row: r, ...buildDoc(r, info.get(r.id)) }));
  // La fila básica (popularidad 0) tiene otro rowid que la completa: se borra (por rowid, sin recorrer nada)
  const basic = docs.filter((d) => d.pop > 0).map((d) => localId(d.row.type, d.row.id));
  const last = rows[rows.length - 1];
  const pending = rows.length >= cfg.enrichPerRun;
  // Palabras del lote para el vocabulario, con su clave fonética (solo se escriben las nuevas)
  const terms = Object.create(null); // sin prototipo: palabras como "constructor" son claves normales
  for (const t of docs.map((d) => `${d.names} ${d.people} ${d.tags}`).join(' ').split(/[ |]+/)) {
    if (t && !(t in terms)) terms[t] = cached('p', t, phon);
  }
  await db.batch([
    ...basic.map((rowid) => db.prepare('DELETE FROM search_fts WHERE rowid = ?').bind(rowid)),
    ...docs.map((d) => searchRow(db, d.row, d)),
    db.prepare('DELETE FROM enrich_queue WHERE (type, id) >= (?, ?)').bind(last.type, last.id),
    db.prepare('INSERT OR IGNORE INTO vocab (term, ph) SELECT key, value FROM json_each(?)').bind(JSON.stringify(terms)),
    ...(pending
      ? [db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('enrich', '1')")]
      : [
          // Cola vacía: se copia el vocabulario a una fila que el buscador carga de una vez:
          // palabras ordenadas + "clave!palabra" ordenadas por clave fonética. Lo ordena D1, sin
          // gastar CPU del Worker; como mucho cada 12 h (si no, queda pendiente para vocabStep).
          ...(vocabDue(state) ? vocabStmts(db) : [db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('vocab_dirty', '1')")]),
          db.prepare("DELETE FROM state WHERE key = 'enrich'"),
        ]),
    db.prepare("DELETE FROM state WHERE key = 'enrich_fail'"),
  ]);
  return { enriched: docs.length, withWikidata: info.size, pending };
}
