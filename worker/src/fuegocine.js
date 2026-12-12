// FuegoCine (fuegocine.com), pedido del usuario 02-12: «¿puedes usarlo como fuente?» y después «se pega mucho, además
// tiene que aportar el 100 % de su catálogo». Sitio latino con ~380 películas y 13 series.
//
// Servidores (medido el 02-12 desde la sesión):
// - GOOGLE DRIVE (varias películas y los capítulos de las series): el archivo entero, directo, con rango, desde
//   `drive.usercontent.google.com/download?id=<id>&export=download&confirm=t` (sin cuenta). El Grinch: MKV 1080p
//   WEB-DL latino + inglés, 19 MB/s. Si Drive llega a su tope de descargas del día responde una página (HTML): la
//   comprobación de 1 byte lo descarta.
// - VIDERO (videro.my, todas las películas): API pública `/api/videos/public/<id>` → lista HLS directa (1080p H.264,
//   una pista «spa»). Va LENTO: 10–450 KB/s por conexión y lo mismo en total con varias (un 1080p pide ~400 KB/s); por
//   eso va al final (como Mubiplex), solo si no hay nada mejor.
// - Unlimplay (Turnstile), Abyss (enlace escondido) y embedorigin.cc de las series (trabas contra robots): no.
//
// Índice (kv `fuegocine:idx2`): el cron, solo con algo pendiente, en una llamada a sí mismo, recorre los sitemaps cada
// 12 h y hasta 10 páginas por vuelta: películas (su página trae Unlimplay con el número de TMDB), series → temporadas →
// capítulos (Unlimplay `tv/<tmdb>/<t>/<e>`). Cada título nuevo entra al catálogo con su IMDb (TMDB) y pasa por la
// verificación como todos (REGLA 2).
//
// Consumo: ~2 subpeticiones por página una sola vez (página + TMDB la 1.ª vez de cada título) + los sitemaps 2 veces
// al día; 1 escritura por vuelta con cambios. Play: 1 lectura del índice (memoria 10 min) + 0–1 subpetición a Videro
// (guardada 30 días); Drive, 0.
import { tmdbGet, addTitles } from './catalog.js';
import { toTmdb } from './nasriplay.js';
import { lightCheck } from './health.js';
import { tmdbParts } from './epmap.js';

export const FUEGOCINE_ID = 'fuegocine';
const SITE = 'https://fuegocine.com';
const VIDERO = 'https://videro.my';
const DAY = 86400000;
const SITEMAP_MS = 12 * 3600000;
const PER_RUN = 15;
const IDX_KEY = 'fuegocine:idx2';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: FUEGOCINE_ID, name: 'FuegoCine', available: true };
const SRC = { id: FUEGOCINE_ID, available: true, limit() {}, recovered() {} };
const driveUrl = (id) => `https://drive.usercontent.google.com/download?id=${id}&export=download&confirm=t`;

let lastError = null;
let memIdx = null; // { at, value }

// idx = { at, pending: ['m|<ruta>', 's|<ruta>', 't|<ruta>', 'e|<ruta>'], done: { item: 1 },
//         titles: { 'movie:<tmdb>' | 'tv:<tmdb>': imdb | '' },
//         movies: { <tmdb>: { v?, d? } }, eps: { '<tmdb>:<t>:<e>': { d? } } }
const empty = () => ({ at: 0, pending: [], done: {}, titles: {}, movies: {}, eps: {} });

async function readIdx(c) {
  if (memIdx && Date.now() - memIdx.at < 10 * 60000) return memIdx.value;
  const saved = await c.cache.get(IDX_KEY).catch(() => null);
  const value = { ...empty(), ...(saved?.value || {}) };
  memIdx = { at: Date.now(), value };
  return value;
}

async function writeIdx(c, idx) {
  memIdx = { at: Date.now(), value: idx };
  await c.cache.set(IDX_KEY, idx, 3650 * DAY).catch(() => {});
}

async function page(url) {
  const r = await fetch(encodeURI(decodeURI(url)), { headers: { 'User-Agent': UA, Accept: 'text/html,application/xml' }, signal: AbortSignal.timeout(8000) });
  if (r.status === 404) return '';
  if (!r.ok) throw new Error(`FuegoCine HTTP ${r.status}`);
  return r.text();
}

const urls = (html, re) => [...new Set([...html.matchAll(re)].map((m) => m[1]))];
const driveOf = (html) => /drive\.google\.com\/file\/d\/([\w-]{20,})/.exec(html)?.[1] || null;

// ---------- Cron: ¿hay algo que hacer? (sin subpeticiones) ----------
export async function fuegocineDue(c) {
  if (!c.cfg.fuegocineEnabled) return false;
  const idx = await readIdx(c);
  return idx.pending.length > 0 || Date.now() - idx.at > SITEMAP_MS;
}

// Un título nuevo: su IMDb (TMDB) y al catálogo (1 subpetición, una vez por título)
async function titleOf(c, idx, kind, tmdb, add) {
  const k = `${kind}:${tmdb}`;
  if (k in idx.titles) return;
  const d = await tmdbGet(c, `/${kind}/${tmdb}`, { language: 'es-MX', append_to_response: 'external_ids' });
  if (!d) throw new Error('TMDB no respondió');
  const imdb = d.external_ids?.imdb_id || d.imdb_id || '';
  idx.titles[k] = imdb;
  const title = d.title || d.name;
  const date = d.release_date || d.first_air_date || '';
  if (imdb && title) add.push({ type: kind === 'tv' ? 'series' : 'movie', id: imdb, title, year: Number(date.slice(0, 4)) || null, poster: d.poster_path ? `https://image.tmdb.org/t/p/w342${d.poster_path}` : null });
}

// Una página del recorrido: agrega lo que encuentra (más páginas o videos) al índice
async function visit(c, idx, item, add) {
  const [k, p] = [item[0], item.slice(2)];
  if (k === 'm') {
    const html = await page(`${SITE}/movies/watch/${p}`);
    const tmdb = /unlimplay\.com\/f\/embed\/movie\/(\d+)/.exec(html)?.[1];
    if (!tmdb) return;
    const v = /videro\.my\/e\/([A-Za-z0-9]+)/.exec(html)?.[1] || null;
    const d = driveOf(html);
    if (!v && !d) return;
    await titleOf(c, idx, 'movie', tmdb, add);
    idx.movies[tmdb] = { ...(v ? { v } : {}), ...(d ? { d } : {}) };
  } else if (k === 's') {
    const html = await page(`${SITE}/shows/details/${p}`);
    for (const t of urls(html, /href="https:\/\/fuegocine\.com\/shows\/([^"]+\/seasons\/[^"]+)"/g)) if (!idx.done[`t|${t}`]) idx.pending.push(`t|${t}`);
  } else if (k === 't') {
    const html = await page(`${SITE}/shows/${p}`);
    for (const e of urls(html, /href="https:\/\/fuegocine\.com\/shows\/([^"/]+\/\d+x\d+[^"]*)"/g)) if (!idx.done[`e|${e}`]) idx.pending.push(`e|${e}`);
  } else if (k === 'e') {
    const html = await page(`${SITE}/shows/${p}`);
    const m = /unlimplay\.com\/f\/embed\/tv\/(\d+)\/(\d+)\/(\d+)/.exec(html);
    const d = driveOf(html);
    if (!m || !d) return;
    await titleOf(c, idx, 'tv', m[1], add);
    idx.eps[`${m[1]}:${Number(m[2])}:${Number(m[3])}`] = { d };
  }
}

// ---------- Cron (dentro de /v1/internal/fuegocine, con su propio cupo de 50 subpeticiones) ----------
export async function fuegocineStep(c) {
  if (!c.cfg.fuegocineEnabled) return { skipped: 'apagada' };
  const idx = structuredClone(await readIdx(c));
  let changed = false;
  const add = [];
  try {
    if (Date.now() - idx.at > SITEMAP_MS) {
      const [mx, sx] = await Promise.all([page(`${SITE}/sitemap-movies.xml`), page(`${SITE}/sitemap-show.xml`)]);
      const movies = urls(mx, /<loc>https:\/\/fuegocine\.com\/movies\/details\/([^<]+)<\/loc>/g).map((p) => `m|${p}`);
      const shows = urls(sx, /<loc>https:\/\/fuegocine\.com\/shows\/details\/([^<]+)<\/loc>/g).map((p) => `s|${p}`);
      if (!movies.length) throw new Error('FuegoCine: sitemap sin películas');
      // Las series se vuelven a recorrer en cada vuelta del sitemap (pueden sumar capítulos); las películas, una vez
      for (const s of shows) delete idx.done[s];
      for (const t of Object.keys(idx.done)) if (t.startsWith('t|')) delete idx.done[t];
      idx.pending = [...new Set([...idx.pending, ...[...movies, ...shows].filter((x) => !idx.done[x])])];
      idx.at = Date.now();
      changed = true;
    }
    // Primero las series y temporadas (abren más páginas), después capítulos y películas
    const order = (x) => ({ s: 0, t: 1, e: 2, m: 3 })[x[0]];
    const todo = [...idx.pending].sort((a, b) => order(a) - order(b)).slice(0, PER_RUN);
    const res = await Promise.all(todo.map((item) => visit(c, idx, item, add).then(() => true, (err) => {
      lastError = String(err.message || err).slice(0, 160);
      return false;
    })));
    todo.forEach((item, i) => {
      if (!res[i]) return; // se reintenta la próxima vuelta
      idx.pending = idx.pending.filter((x) => x !== item);
      idx.done[item] = 1;
      changed = true;
    });
    idx.pending = [...new Set(idx.pending)];
    if (changed) await writeIdx(c, idx);
    const added = add.length ? await addTitles(c, add).catch(() => 0) : 0;
    if (res.every(Boolean)) lastError = null;
    return { movies: Object.keys(idx.movies).length, episodes: Object.keys(idx.eps).length, pending: idx.pending.length, read: todo.length, added };
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    if (changed) await writeIdx(c, idx);
    return { error: lastError };
  }
}

// La lista HLS de un video de Videro (guardada 30 días: la dirección no cambia; «no está» 1 día)
async function videroHls(c, vid) {
  const key = `fuegocine:hls:${vid}`;
  const saved = await c.cache.get(key).catch(() => null);
  if (saved && Date.now() < saved.fresh) return saved.value?.url || null;
  try {
    const r = await fetch(`${VIDERO}/api/videos/public/${vid}?origin=${encodeURIComponent(SITE + '/')}`, {
      headers: { 'User-Agent': UA, Accept: 'application/json', Referer: `${VIDERO}/e/${vid}` },
      signal: AbortSignal.timeout(6000),
    });
    if (r.status === 404) {
      await c.cache.set(key, { url: null }, DAY).catch(() => {});
      return null;
    }
    if (!r.ok) throw new Error(`Videro HTTP ${r.status}`);
    const d = await r.json();
    const hls = d?.status === 'ready' && typeof d.hls_url === 'string' ? d.hls_url : null;
    const url = hls ? (hls.startsWith('http') ? hls : VIDERO + (hls.startsWith('/') ? '' : '/') + hls) : null;
    await c.cache.set(key, { url }, url ? 30 * DAY : DAY, url ? 365 * DAY : DAY).catch(() => {});
    return url;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return saved?.value?.url || null;
  }
}

const base = { accountId: FUEGOCINE_ID, src: SRC, pool: POOL, noSave: true };

// ---------- Play (streams.js) ----------
export async function fuegocineCandidates(c, type, id, { priority }) {
  if (!c.cfg.fuegocineEnabled) return [];
  // 12-12: numeración de TMDB (epmap.js); sin equivalente seguro, no se ofrece (entregaría otro capítulo)
  const parts = await tmdbParts(c, type, id);
  if (!parts) return [];
  const [titleId, season, episode] = parts;
  const tmdb = await toTmdb(c, type, titleId).catch(() => null);
  if (!tmdb) return [];
  const idx = await readIdx(c);
  const out = [];
  if (type === 'series') {
    const e = idx.eps[`${tmdb}:${Number(season)}:${Number(episode)}`];
    if (e?.d) out.push({ ...base, priority, stream: { url: driveUrl(e.d), name: 'FuegoCine', title: 'Latino (Drive)' }, info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] } });
    return out;
  }
  const m = idx.movies[tmdb];
  if (!m) return [];
  if (m.d) out.push({ ...base, priority, stream: { url: driveUrl(m.d), name: 'FuegoCine', title: 'Latino 1080p (Drive)' }, info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] } });
  const hls = m.v ? await videroHls(c, m.v) : null;
  // Videro es lento: al final de la lista (streams.js), solo si no hay nada mejor
  if (hls) out.push({ ...base, priority: priority + 1, slowSource: true, stream: { url: hls, name: 'FuegoCine', title: 'Latino 1080p (Videro)' }, info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] } });
  return out;
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function fuegocineCheck(c, type, id) {
  if (!c.cfg.fuegocineEnabled) return 0;
  let list;
  try {
    list = await fuegocineCandidates(c, type, type === 'series' ? `${id}:1:1` : id, { priority: 0 });
  } catch {
    return null;
  }
  let unknown = false;
  for (const s of list) {
    const check = await lightCheck(c, s.stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
    if (check.ok) return 1;
    if (check.error) unknown = true;
  }
  return unknown ? null : 0;
}

// ---------- /v1/status ----------
export async function fuegocineStatus(c) {
  const on = Boolean(c.cfg.fuegocineEnabled);
  const idx = on ? await readIdx(c) : null;
  return {
    id: FUEGOCINE_ID,
    name: 'FuegoCine (Drive y Videro: latino 1080p, películas y series)',
    available: on,
    index: idx ? { movies: Object.keys(idx.movies).length, moviesDrive: Object.values(idx.movies).filter((m) => m.d).length, episodes: Object.keys(idx.eps).length, series: Object.keys(idx.titles).filter((k) => k.startsWith('tv:')).length, pending: idx.pending.length, sitemapAt: idx.at ? new Date(idx.at).toISOString() : null } : null,
    accounts: [{
      account: 'FuegoCine (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUEGOCINE_ENABLED)',
    }],
  };
}
