// Índice de anime para AnimeNeon (06-12, pedido del usuario: «integrar AnimeNeon como fuente de video, con sus
// múltiples pistas de audio, y que aporte catálogo»). AnimeNeon (animeneon.net, SvelteKit) tiene cada idioma como una
// página aparte («monster-latino» y «monster» subtitulado), con el número de MyAnimeList en sus datos (`mal_id`), así que
// se une con IMDb sin adivinar por nombre:
//   página → mal_id → IMDb + temporada y desfase de TheTVDB (lista pública Fribb/anime-lists, la de LatAnime)
// Idiomas: «Lat» (latino) y «Sub» (japonés con subtítulos en español: va al final, como «Japonés (idioma original)»).
// El castellano no se usa.
// El video: cada capítulo (/ver/<slug>-<n>.<id>/__data.json) trae grupos de servidores; el de «Multiserver»
// (multiserver.sbs) lista Filemoon, Voe, Streamtape… con el enlace cifrado, y la propia página lo pide descifrado a su
// servidor (/embed/api/decrypt-stream) al tocar un servidor: se hace lo mismo, solo para Filemoon (el usuario dio
// permiso el 06-12). Se guarda el código de Filemoon de cada capítulo (la app ya sabe abrirlo, como LatAnime) y, si
// AnimeNeon cae, los videos siguen mientras Filemoon los tenga (REGLA 6).
// Sale en Pages (animeneon/<2 últimos dígitos del id>.json), mismo formato que LatAnime:
//   { "tt…": [[temporada, "slug.id", desfase, capítulos, "t"|"m", "lat"|"sub", [código de Filemoon por capítulo]]] }
// AnimeNeon le muestra a GitHub la revisión de Cloudflare (06-12: 403 «challenge»), así que NO corre al publicar: se
// arma desde una sesión y se guarda en el repositorio:
//   AN_LANGS=lat AN_BUDGET_MS=14400000 node scripts/animeneon-index.mjs public/app scripts/animeneon-datos
// (lo leído queda en scripts/animeneon-datos: la próxima vez solo lee lo nuevo). Tope de tiempo AN_BUDGET_MS; idiomas
// AN_LANGS (lat, sub). 0 Worker/D1 aquí. No se lee el robots.txt (regla 18b).
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { codesOf } from './servidores.mjs';

const SITE = 'https://animeneon.net';
const FRIBB = 'https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PARALLEL = 6;
const FULL_MS = 7 * 86400000;
const BUDGET_MS = Number(process.env.AN_BUDGET_MS || 7 * 60000);
// Las dos listas por idioma (la del castellano no se lee)
const LANGS = String(process.env.AN_LANGS || 'lat,sub').split(',');
const LISTS = [['lat', '/anime-latino'], ['sub', '/anime-sub-espanol']].filter(([l]) => LANGS.includes(l));

async function get(url, { json = false, tries = 3, referer, body } = {}) {
  for (let t = 0; ; t++) {
    try {
      const r = await fetch(url, {
        method: body ? 'POST' : 'GET',
        headers: {
          'User-Agent': UA,
          Accept: json ? 'application/json' : 'text/html',
          'Accept-Language': 'es-419,es;q=0.9',
          ...(referer ? { Referer: referer, Origin: new URL(referer).origin } : {}),
          ...(body ? { 'Content-Type': 'application/json' } : {}),
        },
        body: body ? JSON.stringify(body) : undefined,
        signal: AbortSignal.timeout(20000),
      });
      if (r.status === 404) return null;
      if (!r.ok) throw new Error(`HTTP ${r.status} ${r.headers.get('server') || ''} ${r.headers.get('cf-mitigated') || ''}`.trim());
      return json ? await r.json() : await r.text();
    } catch (err) {
      if (t + 1 >= tries) throw err;
      await new Promise((ok) => setTimeout(ok, 1500 * (t + 1)));
    }
  }
}

async function pool(items, fn, until) {
  let i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < items.length && Date.now() < until) await fn(items[i++]);
  }));
}

/** Datos «aplanados» de SvelteKit (__data.json) → objeto. Toma el último nodo con datos (el de la página). */
export function hydrate(j) {
  const node = (j?.nodes || []).filter((n) => n && n.type === 'data').pop();
  const d = node?.data;
  if (!Array.isArray(d)) return null;
  const memo = new Map();
  const h = (i) => {
    if (typeof i !== 'number' || i < 0) return null;
    if (memo.has(i)) return memo.get(i);
    const v = d[i];
    if (Array.isArray(v)) { const a = []; memo.set(i, a); for (const x of v) a.push(h(x)); return a; }
    if (v && typeof v === 'object') { const o = {}; memo.set(i, o); for (const k in v) o[k] = h(v[k]); return o; }
    return v;
  };
  return h(0);
}

/** «/anime/monster-latino.jJJYy-cl» → «monster-latino.jJJYy-cl» */
export const keyOf = (href) => /\/anime\/([a-z0-9-]+\.[A-Za-z0-9_-]+)/.exec(href || '')?.[1] || '';

/** Dirección del capítulo n: «monster-latino.jJJYy-cl», 3 → «/ver/monster-latino-3.jJJYy-cl» */
export function episodePath(key, n) {
  const dot = key.lastIndexOf('.');
  return `/ver/${key.slice(0, dot)}-${n}${key.slice(dot)}`;
}

/** De la página de Multiserver: { nombre del servidor en minúsculas: texto cifrado de su botón } */
export function multiserverButtons(html) {
  const out = {};
  for (const m of (html || '').matchAll(/go_to_player\('([^']+)'\)[\s\S]{0,400}?<span>([^<]+)<\/span>/g)) out[m[2].trim().toLowerCase()] ||= m[1];
  return out;
}
// Botones de Multiserver que vale la pena pedir (1 pedido cada uno: máx. 3), en orden de preferencia
const MS_ORDER = [/filemoon|byse/, /hgcloud|wish/, /mp4upload/, /ok\.ru/, /uqload/, /sendvid/, /yourupload/, /mixdrop/];
const MS_MAX = 3;

/** Los códigos de un capítulo ('' si nada que la app abra). 26-12: todos los servidores, no solo Filemoon. */
export async function episodeCode(key, n) {
  const j = await get(`${SITE}${episodePath(key, n)}/__data.json`, { json: true });
  if (!j) return '';
  const data = hydrate(j);
  const servers = (data?.groups || []).flatMap((g) => g?.servers || []);
  const urls = servers.map((s) => s?.link || '');
  for (const s of servers) {
    if (!/multiserver/i.test(s?.hostKey || s?.link || '')) continue;
    const buttons = multiserverButtons(await get(s.link, { referer: `${SITE}/` }));
    let asked = 0;
    for (const re of MS_ORDER) {
      const name = Object.keys(buttons).find((k) => re.test(k));
      if (!name || asked >= MS_MAX) continue;
      asked++;
      const out = await get(new URL('/embed/api/decrypt-stream', s.link).href, { json: true, referer: s.link, body: { encrypted: buttons[name] } }).catch(() => null);
      if (out?.url) urls.push(out.url);
    }
  }
  return codesOf(urls);
}

/**
 * Une las páginas con IMDb. animes: { key: [mal, tipo, capítulos, idioma] }. fribb: anime-list-full.json.
 * Devuelve { shards, links, skipped }. Formato de cada entrada: [temporada, key, desfase, capítulos, "t"|"m", idioma].
 */
export function buildIndex(animes, fribb) {
  const malFribb = new Map();
  for (const e of fribb) {
    const mal = Number(e.mal_id);
    const imdbs = (Array.isArray(e.imdb_id) ? e.imdb_id : [e.imdb_id]).filter((x) => /^tt\d+$/.test(x || ''));
    if (!mal || !imdbs.length) continue;
    const season = e.season && Number.isFinite(Number(e.season.tvdb)) ? Number(e.season.tvdb) : null;
    const offset = Number(e.episode_offset?.tvdb ?? 0) || 0;
    malFribb.set(mal, { imdb: imdbs[0], season, offset, movie: String(e.type).toUpperCase() === 'MOVIE' });
  }
  const shards = {};
  let links = 0;
  const skipped = { noMal: 0, noImdb: 0, dup: 0 };
  // El latino primero: si hay dos páginas para la misma temporada, gana la latina (y entre iguales, la primera)
  const order = Object.entries(animes).sort((a, b) => (a[1][3] === 'lat' ? 0 : 1) - (b[1][3] === 'lat' ? 0 : 1));
  for (const [key, [mal, kind, eps, lang]] of order) {
    if (!mal) { skipped.noMal++; continue; }
    const f = malFribb.get(Number(mal));
    if (!f) { skipped.noImdb++; continue; }
    const movie = f.movie || /movie|pel[ií]cula/i.test(kind || '');
    let entry;
    if (movie) entry = [-1, key, 0, 1, 'm', lang];
    else {
      let s = f.season ?? 1;
      const offset = f.offset;
      // Igual que LatAnime: la 1.ª temporada desde el capítulo 1 va con numeración seguida (One Piece y otros largos);
      // la API cuenta los capítulos de las temporadas anteriores de nuestra ficha
      if (s === 1 && offset === 0) s = -1;
      entry = [s, key, offset, eps || 0, 't', lang];
    }
    const list = ((shards[f.imdb.slice(-2)] ||= {})[f.imdb] ||= []);
    if (list.some((x) => x[1] === key || (x[5] === lang && x[4] === entry[4] && x[0] === entry[0] && x[2] === entry[2]))) { skipped.dup++; continue; }
    list.push(entry);
    links++;
  }
  for (const body of Object.values(shards)) for (const list of Object.values(body)) list.sort((a, b) => a[0] - b[0] || a[2] - b[2] || (a[5] === 'lat' ? -1 : 1));
  return { shards, links, skipped };
}

async function getFribb(keepFile) {
  try {
    const v = await get(FRIBB, { json: true });
    if (!Array.isArray(v)) throw new Error('formato');
    writeFileSync(keepFile, JSON.stringify(v));
    return v;
  } catch (err) {
    console.warn('[animeneon] sin lista IMDb↔MyAnimeList nueva:', err.message);
    return existsSync(keepFile) ? JSON.parse(readFileSync(keepFile, 'utf8')) : null;
  }
}

/** Escribe animeneon/*.json en outDir. keepDir: lo ya leído entre vueltas. */
export async function buildAnimeneonIndex(outDir, keepDir = '.anime-copias') {
  const until = Date.now() + BUDGET_MS;
  mkdirSync(keepDir, { recursive: true });
  const stateFile = join(keepDir, 'animeneon.json');
  const state = existsSync(stateFile) ? JSON.parse(readFileSync(stateFile, 'utf8')) : {};
  state.animes ||= {}; // key → [mal, tipo, capítulos, idioma]
  state.eps ||= {}; // key → [código por capítulo; null = sin leer]
  state.fullAt ||= {};
  const save = () => writeFileSync(stateFile, JSON.stringify(state));

  // 1) Qué páginas hay: cada lista entera cada 7 días; si no, sus 3 primeras páginas (lo nuevo)
  const found = new Map(); // key → idioma
  let listErr = '';
  for (const [lang, path] of LISTS) {
    const page = async (p) => {
      const j = await get(`${SITE}${path}/__data.json?page=${p}`, { json: true }).catch((err) => { if (!listErr) listErr = `${path} p${p}: ${err.message}`; return null; });
      const d = hydrate(j);
      for (const a of d?.animes || []) { const k = keyOf(a?.href); if (k && !found.has(k)) found.set(k, lang); }
      return Number(d?.totalPages) || 1;
    };
    const total = await page(1);
    const full = Date.now() - (state.fullAt[lang] || 0) > FULL_MS;
    const last = full ? Math.min(total, 400) : Math.min(3, total);
    let failed = 0;
    await pool(Array.from({ length: Math.max(0, last - 1) }, (_, i) => i + 2), async (p) => { if (!(await page(p).catch(() => 0))) failed++; }, until);
    if (full && !failed && Date.now() < until) state.fullAt[lang] = Date.now();
  }

  // 2) Las páginas nuevas (y las que siguen en emisión, por sus capítulos nuevos): número de MyAnimeList y capítulos
  const airing = new Set(state.airing || []);
  const todo = [...found.keys()].filter((k) => !state.animes[k] || airing.has(k));
  todo.sort((a, b) => (found.get(a) === 'lat' ? 0 : 1) - (found.get(b) === 'lat' ? 0 : 1));
  let read = 0;
  await pool(todo, async (key) => {
    try {
      const j = await get(`${SITE}/anime/${key}/__data.json`, { json: true });
      const a = hydrate(j)?.anime;
      if (!a) return;
      const lang = a.language === 'Lat' ? 'lat' : a.language === 'Sub' ? 'sub' : '';
      if (!lang) { state.animes[key] = [0, '', 0, '']; return; }
      const nums = (a.episodes || []).map((e) => Number(e?.number)).filter((n) => n > 0);
      const eps = Math.max(nums.length ? Math.max(...nums) : 0, Number(a.totalEpisodeCount) || 0);
      state.animes[key] = [Number(a.mal_id) || 0, String(a.type || ''), eps, lang];
      if (a.status === 'RELEASING' || a.status === 'NOT_YET_RELEASED') airing.add(key); else airing.delete(key);
      read++;
    } catch { /* la próxima vuelta */ }
  }, until);
  state.airing = [...airing];
  save();
  console.log(`[animeneon] ${Object.keys(state.animes).length} animes conocidos (${found.size} listados, ${read} leídos)`);
  if (listErr) console.warn('[animeneon] lista:', listErr);
  // Sin ninguna lista (p. ej. la revisión de Cloudflare): no se toca el índice publicado
  if (!found.size) { console.warn('[animeneon] no se pudo leer ninguna lista: el índice queda como estaba'); return; }

  // 3) Unir con IMDb
  const fribb = await getFribb(join(keepDir, 'fribb.json'));
  if (!fribb) return;
  const { shards, links, skipped } = buildIndex(state.animes, fribb);

  // 4) El código de Filemoon de cada capítulo de lo unido (cada capítulo una sola vez; '' = no tiene Filemoon). El
  // latino primero, después el subtitulado. Lo que no alcance queda para la vuelta siguiente
  const want = [];
  for (const body of Object.values(shards)) for (const list of Object.values(body)) for (const e of list) {
    const codes = (state.eps[e[1]] ||= []);
    const v2 = (state.v2 ||= {})[e[1]] || [];
    // 26-12: lo que quedó sin nada se vuelve a leer una vez (antes solo se guardaba Filemoon). AN_ALL=1 relee todo, para sumar
    // los otros servidores a lo que solo tiene Filemoon
    for (let n = 1; n <= (e[3] || 0); n++) if (codes[n - 1] == null || (!v2[n - 1] && (!codes[n - 1] || process.env.AN_ALL === '1'))) want.push([e[1], n, e[5]]);
  }
  want.sort((a, b) => (a[2] === 'lat' ? 0 : 1) - (b[2] === 'lat' ? 0 : 1));
  let epRead = 0;
  let epFailed = 0;
  await pool(want, async ([key, n]) => {
    try {
      const codes = await episodeCode(key, n);
      if (codes || state.eps[key][n - 1] == null) state.eps[key][n - 1] = codes;
      (state.v2[key] ||= [])[n - 1] = 1;
      if (++epRead % 300 === 0) { save(); console.log(`[animeneon] capítulos: ${epRead} de ${want.length}`); }
    } catch {
      epFailed++;
    }
  }, until);
  save();
  console.log(`[animeneon] capítulos: ${epRead} leídos, ${epFailed} fallaron, ${want.length - epRead} pendientes`);

  // 5) Salida: solo las entradas con al menos un capítulo con Filemoon (sin video no hay título: REGLA 2)
  const out = {};
  let withVideo = 0;
  for (const [k, body] of Object.entries(shards)) for (const [id, list] of Object.entries(body)) {
    const keep = [];
    for (const e of list) {
      const codes = Array.from({ length: e[3] || 0 }, (_, i) => state.eps[e[1]]?.[i] || '');
      if (!codes.some(Boolean)) continue;
      keep.push([...e, codes]);
    }
    if (keep.length) { (out[k] ||= {})[id] = keep; withVideo++; }
  }
  mkdirSync(join(outDir, 'animeneon'), { recursive: true });
  for (let i = 0; i < 100; i++) {
    const k = String(i).padStart(2, '0');
    writeFileSync(join(outDir, 'animeneon', `${k}.json`), JSON.stringify(out[k] || {}));
  }
  const all = [];
  for (const body of Object.values(out)) for (const [id, list] of Object.entries(body)) all.push([id, list.some((x) => x[4] === 't') ? 't' : 'm']);
  writeFileSync(join(outDir, 'animeneon', 'all.json'), JSON.stringify(all));
  writeFileSync(join(outDir, 'animeneon', 'info.json'), JSON.stringify({ at: new Date().toISOString(), titles: all.length, links, animes: Object.keys(state.animes).length, pendingEpisodes: want.length - epRead, skipped }));
  console.log(`[animeneon] índice: ${links} páginas unidas, ${withVideo} títulos de IMDb con video (sin unir: ${JSON.stringify(skipped)})`);
}

// Para probarlo a mano: node scripts/animeneon-index.mjs <carpeta de salida> [carpeta de lo guardado]
if (import.meta.url === `file://${process.argv[1]}`) await buildAnimeneonIndex(process.argv[2] || '.web-dist', process.argv[3] || '.anime-copias');
