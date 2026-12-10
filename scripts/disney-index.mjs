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
  return pageInfo(html)?.v || null;
}

// Además del fondo, logo y descripción: nombre, año y si es película (para identificar con IMDb lo que Wikidata no une)
export function pageInfo(html) {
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
  return {
    v: [back, logo, text],
    name: String(hero.titleVisual?.alt || '').trim(),
    year: Number(hero.releaseYear) || 0,
    movie: Number(hero.runtimeMs) > 0,
  };
}

async function getPage(entity, full = false) {
  for (let k = 0; k < 3; k++) {
    try {
      const r = await fetch(PAGE + entity, { headers: { 'User-Agent': UA, 'Accept-Language': 'es-CL,es;q=0.9' }, signal: AbortSignal.timeout(20000) });
      if (r.ok) { const html = await r.text(); return full ? pageInfo(html) : parsePage(html); }
      if (r.status === 404 || r.status === 410) return null;
      if (r.status === 403 || r.status === 429) throw Object.assign(new Error(`Disney+ respondió ${r.status}`), { stop: true });
    } catch (err) {
      if (err.stop) throw err;
    }
    await sleep(1500 * (k + 1));
  }
  return undefined; // no se sabe (se reintenta en la próxima vuelta)
}

// 10-12 (el usuario con Tinker Bell: «faltan muchos títulos»): Wikidata une ~2.800 páginas con IMDb, pero Disney+
// Chile tiene ~3.700. El mapa del sitio (sitemap.xml → 490 archivos, ~42 MB cada uno, todos los países) dice qué
// páginas existen en es-cl; las que Wikidata no une se leen (nombre, año y tipo) y se identifican con IMDb por la API
// (/v1/resolve: mismo nombre latino y año ±1 en TMDB). El mapa del sitio se recorre cada 30 días.
const SITEMAP = 'https://www.disneyplus.com/sitemap.xml';
const SITEMAP_MS = 30 * 86400000;
const RESOLVE_MISS_MS = 14 * 86400000;

async function sitemapEntities() {
  const idx = await (await fetch(SITEMAP, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(30000) })).text();
  const files = [...idx.matchAll(/<loc>([^<]+)<\/loc>/g)].map((m) => m[1]);
  if (!files.length) throw new Error('mapa del sitio vacío');
  const out = new Set();
  let i = 0, failed = 0;
  await Promise.all(Array.from({ length: 8 }, async () => {
    while (i < files.length) {
      const f = files[i++];
      let ok = false;
      for (let k = 0; k < 3 && !ok; k++) {
        try {
          const r = await fetch(f, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(120000) });
          if (!r.ok) { await sleep(2000 * (k + 1)); continue; }
          // Se lee de a trozos (cada archivo pesa ~42 MB): solo se busca es-cl/browse/entity-… guardando el final del trozo
          const dec = new TextDecoder();
          let tail = '';
          for await (const chunk of r.body) {
            const txt = tail + dec.decode(chunk, { stream: true });
            for (const m of txt.matchAll(/es-cl\/browse\/(entity-[0-9a-f-]{36})/g)) out.add(m[1]);
            tail = txt.slice(-80);
          }
          ok = true;
        } catch { await sleep(2000 * (k + 1)); }
      }
      if (!ok) failed++;
    }
  }));
  if (failed > files.length / 10) throw new Error(`mapa del sitio: fallaron ${failed} de ${files.length}`);
  return [...out];
}

async function apiConfig() {
  const cfg = await (await fetch('https://tvchile.pages.dev/config.js', { signal: AbortSignal.timeout(15000) })).text();
  const base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
  const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
  return base ? { base: base.replace(/\/$/, ''), key } : null;
}

// [{ name, year, movie }] → [id de IMDb | null | undefined (no se sabe)], de a 12
async function resolveNames(api, list) {
  const out = [];
  for (let i = 0; i < list.length; i += 12) {
    const part = list.slice(i, i + 12);
    let res = null;
    for (let k = 0; k < 3 && !res; k++) {
      try {
        const r = await fetch(`${api.base}/v1/resolve?key=${encodeURIComponent(api.key)}`, {
          method: 'POST', headers: { 'Content-Type': 'application/json', 'x-api-key': api.key },
          body: JSON.stringify({ items: part.map((x) => ({ name: x.name, year: x.year, type: x.movie ? 'movie' : undefined })) }),
          signal: AbortSignal.timeout(30000),
        });
        if (r.ok) res = (await r.json())?.results || null;
      } catch {}
      if (!res) await sleep(2000 * (k + 1));
    }
    part.forEach((x, j) => {
      const hit = res ? res[j] : undefined;
      if (hit === undefined) return out.push(undefined);
      // Solo si el tipo calza (una página sin duración puede ser serie o película)
      out.push(hit?.id && (!x.movie || hit.type === 'movie') ? hit.id : null);
    });
  }
  return out;
}

/** Escribe disney/*.json en outDir. keepDir: lo ya leído entre vueltas. */
export async function buildDisneyIndex(outDir, keepDir = '.disney-copias') {
  mkdirSync(keepDir, { recursive: true });
  const stateFile = join(keepDir, 'state.json');
  // Lo guardado entre vueltas y lo del repositorio se juntan (gana lo leído más nuevo): así un recorrido hecho desde la
  // sesión y subido al repositorio llega a GitHub aunque su caché sea anterior
  const load = (f) => { try { return existsSync(f) ? JSON.parse(readFileSync(f, 'utf8')) : null; } catch { return null; } };
  const kept = load(stateFile); const seed = load(SEED);
  const state = kept || seed || { items: {} };
  if (kept && seed) {
    for (const k of ['items', 'sm']) {
      state[k] ||= {};
      for (const [id, it] of Object.entries(seed[k] || {})) if (!state[k][id] || (it.t || 0) > (state[k][id].t || 0)) state[k][id] = it;
    }
    if ((seed.smAt || 0) > (state.smAt || 0)) { state.smAt = seed.smAt; state.smList = seed.smList; }
  }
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
  // Lo que Wikidata no une: páginas del mapa del sitio de Disney+ Chile, identificadas por nombre y año
  state.sm ||= {};
  if (!stopped && Date.now() < until && (!state.smAt || now - state.smAt > SITEMAP_MS)) {
    try {
      const list = await sitemapEntities();
      state.smList = list; state.smAt = Date.now();
      console.log(`[disney] mapa del sitio: ${list.length} páginas en es-cl`);
    } catch (err) { console.warn('[disney] mapa del sitio:', err.message); }
  }
  const linked = new Set(Object.values(map));
  const extra = (state.smList || []).filter((e) => !linked.has(e)).filter((e) => {
    const it = state.sm[e];
    return !it || now - it.t > (it.v ? REFRESH_MS : MISS_MS);
  });
  let readExtra = 0;
  for (let i = 0; i < extra.length && Date.now() < until && !stopped; i += PARALLEL) {
    await Promise.all(extra.slice(i, i + PARALLEL).map(async (e) => {
      try {
        const info = await getPage(e, true);
        if (info === undefined) return;
        const old = state.sm[e] || {};
        state.sm[e] = info ? { t: Date.now(), v: info.v, n: info.name, y: info.year, m: info.movie ? 1 : 0, tt: old.n === info.name ? old.tt : undefined, rt: old.n === info.name ? old.rt : 0 }
          : { t: Date.now(), v: null };
        readExtra++;
      } catch (err) { stopped = err.message; }
    }));
  }
  const toResolve = Object.entries(state.sm).filter(([, it]) => it.v && it.n && it.y && !it.tt && now - (it.rt || 0) > RESOLVE_MISS_MS);
  if (toResolve.length && Date.now() < until) {
    try {
      const api = await apiConfig();
      for (let i = 0; i < toResolve.length && Date.now() < until; i += 120) {
        const part = toResolve.slice(i, i + 120);
        const ids = await resolveNames(api, part.map(([, it]) => ({ name: it.n, year: it.y, movie: !!it.m })));
        part.forEach(([, it], j) => { if (ids[j] !== undefined) { it.tt = ids[j] || undefined; it.rt = Date.now(); } });
        save();
      }
    } catch (err) { console.warn('[disney] identificar:', err.message); }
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
  // Los del mapa del sitio (Wikidata manda si el mismo título está en los dos; dos páginas con el mismo IMDb: ninguna)
  const seen = {};
  const smSet = new Set(state.smList || []);
  for (const [e, it] of Object.entries(state.sm)) if (it.v && it.tt && !map[it.tt] && smSet.has(e)) (seen[it.tt] ||= []).push(it);
  let fromSitemap = 0;
  for (const [tt, list] of Object.entries(seen)) {
    if (list.length !== 1) continue;
    (shards[tt.slice(-2)] ||= {})[tt] = list[0].v;
    n++; fromSitemap++;
  }
  const dir = join(outDir, 'disney');
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(dir, { recursive: true });
  for (let k = 0; k < 100; k++) {
    const s = String(k).padStart(2, '0');
    writeFileSync(join(dir, `${s}.json`), JSON.stringify(shards[s] || {}));
  }
  writeFileSync(join(dir, 'info.json'), JSON.stringify({ at: new Date().toISOString(), titles: n, linked: Object.keys(map).length, fromSitemap, readNow: read + readExtra, pending: Math.max(0, todo.length - read) }));
  console.log(`[disney] ${n} títulos con imágenes de Disney+ (${fromSitemap} por el mapa del sitio; leídas ahora ${read + readExtra}, faltan ${Math.max(0, todo.length - read)})`);
  return n;
}

// Desde la sesión: node scripts/disney-index.mjs <salida> [carpeta de lo leído]
if (import.meta.url === `file://${process.argv[1]}`) {
  await buildDisneyIndex(process.argv[2] || '.disney-copias/out', process.argv[3] || '.disney-copias');
}
