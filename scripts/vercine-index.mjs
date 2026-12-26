// Índice de VerCineCalidad (www.vercinecalidad.one), pedido del usuario 05-12. Sus páginas no traen el id de IMDb ni de
// TMDB, y las direcciones pierden los acentos («cada-aso-que-pasy-contigo»), así que se arma un índice por NOMBRE REAL
// (el de las tarjetas del listado) + año, y la API (vercine.js) lo empareja con el nombre latino u original de TMDB.
//
// El listado de todo lo agregado (/lastnews/page/N/, lo más nuevo primero; pasada la última responde 404) trae cada
// tarjeta con su tipo («Película»/«Serie»), su dirección (con el año) y su nombre. ~1.225 páginas de películas (12 por página) y
// ~63 de series (/series/page/N/; /lastnews/ trae solo películas). (/page/N/ NO
// pagina: siempre muestra la portada.) Cada página trae además 6 tarjetas fijas de la barra lateral: se suman igual.
// Sale en Pages como vercine/<1.ª letra del nombre>.json: { "<nombre normalizado>": [[año, "/<ruta>", "m"|"s"], …] }
// 26-12: y por IMDb en vercine/tt/NN.json (ver buildVercineIndex).
// La API lee solo el archivo de la letra del título que busca (en memoria 6 h). 0 Worker/D1 aquí.
//
// Corre en cada publicación de la web (scripts/deploy-web.mjs). Lo ya leído se guarda entre vueltas (.vercine-copias,
// actions/cache): la 1.ª vez lee todo el listado (de a 6 páginas); después solo hasta encontrar 2 páginas sin nada
// nuevo, y el listado entero cada 7 días (por si cambió algo atrás).
import { existsSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';

const SITE = 'https://www.vercinecalidad.one';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PARALLEL = 6;
const MAX_PAGES = 2500;
const FULL_MS = 7 * 86400000;

// Igual que normKey de worker/src/vercine.js (los dos deben dar lo mismo)
export function normKey(s) {
  return String(s || '')
    .replace(/&#0?39;|&apos;|&#x27;/gi, "'").replace(/&amp;/gi, '&').replace(/&quot;/gi, '"')
    .normalize('NFD').replace(/[̀-ͯ]/g, '')
    .toLowerCase().replace(/&/g, ' y ').replace(/['’`´]/g, '').replace(/[^a-z0-9]+/g, ' ').trim();
}
export const shardOf = (key) => (/^[a-z0-9]/.test(key) ? key[0] : '_');

const decode = (s) => s.replace(/&#0?39;|&apos;|&#x27;/gi, "'").replace(/&amp;/gi, '&').replace(/&quot;/gi, '"').trim();

// Tarjetas de una página del listado → [{ id, path, title, year, t }]
export function parseList(html) {
  const out = [];
  for (const art of html.split('<article').slice(1)) {
    const a = /href="\/(\d+)-ver-([^"\/]*?)-(\d{4})-online-cinecalidad[^"]*"/.exec(art);
    const title = /sr-only[^"]*">([^<]+)</.exec(art)?.[1];
    if (!a || !title) continue;
    const kind = /selt[^>]*>\s*Serie/.test(art) || /temporada-\d+-episodio/.test(a[0]) ? 's' : 'm';
    out.push({ id: a[1], path: `/${a[1]}-ver-${a[2]}-${a[3]}-online-cinecalidad`, title: decode(title), year: Number(a[3]) || 0, t: kind });
  }
  return out;
}

async function getPage(listing, n) {
  for (let k = 0; k < 3; k++) {
    try {
      const r = await fetch(n === 1 ? `${SITE}/${listing}/` : `${SITE}/${listing}/page/${n}/`, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(20000) });
      if (r.ok) return parseList(await r.text());
      if (r.status === 404) return [];
    } catch {}
    if (k === 2) break;
    await new Promise((res) => setTimeout(res, 1500 * (k + 1)));
  }
  throw new Error(`${listing} página ${n} no respondió`);
}

// 26-12 (pedido del usuario: «que las fuentes den todo de sí»): su catálogo entero en IMDb. El 26-12 se unieron 13.200 de
// sus 15.300 títulos con los datos públicos de IMDb (datasets.imdbws.com: nombre latino/original + año) y quedaron en
// scripts/vercine-datos/imdb.json ({ "<número de su página>": "tt…" }). Lo nuevo se pregunta a la API (/v1/resolve, por nombre +
// año), de a 48 por vuelta; lo no encontrado se vuelve a preguntar a los 7 días
const RESOLVE_MAX = 48;
const RESOLVE_RETRY_MS = 7 * 86400000;
async function resolveNew(state, seed) {
  state.imdb ||= {}; // número → "tt…" | -<cuándo no se encontró>
  const todo = Object.keys(state.items)
    .filter((id) => !seed[id] && !(typeof state.imdb[id] === 'string') && Date.now() + (state.imdb[id] || -Infinity) > RESOLVE_RETRY_MS)
    .sort((a, b) => Number(b) - Number(a)) // lo más nuevo primero
    .slice(0, RESOLVE_MAX);
  if (!todo.length) return;
  try {
    const cfg = await (await fetch(`${(process.env.WEB_URL || 'https://tvchile.pages.dev').replace(/\/$/, '')}/config.js`, { signal: AbortSignal.timeout(15000) })).text();
    const api = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
    const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
    let found = 0;
    for (let i = 0; i < todo.length; i += 12) {
      const part = todo.slice(i, i + 12);
      const r = await fetch(`${api}/v1/resolve`, {
        method: 'POST', headers: { 'content-type': 'application/json', 'x-api-key': key }, signal: AbortSignal.timeout(30000),
        body: JSON.stringify({ items: part.map((id) => ({ name: state.items[id][0], year: state.items[id][1] || undefined, type: state.items[id][3] === 's' ? 'series' : 'movie' })) }),
      });
      if (!r.ok) break;
      const res = (await r.json())?.results || [];
      part.forEach((id, k) => {
        const want = state.items[id][3] === 's' ? 'series' : 'movie';
        if (res[k]?.id && res[k].type === want) { state.imdb[id] = res[k].id; found++; } else if (res[k] !== undefined) state.imdb[id] = -Date.now();
      });
    }
    console.log(`[vercine] ${found} de ${todo.length} títulos nuevos identificados`);
  } catch (err) {
    console.warn('[vercine] sin identificar lo nuevo:', err.message);
  }
}

export async function buildVercineIndex(dir) {
  mkdirSync(dir, { recursive: true });
  const stateFile = join(dir, 'state.json');
  const state = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, 'utf8')) : { fullAt: 0, items: {} };
  const full = Date.now() - state.fullAt > FULL_MS || !Object.keys(state.items).length;
  const seen = new Set();
  let fresh = 0;
  let n = 0;
  const add = (list) => {
    let news = 0;
    for (const it of list) {
      if (!state.items[it.id]) news++;
      state.items[it.id] = [it.title, it.year, it.path, it.t];
      seen.add(it.id);
    }
    fresh += news;
    return news;
  };
  // Dos listados: /lastnews/ (todas las películas) y /series/ (las series). Pasada la última página: 404
  let done = true;
  for (const listing of ['lastnews', 'series']) {
    const first = await getPage(listing, 1);
    if (!first.length) throw new Error(`el listado ${listing} vino vacío (¿cambió el sitio?)`);
    add(first);
    n++;
    let p = 1;
    let quiet = 0;
    let end = false;
    while (!end && p < MAX_PAGES) {
      const batch = Array.from({ length: PARALLEL }, (_, i) => p + 1 + i);
      p += PARALLEL;
      const pages = await Promise.all(batch.map((x) => getPage(listing, x)));
      for (const list of pages) {
        n++;
        if (!list.length) { end = true; break; }
        const news = add(list);
        if (!full) {
          quiet = news ? 0 : quiet + 1;
          if (quiet >= 2) { end = true; break; }
        }
      }
    }
    done &&= end;
  }
  if (full && done) {
    // Lista completa: lo que ya no está en el sitio se borra
    for (const id of Object.keys(state.items)) if (!seen.has(id)) delete state.items[id];
    state.fullAt = Date.now();
  }
  const seed = JSON.parse(readFileSync(new URL('./vercine-datos/imdb.json', import.meta.url), 'utf8'));
  await resolveNew(state, seed);
  writeFileSync(stateFile, JSON.stringify(state));
  // Archivos para Pages
  const out = join(dir, 'vercine');
  rmSync(out, { recursive: true, force: true });
  mkdirSync(out, { recursive: true });
  const shards = {};
  let movies = 0;
  let series = 0;
  for (const [title, year, path, t] of Object.values(state.items)) {
    const key = normKey(title);
    if (!key) continue;
    const sh = (shards[shardOf(key)] ||= {});
    (sh[key] ||= []).push([year, path, t]);
    if (t === 's') series++; else movies++;
  }
  for (const [k, v] of Object.entries(shards)) writeFileSync(join(out, `${k}.json`), JSON.stringify(v));
  // Por IMDb: vercine/tt/<2 últimos números del id>.json = { tt…: [ruta, "m"|"s", nombre, año] }. Con esto la API no depende de
  // que el nombre calce y suma al catálogo lo que falte (vercineStep)
  const byTt = {};
  let withId = 0;
  for (const [id, [title, year, path, t]] of Object.entries(state.items)) {
    const tt = seed[id] || (typeof state.imdb[id] === 'string' ? state.imdb[id] : '');
    if (!tt) continue;
    const sh = (byTt[tt.slice(-2)] ||= {});
    if (sh[tt] && Math.abs((sh[tt][3] || 0) - year) > 1) continue; // repetido con otro año: el primero
    if (!sh[tt]) withId++;
    sh[tt] = [path, t, title, year];
  }
  mkdirSync(join(out, 'tt'), { recursive: true });
  for (let i = 0; i < 100; i++) writeFileSync(join(out, 'tt', `${String(i).padStart(2, '0')}.json`), JSON.stringify(byTt[String(i).padStart(2, '0')] || {}));
  writeFileSync(join(out, 'info.json'), JSON.stringify({ at: new Date().toISOString(), movies, series, conImdb: withId, full: Boolean(full && done), pagesRead: n, new: fresh }));
  console.log(`[vercine] ${movies} películas y ${series} series (${fresh} nuevas, ${full ? 'listado completo' : 'solo lo nuevo'}, ${n} páginas)`);
  return out;
}

// Para probarlo a mano: node scripts/vercine-index.mjs <carpeta>
if (import.meta.url === `file://${process.argv[1]}`) {
  await buildVercineIndex(process.argv[2] || '.vercine-copias');
}
