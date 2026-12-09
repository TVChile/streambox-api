// Índice IMDb → imágenes y descripción de Disney+ (pedido del usuario 09-12: «me encantan las imágenes de fondo, el logo
// y las descripciones que coloca Disney+, quiero usar esas»). Las páginas de cada título en Disney+
// (www.disneyplus.com/es-cl/browse/entity-<id>) se ven sin cuenta y traen en sus datos (__NEXT_DATA__) el fondo
// (backgroundImage), el logo del título (titleVisual) y la descripción en latino (synopsisText). Qué página es de qué
// título de IMDb lo dice Wikidata (propiedad P13902 «Disney+ browse ID», ~2.900 títulos, 1 consulta).
//
// Sale en Pages como disney/<2 últimos dígitos del id>.json = { "tt…": [fondo, logo, descripción] } (fondo y logo son
// el id de la imagen en el servidor de imágenes de Disney: la API arma la dirección). La API (disney.js) lo pone
// encima de la ficha. 0 Worker/D1 aquí.
//
// Corre en cada publicación de la web (scripts/deploy-web.mjs), con tiempo tope (DISNEY_BUDGET_MS): lee las páginas
// que faltan y vuelve a leer cada 30 días las ya leídas. Lo leído se guarda entre vueltas (.disney-copias, actions/cache)
// y parte de scripts/disney-datos/state.json (el 1.er recorrido completo, hecho desde la sesión).
import { existsSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PAGE = 'https://www.disneyplus.com/es-cl/browse/';
const WIKIDATA = 'https://query.wikidata.org/sparql';
const PARALLEL = 4;
const REFRESH_MS = 30 * 86400000;
const MISS_MS = 7 * 86400000; // página sin datos (no está en Chile): se vuelve a probar a la semana
const BUDGET_MS = Number(process.env.DISNEY_BUDGET_MS || 4 * 60000);
const SEED = new URL('./disney-datos/state.json', import.meta.url).pathname;

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// IMDb → página de Disney+, de Wikidata (1 consulta)
async function wikidataMap() {
  const q = 'SELECT ?imdb ?d WHERE { ?item wdt:P13902 ?d; wdt:P345 ?imdb. }';
  for (let k = 0; k < 3; k++) {
    try {
      const r = await fetch(`${WIKIDATA}?query=${encodeURIComponent(q)}`, { headers: { Accept: 'text/csv', 'User-Agent': 'tvchile-indice/1.0' }, signal: AbortSignal.timeout(60000) });
      if (r.ok) {
        const map = {};
        for (const line of (await r.text()).split('\n').slice(1)) {
          const [imdb, d] = line.trim().split(',');
          if (/^tt\d+$/.test(imdb) && /^entity-[0-9a-f-]{36}$/.test(d || '')) map[imdb] = d;
        }
        return map;
      }
    } catch {}
    await sleep(3000 * (k + 1));
  }
  throw new Error('Wikidata no respondió');
}

// Lo que sirve de una página de Disney+: [fondo, logo, descripción] o null
export function parsePage(html) {
  const m = /<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)<\/script>/.exec(html);
  if (!m) return null;
  let d;
  try { d = JSON.parse(m[1]); } catch { return null; }
  const main = d?.props?.pageProps?.stitchDocument?.mainContent || [];
  const hero = main.find((x) => x?.backgroundImage || x?.titleVisual) || {};
  const img = (x) => x?.defaultImage?.ripcutId || /\/disney\/([^/]+)\//.exec(x?.defaultImage?.source || '')?.[1] || '';
  const back = img(hero.backgroundImage);
  const logo = img(hero.titleVisual);
  const text = String(hero.synopsisText || main.find((x) => x?.summary)?.summary || '').replace(/\s+/g, ' ').trim();
  if (!back && !logo && !text) return null;
  return [back, logo, text];
}

async function getPage(entity) {
  for (let k = 0; k < 3; k++) {
    try {
      const r = await fetch(PAGE + entity, { headers: { 'User-Agent': UA, 'Accept-Language': 'es-CL,es;q=0.9' }, signal: AbortSignal.timeout(20000) });
      if (r.ok) return parsePage(await r.text());
      if (r.status === 404 || r.status === 410) return null;
      if (r.status === 403 || r.status === 429) throw Object.assign(new Error(`Disney+ respondió ${r.status}`), { stop: true });
    } catch (err) {
      if (err.stop) throw err;
    }
    await sleep(1500 * (k + 1));
  }
  return undefined; // no se sabe (se reintenta en la próxima vuelta)
}

/** Escribe disney/*.json en outDir. keepDir: lo ya leído entre vueltas. */
export async function buildDisneyIndex(outDir, keepDir = '.disney-copias') {
  mkdirSync(keepDir, { recursive: true });
  const stateFile = join(keepDir, 'state.json');
  const src = existsSync(stateFile) ? stateFile : existsSync(SEED) ? SEED : null;
  const state = src ? JSON.parse(readFileSync(src, 'utf8')) : { items: {} };
  const save = () => writeFileSync(stateFile, JSON.stringify(state));
  let map = null;
  try { map = await wikidataMap(); state.map = map; } catch (err) { console.warn('[disney]', err.message, '(se usa la lista anterior)'); map = state.map || {}; }
  const now = Date.now();
  const todo = Object.entries(map).filter(([tt, e]) => {
    const it = state.items[tt];
    if (!it || it.e !== e) return true;
    return now - it.t > (it.v ? REFRESH_MS : MISS_MS);
  }).sort((a, b) => (state.items[a[0]] ? 1 : 0) - (state.items[b[0]] ? 1 : 0)); // lo nunca leído primero
  const until = now + BUDGET_MS;
  let read = 0, stopped = '';
  const timer = setInterval(save, 60000);
  for (let i = 0; i < todo.length && Date.now() < until && !stopped; i += PARALLEL) {
    await Promise.all(todo.slice(i, i + PARALLEL).map(async ([tt, e]) => {
      try {
        const v = await getPage(e);
        if (v === undefined) return;
        state.items[tt] = { e, t: Date.now(), v };
        read++;
      } catch (err) { stopped = err.message; }
    }));
  }
  clearInterval(timer);
  save();
  if (stopped) console.warn('[disney] se detuvo:', stopped);
  // Archivos para la API: solo lo que sigue en Wikidata y trae algo
  const shards = {};
  let n = 0;
  for (const [tt, it] of Object.entries(state.items)) {
    if (!it.v || map[tt] !== it.e) continue;
    (shards[tt.slice(-2)] ||= {})[tt] = it.v;
    n++;
  }
  const dir = join(outDir, 'disney');
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(dir, { recursive: true });
  for (let k = 0; k < 100; k++) {
    const s = String(k).padStart(2, '0');
    writeFileSync(join(dir, `${s}.json`), JSON.stringify(shards[s] || {}));
  }
  writeFileSync(join(dir, 'info.json'), JSON.stringify({ at: new Date().toISOString(), titles: n, linked: Object.keys(map).length, readNow: read, pending: Math.max(0, todo.length - read) }));
  console.log(`[disney] ${n} títulos con imágenes de Disney+ (leídas ahora ${read}, faltan ${Math.max(0, todo.length - read)})`);
  return n;
}

// Desde la sesión: node scripts/disney-index.mjs <salida> [carpeta de lo leído]
if (import.meta.url === `file://${process.argv[1]}`) {
  await buildDisneyIndex(process.argv[2] || '.disney-copias/out', process.argv[3] || '.disney-copias');
}
