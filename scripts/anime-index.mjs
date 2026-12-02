// Índice de anime para AnimeAV1 (02-12, pedido del usuario: «fuentes de anime, idealmente en latino, si no en su idioma
// original»). AnimeAV1 (animeav1.com) tiene cada anime en latino («DUB») y/o japonés con subtítulos en español («SUB»)
// y cada página trae su número de MyAnimeList (malId). Nuestros títulos usan el id de IMDb, así que hace falta unir:
//   IMDb → MyAnimeList (+ temporada y desfase de capítulos): la lista pública Fribb/anime-lists (GitHub, ~7,5 MB)
//   MyAnimeList → página de AnimeAV1 (slug): se recorre su catálogo (por año, de a 20) y se lee cada página nueva una vez
// Sale como archivos estáticos en Pages (anime/<2 últimos dígitos del id de IMDb>.json, ~100 archivos chicos):
//   { "tt22248376": [[temporada, "slug", desfase, capítulos, "t"|"m"], …] }   (temporada -1 = numeración absoluta, 0 = especiales)
// La API lee solo el archivo del título que se va a reproducir (animeav1.js, en memoria 6 h). 0 Worker/D1 aquí.
// Corre en cada publicación de la web (scripts/deploy-web.mjs). Lo ya leído se guarda entre vueltas (.anime-copias,
// actions/cache): la 1.ª vez lee todo el catálogo (~250 listas + ~5.000 páginas, de a 6, tope 3.000 por vuelta); después
// solo las 3 primeras listas de «agregados hace poco» y las páginas nuevas, y el catálogo entero cada 7 días.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const SITE = 'https://animeav1.com';
const FRIBB = 'https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PARALLEL = 6;
const MAX_PAGES_PER_RUN = 4000;
const FULL_MS = 7 * 86400000;

// SvelteKit entrega los datos «aplanados» (devalue): cada objeto apunta a sus valores por posición en el arreglo
export function hydrate(data, i = 0, seen = new Map()) {
  if (typeof i !== 'number' || i < 0) return undefined;
  if (seen.has(i)) return seen.get(i);
  const v = data[i];
  if (Array.isArray(v)) {
    const out = [];
    seen.set(i, out);
    for (const x of v) out.push(hydrate(data, x, seen));
    return out;
  }
  if (v && typeof v === 'object') {
    const out = {};
    seen.set(i, out);
    for (const [k, x] of Object.entries(v)) out[k] = hydrate(data, x, seen);
    return out;
  }
  return v;
}

async function getJson(url, tries = 3) {
  for (let t = 0; ; t++) {
    try {
      const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(20000) });
      if (r.status === 404) return null;
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      return await r.json();
    } catch (err) {
      if (t + 1 >= tries) throw err;
      await new Promise((ok) => setTimeout(ok, 1500 * (t + 1)));
    }
  }
}

// El nodo de la página (el último con datos) ya armado
async function pageData(path) {
  const d = await getJson(`${SITE}${path}`);
  const node = d?.nodes?.filter((n) => n?.type === 'data').pop();
  return node ? hydrate(node.data) : null;
}

async function listing(query) {
  const p = await pageData(`/catalogo/__data.json?${query}`);
  return { slugs: (p?.results || []).map((r) => r?.slug).filter(Boolean), pages: p?.pagination?.totalPages || 0, total: p?.pagination?.totalRecords || 0 };
}

async function pool(items, fn) {
  let i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < items.length) await fn(items[i++]);
  }));
}

/** Escribe anime/*.json en outDir. keepDir: lo ya leído de AnimeAV1 entre vueltas. */
export async function buildAnimeIndex(outDir, keepDir = '.anime-copias') {
  mkdirSync(keepDir, { recursive: true });
  const stateFile = join(keepDir, 'animeav1.json');
  const state = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, 'utf8')) : { fullAt: 0, media: {} };

  // 1) Qué páginas hay
  const slugs = new Set();
  const full = Date.now() - (state.fullAt || 0) > FULL_MS || !Object.keys(state.media).length;
  if (full) {
    const year = new Date().getUTCFullYear() + 1;
    const ranges = [[1900, 1979], [1980, 1989]];
    for (let y = 1990; y <= year; y++) ranges.push([y, y]);
    await pool(ranges, async ([a, b]) => {
      const first = await listing(`minYear=${a}&maxYear=${b}`).catch(() => ({ slugs: [], pages: 0 }));
      first.slugs.forEach((s) => slugs.add(s));
      for (let pg = 2; pg <= first.pages; pg++) {
        (await listing(`minYear=${a}&maxYear=${b}&page=${pg}`).catch(() => ({ slugs: [] }))).slugs.forEach((s) => slugs.add(s));
      }
    });
  }
  for (let pg = 1; pg <= 3; pg++) (await listing(`order=latest_added&page=${pg}`).catch(() => ({ slugs: [] }))).slugs.forEach((s) => slugs.add(s));

  // 2) Las páginas nuevas: su número de MyAnimeList y cuántos capítulos tiene
  // Las listadas que no alcanzaron a leerse quedan pendientes para la vuelta siguiente
  const pending = [...new Set([...(state.pending || []), ...slugs])].filter((s) => !state.media[s]);
  const fresh = pending.slice(0, MAX_PAGES_PER_RUN);
  let read = 0;
  let failed = 0;
  await pool(fresh, async (slug) => {
    try {
      const p = await pageData(`/media/${encodeURIComponent(slug)}/__data.json`);
      const m = p?.media;
      if (!m) return;
      state.media[slug] = [Number(m.malId) || 0, Number(m.episodesCount) || 0, m.category?.name || ''];
      read++;
    } catch {
      failed++;
    }
  });
  // Los capítulos de lo que sigue en emisión cambian: se actualizan con el recorrido completo de cada semana
  state.pending = pending.filter((s) => !state.media[s]);
  if (full && failed < 50) state.fullAt = Date.now();
  writeFileSync(stateFile, JSON.stringify(state));
  console.log(`[anime] AnimeAV1: ${Object.keys(state.media).length} páginas conocidas (${slugs.size} listadas${full ? ', recorrido completo' : ''}; ${read} nuevas leídas, ${failed} fallaron, ${state.pending.length} pendientes)`);

  // 3) IMDb → MyAnimeList
  let fribb = null;
  try {
    const r = await fetch(FRIBB, { signal: AbortSignal.timeout(60000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    fribb = await r.json();
    writeFileSync(join(keepDir, 'fribb.json'), JSON.stringify(fribb));
  } catch (err) {
    console.warn('[anime] sin lista IMDb↔MyAnimeList nueva:', err.message);
    if (existsSync(join(keepDir, 'fribb.json'))) fribb = JSON.parse(readFileSync(join(keepDir, 'fribb.json'), 'utf8'));
  }
  if (!fribb) return;
  const byMal = new Map();
  for (const [slug, [mal, eps, cat]] of Object.entries(state.media)) if (mal && !byMal.has(mal)) byMal.set(mal, { slug, eps, cat });

  const shards = {};
  let n = 0;
  for (const e of fribb) {
    const hit = byMal.get(Number(e.mal_id));
    if (!hit || !e.imdb_id) continue;
    const imdbs = Array.isArray(e.imdb_id) ? e.imdb_id : [e.imdb_id];
    const movie = String(e.type).toUpperCase() === 'MOVIE' || /pel[ií]cula/i.test(hit.cat);
    // -1 = sin temporada (numeración absoluta, p. ej. One Piece); 0 = especiales (OVA)
    const season = movie ? -1 : e.season && Number.isFinite(Number(e.season.tvdb)) ? Number(e.season.tvdb) : -1;
    const offset = movie ? 0 : Number(e.episode_offset?.tvdb ?? 0) || 0;
    for (const id of imdbs) {
      if (!/^tt\d+$/.test(id)) continue;
      const k = id.slice(-2);
      (shards[k] ||= {});
      const list = (shards[k][id] ||= []);
      if (!list.some((x) => x[1] === hit.slug)) list.push([season, hit.slug, offset, hit.eps, movie ? 'm' : 't']);
      n++;
    }
  }
  mkdirSync(join(outDir, 'anime'), { recursive: true });
  for (let i = 0; i < 100; i++) {
    const k = String(i).padStart(2, '0');
    const body = shards[k] || {};
    // Orden estable: por temporada y desfase (la API elige el tramo que contiene el capítulo)
    for (const list of Object.values(body)) list.sort((a, b) => a[0] - b[0] || a[2] - b[2]);
    writeFileSync(join(outDir, 'anime', `${k}.json`), JSON.stringify(body));
  }
  // Lista de todos los títulos (la API suma al catálogo los que falten; pasan por la verificación como todos)
  const all = [];
  for (const body of Object.values(shards)) for (const [id, list] of Object.entries(body)) all.push([id, list.some((x) => x[4] === 't') ? 't' : 'm']);
  writeFileSync(join(outDir, 'anime', 'all.json'), JSON.stringify(all));
  writeFileSync(join(outDir, 'anime', 'info.json'), JSON.stringify({ at: new Date().toISOString(), titles: Object.values(shards).reduce((s, x) => s + Object.keys(x).length, 0), links: n, pages: Object.keys(state.media).length }));
  console.log(`[anime] índice: ${n} uniones IMDb → AnimeAV1`);
}

// Para probarlo a mano: node scripts/anime-index.mjs <carpeta de salida>
if (import.meta.url === `file://${process.argv[1]}`) await buildAnimeIndex(process.argv[2] || '.web-dist');
