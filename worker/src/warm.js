import { chileDay, DAILY_KEY } from './daily.js';
// Fichas listas de antemano (22-11, el usuario: «igual demora harto en abrir una ficha; quiero 0 % cuellos de botella»).
// Los reportes de la app mostraron que casi todo el tiempo de abrir una ficha era la API armándola en el momento
// (1–10 s: Cinemeta, TMDB, episodios, sugerencias) cuando no estaba guardada. Ahora el cron las arma antes de que
// alguien las abra: primero las de las filas del inicio (cada 6 h), después todo el catálogo que se puede ver, en
// orden (type, id). Cada ficha se arma en una llamada del Worker a sí mismo (SELF, con su propio cupo de 50
// subpeticiones): la ficha + sus sugerencias (related.js) quedan guardadas para siempre (se renuevan de fondo).
//
// Consumo por vuelta del cron (cada 5 min): hasta LOOK lecturas de kv por clave para ver qué falta + hasta PER_RUN
// llamadas a sí mismo (cada una: ~5–30 subpeticiones a Cinemeta/TMDB y 2–4 escrituras, UNA vez por título) + 1
// escritura del estado. Con todo armado: solo las lecturas de LOOK títulos por vuelta.
import { fichaNeedsWork, getDetails } from './catalog.js';
import { relatedFor } from './related.js';

const PER_RUN = 4;
const LOOK = 24;

// Lo que hace cada llamada interna (/v1/internal/warm): arma y guarda la ficha y sus sugerencias
export async function warmOne(c, type, id) {
  const d = await getDetails(c, type, id);
  if (!d) return { ok: false };
  const rel = await relatedFor(c, type, id, d.genres || []).catch(() => []);
  return { ok: true, related: rel.length };
}

async function missing(c, type, id) {
  const [meta, rel] = await Promise.all([c.cache.get(`meta:es5:${type}:${id}`).catch(() => null), c.cache.get(`related3:${type}:${id}`).catch(() => null)]);
  // Sugerencias guardadas antes del 22-11 (solo la lista, sin las candidatas de TMDB): también se rearman
  if (!meta || !rel || Array.isArray(rel.value)) return 'falta';
  // 12-12: la ficha con algo sin traducir o de una versión vieja: al pedirla, getDetails la traduce / rearma de fondo,
  // así nadie la ve en inglés (antes se arreglaba recién cuando la abría alguien). Una vez por vuelta del catálogo
  return fichaNeedsWork(type, id, meta.value) ? 'arreglar' : null;
}
// 12-12: como mucho 2 «arreglar» por vuelta: nunca le quitan el turno a las fichas que faltan armar (las demás, en la
// vuelta siguiente del catálogo; las de las filas del inicio, a las 6 h)
const FIX_PER_RUN = 2;

export async function warmStep(c, state, perRun = PER_RUN) {
  const self = c.env.SELF;
  const secret = c.env.INTERNAL_KEY;
  if (!self || !secret) return { skipped: 'sin SELF' };
  const st = state.warm ? JSON.parse(state.warm) : {};
  st.home ||= []; st.homeAt ||= 0; st.cursor ||= '';
  const before = JSON.stringify(st);
  if (Date.now() - st.homeAt > 6 * 3600 * 1000) {
    // 02-12: también las filas del tema del día (daily.js), que ya están guardadas (0 lecturas extra si no hay)
    const [home, day] = await Promise.all([
      c.cache.get('home5:20').then((e) => e?.value || []).catch(() => []),
      c.cache.get(`${DAILY_KEY}${chileDay()}`).then((e) => e?.value || []).catch(() => []),
    ]);
    home.push(...day);
    st.home = [...new Set(home.flatMap((r) => (r.items || []).filter((i) => /^tt\d+$/.test(i.id)).map((i) => `${i.type}:${i.id}`)))];
    st.homeAt = Date.now();
  }
  const look = st.home.splice(0, LOOK).map((k) => ({ k }));
  const cur0 = st.cursor;
  if (look.length < LOOK) {
    // titles es WITHOUT ROWID: se recorre por su clave (type, id)
    const [ct, ci] = st.cursor ? st.cursor.split('|') : ['', ''];
    const { results = [] } = await c.db
      .prepare('SELECT type, id FROM titles WHERE (type, id) > (?, ?) AND ok = 1 ORDER BY type, id LIMIT ?')
      .bind(ct, ci, LOOK - look.length)
      .all()
      .catch(() => ({ results: [] }));
    for (const r of results) { st.cursor = `${r.type}|${r.id}`; if (/^tt\d+$/.test(r.id)) look.push({ k: `${r.type}:${r.id}`, cur: st.cursor }); }
    if (!results.length) st.cursor = ''; // vuelta completa: empieza de nuevo (las nuevas del catálogo entran ahí)
  }
  const todo = [];
  let i = 0, fixes = 0;
  for (; i < look.length && todo.length < perRun; i++) {
    const [type, id] = look[i].k.split(':');
    const why = await missing(c, type, id);
    if (why === 'falta' || (why === 'arreglar' && fixes++ < FIX_PER_RUN)) todo.push({ type, id });
  }
  // 09-12 (el usuario: «busca los cuellos de botella al abrir fichas»): lo que no alcanzó a revisarse en esta vuelta
  // (había más de perRun sin armar) ya NO se salta: vuelve a la fila o el recorrido sigue desde ahí. Antes se perdía y
  // ~8 % de los títulos de la búsqueda quedaban sin ficha armada (la app esperaba 2–4 s a que la API la armara)
  if (i < look.length) {
    const rest = look.slice(i);
    st.home.unshift(...rest.filter((x) => !x.cur).map((x) => x.k));
    const lastDone = look.slice(0, i).reverse().find((x) => x.cur);
    if (rest.some((x) => x.cur)) st.cursor = lastDone ? lastDone.cur : cur0;
  }
  const res = await Promise.all(todo.map(({ type, id }) => self.fetch('https://self/v1/internal/warm', {
    method: 'POST',
    headers: { 'x-internal-key': secret, 'content-type': 'application/json' },
    body: JSON.stringify({ type, id }),
  }).then((r) => (r.ok ? r.json() : { ok: false })).catch(() => ({ ok: false }))));
  if (JSON.stringify(st) !== before) await c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('warm', ?)").bind(JSON.stringify(st)).run();
  if (!todo.length) return look.length ? { revisadas: look.length } : { skipped: 'nada' };
  return { armadas: res.filter((r) => r.ok).length, de: todo.length, revisadas: look.length };
}
