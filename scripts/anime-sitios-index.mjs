// Índices de anime de varios sitios a la vez (06-12, pedido del usuario: «busca e integra muchas fuentes de animé, las
// mejores, idealmente multipista; lo más importante latino o con subtítulos en latino; buena calidad»). Mismo molde que
// LatAnime (scripts/latanime-index.mjs): el sitio es solo un índice; por cada capítulo se guarda el código de su video
// en un servidor que la app ya sabe abrir desde la casa (Filemoon/Byse, 1080p, y Savefiles de respaldo). Así:
//   - la API no le pide nada a estos sitios (0 subpeticiones en el play),
//   - si un sitio cae, sus videos se siguen viendo mientras el servidor los tenga (REGLA 6).
// Sitios (revisados el 06-12 desde la sesión; responden sin desafío de Cloudflare):
//   jkanime     jkanime.org: ~5.100 animes; cada capítulo trae sus servidores con idioma (1 = japonés con subtítulos en
//               español, 3 = latino): un mismo capítulo puede tener las dos pistas.
//   monoschinos monoschinos.st: ~4.500 animes subtitulados en español (mismo motor que LatAnime).
// Descartados el 06-12: anime-latino.com (le muestra a los programas una página anti-robots: no se salta), JKAnime.net y
// AnimeLatinoHD (desafío de Cloudflare), TioAnime (solo Mega/Voe/YourUpload), AnimeDBS (sección para adultos y
// servidores de descarga), y los espejos HenaoJara/VerAnimes/AnimeFLV.one (la misma red que MonosChinos2).
// Sale en Pages (<sitio>/<2 últimos dígitos del id>.json, el mismo formato de LatAnime):
//   { "tt…": [[temporada, "clave", desfase, capítulos, "t"|"m", "lat"|"sub", ["fm,sv:xx" por capítulo]]] }
//   código por capítulo: «abc» = Filemoon, «sv:abc» = Savefiles; varios separados por coma; '' = sin video.
// Corre en cada publicación de la web (deploy-web.mjs), con un tiempo tope por sitio: la 1.ª vez el recorrido completo
// tarda varias vueltas (lo leído se guarda en .anime-copias entre vueltas). Cada capítulo se lee una sola vez; los de lo
// que sigue en emisión, una vez al día. Nunca se lee robots.txt (regla 18b).
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { buildIndex, namesOf } from './latanime-index.mjs';
import { codesOf } from './servidores.mjs';

const FRIBB = 'https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json';
const MANAMI = 'https://github.com/manami-project/anime-offline-database/releases/latest/download/anime-offline-database-minified.json';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const PARALLEL = 6;
const FULL_MS = 7 * 86400000;
const ONGOING_MS = 86400000;
// Por sitio y por vuelta: la publicación de GitHub tiene un tope de 25 min para todo. El primer recorrido completo se
// hizo desde la sesión (AS_BUDGET_MS grande) y quedó como punto de partida en scripts/anime-sitios-datos/
const BUDGET_MS = Number(process.env.AS_BUDGET_MS || 3.5 * 60000);
const SEED_DIR = new URL('./anime-sitios-datos/', import.meta.url).pathname;
const MAX_PROBE = 2000; // tope de capítulos de una página (One Piece ~1.150)

// ---------- Utilidades ----------
async function getText(url, tries = 3) {
  for (let t = 0; ; t++) {
    try {
      const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'text/html,application/json', 'Accept-Language': 'es-419,es;q=0.9' }, signal: AbortSignal.timeout(20000) });
      if (r.status === 404 || r.status === 410) return null;
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      const txt = await r.text();
      if (/<title>Just a moment/i.test(txt)) throw new Error('desafío de Cloudflare');
      return txt;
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

const b64 = (s) => { try { return Buffer.from(s, 'base64').toString('utf8').trim(); } catch { return ''; } };
const decode = (s) => String(s || '').replace(/&#0?39;|&apos;/g, "'").replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/&#8217;/g, '’').replace(/&#(\d+);/g, (_, n) => String.fromCharCode(Number(n))).trim();
// ---------- Adaptadores ----------
// Cada uno: list(full) → { slug: {…} } (lo que hay en el directorio); page(slug, item) → { name, alt, langs, movie,
// ongoing, base } (datos de la página del anime); episode(page, n) → { lat: 'códigos', sub: 'códigos' } | null (404)

/** jkanime.org: directorio en JSON dentro de la página (30 por página) */
export function jkDirectory(html) {
  const m = /var animes ?= ?(\{[\s\S]*?\});\s*\n/.exec(html);
  if (!m) return null;
  try { return JSON.parse(m[1]); } catch { return null; }
}
export function jkPage(html) {
  const flat = html.replace(/\s+/g, ' ');
  const idiomas = /Idiomas:(.{0,300}?)(?:Episodios|Duraci)/i.exec(flat)?.[1]?.replace(/<[^>]+>/g, ' ') || '';
  const alts = [];
  const altBlock = /Titulos Alternativos(.{0,1500}?)(?:<\/ul>|<\/div>\s*<\/div>)/i.exec(flat)?.[1] || '';
  for (const m of altBlock.replace(/<[^>]+>/g, '|').split('|').map((x) => decode(x)).filter(Boolean)) {
    if (!/^(ingles|japones|sinonimos?|espa[nñ]ol|frances|aleman|coreano|chino)$/i.test(m) && !/[぀-ヿ一-鿿]/.test(m)) alts.push(m);
  }
  const tipo = /Tipo:\s*<\/span>\s*([^<|]{1,30})/i.exec(flat)?.[1] || /Tipo:[^A-Za-z]{0,40}([A-Za-z ]{3,20})/i.exec(flat.replace(/<[^>]+>/g, ' '))?.[1] || '';
  return {
    alt: alts.slice(0, 3).join(' / '),
    lat: /latino/i.test(idiomas),
    sub: /japon/i.test(idiomas) || !/latino/i.test(idiomas),
    movie: /pel[ií]cula/i.test(tipo),
  };
}
export function jkEpisode(html) {
  const m = /var servers = (\[[\s\S]*?\]);/.exec(html);
  if (!m) return { lat: '', sub: '' };
  let list = [];
  try { list = JSON.parse(m[1]); } catch { /* sin servidores */ }
  const urls = { lat: [], sub: [] };
  for (const s of list) {
    const lang = Number(s.lang) === 3 ? 'lat' : Number(s.lang) === 1 ? 'sub' : '';
    if (lang) urls[lang].push(b64(s.remote || ''));
  }
  return { lat: codesOf(urls.lat), sub: codesOf(urls.sub) };
}

/** monoschinos.st: directorio /animes?p=N, capítulos /ver/<base>-episodio-N, servidores en data-player (base64) */
export function mcPage(html) {
  const flat = html.replace(/\s+/g, ' ');
  const name = decode(/<h1[^>]*>([^<]+)<\/h1>/.exec(flat)?.[1]);
  const dd = (label) => decode(new RegExp(`<dt[^>]*>\\s*${label}\\s*</dt>\\s*<dd[^>]*>(.*?)</dd>`, 'i').exec(flat)?.[1]?.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' '));
  const base = /\/ver\/([a-z0-9-]+?)-episodio-\d+/.exec(flat)?.[1] || '';
  return {
    name,
    alt: [dd('Nombre original'), dd('Nombre alternativo')].filter((x) => x && x !== name).join(' / '),
    movie: /pel[ií]cula/i.test(dd('Tipo')),
    ongoing: /emisi|estreno/i.test(dd('Estado')),
    base,
  };
}
export function mcEpisode(html) {
  return codesOf([...html.matchAll(/data-player="([^"]+)"/g)].map((m) => b64(m[1])));
}

// ---------- Recorrido por sitio ----------
// Lo guardado entre vueltas (.anime-copias) o, si es más viejo o no está, el punto de partida del repositorio
function loadState(keepDir, id) {
  const f = join(keepDir, `sitios-${id}.json`);
  const read = (x) => { try { return existsSync(x) ? JSON.parse(readFileSync(x, 'utf8')) : null; } catch { return null; } };
  const kept = read(f);
  const seed = read(join(SEED_DIR, `sitios-${id}.json`));
  const state = (seed && (!kept || (seed.savedAt || 0) > (kept.savedAt || 0)) ? seed : kept) || { fullAt: 0, items: {}, pages: {}, eps: {}, probedAt: {} };
  return { file: f, state };
}
const saveState = (s) => { s.state.savedAt = Date.now(); writeFileSync(s.file, JSON.stringify(s.state)); };

/**
 * Lee los capítulos de una página desde el que falta hasta el primer 404 (de a 6). eps[slug] = { lat: [...], sub: [...] }.
 * get(n) devuelve null si el capítulo no existe, o { lat, sub }.
 */
async function probeEpisodes(st, slug, get, until) {
  const e = (st.eps[slug] ||= { lat: [], sub: [] });
  let n = Math.max(e.lat.length, e.sub.length) + 1;
  for (;;) {
    if (Date.now() > until || n > MAX_PROBE) return false;
    const batch = Array.from({ length: PARALLEL }, (_, i) => n + i);
    const res = await Promise.all(batch.map((k) => get(k).catch(() => undefined)));
    for (let i = 0; i < res.length; i++) {
      const r = res[i];
      if (r === undefined) return false; // falló la red: se sigue otra vuelta
      if (r === null) { st.probedAt[slug] = Date.now(); return true; }
      e.lat[batch[i] - 1] = r.lat || '';
      e.sub[batch[i] - 1] = r.sub || '';
    }
    n += PARALLEL;
  }
}

/**
 * Vuelve a leer los capítulos ya conocidos de una página para sumar sus otros servidores (26-12). Lo que no responda o ya no
 * esté conserva lo guardado (REGLA 6). Devuelve true si la terminó.
 */
async function refreshEpisodes(st, slug, get, until) {
  const e = st.eps[slug] || { lat: [], sub: [] };
  const last = Math.max(e.lat.length, e.sub.length);
  for (let n = 1; n <= last; n += PARALLEL) {
    if (Date.now() > until) return false;
    const batch = Array.from({ length: Math.min(PARALLEL, last - n + 1) }, (_, i) => n + i);
    const res = await Promise.all(batch.map((k) => get(k).catch(() => undefined)));
    if (res.every((r) => r === undefined)) return false; // el sitio no responde
    res.forEach((r, i) => {
      if (!r) return;
      if (r.lat) e.lat[batch[i] - 1] = r.lat;
      if (r.sub) e.sub[batch[i] - 1] = r.sub;
    });
  }
  (st.v2 ||= {})[slug] = 1;
  return true;
}

async function runJk(st, until) {
  const SITE = 'https://jkanime.org';
  const full = Date.now() - (st.fullAt || 0) > FULL_MS || !Object.keys(st.items).length;
  const first = jkDirectory(await getText(`${SITE}/directorio?p=1`) || '');
  if (!first) throw new Error('directorio sin datos');
  const last = full ? Math.min(first.last_page || 1, 400) : 3;
  const add = (d) => { for (const x of d?.data || []) st.items[x.slug] = { title: x.title, short: x.short_title || '', type: x.type || '', status: x.status || '' }; };
  add(first);
  let failed = 0;
  await pool(Array.from({ length: Math.max(0, last - 1) }, (_, i) => i + 2), async (p) => {
    try { add(jkDirectory(await getText(`${SITE}/directorio?p=${p}`) || '')); } catch { failed++; }
  }, until);
  if (full && !failed) st.fullAt = Date.now();
  // Páginas de anime aún no leídas (nombres alternativos, idiomas, tipo)
  const todo = Object.keys(st.items).filter((s) => !st.pages[s]);
  await pool(todo, async (slug) => {
    try {
      const h = await getText(`${SITE}/${slug}/`);
      if (!h) return;
      const it = st.items[slug];
      const p = jkPage(h);
      st.pages[slug] = { name: it.title, alt: [it.short !== it.title ? it.short : '', p.alt].filter(Boolean).join(' / '), lat: p.lat, sub: p.sub, movie: p.movie || /movie|pel/i.test(it.type), ongoing: !/finish|conclu/i.test(it.status) };
    } catch { /* otra vuelta */ }
  }, until);
  return { listed: Object.keys(st.items).length, pages: Object.keys(st.pages).length, pending: todo.length };
}

async function runMc(st, until) {
  const SITE = 'https://monoschinos.st';
  const full = Date.now() - (st.fullAt || 0) > FULL_MS || !Object.keys(st.items).length;
  const listPage = async (p) => {
    const h = await getText(`${SITE}/animes?p=${p}`) || '';
    for (const m of h.matchAll(/href="https:\/\/monoschinos\.st\/anime\/([^"#?/]+)"/g)) st.items[m[1]] ||= {};
    return Math.max(0, ...[...h.matchAll(/[?&]p=(\d+)/g)].map((m) => Number(m[1])));
  };
  const lastPage = await listPage(1);
  let failed = 0;
  await pool(Array.from({ length: Math.max(0, (full ? Math.min(lastPage, 400) : 3) - 1) }, (_, i) => i + 2), (p) => listPage(p).catch(() => failed++), until);
  if (full && !failed) st.fullAt = Date.now();
  const todo = Object.keys(st.items).filter((s) => !st.pages[s] && !/castellano/i.test(s));
  await pool(todo, async (slug) => {
    try {
      const h = await getText(`${SITE}/anime/${slug}`);
      if (!h) return;
      const p = mcPage(h);
      if (p.name && p.base) st.pages[slug] = { ...p, lat: /latino/i.test(slug), sub: !/latino/i.test(slug) };
    } catch { /* otra vuelta */ }
  }, until);
  return { listed: Object.keys(st.items).length, pages: Object.keys(st.pages).length, pending: todo.length };
}

// ---------- Unión con IMDb y salida ----------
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

/** JKAnime y MonosChinos: nombre → MyAnimeList → IMDb (buildIndex de LatAnime) y después los capítulos de lo unido */
async function indexByName(id, st, manami, fribb, episodeGet, until) {
  const pages = {};
  for (const [slug, p] of Object.entries(st.pages)) {
    const known = Math.max(st.eps[slug]?.lat?.length || 0, st.eps[slug]?.sub?.length || 0);
    const eps = p.movie ? 1 : Math.max(known, 2);
    if (p.lat) pages[`${slug}@lat`] = [p.name, p.alt, eps];
    if (p.sub) pages[`${slug}@sub`] = [p.name, p.alt, eps];
  }
  const { shards, links, skipped } = buildIndex(pages, manami, fribb, { langFor: (key) => key.split('@')[1] });
  // Capítulos de lo unido: lo nunca leído primero; lo que sigue en emisión, una vez al día
  const slugs = new Set();
  for (const body of Object.values(shards)) for (const list of Object.values(body)) for (const e of list) slugs.add(e[1].split('@')[0]);
  const order = [...slugs].sort((a, b) => (st.probedAt[a] || 0) - (st.probedAt[b] || 0));
  let probed = 0;
  for (const slug of order) {
    if (Date.now() > until) break;
    const done = st.probedAt[slug];
    if (done && (st.pages[slug]?.movie || !st.pages[slug]?.ongoing || Date.now() - done < ONGOING_MS)) continue;
    if (await probeEpisodes(st, slug, (n) => episodeGet(slug, n), until)) { probed++; if (!done) (st.v2 ||= {})[slug] = 1; }
  }
  // 26-12: los leídos antes de guardar todos los servidores se releen de a poco, primero los que tienen más capítulos sin nada
  st.v2 ||= {};
  const holes = (s) => ['lat', 'sub'].reduce((n, l) => n + (st.pages[s]?.[l] ? (st.eps[s]?.[l] || []).filter((x) => !x).length : 0), 0);
  const old = order.filter((s) => st.probedAt[s] && !st.v2[s]).map((s) => [holes(s), s]).sort((a, b) => b[0] - a[0]);
  let refreshed = 0;
  for (const [, slug] of old) {
    if (Date.now() > until) break;
    if (await refreshEpisodes(st, slug, (n) => episodeGet(slug, n), until)) refreshed++;
  }
  if (old.length) console.log(`[anime-sitios] ${id}: ${refreshed} de ${old.length} páginas releídas para sumar sus otros servidores`);
  // [temporada, clave, desfase, capítulos, tipo, idioma, [códigos]]; sin ningún código, la entrada no va
  for (const body of Object.values(shards)) for (const [tt, list] of Object.entries(body)) {
    const keep = [];
    for (const e of list) {
      const [slug, lang] = e[1].split('@');
      // «Part 2» / «Cour 2» / «Parte 2» que empieza en el capítulo 1: no se sabe dónde cae en la temporada
      const pn = `${st.pages[slug]?.name || ''} ${slug}`;
      if (e[4] === 't' && e[2] === 0 && /\b(part|parte|cour)[\s-]*([2-9])\b|\b(2nd|second|3rd|third)[\s-]+(cour|part)\b/i.test(pn)) continue;
      const codes = (st.eps[slug]?.[lang] || []).map((x) => x || '');
      if (!codes.some(Boolean)) continue;
      e[3] = e[4] === 'm' ? 1 : codes.length;
      e.push(e[4] === 'm' ? [codes.find(Boolean)] : codes);
      keep.push(e);
    }
    if (keep.length) body[tt] = keep; else delete body[tt];
  }
  return { shards, links, skipped, probed, pendingEps: order.filter((s) => !st.probedAt[s]).length };
}

async function getJsonFile(url, keepFile, label) {
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(120000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const v = await r.json();
    writeFileSync(keepFile, JSON.stringify(v));
    return v;
  } catch (err) {
    console.warn(`[anime-sitios] sin ${label} nueva:`, err.message);
    return existsSync(keepFile) ? JSON.parse(readFileSync(keepFile, 'utf8')) : null;
  }
}

export const SITES = ['jkanime', 'monoschinos'];

/** Escribe <sitio>/*.json en outDir para los sitios pedidos. keepDir: lo ya leído entre vueltas. */
export async function buildAnimeSitesIndex(outDir, keepDir = '.anime-copias', sites = SITES) {
  mkdirSync(keepDir, { recursive: true });
  const fribb = await getJsonFile(FRIBB, join(keepDir, 'fribb.json'), 'lista IMDb↔MyAnimeList');
  const manamiAll = await getJsonFile(MANAMI, join(keepDir, 'manami.json'), 'base de nombres de anime');
  const manami = manamiAll?.data || manamiAll;
  for (const id of sites) {
    const until = Date.now() + BUDGET_MS;
    const s = loadState(keepDir, id);
    if (!fribb || !manami) { console.warn('[anime-sitios] sin las listas para unir con IMDb'); return; }
    // Guardado cada 2 min (un recorrido largo cortado a la mitad no pierde lo leído)
    const timer = setInterval(() => saveState(s), 120000);
    // Si el sitio no responde, se publica igual lo que ya se sabe (sus videos siguen en Filemoon: REGLA 6)
    let r = {};
    try {
      r = id === 'jkanime' ? await runJk(s.state, until) : await runMc(s.state, until);
    } catch (err) {
      console.warn(`[anime-sitios] ${id}: el sitio no respondió (${err.message}); se publica lo ya leído`);
      r = { error: String(err.message || err).slice(0, 120) };
    }
    saveState(s);
    try {
      const get = id === 'jkanime'
        ? async (slug, n) => { const h = await getText(`https://jkanime.org/${slug}/${n}/`); return h == null ? null : jkEpisode(h); }
        : async (slug, n) => {
          const base = s.state.pages[slug]?.base;
          const h = base ? await getText(`https://monoschinos.st/ver/${base}-episodio-${n}`) : null;
          if (h == null) return null;
          const code = mcEpisode(h);
          return s.state.pages[slug].lat ? { lat: code, sub: '' } : { lat: '', sub: code };
        };
      const idx = await indexByName(id, s.state, manami, fribb, get, r.error ? 0 : until + 60000);
      saveState(s);
      const n = writeShards(outDir, id, idx.shards, { ...r, links: idx.links, skipped: idx.skipped, probed: idx.probed, pendingEps: idx.pendingEps });
      console.log(`[anime-sitios] ${id}: ${n} títulos de IMDb (${JSON.stringify({ ...r, probed: idx.probed, pendingEps: idx.pendingEps, skipped: idx.skipped })})`);
    } catch (err) {
      saveState(s);
      console.warn(`[anime-sitios] ${id} no actualizado:`, err.message);
    }
    clearInterval(timer);
  }
}

// Para probarlo a mano: node scripts/anime-sitios-index.mjs <salida> [guardado] [sitio,sitio]
if (import.meta.url === `file://${process.argv[1]}`) await buildAnimeSitesIndex(process.argv[2] || '.web-dist', process.argv[3] || '.anime-copias', process.argv[4] ? process.argv[4].split(',') : SITES);
