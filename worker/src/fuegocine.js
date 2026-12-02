// FuegoCine (fuegocine.com), pedido del usuario 02-12: «¿puedes usarlo como fuente?». Sitio latino con ~380 películas
// (y 13 series, que por ahora no se usan: van en otro servidor, embedorigin.cc, con trabas contra robots). Cada
// película trae 3–4 servidores; se usa VIDERO (videro.my): su página es una app que lee una API pública
// (`/api/videos/public/<id>`) que entrega la lista HLS directa (`/hls/<hash>/index.m3u8`), sin cuenta, sin pase que venza
// y sin pedir Referer. Medido el 02-12 desde la sesión: 1080p H.264 + UNA pista AAC «spa» (el sitio dice latino), trozos
// de 5–7 s. Los otros servidores no sirven aquí: Unlimplay pide un desafío de Cloudflare (Turnstile), Abyss esconde el
// enlace y Google Drive necesita sesión.
//
// Cómo se conecta con nuestro catálogo: la página de cada película trae también el reproductor de Unlimplay con el
// número de TMDB (`/embed/movie/<tmdb>`). El cron arma de a poco un índice TMDB → id de Videro (kv `fuegocine:idx`) y
// suma esas películas al catálogo (pasan por la verificación como todas: REGLA 2). Al reproducir: TMDB del título →
// índice → API de Videro (1 subpetición, guardada 30 días) → la lista HLS.
//
// Consumo: el cron solo trabaja con algo pendiente: el sitemap cada 12 h (1 subpetición) y hasta 8 películas nuevas por
// vuelta (1 página + 1 TMDB cada una), en una llamada a sí mismo con su propio cupo; 1 escritura por vuelta con cambios.
// Play: 1 lectura del índice (en memoria 10 min) + 0–1 subpetición a Videro.
import { tmdbGet, addTitles } from './catalog.js';
import { toTmdb } from './nasriplay.js';
import { lightCheck } from './health.js';

export const FUEGOCINE_ID = 'fuegocine';
const SITE = 'https://fuegocine.com';
const VIDERO = 'https://videro.my';
const DAY = 86400000;
const SITEMAP_MS = 12 * 3600000;
const PER_RUN = 8;
const IDX_KEY = 'fuegocine:idx';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: FUEGOCINE_ID, name: 'FuegoCine', available: true };
const SRC = { id: FUEGOCINE_ID, available: true, limit() {}, recovered() {} };

let lastError = null;
let memIdx = null; // { at, value }

async function readIdx(c) {
  if (memIdx && Date.now() - memIdx.at < 10 * 60000) return memIdx.value;
  const saved = await c.cache.get(IDX_KEY).catch(() => null);
  const value = saved?.value || { at: 0, pending: [], done: {}, movies: {} };
  memIdx = { at: Date.now(), value };
  return value;
}

async function writeIdx(c, idx) {
  memIdx = { at: Date.now(), value: idx };
  await c.cache.set(IDX_KEY, idx, 3650 * DAY).catch(() => {});
}

async function page(url) {
  const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'text/html,application/xml' }, signal: AbortSignal.timeout(8000) });
  if (!r.ok) throw new Error(`FuegoCine HTTP ${r.status}`);
  return r.text();
}

// ---------- Cron: ¿hay algo que hacer? (sin subpeticiones) ----------
export async function fuegocineDue(c) {
  if (!c.cfg.fuegocineEnabled) return false;
  const idx = await readIdx(c);
  return idx.pending.length > 0 || Date.now() - idx.at > SITEMAP_MS;
}

// ---------- Cron (dentro de /v1/internal/fuegocine, con su propio cupo de 50 subpeticiones) ----------
export async function fuegocineStep(c) {
  if (!c.cfg.fuegocineEnabled) return { skipped: 'apagada' };
  const idx = structuredClone(await readIdx(c));
  let changed = false;
  try {
    if (Date.now() - idx.at > SITEMAP_MS) {
      const xml = await page(`${SITE}/sitemap-movies.xml`);
      const paths = [...xml.matchAll(/<loc>https:\/\/fuegocine\.com\/movies\/details\/([^<]+)<\/loc>/g)].map((m) => m[1]);
      if (!paths.length) throw new Error('FuegoCine: sitemap sin películas');
      idx.pending = [...new Set([...idx.pending, ...paths.filter((p) => !idx.done[p])])];
      idx.at = Date.now();
      changed = true;
    }
    const todo = idx.pending.slice(0, PER_RUN);
    const found = await Promise.all(todo.map(async (p) => {
      try {
        const html = await page(`${SITE}/movies/watch/${p}`);
        const tmdb = /unlimplay\.com\/f\/embed\/movie\/(\d+)/.exec(html)?.[1];
        const vid = /videro\.my\/e\/([A-Za-z0-9]+)/.exec(html)?.[1];
        if (!tmdb || !vid) return { p, ok: true };
        const d = await tmdbGet(c, `/movie/${tmdb}`, { language: 'es-MX', append_to_response: 'external_ids' });
        const imdb = d?.external_ids?.imdb_id || d?.imdb_id || null;
        return { p, ok: true, tmdb, vid, imdb, title: d?.title || null, year: Number(String(d?.release_date || '').slice(0, 4)) || null, poster: d?.poster_path ? `https://image.tmdb.org/t/p/w342${d.poster_path}` : null };
      } catch (err) {
        lastError = String(err.message || err).slice(0, 160);
        return { p, ok: false };
      }
    }));
    const add = [];
    for (const f of found) {
      if (!f.ok) continue; // se reintenta la próxima vuelta
      idx.pending = idx.pending.filter((x) => x !== f.p);
      idx.done[f.p] = 1;
      changed = true;
      if (!f.tmdb) continue;
      idx.movies[f.tmdb] = f.vid;
      if (f.imdb && f.title) add.push({ type: 'movie', id: f.imdb, title: f.title, year: f.year, poster: f.poster });
    }
    if (changed) await writeIdx(c, idx);
    const added = add.length ? await addTitles(c, add).catch(() => 0) : 0;
    if (found.every((f) => f.ok)) lastError = null;
    return { movies: Object.keys(idx.movies).length, pending: idx.pending.length, read: found.length, added };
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

// ---------- Play (streams.js) ----------
export async function fuegocineCandidates(c, type, id, { priority }) {
  if (!c.cfg.fuegocineEnabled || type !== 'movie') return [];
  const tmdb = await toTmdb(c, type, id.split(':')[0]).catch(() => null);
  if (!tmdb) return [];
  const vid = (await readIdx(c)).movies[tmdb];
  if (!vid) return [];
  const url = await videroHls(c, vid);
  if (!url) return [];
  return [{
    stream: { url, name: 'FuegoCine', title: 'Latino 1080p' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: FUEGOCINE_ID,
    src: SRC,
    pool: POOL,
    priority,
    noSave: true, // ya queda guardada aquí (kv fuegocine:hls:<id>)
  }];
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function fuegocineCheck(c, type, id) {
  if (!c.cfg.fuegocineEnabled || type !== 'movie') return 0;
  let list;
  try {
    list = await fuegocineCandidates(c, type, id, { priority: 0 });
  } catch {
    return null;
  }
  if (!list.length) return 0;
  const check = await lightCheck(c, list[0].stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
  return check.ok ? 1 : check.error ? null : 0;
}

// ---------- /v1/status ----------
export async function fuegocineStatus(c) {
  const on = Boolean(c.cfg.fuegocineEnabled);
  const idx = on ? await readIdx(c) : null;
  return {
    id: FUEGOCINE_ID,
    name: 'FuegoCine (Videro: HLS latino 1080p, solo películas)',
    available: on,
    index: idx ? { movies: Object.keys(idx.movies).length, pending: idx.pending.length, sitemapAt: idx.at ? new Date(idx.at).toISOString() : null } : null,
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
