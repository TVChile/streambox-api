// Títulos sin ningún enlace que funcione: la fuente los sigue listando, pero al reproducir todos fallan
// (archivo borrado, servidor caído). No se muestran en la búsqueda ni en las filas hasta DEAD_MS después;
// entonces vuelven a aparecer y, si siguen sin funcionar, el próximo play los marca otra vez.
// Se guardan todos en UNA fila de kv ({ "tipo:id": hasta }): cada instancia la lee como mucho cada
// RELOAD_MS (1 lectura) y se escribe solo al marcar uno nuevo (1 escritura).
const KEY = 'dead_titles';
const DEAD_MS = 3 * 24 * 3600 * 1000;
const RELOAD_MS = 10 * 60 * 1000;
const MAX = 5000;
let local = { at: 0, map: {} };

async function load(c, force = false) {
  if (!force && Date.now() - local.at < RELOAD_MS) return local.map;
  const row = await c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(KEY).first();
  local = { at: Date.now(), map: row ? JSON.parse(row.value) : {} };
  return local.map;
}

export async function isDead(c, type, id) {
  return ((await load(c))[`${type}:${id}`] || 0) > Date.now();
}

// Quita de una lista los títulos marcados (búsqueda, filas)
export async function alive(c, items) {
  if (!items?.length) return items || [];
  const map = await load(c);
  const now = Date.now();
  return items.filter((i) => !((map[`${i.type}:${i.id}`] || 0) > now));
}

export async function markDead(c, type, id) {
  const map = { ...(await load(c, true)) };
  const now = Date.now();
  for (const [k, until] of Object.entries(map)) if (until <= now) delete map[k];
  const keys = Object.keys(map);
  if (keys.length >= MAX) delete map[keys[0]];
  map[`${type}:${id}`] = now + DEAD_MS;
  local = { at: now, map };
  await c.db
    .prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)')
    .bind(KEY, JSON.stringify(map), now + DEAD_MS, now + 30 * DEAD_MS)
    .run();
}

// Volvió a funcionar (un play lo encontró): se quita la marca (solo si la tenía: sin escrituras de más)
export async function markAlive(c, type, id) {
  if (!(await isDead(c, type, id))) return;
  const map = { ...(await load(c, true)) };
  delete map[`${type}:${id}`];
  local = { at: Date.now(), map };
  await c.db.prepare('UPDATE kv SET value = ? WHERE key = ?').bind(JSON.stringify(map), KEY).run();
}
