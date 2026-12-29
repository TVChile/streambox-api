// Calces de subtítulos de afuera, compartidos entre todos los equipos (29-12).
//
// La app calza sola un subtítulo escuchando ~100 s del video (VoiceNet/SubSync en el equipo: sin servicios con límite diario,
// pedido del usuario: «no debería depender de ello»). El resultado (qué subtítulo, velocidad y desfase) sirve igual para la
// misma copia del video en cualquier equipo: se guarda para siempre y los demás no escuchan nada.
//
// Consumo: 1 lectura de kv al elegir un idioma que este equipo no ha calzado; 1 lectura y 1 escritura por calce nuevo.
const FOREVER = 100 * 365 * 24 * 3600 * 1000;
const okKey = (k) => typeof k === 'string' && /^(movie\/tt\d+|series\/tt\d+:\d+:\d+)\|[^|]{1,80}\|\d{2,6}$/.test(k);
const num = (x, a, b) => typeof x === 'number' && x >= a && x <= b;

// ?k=<título>|<fuente>|<segundos> → { fits: { es: [url, velocidad, desfase], en: … } }
// Hasta la 1.9.544 (29-12) un equipo podía confirmar y compartir una hora equivocada (escuchando solo lo que iba sonando): esos
// calces («subfit2:») no se usan más. Todos leen los nuevos; solo guardan las versiones que mandan v=3
export async function subfitGet(c, q) {
  const k = q.get('k');
  if (!okKey(k)) return { error: true };
  if (!(q.get('v') >= 2)) return { fits: {} };
  const e = await c.cache.get(`subfit3:${k}`).catch(() => null);
  return { fits: e?.value || {} };
}

// { k, lang, u, r, o }
export async function subfitPost(c, b, q) {
  if (!(q.get('v') >= 3)) return { ok: true, old: true };
  if (!okKey(b?.k) || !['es', 'en'].includes(b.lang) || typeof b.u !== 'string' || b.u.length > 300 || !/^https:\/\/[a-z0-9.-]+\.strem\.io\//.test(b.u) || !num(b.r, 0.9, 1.1) || !num(b.o, -120, 120)) return { ok: false, error: 'bad_request' };
  const key = `subfit3:${b.k}`;
  const was = (await c.cache.get(key).catch(() => null))?.value || {};
  const p = was[b.lang];
  if (p && p[0] === b.u && Math.abs(p[2] - b.o) < 0.5) return { ok: true, same: true };
  await c.cache.set(key, { ...was, [b.lang]: [b.u, b.r, b.o] }, FOREVER);
  return { ok: true };
}
