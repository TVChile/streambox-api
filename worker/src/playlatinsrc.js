// PlayLatinSRC (playlatinsrc.co), pedido del usuario 15-12: API pública de embeds por ID de IMDb (~22.700 películas y
// ~2.300 series, 61.000 capítulos), cada título con sus versiones «latino», «castellano» y «subtitulado». Solo se usa el
// LATINO. RESPONDE al Worker (comprobado 15-12 con /v1/probetmp).
//   1. GET /movie/<imdb> (o /serial/<imdb>) → la página trae un token (dura ~1 h)
//   2. POST /api/embed-links {type, id, token} → servidores por versión. Película: [{version, name, url}];
//      serie: TODAS sus temporadas y capítulos de una vez (una sola versión por serie; numeración de TMDB: Futurama 6×1
//      es «Renacimiento»)
//   3. Se usan sus servidores Dropload (dr0pstream.com/e/<código>) y SuperVideo (superplayer.ws/e/<código>): los dos
//      sirven el MISMO archivo desde dropcdn.io. Su página trae el m3u8 dentro de un script empaquetado («p,a,c,k,e,d»)
//      que se decodifica como TEXTO (unpackPacker: nunca se ejecuta nada).
// El enlace del video va atado a quien lo saca (15-12: sacado por la API daba 403 en el teléfono, como Vimeos, que usa
// el mismo programa de servidor): la API solo entrega el CÓDIGO de Dropload/SuperVideo (como los videos guardados de
// hosters.js) y la app lo saca desde la casa (Dropload.kt; LG: sources.js). Solo apps con hs=1. La API usa
// videoOf (con el User-Agent de la app) solo para VERIFICAR que el archivo existe.
// dropcdn le responde 403 a Cloudflare: el Worker no puede probar el video. REGLA 2: la verificación confirma que la
// versión latina existe y que la página de su servidor trae el video (un archivo borrado dice «no longer available»);
// si en la casa no se ve en ninguna fuente, /dead lo oculta. Doodstream y Mixdrop no se usan (la app no los abre).
// No aporta títulos nuevos al catálogo (su API no tiene listado): confirma los que ya existen. Nunca se guarda su enlace
// (vence a las 4 h). REGLA 6: si PlayLatinSRC cae, los códigos de Dropload guardados (kv pls:*) siguen sirviendo.
// Consumo: por título, la 1.ª vez 2 subpeticiones (página + embed-links; serie: una vez al día para TODOS sus capítulos),
// guardadas; por play 0 (la app saca el video); la verificación, 1 a Dropload. Se apaga con «playlatinsrc» en
// FUENTES_APAGADAS.
import { tmdbParts } from './epmap.js';
import { hosterItem, reportEmbeds } from './hosters.js';

export const PLAYLATINSRC_ID = 'playlatinsrc';
const NAME = 'PlayLatinSRC';
const DAY = 86400000;
const KEEP = 3650 * DAY;
const MISS = 2 * DAY;
const PAGE_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
// El de PlayerActivity.UA (enlaces directos de la app de Android). El token del video va atado a él: NO cambiarlo sin
// cambiarlo también en la app
export const APP_UA = 'Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36 TVChileApp';
const SERVERS = [
  { re: /^https?:\/\/(?:www\.)?(dr0pstream\.com|dropload\.[a-z]+)\/(?:e\/|embed-)?([A-Za-z0-9]{8,20})/i, host: 'dropload' },
  { re: /^https?:\/\/(?:www\.)?(superplayer\.ws|supervideo\.[a-z]+)\/(?:e\/|embed-)?([A-Za-z0-9]{8,20})/i, host: 'supervideo' },
  { re: /^https?:\/\/(?:www\.)?((?:mixdrop|mxdrop)\.[a-z]+)\/[ef]\/([A-Za-z0-9]{6,32})/i, host: 'mixdrop' }, // 26-12: último
];
const ORIGIN = { dropload: 'https://dr0pstream.com', supervideo: 'https://superplayer.ws' };
const memo = new Map(); // `${host}:${code}` → { url, at }
const MEMO_MS = 3600000; // el enlace vale 4 h (e=14400): se usa 1 h

let lastError = null;
let lastOk = null;
const fail = (e) => { lastError = String(e?.message || e).slice(0, 160); };

/** Decodifica el empaquetado «eval(function(p,a,c,k,e,d)…)» como TEXTO (sin ejecutar nada). */
export function unpackPacker(html) {
  const m = /\}\('([\s\S]*)',(\d+),(\d+),'([\s\S]*?)'\.split\('\|'\)/.exec(html || '');
  if (!m) return '';
  const p = m[1];
  const a = Number(m[2]);
  const n = Number(m[3]);
  const k = m[4].split('|');
  if (!(a >= 2 && a <= 62) || n > 20000) return '';
  const d = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';
  const b = (x) => (x >= a ? b(Math.floor(x / a)) : '') + d[x % a];
  const dic = new Map();
  for (let i = 0; i < n; i++) dic.set(b(i), k[i] || b(i));
  return p.replace(/\b\w+\b/g, (w) => (dic.has(w) ? dic.get(w) : w));
}

/** El m3u8 de la página de Dropload/SuperVideo, o null. */
export function masterOf(html) {
  const text = unpackPacker(html) || String(html || '');
  return /file\s*:\s*"(https:\/\/[^"]+\.m3u8[^"]*)"/.exec(text)?.[1] || null;
}
export const fileGone = (html) => /no longer available|file (?:was )?(?:not found|deleted)|expired or has been deleted/i.test(html || '');

/** De una lista de fuentes [{version?, url}], los servidores que sabemos abrir: [{host, code}] (Dropload primero). */
export function serversOf(sources, { needLatino = true } = {}) {
  const out = [];
  for (const s of sources || []) {
    if (needLatino && String(s?.version || 'latino').toLowerCase() !== 'latino') continue;
    for (const sv of SERVERS) {
      const m = sv.re.exec(String(s?.url || ''));
      if (m && !out.some((o) => o.code === m[2])) out.push({ host: sv.host, code: m[2] });
    }
  }
  const at = (x) => SERVERS.findIndex((s) => s.host === x.host);
  return out.sort((x, y) => at(x) - at(y)).slice(0, 3);
}

async function embedLinks(c, kind, imdb) {
  const base = c.cfg.playlatinsrcUrl;
  const pagePath = `${kind === 'tv' ? '/serial' : '/movie'}/${imdb}`;
  const r = await fetch(base + pagePath, { headers: { 'User-Agent': PAGE_UA, Accept: 'text/html' }, signal: AbortSignal.timeout(7000) });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`PlayLatinSRC HTTP ${r.status}`);
  const html = await r.text();
  const token = /token:\s*"([^"]+)"/.exec(html)?.[1];
  if (!token) {
    // 26-12: lo que no tiene lo muestra con el reproductor de OTRO sitio (un <iframe id="player" src="https://unlimplay…">)
    // y sin token: es «no lo tiene». Antes se tomaba como «no se sabe» y atascaba la verificación del catálogo entero
    if (/<iframe[^>]+id="player"[^>]+src="https?:\/\//i.test(html)) return null;
    throw new Error('PlayLatinSRC: la página no trae token');
  }
  const p = await fetch(`${base}/api/embed-links`, {
    method: 'POST',
    headers: { 'User-Agent': PAGE_UA, 'Content-Type': 'application/json', Origin: base, Referer: base + pagePath },
    body: JSON.stringify({ type: kind, id: imdb, token }),
    signal: AbortSignal.timeout(7000),
  });
  if (!p.ok) throw new Error(`PlayLatinSRC embed-links HTTP ${p.status}`);
  const d = await p.json();
  if (!d?.ok) return null;
  return d;
}

// Los servidores latinos del título o capítulo: [{host, code}]. Película: para siempre (los códigos no cambian), «no
// está» 2 días. Serie: el árbol entero 1 día (trae los capítulos nuevos). Una falla de red sube (no se guarda)
async function serversFor(c, type, id) {
  if (type === 'series') {
    const parts = await tmdbParts(c, type, id);
    if (!parts) return [];
    const [imdb, s, e] = parts;
    const tree = await c.cache.swr(`pls:t1:${imdb}`, DAY, async () => {
      const d = await embedLinks(c, 'tv', imdb);
      const tv = d?.tv;
      if (!tv || String(tv.version || 'latino').toLowerCase() !== 'latino') return {};
      const out = {};
      for (const se of tv.seasons || []) {
        for (const ep of se.episodes || []) {
          const sv = serversOf(ep.sources, { needLatino: false });
          if (sv.length) out[`${Number(se.season_number)}:${Number(ep.episode_number)}`] = sv;
        }
      }
      return out;
    }, 30 * DAY);
    return tree?.[`${Number(s)}:${Number(e)}`] || [];
  }
  const k = `pls:m1:${id}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.sv?.length || Date.now() < saved.fresh)) return saved.value?.sv || [];
  const d = await embedLinks(c, 'movie', id);
  const sv = serversOf(d?.sources);
  await c.cache.set(k, { sv }, sv.length ? KEEP : MISS, sv.length ? KEEP : MISS).catch(() => {});
  return sv;
}

// El m3u8 de un servidor (sacado con el User-Agent de la app). null = archivo borrado o sin video; error = no se supo
async function videoOf(server) {
  if (!ORIGIN[server.host]) throw new Error(`${server.host}: no se mira desde el Worker`);
  const mk = `${server.host}:${server.code}`;
  const hit = memo.get(mk);
  if (hit && Date.now() - hit.at < MEMO_MS) return hit.url;
  const origin = ORIGIN[server.host];
  const r = await fetch(`${origin}/e/${server.code}`, {
    headers: { 'User-Agent': APP_UA, Referer: 'https://playlatinsrc.co/', Accept: 'text/html' },
    signal: AbortSignal.timeout(7000),
  });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`${server.host} HTTP ${r.status}`);
  const html = await r.text();
  if (fileGone(html)) return null;
  const url = masterOf(html);
  if (!url) throw new Error(`${server.host}: la página no trae el video (${html.length} letras: ${html.replace(/<style[\s\S]*?<\/style>|<script[\s\S]*?<\/script>|<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 120)})`);
  if (memo.size > 300) memo.clear();
  memo.set(mk, { url, at: Date.now() });
  return url;
}

// ---------- Play (streams.js). Solo la app que abre servidores por código (hs=1) ----------
// 15-12 (el usuario con foto de «Toy Story 5»: «PlayLatinSRC no funcionó», 403 de dropcdn en el teléfono): el enlace
// que saca la API va atado también a QUIÉN lo saca (no solo al User-Agent, como Vimeos: mismo programa de servidor), así
// que ahora la API manda solo el código de Dropload/SuperVideo y la app lo saca desde la casa (Dropload.kt; LG:
// sources.js). Las apps que no conocen esos servidores los saltan solas. REGLA 6: los códigos quedan guardados en el
// título (reportEmbeds): si PlayLatinSRC cae, siguen como «Dropload guardado»
export async function playlatinsrcCandidates(c, type, id, { priority, hs }) {
  if (!c.cfg.playlatinsrcEnabled || !hs) return [];
  if (type === 'series' && id.split(':').length < 3) return [];
  try {
    const servers = await serversFor(c, type, id);
    if (!servers.length) return [];
    lastOk = new Date().toISOString();
    c.ctx.waitUntil(reportEmbeds(c, type, id, { found: servers.map((sv) => ({ h: sv.host, c: sv.code })) }).catch(() => {}));
    return servers
      .map((sv) => hosterItem(sv.host, sv.code, priority, NAME))
      .filter(Boolean)
      .map((it) => ({ ...it, pool: { ...it.pool, id: PLAYLATINSRC_ID }, accountId: PLAYLATINSRC_ID, src: { ...it.src, id: PLAYLATINSRC_ID } }));
  } catch (err) {
    fail(err);
    return [];
  }
}

// ---------- Verificación (verify.js): 1 la versión latina existe y su servidor trae el video, 0 no, null no se supo ----
export async function playlatinsrcCheck(c, type, id) {
  if (!c.cfg.playlatinsrcEnabled) return 0;
  try {
    const servers = await serversFor(c, type, type === 'series' ? `${id}:1:1` : id);
    let unsure = false;
    for (const sv of servers.filter((x) => ORIGIN[x.host])) { // Mixdrop no se mira desde aquí
      try {
        if (await videoOf(sv)) return 1;
      } catch { unsure = true; }
    }
    return unsure ? null : 0;
  } catch {
    return null;
  }
}

// ---------- Diagnóstico (/v1/playlatinsrc?type=movie&id=tt…) ----------
export async function playlatinsrcProbe(c, type, id) {
  const out = { type, id, enabled: Boolean(c.cfg.playlatinsrcEnabled), url: c.cfg.playlatinsrcUrl };
  try {
    if (type === 'series') out.tmdbEpisode = await tmdbParts(c, type, id);
    out.servers = await serversFor(c, type, id);
    out.videos = [];
    for (const sv of out.servers) out.videos.push({ ...sv, url: await videoOf(sv).catch((e) => `ERR ${e?.message}`) });
  } catch (err) {
    out.error = String(err?.message || err);
  }
  return out;
}

// ---------- /v1/status ----------
export function playlatinsrcStatus(c) {
  const on = Boolean(c.cfg.playlatinsrcEnabled);
  return {
    id: PLAYLATINSRC_ID,
    name: 'PlayLatinSRC (embeds por IMDb: latino 720p por Dropload/SuperVideo; solo las apps)',
    available: on,
    accounts: [{
      account: 'PlayLatinSRC (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: c.cfg.playlatinsrcUrl.replace(/^https?:\/\//, ''),
    }],
  };
}
