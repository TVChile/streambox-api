// Índice de anime para LatAnime (06-12, pedido del usuario: anime en latino que aporte catálogo). LatAnime
// (latanime.org) no expone ids de nada: cada página de anime trae solo su nombre (con «Latino»/«Castellano»), un nombre
// alternativo (romaji o inglés) y cuántos capítulos tiene. Nuestros títulos usan el id de IMDb, así que se une así:
//   nombre de LatAnime → MyAnimeList: la base pública manami-project/anime-offline-database (títulos y sinónimos de
//     ~41.000 animes, sin límite de consultas: se baja una vez por vuelta desde GitHub)
//   MyAnimeList → IMDb (+ temporada de TheTVDB): la lista pública Fribb/anime-lists (la misma de scripts/anime-index.mjs)
// Se prefiere NO unir antes que unir mal: el nombre tiene que coincidir entero (normalizado) y, si calza con animes de
// IMDb distintos, se descarta. El año entre paréntesis («(2026)») y el tipo (película/serie) desempatan.
// Solo entra lo marcado «Latino» (el castellano es de España y lo que no dice idioma no se sabe si es japonés).
// Sale en Pages (latanime/<2 últimos dígitos del id>.json):
//   { "tt…": [[temporada, "slug", desfase, capítulos, "t"|"m", "lat", [código de Filemoon por capítulo]]] }
//   (temporada -1 = numeración seguida desde la 1.ª temporada; 0 = especiales; código '' = ese capítulo no tiene Filemoon)
// LatAnime le responde 403 a Cloudflare: por eso el código de cada capítulo se lee AQUÍ (cada capítulo una sola vez, hasta
// 12.000 por vuelta; la 1.ª vez ~19.000 en 2 vueltas) y la API no le pide nada a LatAnime.
// La API lee solo el archivo del título que se va a reproducir (latanime.js). 0 Worker/D1 aquí.
// Corre en cada publicación de la web (scripts/deploy-web.mjs). Lo ya leído se guarda entre vueltas (.anime-copias,
// actions/cache): la 1.ª vez lee el directorio entero (~117 listas + ~3.500 páginas, de a 6); después solo las 3 primeras
// listas (lo nuevo) y las páginas nuevas, y el directorio entero cada 7 días.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { codesOf } from './servidores.mjs';

const SITE = 'https://latanime.org';
const FRIBB = 'https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json';
const MANAMI = 'https://github.com/manami-project/anime-offline-database/releases/latest/download/anime-offline-database-minified.json';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PARALLEL = 8;
const MAX_PAGES_PER_RUN = 4000;
const FULL_MS = 7 * 86400000;
const MAX_EPISODES_PER_RUN = Number(process.env.LA_MAX || 12000);
// 13-12: tope de tiempo para leer capítulos (el 13-12 tardó 26 min con 12.000 y la publicación entera pasó del tope de
// 40 min de GitHub: se cancelaba y no salían ni la APK ni la LG). Lo que no alcanza queda pendiente para la vuelta siguiente.
const EP_BUDGET_MS = Number(process.env.LA_EP_BUDGET_MS || 6 * 60 * 1000);

// Los códigos de todos los servidores de una página de capítulo que la app sabe abrir ('' si ninguno). 26-12: antes solo
// Filemoon, y 1 de cada 4 capítulos quedaba «sin video» aunque estaba en mp4upload, ok.ru o uqload
export function episodeCodes(html) {
  return codesOf([...html.matchAll(/data-player="([^"]+)"/g)].map((m) => { try { return Buffer.from(m[1], 'base64').toString('utf8'); } catch { return ''; } }));
}

async function getText(url, tries = 3) {
  for (let t = 0; ; t++) {
    try {
      const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'text/html', 'Accept-Language': 'es-419,es;q=0.9' }, signal: AbortSignal.timeout(20000) });
      if (r.status === 404) return null;
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      return await r.text();
    } catch (err) {
      if (t + 1 >= tries) throw err;
      await new Promise((ok) => setTimeout(ok, 1500 * (t + 1)));
    }
  }
}

async function pool(items, fn) {
  let i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < items.length) await fn(items[i++]);
  }));
}

const escRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** Datos de la página de un anime: [nombre, alternativo, capítulos] (de su JSON-LD y su lista de capítulos) */
export function parseAnimePage(html, slug) {
  let node = null;
  for (const m of html.matchAll(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/g)) {
    let x;
    try { x = JSON.parse(m[1]); } catch { continue; }
    for (const g of x?.['@graph'] || [x]) if (g?.['@type'] && !/^(BreadcrumbList|WebSite)$/.test(g['@type'])) node = g;
  }
  const eps = new Set([...html.matchAll(new RegExp(`/ver/${escRe(slug)}-episodio-(\\d+)`, 'g'))].map((m) => Number(m[1])));
  const n = Math.max(eps.size ? Math.max(...eps) : 0, Number(node?.numberOfEpisodes) || 0);
  return node?.name ? [String(node.name), String(node.alternateName || ''), n] : null;
}

/** Idioma del nombre: «lat», «cast», «sub» o «» (no dice) */
export function langOf(name) {
  if (/castellano/i.test(name)) return 'cast';
  if (/latino/i.test(name)) return 'lat';
  if (/japon[eé]s|\bsub\b|subtitulad/i.test(name)) return 'sub';
  return '';
}

export const norm = (s) => String(s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase()
  .replace(/&/g, ' and ').replace(/[^a-z0-9]+/g, ' ').trim();

/** Un título tal cual, sin mayúsculas, acentos ni espacios de más (conserva «(2014)», «Part 2», «II»). */
export const exact = (s) => String(s || '').normalize('NFKC').toLowerCase().replace(/[’‘`´]/g, "'").replace(/[“”]/g, '"').replace(/\s+/g, ' ').trim();

/**
 * Los nombres a buscar de una página y su temporada: «Tokyo Ghoul:re S3 Latino» → { names: ['tokyo ghoul re'], season: 3 }.
 * Quita el idioma, «Audio», «Redoblaje», «AMZ»…; separa lo que va entre paréntesis o tras « / »; la temporada sale de
 * «S3», «Temporada 3», «Season 3», «3rd Season». year: el año entre paréntesis, si hay.
 */
export function namesOf(name, alt) {
  let season = 0;
  let year = 0;
  const out = new Set();
  for (const raw of [name, alt]) {
    if (!raw) continue;
    let s = String(raw);
    const y = /\((19[5-9]\d|20\d\d)\)/.exec(s);
    if (y) year = Number(y[1]);
    s = s.replace(/\((19[5-9]\d|20\d\d)\)/g, ' ');
    s = s.replace(/\b(audio|doblaje|redoblaje|latino|castellano|japon[eé]s|sub(titulad[oa])?|espa[nñ]ol|amz|amazon|netflix|crunchyroll|hd|online)\b/gi, ' ');
    const seasonRe = /\b(?:s|temporada|season|temp\.?)\s*(\d{1,2})\b|\b(\d{1,2})(?:st|nd|rd|th)\s+season\b/i;
    const sm = seasonRe.exec(s);
    if (sm) season ||= Number(sm[1] || sm[2]);
    s = s.replace(new RegExp(seasonRe.source, 'gi'), ' ');
    const parts = [s];
    for (const m of s.matchAll(/\(([^)]+)\)|\[([^\]]+)\]/g)) parts.push(m[1] || m[2]);
    parts.push(s.replace(/\([^)]*\)|\[[^\]]*\]/g, ' '));
    for (const p of parts) for (const q of p.split(/\s[\/|–-]\s/)) {
      const n = norm(q);
      if (n.length >= 3 || /\d/.test(n)) out.add(n);
    }
  }
  return { names: [...out], season, year };
}

/**
 * Une las páginas con IMDb. pages: { slug: [nombre, alternativo, capítulos] }. manami: data de anime-offline-database.
 * fribb: anime-list-full.json. Devuelve { shards, links, skipped }.
 */
export function buildIndex(pages, manami, fribb, opts = {}) {
  // MyAnimeList → datos de manami (tipo, capítulos, año) y nombre normalizado → MyAnimeList
  const byName = new Map();
  const byTitle = new Map(); // 26-12: el título principal de MyAnimeList tal cual (con «(2014)», «Part 2»…)
  const malInfo = new Map();
  for (const a of manami) {
    const mal = (a.sources || []).map((u) => /myanimelist\.net\/anime\/(\d+)/.exec(u)?.[1]).find(Boolean);
    if (!mal) continue;
    const id = Number(mal);
    malInfo.set(id, { type: a.type, eps: Number(a.episodes) || 0, year: a.animeSeason?.year || 0 });
    const full = exact(a.title);
    if (full) byTitle.set(full, [...(byTitle.get(full) || []), id]);
    for (const t of [a.title, ...(a.synonyms || [])]) {
      const n = norm(t);
      if (!n) continue;
      if (!byName.has(n)) byName.set(n, new Set());
      byName.get(n).add(id);
    }
  }
  // MyAnimeList → IMDb y temporada de TheTVDB; IMDb → sus animes
  const malFribb = new Map();
  const byImdb = new Map();
  for (const e of fribb) {
    const mal = Number(e.mal_id);
    const imdbs = (Array.isArray(e.imdb_id) ? e.imdb_id : [e.imdb_id]).filter((x) => /^tt\d+$/.test(x || ''));
    if (!mal || !imdbs.length) continue;
    const season = e.season && Number.isFinite(Number(e.season.tvdb)) ? Number(e.season.tvdb) : null;
    const offset = Number(e.episode_offset?.tvdb ?? 0) || 0;
    const movie = String(e.type).toUpperCase() === 'MOVIE';
    const info = { mal, imdb: imdbs[0], season, offset, movie };
    malFribb.set(mal, info);
    if (!byImdb.has(info.imdb)) byImdb.set(info.imdb, []);
    byImdb.get(info.imdb).push(info);
  }

  const shards = {};
  let links = 0;
  const skipped = { lang: 0, noMatch: 0, ambiguous: 0, season: 0 };
  for (const [slug, [name, alt, eps]] of Object.entries(pages)) {
    // opts.langFor (anime-sitios-index.mjs): el idioma lo dice el sitio, no el nombre (null = no entra)
    const lang = opts.langFor ? opts.langFor(slug, name, alt) : langOf(name) || langOf(alt);
    if (opts.langFor ? !lang : lang !== 'lat') { skipped.lang++; continue; }
    const { names, season, year } = namesOf(name, alt);
    const movieHint = /pel[ií]cula|movie|the movie|gekijouban/i.test(`${name} ${alt}`) && eps <= 1;
    // Candidatos: los animes (con IMDb) cuyo nombre coincide entero con alguno de los nombres de la página
    let cands = [];
    for (const n of names) for (const mal of byName.get(n) || []) if (malFribb.has(mal)) cands.push(mal);
    cands = [...new Set(cands)];
    // 26-12 (Fairy Tail, Persona 4, Aldnoah.Zero… quedaban fuera): varios animes comparten nombre o sinónimos (la serie, su
    // 2.ª parte, un especial). Si el nombre de la página es EXACTO al título principal de UNO, es ese: su temporada y su
    // desfase ya vienen en la lista. Tiene que ser película si la página lo es (y al revés: «Little Witch Academia» es el
    // corto y la serie). Dos con el mismo título (Fairy Tail 2009 y 2014): el del año de la página o el más antiguo
    const isM = (m) => malFribb.get(m).movie || malInfo.get(m)?.type === 'MOVIE';
    const same = /latino|castellano/i.test(name) ? [] : (byTitle.get(exact(name)) || []).filter((m) => malFribb.has(m) && isM(m) === (eps <= 1));
    const yearOf = (m) => malInfo.get(m)?.year || 9999;
    const main = same.filter((m) => !year || Math.abs(yearOf(m) - year) <= 1).sort((x, y) => yearOf(x) - yearOf(y))[0] || 0;
    let sure = Boolean(main);
    // Sin temporada en la lista: vale solo si es el más antiguo de su serie (es la 1.ª); si no, lo de siempre
    if (sure && !isM(main) && malFribb.get(main).season == null) {
      const tv = (byImdb.get(malFribb.get(main).imdb) || []).filter((x) => !x.movie && malInfo.get(x.mal)?.type === 'TV');
      if (tv.length > 1 && tv.some((x) => yearOf(x.mal) < yearOf(main))) sure = false;
    }
    if (sure) cands = [main];
    if (!cands.length) { skipped.noMatch++; continue; }
    if (year) {
      const y = cands.filter((m) => Math.abs((malInfo.get(m)?.year || 0) - year) <= 1);
      if (y.length) cands = y;
    }
    // Película (1 capítulo, o dice «película») contra serie
    const movies = cands.filter((m) => malFribb.get(m).movie || malInfo.get(m)?.type === 'MOVIE');
    const isMovie = sure ? movies.length === 1 : eps <= 1 && (movieHint || (movies.length && movies.length === cands.length));
    cands = isMovie ? movies : cands.filter((m) => !malFribb.get(m).movie && malInfo.get(m)?.type !== 'MOVIE');
    // Un especial (OVA, temporada 0) no puede ser una página con bastantes más capítulos que él
    if (!isMovie && !season && !sure) {
      const fit = cands.filter((m) => {
        const f = malFribb.get(m);
        const i = malInfo.get(m);
        const special = f.season === 0 || /^(OVA|SPECIAL|ONA)$/.test(i?.type || '');
        return !special || !i?.eps || eps <= i.eps + 2;
      });
      if (fit.length < cands.length) cands = fit;
    }
    const imdbs = [...new Set(cands.map((m) => malFribb.get(m).imdb))];
    if (imdbs.length !== 1) { skipped[imdbs.length ? 'ambiguous' : 'noMatch']++; continue; }
    const imdb = imdbs[0];
    let entry;
    if (isMovie) {
      entry = [-1, slug, 0, 1, 'm', lang];
    } else {
      // Temporada: la del nombre («S3», desde el capítulo 1) o, si no dice, la de TheTVDB del anime que calzó con su
      // desfase (temporadas partidas en dos, especiales = temporada 0). Si es la 1.ª temporada y la página tiene bastantes
      // más capítulos que esa temporada entera, va con numeración absoluta (One Piece y otros largos)
      const all = byImdb.get(imdb) || [];
      const matched = [...new Map(cands.map((m) => malFribb.get(m)).filter((x) => x.season != null).map((x) => [`${x.season}:${x.offset}`, x])).values()];
      let s;
      let offset = 0;
      if (sure) {
        s = matched[0]?.season ?? 1;
        offset = matched[0]?.offset || 0;
      } else if (season) {
        if (!all.some((x) => x.season === season)) {
          // «S2» en LatAnime pero TheTVDB no tiene esa temporada para este IMDb: no se sabe dónde cae
          skipped.season++;
          continue;
        }
        s = season;
        // «2nd Season Part 2»: si el anime que calzó es de esa temporada y trae desfase, se usa (06-12)
        if (matched.length === 1 && matched[0].season === season) offset = matched[0].offset;
      } else if (matched.length === 1) {
        s = matched[0].season;
        offset = matched[0].offset;
      } else if (!matched.length) {
        s = 1;
      } else {
        skipped.season++; // calza con varias temporadas a la vez
        continue;
      }
      // Sin temporada en el nombre y desde el capítulo 1: numeración seguida (One Piece, Naruto Shippuden y cualquier
      // serie cuya página junta varias temporadas). La API cuenta los capítulos de las temporadas anteriores de nuestra
      // ficha; en una serie de una sola temporada da lo mismo
      if (!season && s === 1 && offset === 0) s = -1;
      entry = [s, slug, offset, eps, 't', lang];
    }
    const k = imdb.slice(-2);
    const list = ((shards[k] ||= {})[imdb] ||= []);
    // Una sola página por temporada (la primera que llegó: el directorio va de lo más nuevo a lo más viejo)
    if (list.some((x) => x[1] === slug || (x[4] === entry[4] && x[0] === entry[0] && x[2] === entry[2] && x[5] === entry[5]))) continue;
    list.push(entry);
    links++;
  }
  for (const body of Object.values(shards)) for (const list of Object.values(body)) list.sort((a, b) => a[0] - b[0] || a[2] - b[2]);
  return { shards, links, skipped };
}

async function getJsonFile(url, keepFile, label) {
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(120000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const v = await r.json();
    writeFileSync(keepFile, JSON.stringify(v));
    return v;
  } catch (err) {
    console.warn(`[latanime] sin ${label} nueva:`, err.message);
    return existsSync(keepFile) ? JSON.parse(readFileSync(keepFile, 'utf8')) : null;
  }
}

/** Escribe latanime/*.json en outDir. keepDir: lo ya leído entre vueltas. */
export async function buildLatanimeIndex(outDir, keepDir = '.anime-copias') {
  mkdirSync(keepDir, { recursive: true });
  const stateFile = join(keepDir, 'latanime.json');
  const state = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, 'utf8')) : { fullAt: 0, pages: {} };

  // 1) Qué páginas hay: el directorio entero cada 7 días; si no, las 3 primeras listas (lo nuevo)
  const slugs = new Set();
  const full = Date.now() - (state.fullAt || 0) > FULL_MS || !Object.keys(state.pages).length;
  const listPage = async (p) => {
    const h = await getText(`${SITE}/animes?p=${p}`).catch(() => '');
    const found = [...(h || '').matchAll(/href="https:\/\/latanime\.org\/anime\/([^"#?]+)"/g)].map((m) => m[1]);
    found.forEach((s) => slugs.add(s));
    return { found: found.length, last: Math.max(0, ...[...(h || '').matchAll(/[?&]p=(\d+)/g)].map((m) => Number(m[1]))) };
  };
  const first = await listPage(1);
  const lastPage = full ? Math.min(first.last || 1, 400) : Math.min(3, first.last || 1);
  await pool(Array.from({ length: Math.max(0, lastPage - 1) }, (_, i) => i + 2), listPage);

  // 2) Las páginas nuevas (y las que siguen en emisión, con el recorrido completo, por sus capítulos)
  const pending = [...new Set([...(state.pending || []), ...slugs])].filter((s) => !state.pages[s] || (full && slugs.has(s)));
  const todo = pending.slice(0, MAX_PAGES_PER_RUN);
  let read = 0;
  let failed = 0;
  await pool(todo, async (slug) => {
    try {
      const h = await getText(`${SITE}/anime/${encodeURIComponent(slug)}`);
      const p = h ? parseAnimePage(h, slug) : null;
      if (p) { state.pages[slug] = p; read++; }
    } catch {
      failed++;
    }
  });
  state.pending = pending.slice(MAX_PAGES_PER_RUN).concat(todo.filter((s) => !state.pages[s]));
  if (full && failed < 50) state.fullAt = Date.now();
  writeFileSync(stateFile, JSON.stringify(state));
  console.log(`[latanime] ${Object.keys(state.pages).length} páginas conocidas (${slugs.size} listadas${full ? ', recorrido completo' : ''}; ${read} leídas, ${failed} fallaron, ${state.pending.length} pendientes)`);

  // 3) Unir con IMDb
  const fribb = await getJsonFile(FRIBB, join(keepDir, 'fribb.json'), 'lista IMDb↔MyAnimeList');
  const manamiAll = await getJsonFile(MANAMI, join(keepDir, 'manami.json'), 'base de nombres de anime');
  if (!fribb || !manamiAll) return;
  const { shards, links, skipped } = buildIndex(state.pages, manamiAll.data || manamiAll, fribb);

  // 4) El código de Filemoon de cada capítulo de lo unido (06-12): LatAnime le responde 403 a Cloudflare, así que el
  // Worker no puede leer las páginas de capítulo; se leen aquí (GitHub sí llega) y van dentro del índice. Además, si
  // LatAnime cae, sus videos se siguen viendo desde Filemoon (REGLA 6). Cada capítulo se lee una sola vez; los de lo que
  // sigue en emisión, a medida que aparecen. Tope por vuelta: lo que falte queda para la siguiente
  state.eps ||= {};
  state.v2 ||= {}; // 26-12: páginas ya releídas con todos sus servidores
  const want = [];
  const again = [];
  for (const body of Object.values(shards)) for (const list of Object.values(body)) for (const e of list) {
    const codes = (state.eps[e[1]] ||= []);
    // v2: ya leído con todos los servidores (desde el 26-12); lo demás se relee de a poco, primero lo que quedó vacío
    for (let n = 1; n <= (e[3] || 0); n++) {
      if (codes[n - 1] == null) want.push([e[1], n]);
      else if (!(state.v2[e[1]] || [])[n - 1]) again.push([codes[n - 1] ? 1 : 0, e[1], n]);
    }
  }
  again.sort((a, b) => a[0] - b[0]);
  const fresh = want.length;
  want.push(...again.map((x) => x.slice(1)));
  const epTodo = want.slice(0, MAX_EPISODES_PER_RUN);
  let epRead = 0;
  let epFailed = 0;
  const epUntil = Date.now() + EP_BUDGET_MS;
  await pool(epTodo, async ([slug, n]) => {
    if (Date.now() > epUntil) return; // sin tiempo: queda pendiente
    try {
      const h = await getText(`${SITE}/ver/${encodeURIComponent(slug)}-episodio-${n}`);
      const codes = h ? episodeCodes(h) : '';
      if (codes || state.eps[slug][n - 1] == null) state.eps[slug][n - 1] = codes; // releído sin nada: queda lo que había (REGLA 6)
      (state.v2[slug] ||= [])[n - 1] = 1;
      epRead++;
    } catch {
      epFailed++;
    }
  });
  writeFileSync(stateFile, JSON.stringify(state));
  console.log(`[latanime] capítulos: ${epRead} leídos, ${epFailed} fallaron, ${Math.max(0, fresh - epRead)} nuevos y ${want.length - epRead} en total pendientes`);
  // [temporada, slug, desfase, capítulos, tipo, idioma, [códigos por capítulo ('' = no tiene; ver servidores.mjs)]]
  for (const body of Object.values(shards)) for (const list of Object.values(body)) for (const e of list) {
    const codes = state.eps[e[1]] || [];
    e.push(Array.from({ length: e[3] || 0 }, (_, i) => codes[i] || ''));
  }
  mkdirSync(join(outDir, 'latanime'), { recursive: true });
  for (let i = 0; i < 100; i++) {
    const k = String(i).padStart(2, '0');
    writeFileSync(join(outDir, 'latanime', `${k}.json`), JSON.stringify(shards[k] || {}));
  }
  const all = [];
  for (const body of Object.values(shards)) for (const [id, list] of Object.entries(body)) all.push([id, list.some((x) => x[4] === 't') ? 't' : 'm']);
  writeFileSync(join(outDir, 'latanime', 'all.json'), JSON.stringify(all));
  writeFileSync(join(outDir, 'latanime', 'info.json'), JSON.stringify({ at: new Date().toISOString(), titles: all.length, links, pages: Object.keys(state.pages).length, skipped }));
  console.log(`[latanime] índice: ${links} páginas unidas a ${all.length} títulos de IMDb (sin unir: ${JSON.stringify(skipped)})`);
}

// Para probarlo a mano: node scripts/latanime-index.mjs <carpeta de salida> [carpeta de lo guardado]
if (import.meta.url === `file://${process.argv[1]}`) await buildLatanimeIndex(process.argv[2] || '.web-dist', process.argv[3] || '.anime-copias');
