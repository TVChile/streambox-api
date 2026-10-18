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
import { normalize } from './text.js';

export const LIVE_MIN_RESULTS = 8; // con menos resultados locales, se busca en vivo
const LIVE_MIN_CHARS = 3; // no se busca en vivo por cada letra que se escribe
const LIVE_TIMEOUT_MS = 4000;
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
  const fromCinemeta = types.map((t) =>
    Promise.race([
      cinemetaPage(c, t, 'top', 0, `search=${term}`),
      new Promise((_, reject) => setTimeout(() => reject(new Error('tiempo de espera agotado')), LIVE_TIMEOUT_MS)),
    ]),
  );
  const fromTmdb = [
    Promise.race([
      tmdbSearch(c, text, types),
      new Promise((_, reject) => setTimeout(() => reject(new Error('tiempo de espera agotado')), LIVE_TIMEOUT_MS)),
    ]),
  ];
  const settled = async (list) => (await Promise.allSettled(list)).flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  const [source, cinemetaAll, tmdbAll] = await Promise.all([settled(fromSources), settled(fromCinemeta), settled(fromTmdb)]);

  // De TMDB (nombres en latino) y Cinemeta, solo lo que alguna fuente sin límite tiene (los primeros
  // CHECK_TOP, en paralelo). TMDB va primero: sus títulos son los mismos que muestran las fichas.
  const inSource = new Set(source.map((i) => `${i.type}:${i.id}`));
  const free = pools.filter((p) => !c.cfg.playLimitedAddons.includes(p.id));
  const seenCand = new Set(inSource);
  const candidates = [...tmdbAll, ...cinemetaAll]
    .filter((i) => /^tt\d+$/.test(i.id) && !seenCand.has(`${i.type}:${i.id}`) && seenCand.add(`${i.type}:${i.id}`))
    .slice(0, CHECK_TOP);
  const checks = free.length ? await Promise.all(candidates.map((i) => hasLinks(c, free, i))) : [];
  const cinemeta = candidates.filter((_, k) => checks[k]);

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
  memo.set(key, { at: Date.now(), items });
  return items;
}
