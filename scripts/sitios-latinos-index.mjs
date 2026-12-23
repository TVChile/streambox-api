// Índices de sitios latinos que no son de anime (23-12, pedido del usuario: «integra RetroTVE y DoramasFlix»). Mismo
// molde que JKAnime/MonosChinos (scripts/anime-sitios-index.mjs): el sitio es solo un índice; por cada capítulo se
// guarda el código de su video en un servidor que la app ya sabe abrir desde la casa. Así la API no le pide nada a estos
// sitios al reproducir, y si un sitio cae sus videos siguen mientras el servidor los tenga (REGLA 6).
// Sitios (revisados el 23-12 desde la sesión; responden sin desafío de Cloudflare):
//   retrotve     retrotve.com: ~255 películas y ~350 series clásicas, casi todo en latino. Películas casi siempre en
//                Filemoon; series sobre todo en ok.ru (también YourUpload, sendvid, Mega: la app no los abre).
//                Cada reproductor sale de /?trembed=<n>&trid=<id>&trtype=<1 película | 2 capítulo>.
//   doramasflix  (23-12: su API le responde 403 a GitHub: el índice se arma DESDE LA SESIÓN, como AnimeNeon:
//                `SL_BUDGET_MS=5400000 node scripts/sitios-latinos-index.mjs public/app scripts/sitios-latinos-datos doramasflix`
//                y se copia `latinos-doramasflix.json` a scripts/sitios-latinos-datos/doramasflix.json; GitHub publica lo guardado)
//                doramasflix.in: su propia API GraphQL (user-api.seriesapi.co, la que usa su página) trae el número de
//                TMDB y los idiomas de cada título (38 = latino); 436 doramas y 238 películas con latino (23-12). Cada
//                capítulo trae sus servidores por idioma con un enlace corto cuyo contenido (visible) es la dirección
//                real: Filemoon (byse…), StreamWish (ghbrisk…), Doodstream y Primeload (estos dos no se usan).
// Identificación con IMDb: DoramasFlix por su número de TMDB y RetroTVE por nombre + año, las dos con /v1/resolve de la
// API (una vez por título, guardado). Temporadas y capítulos con la numeración de TMDB (la de los dos sitios; la API la
// traduce con epmap.js).
// Sale en Pages (<sitio>/<2 últimos dígitos del id>.json, el formato de LatAnime; solo latino):
//   { "tt…": [[temporada, "clave", 0, capítulos, "t"|"m", "lat", ["código por capítulo"]]] }
//   código: «abc» = Filemoon, «sw:abc» = StreamWish, «ok:123» = ok.ru; varios separados por coma; '' = sin video.
// Corre en cada publicación completa de la web (deploy-web.mjs) con un tiempo tope por sitio; lo leído queda en
// .anime-copias entre vueltas. El primer recorrido completo se hizo desde la sesión y quedó como punto de partida en
// scripts/sitios-latinos-datos/. Cada capítulo se lee una vez; lo que sigue en emisión, una vez al día. Nunca se lee
// robots.txt (regla 18b).
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PARALLEL = 6;
const FULL_MS = 7 * 86400000;
const ONGOING_MS = 86400000;
const BUDGET_MS = Number(process.env.SL_BUDGET_MS || 3.5 * 60000);
const SEED_DIR = new URL('./sitios-latinos-datos/', import.meta.url).pathname;
export const SITES = ['retrotve', 'doramasflix'];

// ---------- Utilidades ----------
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));
async function req(url, opts = {}, tries = 3) {
  for (let t = 0; ; t++) {
    try {
      const r = await fetch(url, { ...opts, headers: { 'User-Agent': UA, 'Accept-Language': 'es-419,es;q=0.9', ...(opts.headers || {}) }, signal: AbortSignal.timeout(opts.timeout || 25000) });
      if (r.status === 404 || r.status === 410) return null;
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      const txt = await r.text();
      if (/<title>Just a moment/i.test(txt)) throw new Error('desafío de Cloudflare');
      return txt;
    } catch (err) {
      if (t + 1 >= tries) throw err;
      await sleep(1500 * (t + 1));
    }
  }
}
async function pool(items, fn, until) {
  let i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < items.length && Date.now() < until) await fn(items[i++]);
  }));
}
const decode = (s) => String(s || '').replace(/&#0?39;|&apos;/g, "'").replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/&#8217;/g, '’').replace(/&#(\d+);/g, (_, n) => String.fromCharCode(Number(n))).trim();

// ---------- Servidores: dirección del reproductor → código ----------
const BYSE = /^https?:\/\/[^/]*(?:byse[a-z]*|filemoon)\.[a-z.]+\/[ed]\/([A-Za-z0-9]{4,64})/i;
const SW = /^https?:\/\/(?:www\.)?(?:streamwish|embedwish|hanerix|hglink|ghbrisk|wishembed|strwish|awish|playerwish|sfastwish|wishfast|cdnwish|mwish|dwish|flaswish|obeywish|jodwish|swhoi|swdyu|iplayerhls|wishonly|streamhg)\.[a-z.]+\/(?:e|v|f)\/([A-Za-z0-9]{6,32})/i;
const OK = /^(?:https?:)?\/\/(?:www\.|m\.)?ok\.ru\/video(?:embed)?\/(\d{5,20})/i;
const VOE = /^https?:\/\/(?:www\.)?voe\.sx\/(?:e\/)?([A-Za-z0-9]{8,20})/i;

/** De varias direcciones de reproductores, los códigos que la app sabe abrir (uno por servidor, en este orden). */
export function codesOf(urls) {
  const pick = (re, pre) => { for (const u of urls) { const m = re.exec(u || ''); if (m) return pre + m[1]; } return ''; };
  return [pick(BYSE, ''), pick(SW, 'sw:'), pick(OK, 'ok:'), pick(VOE, 'vo:')].filter(Boolean).join(',');
}

// ---------- Estado entre vueltas ----------
function loadState(keepDir, id) {
  const f = join(keepDir, `latinos-${id}.json`);
  const read = (x) => { try { return existsSync(x) ? JSON.parse(readFileSync(x, 'utf8')) : null; } catch { return null; } };
  const kept = read(f);
  const seed = read(join(SEED_DIR, `${id}.json`));
  // Un estado sin nada (p. ej. de una vuelta en que el sitio no respondió) nunca le gana al del repositorio
  const size = (x) => Object.keys(x?.eps || {}).length;
  const state = (seed && (!kept || size(kept) < size(seed) || (seed.savedAt || 0) > (kept.savedAt || 0)) ? seed : kept) || { fullAt: 0, items: {}, eps: {}, probedAt: {}, imdb: {} };
  return { file: f, state };
}
const saveState = (s) => { s.state.savedAt = Date.now(); writeFileSync(s.file, JSON.stringify(s.state)); };

// ---------- API de la casa (/v1/resolve) ----------
async function apiConfig() {
  const base = process.env.API_BASE || 'https://tvchile.pages.dev';
  const cfg = await (await fetch(`${base.replace(/\/$/, '')}/config.js`, { signal: AbortSignal.timeout(15000) })).text();
  const api = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
  const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
  return api ? { base: api.replace(/\/$/, ''), key } : null;
}
// [{ name, year, type } | { tmdb, type }] → [id | null (no está) | undefined (no se supo)], de a 12
async function resolveItems(api, list) {
  const out = [];
  for (let i = 0; i < list.length; i += 12) {
    const part = list.slice(i, i + 12);
    let res = null;
    for (let k = 0; k < 3 && !res; k++) {
      try {
        const r = await fetch(`${api.base}/v1/resolve`, {
          method: 'POST', headers: { 'Content-Type': 'application/json', 'x-api-key': api.key },
          body: JSON.stringify({ items: part }), signal: AbortSignal.timeout(30000),
        });
        if (r.ok) res = (await r.json())?.results || null;
      } catch { /* reintento */ }
      if (!res) await sleep(2000 * (k + 1));
    }
    part.forEach((x, j) => {
      const hit = res ? res[j] : undefined;
      out.push(hit === undefined ? undefined : hit?.id && hit.type === x.type ? hit.id : null);
    });
  }
  return out;
}

// ---------- RetroTVE ----------
const RT = 'https://retrotve.com';
const RT_SKIP = /^(mega|yourupload|mediafire|1fichier|sendvid|ouo|download|descargar)$/i;

/** Las opciones de reproductor de una página: [{ n, name, lang }] (lang: lat | cast | sub | '') */
export function rtOptions(html) {
  const out = [];
  const re = /data-tplayernv="Opt(\d+)"([\s\S]{0,500}?)<\/li>/g;
  let m;
  while ((m = re.exec(html))) {
    const body = m[2];
    const spans = [...body.matchAll(/<span>([\s\S]*?)<\/span>/g)].map((x) => decode(x[1].replace(/<[^>]+>/g, ' ')).replace(/\s+/g, ' ').trim());
    const flag = /alt="([A-Z]{2})"/.exec(body)?.[1] || '';
    const label = spans.join(' ');
    const lang = /latino/i.test(label) || flag === 'MX' ? 'lat' : /castellano/i.test(label) || flag === 'ES' ? 'cast' : /subtitulado|ingl[eé]s/i.test(label) || flag === 'US' ? 'sub' : '';
    out.push({ n: Number(m[1]), name: spans[0] || '', lang });
  }
  return out;
}
/** Datos de una página de película o serie: nombre, año, tipo, lista de capítulos { 's:e': url } */
export function rtPage(html) {
  const flat = html.replace(/\s+/g, ' ');
  let name = decode(/<h1 class="Title">([^<]+)/.exec(flat)?.[1] || '');
  let year = Number(/\((\d{4})\)\s*$/.exec(name)?.[1]) || 0;
  name = name.replace(/\s*\(\d{4}\)\s*$/, '').trim();
  if (!year) year = Number(/<span class="Date[^"]*">[^<]*?(\d{4})/.exec(flat)?.[1] || /"datePublished":"(\d{4})/.exec(flat)?.[1]) || 0;
  const eps = {};
  for (const u of new Set([...flat.matchAll(/https:\/\/retrotve\.com\/seriestv\/[a-z0-9-]+\/?/g)].map((x) => x[0]))) {
    const m = /-(\d{1,2})x(\d{1,4})\/?$/.exec(u) || /temporada-?(\d{1,2})-episodio-?(\d{1,4})\/?$/.exec(u);
    if (m) eps[`${Number(m[1])}:${Number(m[2])}`] = u;
  }
  const sub = /subtitulad/i.test(flat) && !/latino/i.test(flat);
  return { name, year, eps, sub };
}

async function rtEmbeds(pageUrl, html, trtype) {
  const trid = /trid=(\d+)/.exec(html)?.[1];
  if (!trid) return '';
  const opts = rtOptions(html).filter((o) => !RT_SKIP.test(o.name) && o.lang !== 'cast' && o.lang !== 'sub');
  const urls = [];
  for (const o of opts.slice(0, 5)) {
    const h = await req(`${RT}/?trembed=${o.n - 1}&trid=${trid}&trtype=${trtype}`, { headers: { Referer: pageUrl }, timeout: 15000 }).catch(() => null);
    const src = /<iframe[^>]+src="([^"]+)"/i.exec(h || '')?.[1];
    if (src) urls.push(src.startsWith('//') ? `https:${src}` : src);
  }
  return codesOf(urls);
}

async function runRetro(st, until, api) {
  const full = Date.now() - (st.fullAt || 0) > FULL_MS || !Object.keys(st.items).length;
  if (full) {
    for (const [kind, type] of [['movies', 'movie'], ['series', 'series']]) {
      const xml = await req(`${RT}/${kind}-sitemap.xml`);
      for (const m of (xml || '').matchAll(/<loc>(https:\/\/retrotve\.com\/(?:pelicula|serie)\/[^<]+)<\/loc>/g)) st.items[m[1]] ||= { type };
    }
    st.fullAt = Date.now();
  }
  // Páginas aún no leídas: nombre, año, idioma, capítulos (y en películas, sus reproductores)
  const todo = Object.keys(st.items).filter((u) => !st.items[u].name && !st.items[u].gone);
  await pool(todo, async (u) => {
    try {
      const h = await req(u);
      if (!h) { st.items[u].gone = true; return; }
      const p = rtPage(h);
      Object.assign(st.items[u], { name: p.name, year: p.year, sub: p.sub, eps: st.items[u].type === 'series' ? p.eps : undefined });
      if (st.items[u].type === 'movie' && !p.sub) { st.eps[u] = { '1:1': await rtEmbeds(u, h, 1) }; st.probedAt[u] = Date.now(); }
    } catch { /* otra vuelta */ }
  }, until);
  // IMDb por nombre + año (una vez por título)
  if (api) {
    const need = Object.keys(st.items).filter((u) => st.items[u].name && !st.items[u].sub && st.imdb[u] === undefined);
    for (let i = 0; i < need.length && Date.now() < until; i += 48) {
      const part = need.slice(i, i + 48);
      const ids = await resolveItems(api, part.map((u) => ({ name: st.items[u].name, year: st.items[u].year || undefined, type: st.items[u].type })));
      part.forEach((u, j) => { if (ids[j] !== undefined) st.imdb[u] = ids[j]; });
    }
  }
  // Capítulos de las series identificadas: lo nunca leído primero; cada serie, completa de una vez
  const series = Object.keys(st.items).filter((u) => st.items[u].type === 'series' && st.imdb[u] && st.items[u].eps);
  series.sort((a, b) => (st.probedAt[a] || 0) - (st.probedAt[b] || 0));
  let probed = 0;
  for (const u of series) {
    if (Date.now() > until) break;
    if (st.probedAt[u] && Date.now() - st.probedAt[u] < 30 * 86400000) continue; // series viejas: cada 30 días
    const have = (st.eps[u] ||= {});
    const list = Object.entries(st.items[u].eps).filter(([k]) => have[k] === undefined);
    let failed = false;
    await pool(list, async ([k, eu]) => {
      try {
        const h = await req(eu);
        have[k] = h ? await rtEmbeds(eu, h, 2) : '';
      } catch { failed = true; }
    }, until);
    if (!failed && list.every(([k]) => have[k] !== undefined)) { st.probedAt[u] = Date.now(); probed++; }
  }
  return { listed: Object.keys(st.items).length, identified: Object.values(st.imdb).filter(Boolean).length, probed, pending: series.filter((u) => !st.probedAt[u]).length };
}

// ---------- DoramasFlix ----------
const GQL = 'https://user-api.seriesapi.co/graphql';
const APP = 'com.asiapp.doramasgo';
const LATINO = '38';
// Su API pone un límite (medido el 23-12: tras ~14 pedidos de servidores seguidos responde «Too Many Requests» en esos
// campos). Se piden de a 8, con pausa entre pedidos; si igual avisa el límite, se espera y se reintenta lo que faltó
const LINKS_PER_REQ = 8;
const PAUSE_MS = 4000;
async function gql(query) {
  const txt = await req(GQL, {
    method: 'POST', timeout: 60000,
    headers: { 'Content-Type': 'application/json', Origin: 'https://doramasflix.in', Referer: 'https://doramasflix.in/' },
    body: JSON.stringify({ query }),
  });
  const j = JSON.parse(txt || '{}');
  if (!j.data) throw new Error(`GraphQL: ${JSON.stringify(j.errors || j).slice(0, 120)}`);
  return j.data;
}
/** Servidores de varios capítulos o películas: { alias: links_online } solo de los que llegaron (null = límite). */
async function linksOf(field, ids, until) {
  const out = {};
  for (let i = 0; i < ids.length; i += LINKS_PER_REQ) {
    const part = ids.slice(i, i + LINKS_PER_REQ);
    for (let tries = 0; tries < 4; tries++) {
      if (Date.now() > until) return out;
      const todo = part.filter((id) => !(id in out));
      if (!todo.length) break;
      const d = await gql(`query{${todo.map((id, j) => `l${j}:${field}(id:${q(id)},app:${q(APP)}){links_online{lang link}}`).join(' ')}}`);
      todo.forEach((id, j) => { if (d[`l${j}`]) out[id] = d[`l${j}`].links_online || []; });
      await sleep(todo.some((id) => !(id in out)) ? 30000 : PAUSE_MS);
    }
  }
  return out;
}
/** Enlace corto de DoramasFlix → dirección real del reproductor (va visible dentro del enlace). */
export function dfLink(link) {
  try {
    const part = String(link || '').split('/e/').pop().split('.')[1];
    const j = JSON.parse(Buffer.from(part, 'base64url').toString('utf8'));
    return Buffer.from(String(j.link || ''), 'base64').toString('utf8');
  } catch { return ''; }
}
const q = (s) => JSON.stringify(String(s));

async function runDoramas(st, until, api) {
  const full = Date.now() - (st.fullAt || 0) > ONGOING_MS || !Object.keys(st.items).length; // el listado: 1 vez al día (~10 pedidos)
  if (full) {
    for (const [kind, type] of [['Dorama', 'series'], ['Movie', 'movie']]) {
      const date = type === 'movie' ? 'release_date' : 'first_air_date';
      const seasons = type === 'movie' ? '' : 'seasons{season_number number_of_episodes_online}';
      for (let page = 1; page <= 20; page++) {
        const d = await gql(`query{pagination${kind}(limit:500,page:${page}){pageInfo{hasNextPage} items{_id slug name name_es tmdb_id ${date} languages ${seasons}}}}`);
        const r = d[`pagination${kind}`];
        for (const x of r?.items || []) {
          if (!(x.languages || []).includes(LATINO) || !x.tmdb_id) continue;
          const old = st.items[x.slug] || {};
          const seas = Object.fromEntries((x.seasons || []).map((s) => [s.season_number, s.number_of_episodes_online || 0]));
          st.items[x.slug] = { ...old, id: x._id, type, tmdb: Number(x.tmdb_id), name: x.name_es || x.name, year: Number(String(x[date] || '').slice(0, 4)) || 0, seasons: type === 'series' ? seas : undefined };
          // Capítulos nuevos desde la última vez: se vuelve a mirar esa serie
          if (type === 'series' && JSON.stringify(old.seasons || {}) !== JSON.stringify(seas)) delete st.probedAt[x.slug];
        }
        if (!r?.pageInfo?.hasNextPage) break;
      }
    }
    st.fullAt = Date.now();
  }
  // IMDb por el número de TMDB (una vez por título)
  if (api) {
    const need = Object.keys(st.items).filter((k) => st.imdb[k] === undefined);
    for (let i = 0; i < need.length && Date.now() < until; i += 48) {
      const part = need.slice(i, i + 48);
      const ids = await resolveItems(api, part.map((k) => ({ tmdb: st.items[k].tmdb, type: st.items[k].type, name: st.items[k].name })));
      part.forEach((k, j) => { if (ids[j] !== undefined) st.imdb[k] = ids[j]; });
    }
  }
  const latinCodes = (links) => codesOf((links || []).filter((l) => String(l.lang) === LATINO).map((l) => dfLink(l.link)));
  // Películas (las vacías se vuelven a mirar cada 7 días)
  const movies = Object.keys(st.items).filter((k) => st.items[k].type === 'movie' && st.imdb[k] && (!st.probedAt[k] || (!st.eps[k]?.['1:1'] && Date.now() - st.probedAt[k] > FULL_MS)));
  try {
    const got = await linksOf('getMovieLinks', movies.map((k) => st.items[k].id), until);
    for (const k of movies) {
      const links = got[st.items[k].id];
      if (!links) continue;
      st.eps[k] = { '1:1': latinCodes(links) };
      st.probedAt[k] = Date.now();
    }
  } catch { /* otra vuelta */ }
  // Series: los capítulos de cada temporada (id por su nombre «<serie>-<t>x<c>», de a 40) y sus servidores (de a 25)
  const series = Object.keys(st.items).filter((k) => st.items[k].type === 'series' && st.imdb[k]);
  series.sort((a, b) => (st.probedAt[a] || 0) - (st.probedAt[b] || 0));
  let probed = 0;
  for (const k of series) {
    if (Date.now() > until) break;
    if (st.probedAt[k] && Date.now() - st.probedAt[k] < ONGOING_MS) continue;
    const have = (st.eps[k] ||= {});
    const want = [];
    for (const [s, n] of Object.entries(st.items[k].seasons || {})) for (let e = 1; e <= n; e++) if (!have[`${s}:${e}`]) want.push([Number(s), e]);
    if (!want.length) { st.probedAt[k] = Date.now(); continue; }
    try {
      let complete = true;
      for (let i = 0; i < want.length; i += 40) {
        const part = want.slice(i, i + 40);
        const ids = await gql(`query{${part.map(([s, e], j) => `e${j}:detailEpisode(filter:{slug:${q(`${k}-${s}x${e}`)}}){_id}`).join(' ')}}`);
        const got = part.map((p, j) => [p, ids[`e${j}`]?._id]).filter(([, id]) => id);
        const links = await linksOf('getEpisodeLinks', got.map(([, id]) => id), until);
        for (const [[s, e], id] of got) {
          if (links[id]) have[`${s}:${e}`] = latinCodes(links[id]); else complete = false;
        }
      }
      if (complete) { st.probedAt[k] = Date.now(); probed++; }
    } catch { /* otra vuelta */ }
  }
  return { listed: Object.keys(st.items).length, identified: Object.values(st.imdb).filter(Boolean).length, probed, pending: series.filter((k) => !st.probedAt[k]).length };
}

// ---------- Salida ----------
function buildShards(st) {
  const shards = {};
  for (const [key, it] of Object.entries(st.items)) {
    const tt = st.imdb[key];
    const eps = st.eps[key];
    if (!tt || !eps) continue;
    const body = (shards[tt.slice(-2)] ||= {});
    const list = (body[tt] ||= []);
    if (it.type === 'movie') {
      if (eps['1:1']) list.push([1, key, 0, 1, 'm', 'lat', [eps['1:1']]]);
      continue;
    }
    const bySeason = {};
    for (const [k, code] of Object.entries(eps)) {
      const [s, e] = k.split(':').map(Number);
      if (!s || !e || !code) continue;
      (bySeason[s] ||= [])[e - 1] = code;
    }
    for (const [s, codes] of Object.entries(bySeason)) {
      const arr = Array.from({ length: codes.length }, (_, i) => codes[i] || '');
      if (arr.some(Boolean)) list.push([Number(s), key, 0, arr.length, 't', 'lat', arr]);
    }
    if (!list.length) delete body[tt];
  }
  return shards;
}
function writeShards(outDir, id, shards, info) {
  mkdirSync(join(outDir, id), { recursive: true });
  for (let i = 0; i < 100; i++) {
    const k = String(i).padStart(2, '0');
    writeFileSync(join(outDir, id, `${k}.json`), JSON.stringify(shards[k] || {}));
  }
  const all = [];
  for (const body of Object.values(shards)) for (const [tt, list] of Object.entries(body)) all.push([tt, list.some((x) => x[4] === 't') ? 't' : 'm']);
  writeFileSync(join(outDir, id, 'all.json'), JSON.stringify(all));
  writeFileSync(join(outDir, id, 'info.json'), JSON.stringify({ at: new Date().toISOString(), titles: all.length, ...info }));
  return all.length;
}

/** Escribe <sitio>/*.json en outDir para los sitios pedidos. keepDir: lo ya leído entre vueltas. */
export async function buildLatinSitesIndex(outDir, keepDir = '.anime-copias', sites = SITES) {
  mkdirSync(keepDir, { recursive: true });
  const api = await apiConfig().catch(() => null);
  if (!api) console.warn('[sitios-latinos] sin la API: no se identifican títulos nuevos');
  for (const id of sites) {
    const until = Date.now() + BUDGET_MS;
    const s = loadState(keepDir, id);
    const timer = setInterval(() => saveState(s), 120000);
    let r = {};
    try {
      r = id === 'retrotve' ? await runRetro(s.state, until, api) : await runDoramas(s.state, until, api);
    } catch (err) {
      // Si el sitio no responde, se publica igual lo ya leído (sus videos siguen en su servidor: REGLA 6)
      console.warn(`[sitios-latinos] ${id}: el sitio no respondió (${err.message}); se publica lo ya leído`);
      r = { error: String(err.message || err).slice(0, 120) };
    }
    clearInterval(timer);
    saveState(s);
    const n = writeShards(outDir, id, buildShards(s.state), r);
    console.log(`[sitios-latinos] ${id}: ${n} títulos de IMDb (${JSON.stringify(r)})`);
  }
}

// Para probarlo a mano: node scripts/sitios-latinos-index.mjs <salida> [guardado] [sitio,sitio]
if (import.meta.url === `file://${process.argv[1]}`) await buildLatinSitesIndex(process.argv[2] || '.web-dist', process.argv[3] || '.anime-copias', process.argv[4] ? process.argv[4].split(',') : SITES);
