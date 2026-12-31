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
import { fetchJson, getPools } from './accounts.js';
import { dbDown } from './dbguard.js';
import { addTitles, cinemetaPage, searchCatalogs, tmdbGet, toItem } from './catalog.js';
import { normalize, STOP } from './text.js';
import { isTrusted, playable, unreleased, QUICK_CHECK_MS, statuses, trust, verifyMany } from './verify.js';

export const LIVE_MIN_RESULTS = 8; // con menos resultados locales, se busca en vivo
const LIVE_MIN_CHARS = 3; // no se busca en vivo por cada letra que se escribe
const LIVE_TIMEOUT_MS = 3000; // por consulta
const LIVE_DEADLINE_MS = 5000; // tope de toda la búsqueda en vivo
const MEMO_MS = 30 * 60 * 1000;
const MEMO_MAX = 300;
const memo = new Map();
const CHECK_TOP = 6; // resultados de Cinemeta que se consideran por búsqueda
const MAX_VERIFY = 8; // títulos sin verificar que se verifican por grupo (fuentes, TMDB, Cinemeta), 4 llamadas cada uno
export const VERIFY_WAIT_MS = 5000; // lo que no se confirma en este tiempo no se muestra en esta búsqueda
const TMDB_TOP = 4;
const TMDB_MAX = 10; // con los que se parecen de verdad (sagas)

// TMDB en latino → títulos con id de IMDb (1 búsqueda + 1 consulta de ids por resultado, en paralelo)
async function tmdbSearch(c, text, types) {
  if (!c.cfg.tmdbKey) return [];
  const data = await tmdbGet(c, '/search/multi', { query: text, language: c.cfg.tmdbLang, include_adult: 'false' });
  const kinds = { movie: 'movie', tv: 'series' };
  // 20-11 (el usuario: buscando «mi pobre angelito» no salían todas): los 4 primeros y, además, los que se parecen de
  // verdad a lo buscado (una saga entera), hasta 10. 1 subpetición de ids por resultado
  const score = bestScorer(text);
  const all = (data?.results || []).filter((r) => types.includes(kinds[r.media_type]));
  const top = all.filter((r, i) => i < TMDB_TOP || score(r.title || r.name || '') >= 60 || score(r.original_title || r.original_name || '') >= 60).slice(0, TMDB_MAX);
  const items = await Promise.all(
    top.map(async (r) => {
      const ids = await tmdbGet(c, `/${r.media_type}/${r.id}/external_ids`, {});
      if (!/^tt\d+$/.test(ids?.imdb_id || '')) return null;
      const year = Number(String(r.release_date || r.first_air_date || '').slice(0, 4)) || null;
      return { id: ids.imdb_id, type: kinds[r.media_type], title: r.title || r.name, _es: true, year, poster: r.poster_path ? `https://image.tmdb.org/t/p/w342${r.poster_path}` : null };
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
  // Las sin límite (Addon Latam) se consultan directo, aunque estén en pausa por lentitud y sin sumar a su
  // contador de fallos: un buscador lento no debe dejar a la fuente fuera de los play. Las con límite, por su
  // cuenta disponible (respeta límites y cupos).
  const pools = (await getPools(c)).filter((p) => p.available || !c.cfg.playLimitedAddons.includes(p.id));
  const ask = async (pool, path) => {
    if (c.cfg.playLimitedAddons.includes(pool.id)) return (await pool.request(path, undefined, LIVE_TIMEOUT_MS)).data;
    const account = pool.accounts.find((a) => a.available) || pool.accounts.find((a) => a.manifest);
    return fetchJson(`${account.baseUrl}${path}`, LIVE_TIMEOUT_MS);
  };
  const fromSources = pools.flatMap((pool) =>
    searchCatalogs(pool)
      .filter((cat) => types.includes(cat.type))
      .map(async (cat) => {
        const data = await ask(pool, `/catalog/${cat.type}/${encodeURIComponent(cat.id)}/search=${term}.json`);
        const trusted = isTrusted(c, pool.id); // lo que encuentra Nuve+ se puede reproducir (verify.js)
        return (data.metas || []).filter((m) => m.id && m.name).map((m) => ({ ...toItem({ ...m, type: cat.type }), trusted }));
      }),
  );
  const within = (p) => Promise.race([p, new Promise((_, reject) => setTimeout(() => reject(new Error('tiempo de espera agotado')), LIVE_TIMEOUT_MS))]);
  const settled = async (list) => (await Promise.allSettled(list)).flatMap((r) => (r.status === 'fulfilled' ? r.value : []));
  let cut = false; // si el tope cortó algo, el resultado se recuerda poco tiempo (está incompleto)
  const deadline = new Promise((r) => setTimeout(r, LIVE_DEADLINE_MS));
  const capped = (p) => Promise.race([p.catch(() => []), deadline.then(() => ((cut = true), []))]);
  // Candidatos: lo que encontraron las fuentes, TMDB (sus títulos son los que muestran las fichas) y Cinemeta.
  // Solo se muestra lo que se puede reproducir: cada grupo se verifica apenas llega (sin esperar a los demás),
  // en paralelo (verify.js). Lo de Nuve+ entra directo; lo demás, si funciona. Lo que no, no se muestra.
  const seen = new Set();
  const accept = async (list) => {
    const fresh = list.filter((i) => {
      const k = `${i.type}:${i.id}`;
      if (seen.has(k) || !i.id || !i.title || unreleased(i)) return false;
      seen.add(k);
      return true;
    });
    const sure = fresh.filter((i) => i.trusted);
    if (sure.length) {
      // Si D1 no puede escribir (límite diario), se muestran igual
      await addTitles(c, sure).then(() => trust(c, sure)).catch(() => {});
    }
    const st = await statuses(c, fresh);
    // Sin D1 (31-12) no se verifica nada: solo lo que se podía ver al armar el índice
    const unknown = dbDown() ? [] : fresh.filter((i) => !i.trusted && !st.get(`${i.type}:${i.id}`)?.checked).slice(0, MAX_VERIFY);
    const verified = await verifyMany(c, unknown, { batch: 2, waitMs: VERIFY_WAIT_MS, checkMs: QUICK_CHECK_MS });
    if (verified.size < unknown.length) cut = true; // alguno se sigue verificando: se vuelve a buscar pronto
    return fresh.filter((i) => {
      const k = `${i.type}:${i.id}`;
      return i.trusted || (verified.has(k) ? verified.get(k) === 1 : st.get(k)?.ok === 1);
    });
  };
  const groups = await Promise.all([
    capped(settled(fromSources)).then(accept),
    capped(within(tmdbSearch(c, text, types))).then((l) => accept(l)),
    capped(settled(types.map((t) => within(cinemetaPage(c, t, 'top', 0, `search=${term}`))))).then((l) => accept(dbDown() ? l : l.slice(0, CHECK_TOP))),
  ]);
  const items = groups.flat().map(({ trusted, ...i }) => i);
  if (memo.size >= MEMO_MAX) memo.delete(memo.keys().next().value);
  memo.set(key, { at: Date.now() - (cut ? MEMO_MS - 2 * 60000 : 0), items });
  return items;
}

// ---------- Orden final ----------
// Lo del índice y lo de la búsqueda en vivo juntos, ordenados por cuánto se parece cada título a lo buscado:
// título exacto, luego que empieza igual, luego con todas las palabras, luego con algunas. A igual parecido
// se mantiene el orden de llegada (el del índice ya pondera la popularidad).
// ¿Alguno de estos títulos tiene todas las palabras buscadas? Si no, el índice solo encontró parecidos flojos
// (ej. "el chapulin colorado" → "Juan Colorado") y conviene buscar también en vivo
export function hasStrongMatch(q, items) {
  const score = bestScorer(q);
  return items.some((i) => score(i.title) >= 60);
}

// q puede ser varias consultas (lo escrito y la corrección): cuenta la que mejor coincide, con preferencia por
// lo escrito (la corrección pesa CORRECTED_PENALTY menos: "chapulin" no debe quedar bajo "Chaplin")
const CORRECTED_PENALTY = 30;
// Cuánto se parece un nombre a lo buscado (0 a ~100): 100 igual, 90+ empieza igual, 80+ lo contiene (searchplus.js)
export const matchScore = (q, title) => bestScorer(q)(title);
function bestScorer(q) {
  const scorers = (Array.isArray(q) ? q : [q]).filter(Boolean).map(titleScorer);
  return (title) => Math.max(0, ...scorers.map((s, i) => s(title) - (i ? CORRECTED_PENALTY : 0)));
}

function titleScorer(q) {
  const nq = normalize(q);
  const words = nq.split(' ').filter((w) => w && !STOP.has(w));
  return (title) => {
    const t = normalize(title);
    if (!t || !nq) return 0;
    if (t === nq) return 100;
    // Entre los que empiezan igual (o lo contienen), primero el más cercano a lo escrito: con "one pi",
    // "One Piece" antes que "One Piece Film Red" (antes empataban y quedaba según el orden de llegada)
    const near = 9 * (nq.length / t.length);
    if (t.startsWith(nq)) return 90 + near;
    if (t.includes(nq)) return 80 + near;
    const tw = t.split(' ');
    const hits = words.filter((w) => tw.some((x) => x === w || (w.length >= 3 && x.startsWith(w)))).length;
    if (words.length && hits === words.length) return 60 + Math.min(10, 10 * (words.length / tw.length));
    return words.length ? 50 * (hits / words.length) : 0;
  };
}

// keepAll (21-11): búsqueda de un género, persona o estudio (search.js: topical): no se quita nada y lo que no se
// parece por el nombre queda en el orden del índice (género + popularidad)
export function rankByTitle(q, items, { keepAll = false } = {}) {
  // Un estudio («disney», search.js: topical = 'brand'): el orden del índice (lo más conocido) tal cual
  if (keepAll === 'brand') return items;
  const score = bestScorer(q);
  // Con todos sus nombres (index.js: _names), no solo el que se muestra: "mi pobre angelito" encuentra
  // "Home Alone" igual de bien que "Mi Angelito Favorito"
  // 21-11 («por una letra no aparece»): si lo buscado es UNA palabra, cada nombre cuenta también sin espacios: «(Des)encanto»
  // se guarda «des encanto» y «desencant» no se le parecía (este filtro la quitaba al lado de «Desencantos amorosos»)
  const oneWord = (Array.isArray(q) ? q : [q]).filter(Boolean).some((t) => !normalize(t).includes(' '));
  const namesOf = (it) => {
    const list = [normalize(it.title), ...(it._names ? it._names.split(' | ') : [])].filter(Boolean);
    if (oneWord) for (const n of [...list]) if (n.includes(' ') && n.split(' ').length <= 3) list.push(n.replace(/ /g, ''));
    return list;
  };
  const scored = items.map((it, i) => ({ it, i, names: namesOf(it), s: 0 }));
  for (const x of scored) x.s = Math.max(...x.names.map(score));
  // Saga: lo que empieza con un nombre del mejor resultado va junto a él, por año ("solo en casa" → Home Alone,
  // Home Alone 2, 3, 4, The Holiday Heist… aunque las secuelas no se llamen "Solo en casa 3" en su ficha)
  const top = scored.reduce((a, b) => (b.s > (a?.s ?? -1) ? b : a), null);
  if (top && top.s >= 60) {
    const family = top.names.filter((n) => n.length >= 6 && n.includes(' ')).map((n) => n.replace(/ \d+$/, ''));
    // 29-11 (pedido del usuario con foto de «Home Alone»: «sería genial que estuvieran ordenadas»): también es de la saga
    // lo que empieza con lo buscado («harry potter» → las 8 películas, aunque la mejor sea «… Deathly Hallows Part 1»)
    for (const t of (Array.isArray(q) ? q : [q]).filter(Boolean)) { const n = normalize(t); if (n.length >= 6 && n.includes(' ')) family.push(n); }
    for (const x of scored) {
      if (x === top || !x.names.some((n) => family.some((f) => n === f || n.startsWith(`${f} `)))) continue;
      x.saga = true;
      x.s = top.s; // toda la saga junta, en orden de estreno (abajo: a igual puntaje, por año)
    }
    top.saga = true;
  }
  // 20-11: si hay títulos que de verdad se parecen, se quitan los que casi no tienen nada que ver («solo en casa»
  // traía El laberinto del fauno y Biutiful por la palabra «casa» en otros datos)
  const strong = !keepAll && top && top.s >= 60;
  // Con un género, solo los que lo tienen en el nombre tal cual van primero («Tropa Acción»); «Las acciones pequeñas»
  // no le gana a Avatar
  if (keepAll) {
    const qs = (Array.isArray(q) ? q : [q]).filter(Boolean).map((t) => ` ${normalize(t)} `);
    for (const x of scored) if (!x.names.some((n) => qs.some((w) => ` ${n} `.includes(w)))) x.s = 0;
  }
  return scored
    .filter((x) => !strong || x.saga || x.s >= 30)
    .sort((a, b) => b.s - a.s || (a.saga && b.saga ? (a.it.year || 9999) - (b.it.year || 9999) : 0) || a.i - b.i)
    .map((x) => x.it);
}
