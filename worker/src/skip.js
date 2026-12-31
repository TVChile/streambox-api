// «Omitir intro» (02-12, pedido del usuario: «haz todo lo más conveniente para que cubra todo»).
//
// Dos capas, para que el botón salga en prácticamente todas las series:
//  1) Bases públicas de tiempos (sin cuenta ni clave), preguntadas A LA VEZ y una sola vez por capítulo para todos:
//     introdb.app (IMDb), theintrodb.org (IMDb), skipdb.tv (IMDb), SkipMe.db (db.skipme.workers.dev, solo si
//     SKIPME_ENABLED="1": POST /movies por lotes con el User-Agent de su plugin de Jellyfin) y, en anime, AniSkip
//     (número de MyAnimeList, con el índice IMDb → MyAnimeList que deja scripts/skip-index.mjs en Pages). Se junta lo
//     mejor de cada una: si dos
//     coinciden (±4 s) gana esa; si no, el orden de confianza. Guardado para siempre (sin nada: se vuelve a preguntar a
//     los 7 días por si alguien lo agregó).
//  2) Lo que la app APRENDE escuchando (SkipPrint.kt): la intro de una serie es el mismo sonido en todos los capítulos.
//     Mientras se ve un capítulo la app saca una «huella» del sonido del comienzo (12 min) y del final (5 min), 10 por
//     segundo, y la manda aquí. Cuando otro equipo ve otro capítulo de la misma temporada, recibe esa huella (`peer`),
//     las compara en el equipo y manda lo que se repite: la intro y los créditos, con su huella. Desde ahí, en cualquier
//     capítulo de la temporada, la app reconoce la intro EN EL MOMENTO (como Shazam) con su copia, aunque esté corrida.
//     Así cubre también novelas, series turcas y todo lo que ninguna base tiene.
//
// GET  /v1/skip?id=tt…&s=1&e=2[&dur=segundos] → { intro, recap, credits, scenes, prints, want, peer }  (tiempos en ms)
// GET  /v1/skip?id=tt…&m=1&dur=segundos → película: { intro, credits, scenes } (30-12, «Omitir créditos»)
// POST /v1/skip { id, s, e, fp, dur, head, tail, tailAt, found, miss }  ← la app (huellas y lo aprendido)
//
// Consumo: GET 1 lectura de D1 (todas las claves en 1 consulta; memoria de la instancia antes); la 1.ª vez por capítulo
// hasta 4 subpeticiones (bases) + 1 escritura. POST solo la 1.ª vez por capítulo y mientras falte aprender: 1–2
// escrituras. Fuentes de video y Nuve+: nada.
import { getDetails } from './catalog.js';

const DAY = 86400000;
const FOUND_KEEP = 10 * 365 * DAY;
const EMPTY_RETRY = 7 * DAY;
const SRC_TIMEOUT = 3500;
const FP_VERSION = 1; // versión de la huella (SkipPrint.kt); solo se comparan huellas de la misma versión
const MAX_EPS = 6; // capítulos con huella guardada por temporada (para aprender)
const MAX_PRINTS = 3; // huellas de intro distintas por temporada (copias con otra música)
const MAX_HEAD_B64 = 60000; // 12 min a 10 por segundo = 7.200 enteros = 28,8 KB → ~38 KB en base64
const MAX_TAIL_B64 = 24000; // 5 min = 3.000 enteros → ~16 KB
const MAX_PRINT_B64 = 16000; // intro/créditos hasta ~5 min

const valid = (id) => /^tt\d{5,10}$/.test(id);

// ---------- Capa 1: bases públicas ----------

async function getJson(url) {
  const r = await fetch(url, { headers: { Accept: 'application/json', 'User-Agent': 'streambox-api' }, signal: AbortSignal.timeout(SRC_TIMEOUT) });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return r.json();
}

// POST como el plugin de SkipMe.db: su servidor exige ESTE User-Agent (a otros clientes responde «Client not supported»)
async function postJson(url, body) {
  const r = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json', 'User-Agent': 'SkipMe.db/0.0' },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(SRC_TIMEOUT),
  });
  if (r.status === 404) return null;
  if (!r.ok) throw new Error(`HTTP ${r.status}`); // 503/USAGE_EXCEEDED cuando su backend está suspendido
  return r.json();
}

const seg = (s, e) => {
  const a = Number.isFinite(s) && s > 0 ? Math.round(s) : 0;
  const b = Number.isFinite(e) && e > 0 ? Math.round(e) : null;
  return b != null && b <= a ? null : { s: a, e: b };
};

async function fromIntrodb(id, s, e) {
  const d = await getJson(`https://api.introdb.app/segments?imdb_id=${id}&season=${s}&episode=${e}`);
  if (!d) return {};
  const one = (x) => (x ? seg(x.start_ms, x.end_ms) : null);
  return { intro: one(d.intro), recap: one(d.recap), credits: one(d.outro) };
}

// 30-12 («Omitir créditos»): theintrodb trae TODOS los tramos de créditos (Iron Man: créditos, la escena con Nick Fury
// y otro tramo corto). Se guardan todos (`creditsAll`) para saber dónde hay una escena entremedio. Sin s/e = película.
// 30-12: theintrodb le responde 429 «usage_limit_exceeded» a la API (sale por direcciones de Cloudflare que comparten
// muchos; desde una casa responde). Con un 429 se descansa lo que dice (`retry_after_seconds`) sin preguntarle, y la
// respuesta lleva `ask` (su dirección): la app la pide desde la casa y la manda (POST /v1/skip { tidb }), que queda
// guardada para todos.
let tidbPause = 0;
export const tidbUrl = (id, s, e) => `https://api.theintrodb.org/v2/media?imdb_id=${id}${s == null ? '' : `&season=${s}&episode=${e}`}`;
async function fromTheIntroDb(id, s, e) {
  if (Date.now() < tidbPause) throw new Error('pausa');
  const r = await fetch(tidbUrl(id, s, e), { headers: { Accept: 'application/json', 'User-Agent': 'streambox-api' }, signal: AbortSignal.timeout(SRC_TIMEOUT) });
  if (r.status === 429) {
    const j = await r.json().catch(() => ({}));
    const sec = Math.min(24 * 3600, Math.max(600, Number(j?.retry_after_seconds) || 3600));
    tidbPause = Date.now() + sec * 1000;
    throw new Error('HTTP 429');
  }
  if (r.status === 404) return {};
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return parseTidb(await r.json());
}
export function parseTidb(d) {
  if (!d || typeof d !== 'object' || d.error) return {};
  const one = (list) => (Array.isArray(list) && list.length ? seg(list[0].start_ms ?? 0, list[0].end_ms) : null);
  const all = Array.isArray(d.credits) ? d.credits.map((x) => seg(x.start_ms ?? 0, x.end_ms)).filter(Boolean) : [];
  return { intro: one(d.intro), recap: one(d.recap), credits: one(d.credits), creditsAll: all.length > 1 ? all.slice(1) : [] };
}

async function fromSkipDb(id, s, e) {
  const q = s == null ? '' : `&season=${s}&episode=${e}`;
  const d = await getJson(`https://api.skipdb.tv/api/segments?imdb_id=${id}${q}`);
  const g = d?.segments;
  if (!g) return {};
  const one = (x) => (x ? seg(x.start_ms, x.end_ms) : null);
  return { intro: one(g.intro), recap: one(g.recap), credits: one(g.outro) };
}

// Índice IMDb → MyAnimeList (Pages, en memoria 6 h por instancia)
const malShards = new Map();
async function malShard(c, imdb) {
  const k = imdb.slice(-2);
  const m = malShards.get(k);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.skipIndexUrl}/${k}.json`, { signal: AbortSignal.timeout(3000) });
    const value = r.ok ? await r.json() : {};
    malShards.set(k, { at: Date.now(), value });
    return value;
  } catch {
    return m?.value || {};
  }
}

// Qué anime y qué capítulo de MyAnimeList corresponden (misma lógica que AnimeAV1: tramos por temporada con desfase;
// sin temporada de TVDB = numeración absoluta, contando los capítulos de las temporadas anteriores de nuestra ficha)
export async function malTarget(c, imdb, season, ep) {
  const list = (await malShard(c, imdb))[imdb];
  if (!list?.length) return null;
  const inSeason = list.filter((x) => x[0] === season && ep > x[2]).sort((a, b) => b[2] - a[2])[0];
  if (inSeason) return { mal: inSeason[1], ep: ep - inSeason[2] };
  const abs = list.find((x) => x[0] === -1);
  if (!abs || season === 0) return null;
  if (season === 1) return { mal: abs[1], ep };
  const d = await getDetails(c, 'series', imdb).catch(() => null);
  const before = (d?.seasons || []).filter((x) => x.number > 0 && x.number < season).reduce((n, x) => n + (x.episodes?.length || 0), 0);
  return before ? { mal: abs[1], ep: before + ep } : null;
}

async function fromAniSkip(c, id, s, e) {
  const t = await malTarget(c, id, s, e);
  if (!t) return {};
  const d = await getJson(`https://api.aniskip.com/v2/skip-times/${t.mal}/${t.ep}?types=op&types=ed&types=recap&episodeLength=0`);
  const out = {};
  for (const r of d?.results || []) {
    const v = seg(r.interval?.startTime * 1000, r.interval?.endTime * 1000);
    const k = r.skipType === 'op' ? 'intro' : r.skipType === 'ed' ? 'credits' : r.skipType === 'recap' ? 'recap' : null;
    if (k && v && !out[k]) out[k] = v;
  }
  return out;
}

// SkipMe.db: mismo protocolo que su plugin de Jellyfin (Models/MovieLookupRequest.cs y MediaResponse.cs). Un episodio se
// consulta en /movies con el id de la SERIE + temporada + episodio + duración en ms; devuelve un array (posicional, null =
// sin dato) de { intro, recap, credits, preview }, cada uno lista de { start_ms, end_ms, duration_ms, submissions } en ms.
// Nos quedamos con el tramo más votado (submissions). Apagada salvo SKIPME_ENABLED="1" (ver config.js: servicio inestable
// y licencia que prohíbe este uso); apagada no hace ninguna petición.
async function fromSkipMe(c, id, s, e, durMs) {
  if (!c.cfg.skipmeEnabled) return {};
  const d = await postJson(`${c.cfg.skipmeUrl}/movies`, [{ imdb_id: id, season: s, episode: e, duration_ms: durMs || 0 }]);
  const m = Array.isArray(d) ? d[0] : null;
  if (!m) return {};
  const best = (list) => {
    if (!Array.isArray(list) || !list.length) return null;
    const x = list.reduce((a, b) => ((b?.submissions || 0) > (a?.submissions || 0) ? b : a));
    return x ? seg(x.start_ms, x.end_ms) : null;
  };
  return { intro: best(m.intro), recap: best(m.recap), credits: best(m.credits) };
}

const SOURCES = [['introdb', fromIntrodb], ['theintrodb', fromTheIntroDb], ['skipdb', fromSkipDb], ['skipme', fromSkipMe], ['aniskip', fromAniSkip]];

// Lo que trajo cada base, sin decidir (se decide al responder, con el largo del video de esa copia)
async function askSources(c, id, s, e, durMs) {
  const got = await Promise.all(SOURCES.map(([name, fn]) =>
    (name === 'aniskip' ? fn(c, id, s, e) : name === 'skipme' ? fn(c, id, s, e, durMs) : fn(id, s, e)).then((v) => [name, v], () => [name, null])));
  const out = {};
  let failed = 0;
  for (const [name, v] of got) {
    if (v === null) { failed++; continue; }
    if (name === 'theintrodb') out._t = 1;
    for (const k of ['intro', 'recap', 'credits']) if (v[k]) (out[k] ||= []).push({ ...v[k], src: name });
    for (const x of v.creditsAll || []) (out.credits ||= []).push({ ...x, src: name, more: 1 });
  }
  return { cands: out, failed };
}

// ---------- «Omitir créditos» (30-12, pedido del usuario: «omitir créditos para películas/series con escenas
// postcréditos») ----------
// Una escena durante o después de los créditos = un tramo de créditos que TERMINA antes del final del video (queda algo
// después). El botón «Omitir créditos» salta al final de ese tramo (el comienzo de la escena). Los tiempos son de la copia
// que midió cada base: con el largo de ESTA copia (`dur`) se descarta lo que no calza (termina después del final, o los
// créditos empiezan antes de la mitad). Sin `dur` no se ofrece (no se sabe si queda algo después).
// Se usa UNA base (la primera con tramos válidos, en orden de confianza): bases distintas miden copias distintas.
const SCENE_MIN_AFTER = 8000; // lo que tiene que quedar después de los créditos para que sea una escena (la de Howard el pato: ~10 s)
export function creditScenes(list, durMs) {
  if (!durMs || !Array.isArray(list) || !list.length) return [];
  for (const src of ['theintrodb', 'skipdb', 'introdb', 'skipme']) {
    const mine = list.filter((x) => x.src === src);
    if (!mine.length) continue;
    // Algo de esta base no calza con esta copia (termina pasado el final): sus tiempos no sirven aquí
    if (mine.some((x) => x.s >= durMs || (x.e != null && x.e > durMs + 2000))) continue;
    const ok = mine.filter((x) => x.e != null && x.s >= durMs * 0.6 && x.e - x.s >= 20000 && x.e <= durMs - SCENE_MIN_AFTER)
      .sort((a, b) => a.s - b.s);
    const out = [];
    for (const x of ok) {
      const last = out[out.length - 1];
      if (last && x.s <= last.e + 1000) last.e = Math.max(last.e, x.e);
      else out.push({ s: x.s, e: x.e });
    }
    if (out.length) return out.slice(0, 4);
  }
  return [];
}

// Diagnóstico: qué responde cada base a la API, sin guardar nada
async function skipDiag(id) {
  const one = async (url) => {
    try {
      const r = await fetch(url, { headers: { Accept: 'application/json', 'User-Agent': 'streambox-api' }, signal: AbortSignal.timeout(SRC_TIMEOUT) });
      return { status: r.status, body: (await r.text()).slice(0, 300) };
    } catch (err) { return { error: String(err?.message || err) }; }
  };
  return { theintrodb: await one(`https://api.theintrodb.org/v2/media?imdb_id=${id}`), skipdb: await one(`https://api.skipdb.tv/api/segments?imdb_id=${id}`) };
}

// Película: solo tiempos de las bases (theintrodb y skipdb conocen películas por IMDb; introdb no). Sin huellas: el
// aprendizaje escuchando compara capítulos de una misma serie
const movieKey = (id) => `skipmv2:${id}`; // v2: la v1 guardaba para siempre lo que trajo una sola base cuando la otra falló
async function skipMovie(c, id, durMs) {
  let db = await c.cache.get(movieKey(id)).catch(() => null);
  if (!db || Date.now() > db.fresh) {
    const got = await Promise.all([['theintrodb', fromTheIntroDb], ['skipdb', fromSkipDb]].map(([name, fn]) =>
      fn(id, null, null).then((v) => [name, v], () => [name, null])));
    const cands = {};
    let failed = 0;
    for (const [name, v] of got) {
      if (v === null) { failed++; continue; }
      if (name === 'theintrodb') cands._t = 1;
      for (const k of ['intro', 'credits']) if (v[k]) (cands[k] ||= []).push({ ...v[k], src: name });
      for (const x of v.creditsAll || []) (cands.credits ||= []).push({ ...x, src: name, more: 1 });
    }
    const found = Object.keys(cands).some((k) => k !== '_t');
    const value = failed === got.length && db ? db.value : cands;
    // Si una base falló (red, tiempo), lo de la otra sirve ahora pero se vuelve a preguntar en 1 h: theintrodb es la que
    // trae los tramos que separan la escena de los créditos
    const ms = failed ? 3600000 : found ? FOUND_KEEP : EMPTY_RETRY;
    await c.cache.set(movieKey(id), value, ms, FOUND_KEEP).catch(() => {});
    db = { value };
  }
  const v = db.value || {};
  return { v: 1, movie: 1, ...(v._t ? {} : { ask: tidbUrl(id) }), intro: pick(v.intro, 'intro', durMs, false), recap: null, credits: pick((v.credits || []).filter((x) => !x.more), 'credits', durMs, false), scenes: creditScenes(v.credits, durMs) };
}

const near = (a, b) => Math.abs(a.s - b.s) <= 4000 && Math.abs((a.e ?? a.s) - (b.e ?? b.s)) <= 4000;

// 31-12 (el usuario con «Spidey y sus sorprendentes amigos»: «tiene mal el omitir intro… duran tan poco que creo que ni
// intro tienen»): sus videos duran 2,5–6 min y las bases dicen 63 s de intro en TODOS (cargado en serie, medido en los
// capítulos de 24 min de la TV). Si una base marca algo mucho después del final de esta copia, midió otro video más largo:
// sus tiempos (y los de las demás, que copian el mismo capítulo) no sirven aquí.
export const otherCut = (cands, durMs) => !!durMs && ['intro', 'recap', 'credits'].some((k) => (cands?.[k] || []).some((x) => x.s > durMs * 1.5));
const SHORT_EP = 15 * 60000; // en un capítulo corto la intro es corta: más del 15 % no se le cree a una base (anime aparte)

// Elige un tramo: el que más bases comparten; si empatan, el orden de confianza (en anime, AniSkip primero)
export function pick(list, kind, durMs, anime) {
  const order = anime ? ['aniskip', 'skipme', 'introdb', 'theintrodb', 'skipdb'] : ['introdb', 'theintrodb', 'skipdb', 'skipme', 'aniskip'];
  const ok = (list || []).filter((x) => {
    const end = x.e ?? durMs ?? null;
    if (kind === 'intro' || kind === 'recap') {
      if (x.e == null) return false;
      const len = x.e - x.s;
      if (len < 5000 || len > (kind === 'intro' ? 240000 : 300000)) return false;
      if (x.s > 20 * 60000) return false;
      if (durMs && x.e > durMs * 0.6) return false;
      if (kind === 'intro' && !anime && durMs && durMs < SHORT_EP && len > durMs * 0.15) return false;
      return true;
    }
    // Créditos: en la 2.ª mitad del capítulo (theintrodb a veces marca la apertura del anime como créditos en 0 s)
    if (durMs) return x.s >= durMs * 0.5 && x.s < durMs && (!end || end - x.s >= 5000);
    return x.s >= 5 * 60000;
  });
  if (!ok.length) return null;
  let best = null;
  let bestScore = -1;
  for (const x of ok) {
    const agree = ok.filter((y) => y !== x && near(x, y)).length;
    const score = agree * 10 + (order.length - order.indexOf(x.src));
    if (score > bestScore) { best = x; bestScore = score; }
  }
  return { s: best.s, e: best.e ?? null, src: best.src };
}

// ---------- Capa 2: huellas aprendidas ----------

const stateKey = (id, s) => `skips:${id}:${s}`;
const fpKey = (id, s, e) => `skipfp:${id}:${s}:${e}`;
const dbKey = (id, s, e) => `skipdb1:${id}:${s}:${e}`;
// 1.9.333 (el usuario: «faltan muchos títulos con omitir intro»): lo aprendido vale para TODA la serie (la intro casi
// siempre es la misma en todas las temporadas) y «semillas»: el sonido del tramo que una base marcó como intro en un
// capítulo; otro capítulo sin datos lo compara con el suyo y, si se repite, aprende la intro (se vuelve huella)
const seriesKey = (id) => `skipser:${id}`;
const MAX_SERIES_PRINTS = 4;
const MAX_SEEDS = 3;
function normSeries(v) {
  const x = v && typeof v === 'object' ? v : {};
  return { intro: Array.isArray(x.intro) ? x.intro : [], credits: Array.isArray(x.credits) ? x.credits : [], seeds: Array.isArray(x.seeds) ? x.seeds : [] };
}

function emptyState() {
  return { intro: [], credits: [], eps: [], learned: {}, miss: 0 };
}

function normState(v) {
  const st = { ...emptyState(), ...(v || {}) };
  st.intro = Array.isArray(st.intro) ? st.intro : [];
  st.credits = Array.isArray(st.credits) ? st.credits : [];
  st.eps = Array.isArray(st.eps) ? st.eps : [];
  st.learned = st.learned && typeof st.learned === 'object' ? st.learned : {};
  return st;
}

// ¿Hace falta que este equipo saque huellas de este capítulo?
function wants(st, e) {
  if (st.eps.length >= MAX_EPS || st.eps.includes(e)) return false;
  return !st.intro.length || !st.credits.length || (st.miss >= 2 && st.intro.length < MAX_PRINTS);
}

// 30-12 (el usuario: «en Heidi solo avanza un poco siendo que hasta el 1:20 es pura intro»): una intro aprendida de
// menos de 40 s puede ser solo un pedazo (un hueco en el sonido la cortaba). Mientras sea corta, cada equipo vuelve a
// comparar con otro capítulo y, si sale una más larga (1,3 veces o más), reemplaza a la corta. Tras 3 comparaciones
// que no la alargan, se da por buena (hay intros cortas de verdad).
const SHORT_INTRO = 400; // huellas de 100 ms = 40 s
const printLen = (h) => Math.floor((String(h || '').length * 3) / 4 / 4);
const longest = (list) => list.reduce((m, p) => Math.max(m, printLen(p.h)), 0);
const shortIntro = (st, ser) => {
  const n = Math.max(longest(st.intro), longest(ser.intro));
  return n > 0 && n < SHORT_INTRO && (st.grow || 0) < 3;
};

export async function skipGet(c, q) {
  const id = String(q.get('id') || '');
  const s = Math.max(0, Math.min(200, Number(q.get('s')) || 0));
  const e = Math.max(1, Math.min(5000, Number(q.get('e')) || 1));
  if (!valid(id)) return { error: 'id' };
  const durMs = Number(q.get('dur')) > 0 ? Math.round(Number(q.get('dur')) * 1000) : null;
  if (q.get('m') === '1' && q.get('diag') === '1') return skipDiag(id); // qué responde cada base a la API (2 subpeticiones)
  if (q.get('m') === '1') return skipMovie(c, id, durMs);

  // Todo lo guardado en UNA consulta: lo de las bases, la temporada y la anterior (su intro suele ser la misma)
  const keys = [dbKey(id, s, e), stateKey(id, s), seriesKey(id), ...(s > 1 ? [stateKey(id, s - 1)] : [])];
  const got = await c.cache.getMany(keys).catch(() => new Map());
  let db = got.get(keys[0]);
  if (!db || Date.now() > db.fresh) {
    const fresh = await askSources(c, id, s, e, durMs);
    const found = Object.keys(fresh.cands).some((k) => k !== '_t');
    // Si todas fallaron por la red, se guarda lo de antes (o nada) y se vuelve a preguntar en 1 h
    const value = fresh.failed === SOURCES.length && db ? db.value : fresh.cands;
    const ms = found ? FOUND_KEEP : fresh.failed === SOURCES.length ? 3600000 : EMPTY_RETRY;
    await c.cache.set(keys[0], value, ms, FOUND_KEEP).catch(() => {});
    db = { value };
  }
  const anime = ['intro', 'credits'].some((k) => (db.value?.[k] || []).some((x) => x.src === 'aniskip'));
  const st = normState(got.get(keys[1])?.value);
  const ser = normSeries(got.get(keys[2])?.value);
  const prev = keys[3] ? normState(got.get(keys[3])?.value) : null;
  const out = { v: 1, fp: FP_VERSION };
  const dbv = otherCut(db.value, durMs) ? {} : db.value;
  for (const k of ['intro', 'recap', 'credits']) out[k] = pick(k === 'credits' ? (dbv?.[k] || []).filter((x) => !x.more) : dbv?.[k], k, durMs, anime);
  out.scenes = creditScenes(dbv?.credits, durMs);
  if (!db.value?._t) out.ask = tidbUrl(id, s, e);

  // Lo aprendido escuchando este mismo capítulo (de otra copia, puede ir corrido: la huella manda en la app)
  const mine = st.learned[e];
  if (mine?.i && !out.intro) out.intro = { s: mine.i[0], e: mine.i[1], src: 'audio' };
  if (mine?.c && !out.credits) out.credits = { s: mine.c[0], e: mine.c[1] ?? null, src: 'audio' };

  // Huellas de la temporada (y de la anterior, por si es la misma intro)
  const prints = { intro: st.intro.map((p) => p.h), credits: st.credits.map((p) => p.h) };
  if (prev) {
    for (const p of prev.intro) if (prints.intro.length < MAX_PRINTS + 1 && !prints.intro.includes(p.h)) prints.intro.push(p.h);
    for (const p of prev.credits) if (prints.credits.length < MAX_PRINTS + 1 && !prints.credits.includes(p.h)) prints.credits.push(p.h);
  }
  // Lo aprendido en cualquier otra temporada de la serie
  for (const p of ser.intro) if (prints.intro.length < MAX_PRINTS + 3 && !prints.intro.includes(p.h)) prints.intro.push(p.h);
  for (const p of ser.credits) if (prints.credits.length < MAX_PRINTS + 3 && !prints.credits.includes(p.h)) prints.credits.push(p.h);
  prints.intro.sort((x, y) => printLen(y) - printLen(x)); // la más larga primero: si calza, el botón llega más lejos
  if (prints.intro.length || prints.credits.length) out.prints = prints;
  // Sin huella de intro: las semillas para comparar, y si faltan, pedirle una al equipo (si tiene la intro de una base)
  if (!prints.intro.length) {
    if (ser.seeds.length) out.seeds = ser.seeds.map((x) => x.h);
    out.seed = ser.seeds.length < MAX_SEEDS;
  }

  out.want = wants(st, e);
  // Otro capítulo de la temporada ya escuchado: el equipo compara y manda lo que se repite
  const needLearn = !st.intro.length || !st.credits.length || st.miss >= 2 || shortIntro(st, ser);
  const peerE = needLearn ? [...st.eps].reverse().find((x) => x !== e) : undefined;
  if (peerE != null) {
    const fp = await c.cache.get(fpKey(id, s, peerE)).catch(() => null);
    if (fp?.value?.fp === FP_VERSION) out.peer = { e: peerE, head: fp.value.head, tail: fp.value.tail, tailAt: fp.value.tailAt };
  }
  return out;
}

const b64ok = (x, max) => typeof x === 'string' && x.length > 0 && x.length <= max && /^[A-Za-z0-9+/=]+$/.test(x);
const pair = (x, maxMs) => Array.isArray(x) && x.length === 2 && x.every((v) => v == null || (Number.isFinite(v) && v >= 0 && v <= maxMs)) && x[0] != null && (x[1] == null || x[1] > x[0]);

// Lo que el equipo trajo de theintrodb desde la casa (respuesta a `ask`): se junta con lo guardado y se responde lo de
// siempre ya recalculado. Solo si la API todavía no tenía lo de theintrodb (el primero gana).
async function tidbPost(c, body) {
  const id = String(body?.id || '');
  if (!valid(id)) return { ok: false };
  const movie = Number(body.m) === 1;
  const s = Math.max(0, Math.min(200, Number(body?.s) || 0));
  const e = Math.max(1, Math.min(5000, Number(body?.e) || 1));
  const key = movie ? movieKey(id) : dbKey(id, s, e);
  const v = parseTidb(body.tidb);
  const okSeg = (x) => x && x.s <= 6 * 3600000 && (x.e == null || x.e <= 6 * 3600000);
  const cur = await c.cache.get(key).catch(() => null);
  if (cur && !cur.value?._t) {
    const value = { ...cur.value, _t: 1 };
    for (const k of ['intro', 'recap', 'credits']) {
      const list = (value[k] || []).filter((x) => x.src !== 'theintrodb');
      if (okSeg(v[k])) list.push({ ...v[k], src: 'theintrodb' });
      if (k === 'credits') for (const x of v.creditsAll || []) if (okSeg(x)) list.push({ ...x, src: 'theintrodb', more: 1 });
      if (list.length) value[k] = list; else delete value[k];
    }
    await c.cache.set(key, value, FOUND_KEEP, FOUND_KEEP).catch(() => {});
  }
  const q = new URLSearchParams({ id, dur: String(Number(body.dur) || 0) });
  if (movie) q.set('m', '1'); else { q.set('s', String(s)); q.set('e', String(e)); }
  return skipGet(c, q);
}

export async function skipPost(c, body) {
  if (body?.tidb) return tidbPost(c, body);
  const id = String(body?.id || '');
  const s = Math.max(0, Math.min(200, Number(body?.s) || 0));
  const e = Math.max(1, Math.min(5000, Number(body?.e) || 1));
  if (!valid(id) || Number(body?.fp) !== FP_VERSION) return { ok: false };
  const maxMs = 6 * 3600000;
  const key = stateKey(id, s);
  const sk = seriesKey(id);
  const got = await c.cache.getMany([key, sk]).catch(() => new Map());
  const st = normState(got.get(key)?.value);
  const ser = normSeries(got.get(sk)?.value);
  const serBefore = JSON.stringify(ser);
  const before = JSON.stringify(st);
  const writes = [];

  // Lo encontrado comparando con otro capítulo (intro y créditos, con su huella)
  const f = body?.found || {};
  const peer = Number(f.peer) || 0;
  for (const [k, short, minLen, maxLen] of [['intro', 'i', 8000, 240000], ['credits', 'c', 8000, 900000]]) {
    const x = f[k];
    if (!x || !pair(x.a, maxMs) || !b64ok(x.h, MAX_PRINT_B64)) continue;
    const len = (x.a[1] ?? x.a[0] + minLen) - x.a[0];
    if (len < minLen || len > maxLen) continue;
    if (k === 'intro' && x.a[0] > 20 * 60000) continue;
    if (k === 'intro' && shortIntro(st, ser)) {
      const old = Math.max(longest(st.intro), longest(ser.intro));
      if (printLen(x.h) * 10 >= old * 13) {
        // Más larga: las cortas eran un pedazo de esta misma intro y se van (también lo aprendido con ellas)
        st.intro = st.intro.filter((p) => printLen(p.h) >= SHORT_INTRO);
        ser.intro = ser.intro.filter((p) => printLen(p.h) >= SHORT_INTRO);
        for (const v of Object.values(st.learned)) if (v?.i && v.i[1] - v.i[0] < SHORT_INTRO * 100) delete v.i;
        st.grow = 0;
      } else {
        st.grow = (st.grow || 0) + 1;
        continue;
      }
    }
    (st.learned[e] ||= {})[short] = x.a;
    if (peer && pair(x.b, maxMs)) (st.learned[peer] ||= {})[short] = x.b;
    const list = st[k];
    if (list.length < MAX_PRINTS && !list.some((p) => p.h === x.h)) list.push({ h: x.h, at: Date.now() });
    const sl = ser[k];
    if (sl.length < MAX_SERIES_PRINTS && !sl.some((p) => p.h === x.h)) sl.push({ h: x.h, s, at: Date.now() });
    if (k === 'intro') st.miss = 0;
  }
  // La huella de la temporada no se reconoció en este capítulo y no había otra forma de saber la intro
  if (body?.miss && st.intro.length) st.miss = Math.min(9, (st.miss || 0) + 1);

  // Huella de este capítulo (para que otro equipo compare)
  if (wants(st, e) && b64ok(body?.head, MAX_HEAD_B64) && (!body.tail || b64ok(body.tail, MAX_TAIL_B64))) {
    const tailAt = Number(body.tailAt) > 0 ? Math.round(Number(body.tailAt)) : 0;
    writes.push(c.cache.set(fpKey(id, s, e), { fp: FP_VERSION, head: body.head, tail: body.tail || null, tailAt }, 180 * DAY));
    st.eps.push(e);
  }
  // Semilla: el sonido del tramo que una base marcó como intro en este capítulo (8 s a 4 min)
  const sd = body?.seed;
  if (sd && b64ok(sd.h, MAX_PRINT_B64) && !ser.intro.length && ser.seeds.length < MAX_SEEDS && !ser.seeds.some((p) => p.h === sd.h)) {
    const n = Math.floor((sd.h.length * 3) / 4 / 4); // huellas de 100 ms
    if (n >= 80 && n <= 2400) ser.seeds.push({ h: sd.h, s, e, at: Date.now() });
  }
  if (ser.intro.length && ser.seeds.length) ser.seeds = []; // ya hay huella de verdad: las semillas sobran
  if (JSON.stringify(ser) !== serBefore) writes.push(c.cache.set(sk, ser, FOUND_KEEP));
  if (JSON.stringify(st) !== before) writes.push(c.cache.set(key, st, FOUND_KEEP));
  await Promise.all(writes).catch(() => {});
  return { ok: true, want: wants(st, e) };
}
