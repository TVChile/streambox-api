// Caché en dos niveles: memoria de la instancia (gratis) → tabla kv de D1 → origen.
// Regla del proyecto: leer D1 solo por clave y escribir solo cuando el dato cambia.

const mem = new Map(); // key -> { value, fresh, expires }
// 22-11 (optimización extrema): 1.500 (antes 400). Las fichas, filas y catálogos se empujaban entre sí y cada vez había
// que leer la base (D1, en EE. UU.: ~150 ms por lectura desde Chile). ~20 KB de promedio: ~30 MB de los 128 de la instancia
const MEM_MAX = 1500;
const inflight = new Map(); // une peticiones simultáneas al mismo origen

function memSet(key, entry) {
  if (mem.size >= MEM_MAX && !mem.has(key)) mem.delete(mem.keys().next().value);
  mem.set(key, entry);
}

// 13-12 (se acabaron las 100.000 escrituras gratis de D1 del día): en la verificación (verify.js) cada fuente guardaba
// su «no lo tengo» de 1–2 días por título (~5 escrituras por título, ~25.000 al día). Esa verificación vuelve a pasar
// por el título recién a los 7 días, así que esas claves cortas nunca se reusaban: con `lean`, lo que es fresco 3 días
// o menos queda solo en la memoria de la instancia (0 escrituras). Lo largo (mapeos a TMDB, códigos de video, REGLA 6)
// se sigue guardando. Fuera de la verificación (play, fichas) todo se guarda como siempre
const LEAN_MS = 3 * 24 * 3600 * 1000;

export function createCache(db, ctx, { lean = false } = {}) {
  async function get(key) {
    const now = Date.now();
    const m = mem.get(key);
    if (m && m.expires > now) return m;
    const row = await db.prepare('SELECT value, fresh, expires FROM kv WHERE key = ?').bind(key).first();
    if (!row || row.expires <= now) return null;
    const entry = { value: JSON.parse(row.value), fresh: row.fresh, expires: row.expires };
    memSet(key, entry);
    return entry;
  }

  // freshMs: tiempo en que el dato es fresco. keepMs: cuánto se puede servir "viejo" mientras se refresca.
  async function set(key, value, freshMs, keepMs = freshMs) {
    const now = Date.now();
    const entry = { value, fresh: now + freshMs, expires: now + Math.max(freshMs, keepMs) };
    memSet(key, entry);
    if (lean && freshMs <= LEAN_MS) return;
    await db
      .prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)')
      .bind(key, JSON.stringify(value), entry.fresh, entry.expires)
      .run();
  }

  async function del(key) {
    mem.delete(key);
    await db.prepare('DELETE FROM kv WHERE key = ?').bind(key).run();
  }

  function refresh(key, freshMs, keepMs, fn) {
    if (inflight.has(key)) return inflight.get(key);
    const p = (async () => {
      const value = await fn();
      await set(key, value, freshMs, keepMs);
      return value;
    })().finally(() => inflight.delete(key));
    inflight.set(key, p);
    return p;
  }

  // Stale-while-revalidate: responde al instante con lo guardado y refresca en segundo plano.
  // 22-11 (el usuario: «odio eso de guardar 7 días; debe funcionar siempre todo instantáneo»): lo guardado NO vence
  // (antes a los 7 días se borraba y la siguiente petición esperaba al origen); todas estas claves dependen del
  // catálogo (filas, fichas, ids de las fuentes), así que no crecen sin fin
  async function swr(key, freshMs, fn, keepMs = 10 * 365 * 24 * 3600 * 1000) {
    const entry = await get(key);
    if (entry) {
      if (Date.now() > entry.fresh) ctx.waitUntil(refresh(key, freshMs, keepMs, fn).catch(() => {}));
      return entry.value;
    }
    return refresh(key, freshMs, keepMs, fn);
  }

  // Varias claves con UNA consulta (22-11, fichas por adelantado): lo que esté en memoria no se lee; el resto en 1 SELECT
  async function getMany(keys) {
    const now = Date.now();
    const out = new Map();
    const miss = [];
    for (const k of keys) {
      const m = mem.get(k);
      if (m && m.expires > now) out.set(k, m); else miss.push(k);
    }
    if (miss.length) {
      const { results } = await db.prepare(`SELECT key, value, fresh, expires FROM kv WHERE key IN (${miss.map(() => '?').join(',')})`).bind(...miss).all();
      for (const row of results || []) {
        if (row.expires <= now) continue;
        const entry = { value: JSON.parse(row.value), fresh: row.fresh, expires: row.expires };
        memSet(row.key, entry);
        out.set(row.key, entry);
      }
    }
    return out;
  }

  // Varias claves con UNA consulta (27-12, mas.js): [[clave, valor], …]
  async function setMany(list, freshMs, keepMs = freshMs) {
    const now = Date.now();
    const fresh = now + freshMs, expires = now + Math.max(freshMs, keepMs);
    for (const [key, value] of list) memSet(key, { value, fresh, expires });
    await db
      .prepare("INSERT OR REPLACE INTO kv (key, value, fresh, expires) SELECT json_extract(value, '$[0]'), json_extract(value, '$[1]'), ?, ? FROM json_each(?)")
      .bind(fresh, expires, JSON.stringify(list.map(([key, value]) => [key, JSON.stringify(value)])))
      .run();
  }

  return { get, set, del, swr, getMany, setMany };
}

// Hash corto y estable (para claves y para no exponer tokens)
export async function sha1(input) {
  const data = typeof input === 'string' ? new TextEncoder().encode(input) : input;
  const buf = await crypto.subtle.digest('SHA-1', data);
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

// Huella (ETag) de un texto: FNV-1a de 32 bits dos veces (con semillas distintas), 16 hex, rápido (~46 KB en < 1 ms) y
// sin async. Sale del contenido: es la misma en todas las instancias de Cloudflare
export function etagOf(text) {
  let a = 0x811c9dc5, b = 0x9747b28c;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    a = Math.imul(a ^ ch, 16777619);
    b = Math.imul(b ^ ch, 0x5bd1e995);
  }
  const hex = (n) => (n >>> 0).toString(16).padStart(8, '0');
  return `W/"${hex(a)}${hex(b)}"`;
}

// ¿La app ya tiene esta misma respuesta? (If-None-Match). Cloudflare puede volver «débil» la huella al comprimir,
// por eso se compara sin el «W/»
export function sameEtag(req, etag) {
  const inm = req.headers.get('if-none-match');
  if (!inm) return false;
  const strip = (t) => String(t || '').replace(/^W\//, '').trim();
  return inm.split(',').some((t) => strip(t) === strip(etag));
}
