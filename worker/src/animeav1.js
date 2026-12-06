// AnimeAV1 (animeav1.com), pedido del usuario 02-12: «fuentes para la API de anime, idealmente en latino, si no en su
// idioma original». Cada capítulo trae sus servidores en dos grupos: «DUB» (latino) y «SUB» (japonés con subtítulos en
// español). Se usa su servidor «HLS» (player.zilla-networks.com): `/play/<id>` es la página del reproductor y
// `/m3u8/<id>` la lista HLS directa (dirección fija, sin pase que venza, CORS abierto; trozos fMP4 con nombre .html).
// Medido el 02-12 desde la sesión: la página del capítulo (`/media/<slug>/<n>/__data.json`) y la lista responden a un
// servidor; los trozos dan 403 a la IP de la sesión (protección de Cloudflare por IP de centro de datos): desde una casa
// se bajan como cualquier video.
//
// Cómo se une con nuestro catálogo (ids de IMDb): scripts/anime-index.mjs arma en cada publicación de la web un índice
// IMDb → [temporada, página de AnimeAV1, desfase, capítulos, tipo] (Fribb/anime-lists + el catálogo de AnimeAV1) y lo
// deja en Pages: anime/<2 últimos dígitos>.json. Aquí se lee solo el archivo del título (en memoria 6 h).
//
// Al reproducir: el latino va con las demás fuentes según su calidad; el japonés subtitulado va AL FINAL (antes solo de
// los torrents): solo se ve si nada en latino lo tiene. La verificación (verify.js) también lo prueba: un anime que
// solo tiene AnimeAV1 se puede mostrar (REGLA 2: hasta la lista HLS, como FuegoCine).
// Consumo: por capítulo, 1 subpetición a su página la 1.ª vez (guardada 7 días; la dirección no cambia) + 1 lectura de
// kv; el índice, 1 subpetición a Pages por archivo cada 6 h por instancia. 0 escrituras salvo la de cada capítulo nuevo.
import { getDetails, tmdbGet, addTitles } from './catalog.js';
import { lightCheck } from './health.js';

export const ANIMEAV1_ID = 'animeav1';
const SITE = 'https://animeav1.com';
const HLS = 'https://player.zilla-networks.com';
const DAY = 86400000;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: ANIMEAV1_ID, name: 'AnimeAV1', available: true };
// El japonés subtitulado lleva otro nombre: la app (1.9.326+) llama a su audio «Japonés (idioma original)» por él
const POOL_SUB = { id: ANIMEAV1_ID, name: 'AnimeAV1 (japonés)', available: true };
const SRC = { id: ANIMEAV1_ID, available: true, limit() {}, recovered() {} };
let lastError = null;
const shards = new Map(); // '76' → { at, value }

// SvelteKit entrega los datos «aplanados» (devalue): cada objeto apunta a sus valores por posición
function hydrate(data, i = 0, seen = new Map()) {
  if (typeof i !== 'number' || i < 0) return undefined;
  if (seen.has(i)) return seen.get(i);
  const v = data[i];
  if (Array.isArray(v)) {
    const out = [];
    seen.set(i, out);
    for (const x of v) out.push(hydrate(data, x, seen));
    return out;
  }
  if (v && typeof v === 'object') {
    const out = {};
    seen.set(i, out);
    for (const [k, x] of Object.entries(v)) out[k] = hydrate(data, x, seen);
    return out;
  }
  return v;
}

async function shardFor(c, imdb) {
  const k = imdb.slice(-2);
  const m = shards.get(k);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.animeIndexUrl}/${k}.json`, { signal: AbortSignal.timeout(4000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    shards.set(k, { at: Date.now(), value });
    return value;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    if (m) shards.set(k, { at: Date.now() - 5 * 3600000, value: m.value }); // reintenta en 1 h
    return m?.value || {};
  }
}

// Qué página y qué capítulo de AnimeAV1 corresponden a este título (null si AnimeAV1 no lo tiene)
export async function animeav1Target(c, type, id) {
  const [imdb, s, e] = id.split(':');
  if (!/^tt\d+$/.test(imdb)) return null;
  const list = (await shardFor(c, imdb))[imdb];
  if (!list?.length) return null;
  if (type === 'movie') {
    const m = list.find((x) => x[4] === 'm') || (list.length === 1 ? list[0] : null);
    return m ? { slug: m[1], ep: 1 } : null;
  }
  const season = Number.isFinite(Number(s)) ? Number(s) : 1;
  const ep = Number(e) || 1;
  const tv = list.filter((x) => x[4] !== 'm');
  // El tramo de esta temporada que contiene el capítulo (las temporadas partidas en dos tienen desfase)
  const inSeason = tv.filter((x) => x[0] === season).find((x) => ep > x[2] && (!x[3] || ep <= x[2] + x[3]));
  if (inSeason) return { slug: inSeason[1], ep: ep - inSeason[2] };
  // Numeración absoluta (One Piece y otros largos van en una sola página): se cuentan los capítulos de las temporadas
  // anteriores en nuestra ficha (guardada; 0 subpeticiones casi siempre)
  const abs = tv.find((x) => x[0] === -1);
  if (!abs) return null;
  if (season === 0) return null; // especiales sin tramo propio
  if (season === 1) return { slug: abs[1], ep };
  const d = await getDetails(c, 'series', imdb).catch(() => null);
  const before = (d?.seasons || []).filter((x) => x.number > 0 && x.number < season).reduce((n, x) => n + (x.episodes?.length || 0), 0);
  return before ? { slug: abs[1], ep: before + ep } : null;
}

// Los ids del servidor HLS de un capítulo: { dub, sub } (guardado 7 días; «no existe» 1 día)
async function episodeIds(c, slug, ep) {
  const key = `animeav1:ep:${slug}:${ep}`;
  const saved = await c.cache.get(key).catch(() => null);
  if (saved && Date.now() < saved.fresh) return saved.value;
  try {
    const r = await fetch(`${SITE}/media/${encodeURIComponent(slug)}/${ep}/__data.json`, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(6000) });
    if (r.status === 404) {
      await c.cache.set(key, null, DAY).catch(() => {});
      return null;
    }
    if (!r.ok) throw new Error(`AnimeAV1 HTTP ${r.status}`);
    const d = await r.json();
    const node = d?.nodes?.filter((n) => n?.type === 'data').pop();
    const page = node ? hydrate(node.data) : null;
    const pick = (group) => {
      const hls = (group || []).find((x) => /^HLS$/i.test(x?.server || '') && /zilla-networks\.com\/play\/[a-f0-9]+/i.test(x?.url || ''));
      return hls ? /\/play\/([a-f0-9]+)/i.exec(hls.url)[1] : null;
    };
    const value = page?.embeds ? { dub: pick(page.embeds.DUB), sub: pick(page.embeds.SUB) } : null;
    await c.cache.set(key, value, value ? 7 * DAY : DAY, value ? 365 * DAY : DAY).catch(() => {});
    lastError = null;
    return value;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return saved?.value || null;
  }
}

// `?f=.m3u8`: el servidor lo ignora (comprobado: 200 con la misma lista), pero así la dirección «se ve» como HLS para la
// carrera de la app (DIRECT_MEDIA en streams.js) y para el reproductor (todas las versiones miran si dice «.m3u8»)
const hlsUrl = (id) => `${HLS}/m3u8/${id}?f=.m3u8`;

// ---------- Play (streams.js) ----------
export async function animeav1Candidates(c, type, id, { priority }) {
  if (!c.cfg.animeav1Enabled) return [];
  const t = await animeav1Target(c, type, id);
  if (!t) return [];
  const ids = await episodeIds(c, t.slug, t.ep);
  const out = [];
  if (ids?.dub) out.push({
    stream: { url: hlsUrl(ids.dub), name: 'AnimeAV1', title: 'Latino' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: ANIMEAV1_ID, src: SRC, pool: POOL, priority, noSave: true,
  });
  if (ids?.sub) out.push({
    stream: { url: hlsUrl(ids.sub), name: 'AnimeAV1', title: 'Japonés subtitulado' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['ja'] },
    accountId: ANIMEAV1_ID, src: SRC, pool: POOL_SUB, priority: priority + 1, noSave: true,
    subbed: true, // japonés con subtítulos: al final (streams.js)
  });
  return out;
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function animeav1Check(c, type, id) {
  if (!c.cfg.animeav1Enabled) return 0;
  let list;
  try {
    list = await animeav1Candidates(c, type, id, { priority: 0 });
  } catch {
    return null;
  }
  if (!list.length) return 0;
  const check = await lightCheck(c, list[0].stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
  return check.ok ? 1 : check.error ? null : 0;
}

// ---------- Cron: sumar al catálogo los animes del índice que aún no tenemos ----------
// Cada 24 h se lee la lista del índice (anime/all.json en Pages, 1 subpetición) y se ve cuáles faltan en `titles` (≈30
// lecturas por índice en un solo lote, ~3.000 filas una vez al día). Después, de a 8 por vuelta: nombre, año y póster en
// latino de TMDB (1 subpetición cada uno) y se agregan (addTitles). Entran ocultos hasta que la verificación (verify.js,
// animeav1Check) compruebe que tienen video (REGLA 2). El trabajo va en /v1/internal/animeav1 (su propio cupo).
// Lo mismo sirve para otros índices de anime en Pages con el mismo all.json (LatAnime, 06-12): indexAddDue/indexAddStep
// con su propia clave de estado.
const PER_RUN = 8;
const memAdd = new Map(); // clave → { at, value }
export async function readAdd(c, key) {
  const m = memAdd.get(key);
  if (m && Date.now() - m.at < 10 * 60000) return m.value;
  const value = (await c.cache.get(key).catch(() => null))?.value || { listAt: 0, pending: [], added: 0 };
  memAdd.set(key, { at: Date.now(), value });
  return value;
}
async function writeAdd(c, key, v) {
  memAdd.set(key, { at: Date.now(), value: v });
  await c.cache.set(key, v, 3650 * DAY).catch(() => {});
}

export async function indexAddDue(c, key) {
  const s = await readAdd(c, key);
  return s.pending.length > 0 || Date.now() - s.listAt > DAY || !s.seen2;
}

export async function indexAddStep(c, key, indexUrl) {
  const st = structuredClone(await readAdd(c, key));
  if (Date.now() - st.listAt > DAY || !st.seen2) {
    const r = await fetch(`${indexUrl}/all.json`, { signal: AbortSignal.timeout(8000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const all = (await r.json()).filter((x) => /^tt\d+$/.test(x?.[0] || '')).map(([id, k]) => [id, k === 'm' ? 'movie' : 'series']);
    const have = new Set();
    for (const type of ['movie', 'series']) {
      const ids = all.filter((x) => x[1] === type).map((x) => x[0]);
      const stmts = [];
      for (let i = 0; i < ids.length; i += 90) {
        const part = ids.slice(i, i + 90);
        stmts.push(c.db.prepare(`SELECT id FROM titles WHERE type = ? AND id IN (${part.map(() => '?').join(',')})`).bind(type, ...part));
      }
      if (stmts.length) for (const res of await c.db.batch(stmts)) for (const row of res.results) have.add(`${type}:${row.id}`);
    }
    st.pending = all.filter(([id, type]) => !have.has(`${type}:${id}`));
    // 06-12 (el usuario: «One Piece el animé no aparece»): un título que YA estaba en el catálogo pero oculto (ninguna
    // fuente lo tenía al revisarlo antes) se vuelve a verificar al tiro apenas aparece en el índice, sin esperar sus 7
    // días: ahora esta fuente lo tiene. checked = 0 = «sin verificar»: lo verifica el cron y también la búsqueda al
    // momento. Una sola vez por título (`seen2`); 1 escritura solo por los que estaban ocultos
    const seen = new Set(st.seen2 || []);
    const fresh = all.filter(([id, type]) => have.has(`${type}:${id}`) && !seen.has(`${type}:${id}`));
    const upd = [];
    for (const type of ['movie', 'series']) {
      const ids = fresh.filter((x) => x[1] === type).map((x) => x[0]);
      for (let i = 0; i < ids.length; i += 90) {
        const part = ids.slice(i, i + 90);
        upd.push(c.db.prepare(`UPDATE titles SET checked = 0 WHERE ok = 0 AND checked > 1 AND type = ? AND id IN (${part.map(() => '?').join(',')})`).bind(type, ...part));
      }
    }
    if (upd.length) await c.db.batch(upd);
    st.seen2 = all.filter(([id, type]) => have.has(`${type}:${id}`)).map(([id, type]) => `${type}:${id}`);
    st.listAt = Date.now();
  }
  const todo = st.pending.slice(0, PER_RUN);
  const found = await Promise.all(todo.map(async ([id, type]) => {
    try {
      const d = await tmdbGet(c, `/find/${id}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
      if (!d) return { id, ok: false };
      const r = (type === 'series' ? d.tv_results : d.movie_results)?.[0];
      if (!r) return { id, ok: true };
      const date = r.release_date || r.first_air_date || '';
      return { id, ok: true, item: { type, id, title: r.title || r.name || '', year: Number(date.slice(0, 4)) || null, poster: r.poster_path ? `https://image.tmdb.org/t/p/w342${r.poster_path}` : null } };
    } catch {
      return { id, ok: false };
    }
  }));
  const done = new Set(found.filter((f) => f.ok).map((f) => f.id));
  st.pending = st.pending.filter(([id]) => !done.has(id));
  const items = found.map((f) => f.item).filter((x) => x?.title);
  const added = items.length ? await addTitles(c, items).catch(() => 0) : 0;
  st.added += added;
  await writeAdd(c, key, st);
  return { pending: st.pending.length, read: found.length, added, total: st.added };
}

const ADD_KEY = 'animeav1:add';
export async function animeav1Due(c) {
  if (!c.cfg.animeav1Enabled) return false;
  return indexAddDue(c, ADD_KEY);
}

export async function animeav1Step(c) {
  if (!c.cfg.animeav1Enabled) return { skipped: 'apagada' };
  try {
    return await indexAddStep(c, ADD_KEY, c.cfg.animeIndexUrl);
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return { error: lastError };
  }
}

// ---------- Diagnóstico: GET /v1/animeav1?type=series&id=tt…:2:3 (qué página, qué capítulo y qué enlaces; sin guardar) ----------
export async function animeav1Probe(c, type, id) {
  const out = { type, id };
  try {
    const imdb = id.split(':')[0];
    const r = await fetch(`${c.cfg.animeIndexUrl}/${imdb.slice(-2)}.json`, { signal: AbortSignal.timeout(4000) });
    out.index = { status: r.status, type: r.headers.get('content-type'), entry: r.ok ? (await r.json().catch(() => ({})))[imdb] || null : null };
    out.target = await animeav1Target(c, type, id);
    if (out.target) {
      const p = await fetch(`${SITE}/media/${encodeURIComponent(out.target.slug)}/${out.target.ep}/__data.json`, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(6000) });
      const body = await p.text();
      out.page = { status: p.status, type: p.headers.get('content-type'), start: body.slice(0, 120) };
      out.saved = (await c.cache.get(`animeav1:ep:${out.target.slug}:${out.target.ep}`).catch(() => null))?.value ?? null;
    }
  } catch (err) {
    out.error = String(err.message || err);
  }
  out.lastError = lastError;
  return out;
}

// ---------- /v1/status ----------
export async function animeav1Status(c) {
  const on = Boolean(c.cfg.animeav1Enabled);
  return {
    id: ANIMEAV1_ID,
    name: 'AnimeAV1 (anime: latino y japonés subtitulado, HLS directo)',
    available: on,
    catalog: on ? await readAdd(c, ADD_KEY).then((x) => ({ pending: x.pending.length, added: x.added, listAt: x.listAt ? new Date(x.listAt).toISOString() : null })).catch(() => null) : null,
    accounts: [{
      account: 'AnimeAV1 (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (ANIMEAV1_ENABLED)',
    }],
  };
}
