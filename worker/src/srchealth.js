// Fuentes que se suspenden solas (02-12, pedido del usuario tras «Operación Cachorro»: «deberían suspenderse solas las
// fuentes que demuestren que no funcionan en varios títulos distintos… pero que sea falla de tipo 404 o que cayó, no
// por internet»).
//
// La app avisa (en /seen) qué fuente falló DE VERDAD en ese título: el servidor respondió 4xx/5xx (salvo 429), no
// existe, rechazó la conexión o entregó una página en vez de video; nunca por falta de internet ni por demoras (eso lo
// decide la app y solo avisa si el equipo tiene internet). Aquí se cuentan TÍTULOS DISTINTOS (los episodios de una
// serie cuentan como uno): con FAILS_TO_SUSPEND en WINDOW_MS sin ningún éxito de esa fuente entremedio, queda
// suspendida SUSPEND_MS: no cuenta para mostrar títulos (verify.js) ni se ofrece al reproducir (se suma a `disabled`).
// Un éxito de la fuente borra su cuenta. Al suspender, los títulos visibles se vuelven a verificar sin ella (así se
// ocultan los que solo tenía esa fuente, REGLA 2). Pasado el plazo vuelve a probarse; si falla otra vez, otra vez.
//
// Consumo: todo en UNA clave de kv (`srchealth`), en memoria 60 s por instancia (1 lectura por minuto); 1 escritura
// solo cuando cambia algo (una falla nueva o un éxito que borra fallas). Al suspender, 1 UPDATE de los títulos.

const TRUSTED = 8e15; // = TRUSTED de verify.js (sin importarlo: verify.js importa este archivo)

const KEY = 'srchealth';
export const FAILS_TO_SUSPEND = 5; // títulos distintos
const WINDOW_MS = 7 * 24 * 3600 * 1000;
const SUSPEND_MS = 7 * 24 * 3600 * 1000;
const MEMO_MS = 60 * 1000;
// Nunca se suspenden: Mi fuente (lo propio del usuario, REGLA 5), Nuve+ (tiene su propio descanso, REGLA 4) y Telegram
const EXEMPT = new Set(['mifuente', 'app.nuvehub.plus', 'telegram']);
const VALID = /^[\w.#+-]{1,60}$/;

let memo = null; // { at, data }

async function load(c) {
  if (memo && Date.now() - memo.at < MEMO_MS) return memo.data;
  const data = (await c.cache.live(KEY).catch(() => null))?.value || {};
  memo = { at: Date.now(), data };
  return data;
}

async function save(c, data) {
  memo = { at: Date.now(), data };
  await c.cache.set(KEY, data, 10 * 365 * 24 * 3600 * 1000);
}

/** Fuentes suspendidas ahora (Set de ids). */
export async function suspendedIds(c) {
  const data = await load(c).catch(() => ({}));
  const now = Date.now();
  return new Set(Object.entries(data).filter(([, s]) => s.until > now).map(([id]) => id));
}

/** Para /v1/status: estado de cada fuente con fallas o suspendida. */
export async function healthStatus(c) {
  const data = await load(c).catch(() => ({}));
  const now = Date.now();
  return Object.fromEntries(
    Object.entries(data).map(([id, s]) => [
      id,
      {
        suspendida: s.until > now ? new Date(s.until).toISOString() : null,
        fallas: Object.keys(s.f || {}).length,
        titulos: Object.keys(s.f || {}).slice(0, 10),
        vecesSuspendida: s.n || 0,
      },
    ]),
  );
}

/**
 * La app informa: `worked` = fuente que reprodujo, `broken` = fuentes que fallaron de verdad en `titleId` (sin episodio).
 * Devuelve las fuentes que quedaron suspendidas con este aviso.
 */
export async function reportHealth(c, titleId, { worked, broken = [] }) {
  const data = structuredClone(await load(c));
  const now = Date.now();
  let changed = false;
  const fresh = [];
  if (worked && VALID.test(worked) && data[worked]?.f && Object.keys(data[worked].f).length) {
    data[worked].f = {};
    changed = true;
  }
  for (const id of new Set(broken)) {
    if (!VALID.test(id) || EXEMPT.has(id) || id === worked) continue;
    const s = (data[id] ||= { f: {}, until: 0, n: 0 });
    s.f ||= {};
    if (s.until > now) continue; // ya suspendida
    for (const [t, at] of Object.entries(s.f)) if (now - at > WINDOW_MS) delete s.f[t];
    if (s.f[titleId]) continue; // mismo título: no suma
    s.f[titleId] = now;
    changed = true;
    if (Object.keys(s.f).length >= FAILS_TO_SUSPEND) {
      s.until = now + SUSPEND_MS;
      s.n = (s.n || 0) + 1;
      s.last = Object.keys(s.f);
      s.f = {};
      fresh.push(id);
    }
  }
  if (!changed) return [];
  await save(c, data);
  if (fresh.length) {
    console.log('[fuentes] suspendida(s) 7 días por fallar en varios títulos:', fresh.join(', '));
    // Lo visible (salvo lo de confianza de Nuve+) se vuelve a verificar ya, sin las suspendidas: lo que solo tenían
    // ellas se oculta. Es el mismo trabajo que la verificación hace igual cada 7 días, adelantado
    await c.db.prepare('UPDATE titles SET checked = 0 WHERE ok = 1 AND checked > 0 AND checked < ?').bind(TRUSTED).run().catch(() => {});
  }
  return fresh;
}
