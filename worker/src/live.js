// Búsqueda en vivo, como Stremio: si el índice local encuentra poco, se pregunta en el momento a Cinemeta
// (conoce todo IMDb) y a los buscadores de las fuentes (Addon Latam: nombres en español y lo que tiene).
//   - Lo que devuelve una fuente se suma al catálogo (la fuente lo tiene): desde ahí lo encuentra también el
//     buscador inteligente y sale en las filas.
//   - TMDB en latino (si hay TMDB_API_KEY): encuentra por el nombre en español que muestran las fichas
//     (ej. «El conejo de peluche»), aunque Wikidata no lo tenga. Sus 4 primeros se traducen a IMDb.
//   - Lo de Cinemeta y TMDB solo se muestra si una fuente sin límite de reproducciones (Addon Latam) tiene enlaces
//     para ese título: se le pide su lista (no cuenta como reproducción) para los primeros CHECK_TOP, en
//     paralelo. Los que tienen entran al catálogo; los demás no se muestran (no hay nada que ver).
// Coste por búsqueda nueva: hasta 2 subpeticiones a Cinemeta + 2 por fuente con buscador + 1+4 a TMDB +
// CHECK_TOP listas,
// en paralelo y con tope de LIVE_TIMEOUT_MS. Resultados y disponibilidad en memoria (sin escribir en D1 por
// búsqueda); solo se escriben los títulos nuevos que alguna fuente tiene.
import { fetchJson, getPools } from './accounts.js';
import { addTitles, cinemetaPage, searchCatalogs, tmdbGet, toItem } from './catalog.js';
import { normalize, STOP } from './text.js';
import { alive, isDead } from './dead.js';

export const LIVE_MIN_RESULTS = 8; // con menos resultados locales, se busca en vivo
const LIVE_MIN_CHARS = 3; // no se busca en vivo por cada letra que se escribe
const LIVE_TIMEOUT_MS = 3000; // por consulta
const LIVE_DEADLINE_MS = 5000; // tope de toda la búsqueda en vivo
const MEMO_MS = 30 * 60 * 1000;
const MEMO_MAX = 300;
const memo = new Map();
const CHECK_TOP = 6; // resultados de Cinemeta/TMDB que se comprueban por búsqueda
const TMDB_TOP = 4;

// TMDB en latino → títulos con id de IMDb (1 búsqueda + 1 consulta de ids por resultado, en paralelo)
async function tmdbSearch(c, text, types) {
  if (!c.cfg.tmdbKey) return [];
  const data = await tmdbGet(c, '/search/multi', { query: text, language: c.cfg.tmdbLang, include_adult: 'false' });
  const kinds = { movie: 'movie', tv: 'series' };
  const top = (data?.results || []).filter((r) => types.includes(kinds[r.media_type])).slice(0, TMDB_TOP);
  const items = await Promise.all(
    top.map(async (r) => {
      const ids = await tmdbGet(c, `/${r.media_type}/${r.id}/external_ids`, {});
      if (!/^tt\d+$/.test(ids?.imdb_id || '')) return null;
      const year = Number(String(r.release_date || r.first_air_date || '').slice(0, 4)) || null;
      return { id: ids.imdb_id, type: kinds[r.media_type], title: r.title || r.name, year, poster: r.poster_path ? `https://image.tmdb.org/t/p/w342${r.poster_path}` : null };
    }),
  );
  return items.filter(Boolean);
}
const AVAIL_MS = 6 * 3600 * 1000;
const avail = new Map(); // "tipo:id" -> { at, ok }: ¿alguna fuente tiene enlaces? (memoria de la instancia)

// ¿Alguna fuente sin límite tiene enlaces para este título? (en series, el 1.er episodio)
async function hasLinks(c, pools, item) {
  const key = `${item.type}:${item.id}`;
  const hit = avail.get(key);
  if (hit && Date.now() - hit.at < AVAIL_MS) return hit.ok;
  if (await isDead(c, item.type, item.id)) return false; // listado, pero sus enlaces no funcionan (dead.js)
  const streamId = item.type === 'series' ? `${item.id}:1:1` : item.id;
  let ok = false;
  for (const pool of pools.filter((p) => p.supports('stream', item.type, item.id))) {
    const account = pool.accounts.find((a) => a.available);
    if (!account) continue;
    try {
      // Directo, sin pasar por el contador de fallos de la cuenta: unas consultas lentas aquí no deben
      // pausar la fuente (es el respaldo de los play)
      const data = await fetchJson(`${account.baseUrl}/stream/${item.type}/${encodeURIComponent(streamId)}.json`, LIVE_TIMEOUT_MS);
      if ((data.streams || []).some((s) => s.url)) {
        ok = true;
        break;
      }
    } catch {
      // esa fuente no respondió: se prueba la siguiente
    }
  }
  if (avail.size >= 2000) avail.delete(avail.keys().next().value);
  avail.set(key, { at: Date.now(), ok });
  return ok;
}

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
  // Cada resultado de TMDB/Cinemeta se comprueba apenas llega (sin esperar a los demás buscadores), y todo
  // tiene un tope común de LIVE_DEADLINE_MS: lo que no llegó a tiempo no se muestra en esta búsqueda.
  const free = pools.filter((p) => !c.cfg.playLimitedAddons.includes(p.id));
  const claimed = new Set();
  const checkAll = (list, max) =>
    Promise.all(
      list
        .filter((i) => /^tt\d+$/.test(i.id) && !claimed.has(`${i.type}:${i.id}`) && claimed.add(`${i.type}:${i.id}`))
        .slice(0, max)
        .map(async (i) => (free.length && (await hasLinks(c, free, i)) ? i : null)),
    );
  const within = (p) => Promise.race([p, new Promise((_, reject) => setTimeout(() => reject(new Error('tiempo de espera agotado')), LIVE_TIMEOUT_MS))]);
  // TMDB primero (sus títulos son los mismos que muestran las fichas): hasta 4; Cinemeta: hasta 3
  const tmdbChecked = within(tmdbSearch(c, text, types)).then((list) => checkAll(list, TMDB_TOP));
  const cineChecked = Promise.allSettled(types.map((t) => within(cinemetaPage(c, t, 'top', 0, `search=${term}`)))).then((r) =>
    checkAll(r.flatMap((x) => (x.status === 'fulfilled' ? x.value : [])), CHECK_TOP - TMDB_TOP + 1),
  );
  const settled = async (list) => (await Promise.allSettled(list)).flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  let cut = false; // si el tope cortó algo, el resultado se recuerda poco tiempo (está incompleto)
  const deadline = new Promise((r) => setTimeout(r, LIVE_DEADLINE_MS));
  const capped = (p) => Promise.race([p.catch(() => []), deadline.then(() => ((cut = true), []))]);
  const [sourceAll, tmdbOk, cineOk] = await Promise.all([capped(settled(fromSources)), capped(tmdbChecked), capped(cineChecked)]);
  const source = await alive(c, sourceAll); // lo que la fuente encontró, menos lo que ya se sabe caído
  const inSource = new Set(source.map((i) => `${i.type}:${i.id}`));
  const cinemeta = [...tmdbOk, ...cineOk].filter((i) => i && !inSource.has(`${i.type}:${i.id}`));

  // Lo que tiene una fuente entra al catálogo (en segundo plano: el usuario no espera por las escrituras)
  if (source.length || cinemeta.length) c.ctx.waitUntil(addTitles(c, [...source, ...cinemeta]).catch(() => {}));

  // Primero lo que encontraron las fuentes, luego lo de Cinemeta que alguna tiene; sin repetidos
  const seen = new Set();
  const items = [...source, ...cinemeta].filter((i) => {
    const k = `${i.type}:${i.id}`;
    if (seen.has(k)) return false;
    seen.add(k);
    return true;
  });
  if (memo.size >= MEMO_MAX) memo.delete(memo.keys().next().value);
  memo.set(key, { at: Date.now() - (cut ? MEMO_MS - 2 * 60000 : 0), items });
  return items;
}

// ---------- Orden final ----------
// Lo del índice y lo de la búsqueda en vivo juntos, ordenados por cuánto se parece cada título a lo buscado:
// título exacto, luego que empieza igual, luego con todas las palabras, luego con algunas. A igual parecido
// se mantiene el orden de llegada (el del índice ya pondera la popularidad).
export function rankByTitle(q, items) {
  const nq = normalize(q);
  const words = nq.split(' ').filter((w) => w && !STOP.has(w));
  const score = (title) => {
    const t = normalize(title);
    if (!t || !nq) return 0;
    if (t === nq) return 100;
    if (t.startsWith(`${nq} `) || t.startsWith(nq)) return 90;
    if (t.includes(nq)) return 80;
    const tw = t.split(' ');
    const hits = words.filter((w) => tw.some((x) => x === w || (w.length >= 3 && x.startsWith(w)))).length;
    if (words.length && hits === words.length) return 60 + Math.min(10, 10 * (words.length / tw.length));
    return words.length ? 50 * (hits / words.length) : 0;
  };
  return items
    .map((it, i) => ({ it, i, s: score(it.title) }))
    .sort((a, b) => b.s - a.s || a.i - b.i)
    .map((x) => x.it);
}
