// Búsqueda en vivo, como Stremio: si el índice local encuentra poco, se pregunta en el momento a Cinemeta
// (conoce todo IMDb), a TMDB en latino (encuentra por el nombre en español que muestran las fichas) y a los
// buscadores de las fuentes (Addon Latam: nombres en español y lo que tiene).
//   - Solo se muestra lo que se puede reproducir: cada candidato sin verificar se verifica ahora mismo, en
//     paralelo (verify.js, llamadas del Worker a sí mismo). Lo que funciona entra al catálogo; lo demás no se
//     muestra. Lo que encuentra el buscador de Nuve+ entra directo (sus enlaces siempre funcionan). Nunca se
//     gastan reproducciones ni se le pide a Nuve+ nada más que la búsqueda.
// Coste por búsqueda nueva: hasta 2 subpeticiones a Cinemeta + 2 por fuente con buscador + 1+4 a TMDB + hasta
// 6 llamadas de verificación (cada una con su propio cupo), con tope de LIVE_DEADLINE_MS para las búsquedas.
// Resultados en memoria; en D1 solo se escriben los títulos nuevos que funcionan y su verificación.
import { getPools } from './accounts.js';
import { addTitles, cinemetaPage, searchCatalogs, tmdbGet, toItem } from './catalog.js';
import { normalize, STOP } from './text.js';
import { isTrusted, playable, statuses, trust, verifyMany } from './verify.js';

export const LIVE_MIN_RESULTS = 8; // con menos resultados locales, se busca en vivo
const LIVE_MIN_CHARS = 3; // no se busca en vivo por cada letra que se escribe
const LIVE_TIMEOUT_MS = 3000; // por consulta
const LIVE_DEADLINE_MS = 5000; // tope de toda la búsqueda en vivo
const MEMO_MS = 30 * 60 * 1000;
const MEMO_MAX = 300;
const memo = new Map();
const CHECK_TOP = 6; // resultados de Cinemeta que se consideran por búsqueda
const MAX_VERIFY = 20; // títulos sin verificar que se verifican por búsqueda (10 llamadas en paralelo)
export const VERIFY_WAIT_MS = 3500; // lo que no se confirma en este tiempo no se muestra en esta búsqueda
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
export async function liveSearch(c, q, type) {
  const text = String(q || '').trim();
  if (normalize(text).replace(/\s/g, '').length < LIVE_MIN_CHARS) return [];
  const key = `${type || ''}|${normalize(text)}`;
  const hit = memo.get(key);
  if (hit && Date.now() - hit.at < MEMO_MS) return playable(c, hit.items); // un play pudo marcar alguno caído

  const types = type ? [type] : ['movie', 'series'];
  const term = encodeURIComponent(text);
  const pools = (await getPools(c)).filter((p) => p.available);
  const fromSources = pools.flatMap((pool) =>
    searchCatalogs(pool)
      .filter((cat) => types.includes(cat.type))
      .map(async (cat) => {
        const { data } = await pool.request(`/catalog/${cat.type}/${encodeURIComponent(cat.id)}/search=${term}.json`, undefined, LIVE_TIMEOUT_MS);
        const trusted = isTrusted(c, pool.id); // lo que encuentra Nuve+ se puede reproducir (verify.js)
        return (data.metas || []).filter((m) => m.id && m.name).map((m) => ({ ...toItem({ ...m, type: cat.type }), trusted }));
      }),
  );
  const within = (p) => Promise.race([p, new Promise((_, reject) => setTimeout(() => reject(new Error('tiempo de espera agotado')), LIVE_TIMEOUT_MS))]);
  const settled = async (list) => (await Promise.allSettled(list)).flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  let cut = false; // si el tope cortó algo, el resultado se recuerda poco tiempo (está incompleto)
  const deadline = new Promise((r) => setTimeout(r, LIVE_DEADLINE_MS));
  const capped = (p) => Promise.race([p.catch(() => []), deadline.then(() => ((cut = true), []))]);
  // Candidatos: lo que encontraron las fuentes, TMDB (sus títulos son los que muestran las fichas) y Cinemeta
  const [source, tmdb, cine] = await Promise.all([
    capped(settled(fromSources)),
    capped(within(tmdbSearch(c, text, types))),
    capped(settled(types.map((t) => within(cinemetaPage(c, t, 'top', 0, `search=${term}`))))),
  ]);
  const seen = new Set();
  const candidates = [...source, ...tmdb.slice(0, TMDB_TOP), ...cine.slice(0, CHECK_TOP)].filter((i) => {
    const k = `${i.type}:${i.id}`;
    if (seen.has(k) || !i.id || !i.title) return false;
    seen.add(k);
    return true;
  });
  // Solo se muestra lo que se puede reproducir: lo ya verificado al instante y el resto se verifica ahora, todo
  // en paralelo (verify.js). Lo que funciona entra al catálogo; lo que no, no se muestra.
  const sure = candidates.filter((i) => i.trusted);
  if (sure.length) {
    await addTitles(c, sure);
    await trust(c, sure);
  }
  const st = await statuses(c, candidates);
  const unknown = candidates.filter((i) => !i.trusted && !st.get(`${i.type}:${i.id}`)?.checked).slice(0, MAX_VERIFY);
  const verified = await verifyMany(c, unknown, { batch: 2, waitMs: VERIFY_WAIT_MS });
  if (verified.size < unknown.length) cut = true; // alguno se sigue verificando: se vuelve a buscar pronto
  const items = candidates.filter((i) => {
    const k = `${i.type}:${i.id}`;
    return i.trusted || (verified.has(k) ? verified.get(k) === 1 : st.get(k)?.ok === 1);
  }).map(({ trusted, ...i }) => i);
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
