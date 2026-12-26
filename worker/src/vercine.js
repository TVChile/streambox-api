// VerCineCalidad (www.vercinecalidad.one), pedido del usuario 05-12: «¿y https://www.vercinecalidad.one/?» → «hazlo».
// Distinto del CineCalidad de cinecalidad.js (cinecalidad.my + Filemoon). Sitio latino con ~14.700 películas y ~750
// series, todo guardado en el servidor UFOLoad (iframe.andromedans.live): su reproductor trae la lista HLS YA LISTA
// dentro de la página (datos de Nuxt, sin desafío ni «captcha»), 1080p/720p/480p/360p H.264 con audio español + inglés
// en el mismo video (los archivos son de «LatTeam»). Medido el 05-12 desde la sesión: un trozo de 5 s de 1080p baja en
// ~2,2 s por una sola conexión; la lista responde sin Referer y con cualquier agente. La dirección vence en ~6 h.
//
// Pasos (todo desde el Worker, sin la app):
//   1. qué página del sitio es el título: índice por NOMBRE + año en Pages (scripts/vercine-index.mjs, las páginas del
//      sitio no traen IMDb ni TMDB) contra el nombre latino y el original de TMDB (tmdbInfo, la caché de GnulaHD).
//      Guardado para siempre (kv `vcine:t:`); «no está» 2 días.
//   2. el código de UFOLoad: película → el de la sección «Audio Latino» de su página; capítulo → `<página>/<t>-temporada-
//      <e>-episodio`, `playlist_lang.links.latino`. Guardado PARA SIEMPRE (kv `vcine:c:`): REGLA 6, si el sitio cae los
//      videos se siguen viendo mientras UFOLoad viva (los pasos 1 y 2 ya no hacen falta).
//   3. la lista HLS: la página del reproductor de UFOLoad (en memoria 1 h por instancia y, desde el 05-12, guardada
//      junto al código en kv: el play no espera a UFOLoad en una instancia nueva; se renueva de fondo pasada 1 h).
// Cumple la REGLA 2: la verificación (verify.js) llega hasta la lista HLS, como FuegoCine. Nunca se guarda su enlace
// (vence). Desde el 26-12 (pedido del usuario: «que las fuentes den todo de sí») SUMA su catálogo: el índice trae también
// el IMDb de ~13.200 títulos (vercine/tt/NN.json) y el cron agrega los que falten (vercineStep, al final).
//
// Consumo: por título, la 1.ª vez 1–2 subpeticiones a Pages (índice, memoria 6 h) + 1 a la página del sitio + 1 a
// UFOLoad; después 1 a UFOLoad (de fondo) y 1 escritura como mucho cada hora por título visto. 1–2 lecturas de kv por
// play; 1–2 escrituras la 1.ª vez.
import { tmdbInfo } from './gnula.js';
import { addTitles, tmdbGet } from './catalog.js';
import { lightCheck } from './health.js';

export const VERCINE_ID = 'vercine';
const UFO = 'https://iframe.andromedans.live';
const DAY = 86400000;
const KEEP = 3650 * DAY;
const MISS = 2 * DAY;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: VERCINE_ID, name: 'VerCineCalidad', available: true };
const SRC = { id: VERCINE_ID, available: true, limit() {}, recovered() {} };

let lastError = null;
let lastOk = null;
const shards = new Map(); // letra → { at, value }
const masters = new Map(); // código → { at, url }
// 11-12: UFOLoad caído (503 a todo; visto el 11-12) hacía esperar 1,5 s CADA play de la app. Con 2 fallas seguidas
// (error del servidor o sin respuesta, no «no existe») descansa 10 min en esta instancia, y el título queda marcado
// 10 min junto a su código (las demás instancias lo ven en la misma lectura de siempre): el play no lo espera
const REST_MS = 10 * 60000;
let ufoFails = 0;
let ufoRestUntil = 0;

// Igual que normKey de scripts/vercine-index.mjs (los dos deben dar lo mismo)
export function normKey(s) {
  return String(s || '')
    .replace(/&#0?39;|&apos;|&#x27;/gi, "'").replace(/&amp;/gi, '&').replace(/&quot;/gi, '"')
    .normalize('NFD').replace(/[̀-ͯ]/g, '')
    .toLowerCase().replace(/&/g, ' y ').replace(/['’`´]/g, '').replace(/[^a-z0-9]+/g, ' ').trim();
}
const shardOf = (key) => (/^[a-z0-9]/.test(key) ? key[0] : '_');
const fail = (err) => { lastError = String(err?.message || err).slice(0, 160); };

async function shard(c, letter) {
  const m = shards.get(letter);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.vercineIndexUrl}/${letter}.json`, { signal: AbortSignal.timeout(4000) });
    if (r.status === 404 || (r.ok && !(r.headers.get('content-type') || '').includes('json'))) {
      shards.set(letter, { at: Date.now(), value: {} });
      return {};
    }
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    shards.set(letter, { at: Date.now(), value });
    return value;
  } catch (err) {
    fail(err);
    if (m) shards.set(letter, { at: Date.now() - 5 * 3600000, value: m.value }); // reintenta en 1 h
    return m?.value || {};
  }
}

/** De las entradas del índice [[año, ruta, "m"|"s"]], la del tipo pedido con el año más cercano (±1). */
export function pickEntry(list, kind, year) {
  let best = null;
  for (const [y, path, t] of list || []) {
    if (t !== kind) continue;
    const d = year && y ? Math.abs(y - year) : 0;
    if (d > 1) continue;
    if (!best || d < best.d) best = { d, path };
  }
  return best?.path || null;
}

// Paso 1: la página del título en el sitio (o null)
async function pageOf(c, type, titleId) {
  const k = `vcine:t:${type}:${titleId}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved?.value?.path) return saved.value.path;
  // 26-12: por IMDb (sin depender de que el nombre calce). 1 subpetición a Pages por archivo cada 6 h por instancia
  const e = (await shard(c, `tt/${titleId.slice(-2)}`))[titleId];
  if (e && e[1] === (type === 'series' ? 's' : 'm')) return e[0];
  if (saved && Date.now() < saved.fresh) return null;
  const t = await tmdbInfo(c, type, titleId);
  if (!t?.name) return null;
  const kind = type === 'series' ? 's' : 'm';
  let path = null;
  for (const name of [...new Set([normKey(t.name), normKey(t.original)])].filter(Boolean)) {
    path = pickEntry((await shard(c, shardOf(name)))[name], kind, t.year);
    if (path) break;
  }
  await c.cache.set(k, { path }, path ? KEEP : MISS, path ? KEEP : MISS).catch(() => {});
  return path;
}

async function site(c, path) {
  const r = await fetch(`${c.cfg.vercineUrl}${path}`, { headers: { 'User-Agent': UA, Accept: 'text/html' }, signal: AbortSignal.timeout(6000) });
  if (r.status === 404) return '';
  if (!r.ok) throw new Error(`VerCineCalidad HTTP ${r.status}`);
  return r.text();
}

/** Película: el código de UFOLoad de la sección «Audio Latino» (no el subtitulado). */
export function movieCode(html) {
  const at = html.search(/>\s*Audio Latino\s*</i);
  if (at < 0) return null;
  const end = html.indexOf('</aside>', at);
  const part = html.slice(at, end > 0 ? end : at + 4000);
  return /andromedans\.live\/e\/([A-Za-z0-9]+)/.exec(part)?.[1] || null;
}

/** Capítulo: `var playlist_lang = {"links":{"latino":"<código>",…}}`. */
export function episodeCode(html) {
  const m = /var playlist_lang\s*=\s*(\{.*?\});/.exec(html);
  if (!m) return null;
  try {
    const code = JSON.parse(m[1])?.links?.latino;
    return typeof code === 'string' && /^[A-Za-z0-9]{4,40}$/.test(code) ? code : null;
  } catch {
    return null;
  }
}

// Paso 2: el código de UFOLoad del título o capítulo (guardado para siempre: REGLA 6). Devuelve lo guardado
// ({ code, m, mt }: con la última lista HLS y cuándo se sacó, ver masterFor) o null
async function codeOf(c, type, id) {
  const k = `vcine:c:${type}:${id}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.code || Date.now() < saved.fresh)) return saved.value?.code ? { ...saved.value, key: k } : null;
  const [titleId, season, episode] = id.split(':');
  const path = await pageOf(c, type, titleId);
  let code = null;
  if (path) {
    const html = await site(c, type === 'series' ? `${path}/${Number(season)}-temporada-${Number(episode)}-episodio` : path);
    code = html ? (type === 'series' ? episodeCode(html) : movieCode(html)) : null;
  }
  // Un título que está en el índice pero sin ese capítulo: «no está» 2 días (puede subirse después)
  await c.cache.set(k, { code }, code ? KEEP : MISS, code ? KEEP : MISS).catch(() => {});
  return code ? { code, key: k } : null;
}

/** La lista HLS dentro de la página del reproductor de UFOLoad (datos de Nuxt). */
export function masterOf(html) {
  const m = /"(https:(?:\\u002F|\/){2}stream\.[^"]+?(?:\\u002F|\/)master\.m3u8[^"]*)"/.exec(html);
  return m ? m[1].replace(/\\u002F/g, '/') : null;
}

// Cuándo vence la lista: la dirección lo dice (`…/<firma>:AAAAMMDDHH/master.m3u8`, hora UTC; ~6 h después de sacarla)
export function expiryOf(url) {
  const m = /:(\d{4})(\d{2})(\d{2})(\d{2})\/master\.m3u8/.exec(url || '');
  return m ? Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4]) : 0;
}

async function fetchMaster(c, code) {
  const r = await fetch(`${UFO}/e/${code}`, { headers: { 'User-Agent': UA, Referer: `${c.cfg.vercineUrl}/` }, signal: AbortSignal.timeout(6000) });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`UFOLoad HTTP ${r.status}`);
  return masterOf(await r.text());
}

// Paso 3: la lista HLS (vence en ~6 h). En memoria 1 h por instancia y, desde el 05-12, también junto al código en kv
// (pedido del usuario: «sigue buscando cómo hacer que reproduzca más rápido»): con pocas personas casi cada play cae en
// una instancia nueva y esperaba a UFOLoad (~0,8–1 s, el paso más lento del play). La guardada se usa mientras le
// queden más de 90 min (y como mucho 4 h); pasada 1 h se renueva de fondo. Consumo: 1 escritura por título visto cada
// hora como mucho (antes 0), 1 subpetición a UFOLoad menos en la mayoría de los plays
async function masterFor(c, e, store = true) {
  const { code } = e;
  const m = masters.get(code);
  if (m && Date.now() - m.at < 3600000) return m.url;
  const now = Date.now();
  const resting = now < ufoRestUntil || (e.fail && now - e.fail < REST_MS);
  const save = async (url) => {
    if (masters.size > 300) masters.clear();
    masters.set(code, { at: Date.now(), url });
    // Solo al reproducir (la verificación del cron no escribe: serían miles de escrituras al día)
    if (store && e.key) await c.cache.set(e.key, { code, m: url, mt: Date.now() }, KEEP, KEEP).catch(() => {});
  };
  const exp = expiryOf(e.m);
  if (e.m && now - (e.mt || 0) < 4 * 3600000 && (!exp || now < exp - 90 * 60000)) {
    if (now - (e.mt || 0) > 3600000) {
      c.ctx.waitUntil(fetchMaster(c, code).then((url) => url && save(url)).catch(() => {}));
    } else {
      masters.set(code, { at: e.mt, url: e.m });
    }
    return e.m;
  }
  if (resting) return null; // UFOLoad falló hace poco: no se le espera
  let url;
  try {
    url = await fetchMaster(c, code);
    ufoFails = 0;
  } catch (err) {
    if (++ufoFails >= 2) ufoRestUntil = Date.now() + REST_MS;
    // El título queda marcado (1 escritura, solo al reproducir; la verificación del cron no escribe)
    if (store && e.key) c.ctx.waitUntil(c.cache.set(e.key, { code, ...(e.m ? { m: e.m, mt: e.mt } : {}), fail: Date.now() }, KEEP, KEEP).catch(() => {}));
    throw err;
  }
  if (url) c.ctx.waitUntil(save(url));
  return url;
}

// ---------- Play (streams.js) ----------
export async function vercineCandidates(c, type, id, { priority, store = true }) {
  if (!c.cfg.vercineEnabled) return [];
  if (type === 'series' && id.split(':').length < 3) return [];
  try {
    const saved = await codeOf(c, type, id);
    if (!saved?.code) return [];
    const url = await masterFor(c, saved, store);
    if (!url) return [];
    lastOk = new Date().toISOString();
    return [{
      stream: { url, name: 'VerCineCalidad', title: 'Latino + inglés 1080p (UFOLoad)' },
      info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es', 'en'] },
      accountId: VERCINE_ID,
      src: SRC,
      pool: POOL,
      priority,
      noSave: true,
    }];
  } catch (err) {
    fail(err);
    throw err;
  }
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function vercineCheck(c, type, id) {
  if (!c.cfg.vercineEnabled) return 0;
  let list;
  try {
    list = await vercineCandidates(c, type, type === 'series' ? `${id}:1:1` : id, { priority: 0, store: false });
  } catch {
    return null;
  }
  for (const s of list) {
    const check = await lightCheck(c, s.stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
    if (check.ok) return 1;
    if (check.error) return null;
  }
  return 0;
}

// ---------- Cron: su catálogo a D1 (26-12) ----------
// Un archivo del índice (tt/NN.json, ~135 títulos) por vez: se mira cuáles faltan en `titles` y se agregan de a ADD_PER_RUN
// por vuelta, con nombre y póster latinos de TMDB (como los demás índices). Entran ocultos hasta que la verificación
// (vercineCheck) llegue a su lista HLS (REGLA 2). En el 1.er recorrido, los que ya estaban pero ocultos se vuelven a
// verificar. Terminados los 100 archivos, otra pasada a las 24 h (lo nuevo del sitio).
// Consumo: por vuelta, 1 subpetición a Pages + hasta 12 a TMDB, ~140 lecturas y ~6 escrituras por título agregado.
const ADD_KEY = 'vercine:add';
const ADD_PER_RUN = 12;
const readStep = async (c) => (await c.cache.get(ADD_KEY).catch(() => null))?.value || { sh: 0, added: 0, doneAt: 0, first: true, skip: [] };
export async function vercineDue(c) {
  if (!c.cfg.vercineEnabled || !c.cfg.vercineCatalog) return false;
  const s = await readStep(c);
  return s.sh < 100 ? true : Date.now() - s.doneAt > DAY;
}
export async function vercineStep(c) {
  if (!c.cfg.vercineEnabled || !c.cfg.vercineCatalog) return { skipped: 'sin catálogo' };
  const st = { skip: [], ...(await readStep(c)) };
  if (st.sh >= 100) Object.assign(st, { sh: 0, skip: [] });
  const name = String(st.sh).padStart(2, '0');
  const r = await fetch(`${c.cfg.vercineIndexUrl}/tt/${name}.json`, { signal: AbortSignal.timeout(8000) });
  if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) return { error: `índice tt/${name}: HTTP ${r.status}` };
  const all = Object.entries(await r.json()).map(([id, [, k, title, year]]) => ({ id, type: k === 's' ? 'series' : 'movie', title, year }));
  const have = new Set();
  const stmts = [];
  for (const type of ['movie', 'series']) {
    const ids = all.filter((x) => x.type === type).map((x) => x.id);
    for (let i = 0; i < ids.length; i += 90) {
      const part = ids.slice(i, i + 90);
      const q = part.map(() => '?').join(',');
      stmts.push(c.db.prepare(`SELECT id FROM titles WHERE type = ? AND id IN (${q})`).bind(type, ...part));
      // Ya estaba pero oculto (ninguna fuente lo tenía al revisarlo): VerCineCalidad lo tiene, se vuelve a verificar
      if (st.first && !st.seen) stmts.push(c.db.prepare(`UPDATE titles SET checked = 0 WHERE ok = 0 AND checked > 0 AND type = ? AND id IN (${q})`).bind(type, ...part));
    }
  }
  if (stmts.length) for (const res of await c.db.batch(stmts)) for (const row of res.results || []) have.add(row.id);
  st.seen = true;
  const skip = new Set(st.skip);
  const missing = all.filter((x) => !have.has(x.id) && !skip.has(x.id));
  const todo = missing.slice(0, ADD_PER_RUN);
  const found = await Promise.all(todo.map(async (x) => {
    try {
      const d = await tmdbGet(c, `/find/${x.id}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
      if (!d) return null; // TMDB no respondió: la próxima vuelta
      const t = (x.type === 'series' ? d.tv_results : d.movie_results)?.[0];
      const year = Number(String(t?.release_date || t?.first_air_date || '').slice(0, 4)) || x.year || null;
      return { x, item: { type: x.type, id: x.id, title: t?.title || t?.name || x.title, year, poster: t?.poster_path ? `https://image.tmdb.org/t/p/w342${t.poster_path}` : null } };
    } catch {
      return null;
    }
  }));
  const items = found.filter(Boolean).map((f) => f.item).filter((i) => i.title);
  const added = items.length ? await addTitles(c, items) : 0;
  st.added += added;
  // Lo que no quedó en la base (sin nombre…) no se repite en este recorrido
  st.skip.push(...found.filter((f) => f && !f.item.title).map((f) => f.x.id));
  if (missing.length <= todo.length && found.every(Boolean)) Object.assign(st, { sh: st.sh + 1, seen: false, skip: [] });
  if (st.sh >= 100) Object.assign(st, { doneAt: Date.now(), first: false });
  await c.cache.set(ADD_KEY, st, KEEP, KEEP).catch(() => {});
  return { archivo: name, faltaban: missing.length, agregados: added, total: st.added };
}

// ---------- /v1/status ----------
export async function vercineStatus(c) {
  const on = Boolean(c.cfg.vercineEnabled);
  return {
    id: VERCINE_ID,
    name: 'VerCineCalidad (UFOLoad: latino + inglés 1080p, películas y series; la API lo comprueba sola)',
    available: on,
    index: c.cfg.vercineIndexUrl,
    catalog: on && c.cfg.vercineCatalog ? await readStep(c).then((s) => ({ archivo: `${Math.min(s.sh, 100)} de 100`, added: s.added, doneAt: s.doneAt ? new Date(s.doneAt).toISOString() : null })).catch(() => null) : null,
    accounts: [{
      account: 'VerCineCalidad (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: c.cfg.vercineUrl.replace(/^https?:\/\//, ''),
    }],
  };
}
