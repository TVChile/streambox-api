// Copias en inglés de mejor imagen ya calzadas con la latina, compartidas entre todos los equipos (29-12, MixPrep de la app).
//
// Calzarlas cuesta bajar ~40 MB de sonido y varios segundos; el resultado (cuántos ms va corrida, o que no calza) sirve igual
// para las mismas dos copias en cualquier equipo: se guarda para siempre y los demás parten de una con la mejor imagen.
//
// Consumo: 1 lectura de kv por película que se prepara; 1 lectura y 1 escritura por copia nueva.
const FOREVER = 100 * 365 * 24 * 3600 * 1000;
const okKey = (k) => typeof k === 'string' && /^(movie\/tt\d+|series\/tt\d+:\d+:\d+)\|[^|]{1,80}\|\d{2,6}$/.test(k);

// ?k=movie/tt…|<fuente>|<segundos> → { fits: { "VidNest:<segundos>": "-127" | "no se parecen" } }
export async function mixfitGet(c, q) {
  const k = q.get('k');
  if (!okKey(k)) return { error: true };
  const e = await c.cache.get(`mixfit:${k}`).catch(() => null);
  return { fits: e?.value || {} };
}

// { k, id: "VidNest:6268", v: "-127" | por qué no calza }
export async function mixfitPost(c, b) {
  if (!okKey(b?.k) || typeof b.id !== 'string' || !/^[A-Za-z]{3,20}:\d{2,6}$/.test(b.id) || typeof b.v !== 'string' || !/^(-?\d{1,6}|[^<>{}"]{3,90})$/.test(b.v)) return { ok: false, error: 'bad_request' };
  if (/^-?\d+$/.test(b.v) && Math.abs(+b.v) > 60_000) return { ok: false, error: 'bad_request' };
  const key = `mixfit:${b.k}`;
  const was = (await c.cache.get(key).catch(() => null))?.value || {};
  if (was[b.id] === b.v) return { ok: true, same: true };
  const all = Object.entries({ ...was, [b.id]: b.v }).slice(-8);
  await c.cache.set(key, Object.fromEntries(all), FOREVER);
  return { ok: true };
}
