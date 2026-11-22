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

export function createCache(db, ctx) {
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

  return { get, set, del, swr };
}

// Hash corto y estable (para claves y para no exponer tokens)
export async function sha1(input) {
  const data = typeof input === 'string' ? new TextEncoder().encode(input) : input;
  const buf = await crypto.subtle.digest('SHA-1', data);
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
}
