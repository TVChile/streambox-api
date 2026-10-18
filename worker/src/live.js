// Búsqueda en vivo, como Stremio: si el índice local encuentra poco, se pregunta en el momento a Cinemeta
// (conoce todo IMDb) y a los buscadores de las fuentes (Addon Latam: nombres en español y lo que tiene).
//   - Lo que devuelve una fuente se suma al catálogo (la fuente lo tiene): desde ahí lo encuentra también el
//     buscador inteligente y sale en las filas.
//   - Lo de Cinemeta solo se muestra (puede que ninguna fuente lo tenga: se ve al abrir la ficha).
// Coste por búsqueda nueva: hasta 2 subpeticiones a Cinemeta + 2 por fuente con buscador, en paralelo y con
// tope de LIVE_TIMEOUT_MS. Resultados en memoria (sin escribir en D1 por búsqueda); solo se escriben los
// títulos nuevos de las fuentes.
import { getPools } from './accounts.js';
import { addTitles, cinemetaPage, searchCatalogs, toItem } from './catalog.js';
import { normalize } from './text.js';

export const LIVE_MIN_RESULTS = 8; // con menos resultados locales, se busca en vivo
const LIVE_MIN_CHARS = 3; // no se busca en vivo por cada letra que se escribe
const LIVE_TIMEOUT_MS = 4000;
const MEMO_MS = 30 * 60 * 1000;
const MEMO_MAX = 300;
const memo = new Map();

export async function liveSearch(c, q, type) {
  const text = String(q || '').trim();
  if (normalize(text).replace(/\s/g, '').length < LIVE_MIN_CHARS) return [];
  const key = `${type || ''}|${normalize(text)}`;
  const hit = memo.get(key);
  if (hit && Date.now() - hit.at < MEMO_MS) return hit.items;

  const types = type ? [type] : ['movie', 'series'];
  const term = encodeURIComponent(text);
  const pools = (await getPools(c)).filter((p) => p.available);
  const fromSources = pools.flatMap((pool) =>
    searchCatalogs(pool)
      .filter((cat) => types.includes(cat.type))
      .map(async (cat) => {
        const { data } = await pool.request(`/catalog/${cat.type}/${encodeURIComponent(cat.id)}/search=${term}.json`, undefined, LIVE_TIMEOUT_MS);
        return (data.metas || []).filter((m) => m.id && m.name).map((m) => toItem({ ...m, type: cat.type }));
      }),
  );
  const fromCinemeta = types.map((t) =>
    Promise.race([
      cinemetaPage(c, t, 'top', 0, `search=${term}`),
      new Promise((_, reject) => setTimeout(() => reject(new Error('tiempo de espera agotado')), LIVE_TIMEOUT_MS)),
    ]),
  );
  const settled = async (list) => (await Promise.allSettled(list)).flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  const [source, cinemeta] = await Promise.all([settled(fromSources), settled(fromCinemeta)]);

  // Lo de las fuentes entra al catálogo (en segundo plano: el usuario no espera por las escrituras)
  if (source.length) c.ctx.waitUntil(addTitles(c, source).catch(() => {}));

  // Primero lo que tienen las fuentes, luego Cinemeta; sin repetidos
  const seen = new Set();
  const items = [...source, ...cinemeta].filter((i) => {
    const k = `${i.type}:${i.id}`;
    if (seen.has(k)) return false;
    seen.add(k);
    return true;
  });
  if (memo.size >= MEMO_MAX) memo.delete(memo.keys().next().value);
  memo.set(key, { at: Date.now(), items });
  return items;
}
