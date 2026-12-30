// Todo en español latino (05-12, pedido del usuario con la ficha de «Monster» en inglés: «tienes que buscar la forma
// de que haya siempre descripciones en español latino (no España)… no solo las descripciones sino todo»).
//
// La ficha toma primero lo de TMDB en latino (es-MX). Lo que TMDB no tiene en latino (sinopsis, nombre y resumen de
// cada capítulo y, si TMDB ni siquiera conoce el título, su nombre) queda «pendiente» con su texto de origen (inglés
// de Cinemeta o, si no hay, el de España) y se traduce al latino con Workers AI (Gemma 4, gratis hasta 10.000
// neuronas al día). Cada traducción se guarda PARA SIEMPRE (kv `tr1:<tipo>:<id>`, por texto de origen): al rearmar
// la ficha cada 6 h se aplica sin volver a traducir. Nunca hace esperar a la ficha: se traduce de fondo y se pone en
// la ficha guardada al terminar (como el logo y las sugerencias). Si se acaba lo gratis del día, se espera al día
// siguiente (lo pendiente se reintenta cuando alguien vuelve a abrir la ficha).
//
// Consumo: por ficha con algo pendiente, 1 lectura de kv al armarla; la 1.ª vez, 1–4 llamadas a Workers AI (una
// película ~2 neuronas, una serie de 40 capítulos ~120) + 1–2 escrituras. Las fichas ya en latino: 0.

const MODEL = '@cf/google/gemma-4-26b-a4b-it';
const BATCH = 30; // textos por llamada
const PER_PASS = 150; // textos por vuelta (las series enormes se completan en varias)
const FOREVER = 100 * 365 * 24 * 3600 * 1000;

// Géneros de Cinemeta (IMDb, en inglés) → latino. Sin IA: lista fija
const GENRES = {
  action: 'Acción', adventure: 'Aventura', animation: 'Animación', biography: 'Biografía', comedy: 'Comedia',
  crime: 'Crimen', documentary: 'Documental', drama: 'Drama', family: 'Familia', fantasy: 'Fantasía',
  'film-noir': 'Cine negro', 'game-show': 'Concurso', history: 'Historia', horror: 'Terror', music: 'Música',
  musical: 'Musical', mystery: 'Misterio', news: 'Noticias', 'reality-tv': 'Reality', reality: 'Reality',
  romance: 'Romance', 'sci-fi': 'Ciencia ficción', 'science fiction': 'Ciencia ficción', short: 'Cortometraje',
  sport: 'Deporte', sports: 'Deporte', 'talk-show': 'Talk show', thriller: 'Suspenso', war: 'Bélica',
  western: 'Western', kids: 'Infantil', anime: 'Anime', adult: 'Adultos', soap: 'Telenovela',
};
export const latinGenres = (list) => [...new Set((list || []).map((g) => GENRES[String(g).toLowerCase().trim()] || g))];

// ---------- Pendientes en la ficha ----------
// d.trPending = [[ruta, texto de origen], …]. Rutas: 'title', 'overview', 'e:<temporada>:<capítulo>:t' (nombre)
// y 'e:<temporada>:<capítulo>:o' (resumen)

function setPath(d, path, text) {
  if (path === 'title' || path === 'overview') { d[path] = text; return true; }
  const m = /^e:(\d+):(\d+):([to])$/.exec(path);
  if (!m) return false;
  const s = (d.seasons || []).find((x) => x.number === +m[1]);
  const e = s?.episodes?.find((x) => x.episode === +m[2]);
  if (!e) return false;
  e[m[3] === 't' ? 'title' : 'overview'] = text;
  return true;
}

// Pone en la ficha lo ya traducido; deja en trPending solo lo que falta. true si cambió algo
export function applyTranslations(d, map) {
  if (!d?.trPending?.length || !map) return false;
  let changed = false;
  const left = [];
  for (const [path, src] of d.trPending) {
    const t = map[src];
    if (t && setPath(d, path, t)) changed = true;
    else if (!t) left.push([path, src]);
  }
  if (left.length) d.trPending = left; else delete d.trPending;
  return changed || !left.length;
}

// Al armar la ficha: 1 lectura de lo ya traducido (solo si hay algo pendiente)
export async function savedTranslations(c, type, id, d) {
  if (!d?.trPending?.length) return;
  const map = (await c.cache.get(`tr1:${type}:${id}`).catch(() => null))?.value;
  if (map) applyTranslations(d, map);
}

// ---------- Traducir ----------

const st = { model: MODEL, done: 0, calls: 0, inTokens: 0, outTokens: 0, failed: 0, pauseUntil: 0, lastError: null, lastOk: null };
export const translateStatus = () => ({ ...st, pauseUntil: st.pauseUntil ? new Date(st.pauseUntil).toISOString() : null });
const busy = new Set();
const tried = new Map();

const SYSTEM = [
  'Eres traductor profesional de fichas de películas y series para Latinoamérica.',
  'Traduce cada texto al español latinoamericano neutro, como el doblaje de México. Nunca español de España: no uses',
  'vosotros, os, vuestro, coger, vale, tío, guay, ordenador, móvil, coche, zumo, piso (por departamento) ni gilipollas;',
  'usa ustedes, computadora, celular, auto, jugo, departamento. Si un texto ya está en español de España, adáptalo al',
  'latino y corrige sus errores de escritura (por ejemplo «la llega» → «la llegada»). Si ya está en español latino, déjalo igual. Conserva los nombres propios de personas, lugares y marcas.',
  'Las claves que empiezan con «t» son NOMBRES (del título o de un capítulo): tradúcelos como se conocerían en',
  'Latinoamérica; si son un nombre propio, una marca o se conocen con su nombre original, déjalos igual. Las claves que',
  'empiezan con «d» son sinopsis: tradúcelas completas, con naturalidad, sin agregar ni quitar información.',
  'Responde SOLO con un objeto JSON con exactamente las mismas claves y el texto traducido como valor. Sin explicaciones.',
].join(' ');

function nextMidnightUtc() {
  const d = new Date();
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() + 1, 0, 5);
}

// Lo que devuelve el modelo: el JSON (a veces envuelto en ```json … ``` o con el razonamiento antes)
function parseOut(r) {
  let text = r?.choices?.[0]?.message?.content ?? r?.response ?? '';
  if (typeof text !== 'string') text = text ? JSON.stringify(text) : '';
  text = text.replace(/<think>[\s\S]*?<\/think>/g, '');
  const a = text.indexOf('{');
  const b = text.lastIndexOf('}');
  if (a < 0 || b <= a) return null;
  try { return JSON.parse(text.slice(a, b + 1)); } catch { return null; }
}

// Una traducción que no sirve (vacía, en otro alfabeto, demasiado corta o larga) se descarta
function sane(src, out) {
  if (typeof out !== 'string') return null;
  const t = out.trim().replace(/^["«“]+|["»”]+$/g, '').trim();
  if (!t || t.length > src.length * 3 + 40 || t.length < Math.min(src.length * 0.3, 20)) return null;
  if (/[Ѐ-ӿ؀-ۿ぀-ヿ一-鿿가-힯]/.test(t) && !/[Ѐ-ӿ؀-ۿ぀-ヿ一-鿿가-힯]/.test(src)) return null;
  return t;
}

// Lo gratis del día se acabó (4006) o hay demasiados pedidos: se espera
function pauseIf(error) {
  if (/4006|neuron|allocation|quota|limit|429|capacity/i.test(error)) st.pauseUntil = /4006|neuron|allocation|quota/i.test(error) ? nextMidnightUtc() : Date.now() + 10 * 60000;
}
// La pausa la conocen todas las instancias (29-12: cada una tenía que chocar con el límite para enterarse)
const sharePause = (c) => (st.pauseUntil - Date.now() > 30 * 60000 ? c.cache.set('ai:pause', st.pauseUntil, st.pauseUntil - Date.now(), st.pauseUntil - Date.now()).catch(() => {}) : null);
export async function aiOff(c) {
  if (Date.now() < st.pauseUntil) return true;
  const until = (await c.cache.get('ai:pause').catch(() => null))?.value || 0;
  if (until > Date.now()) st.pauseUntil = until;
  return Date.now() < st.pauseUntil;
}
// Un error de otra llamada a Workers AI (recdata.js): si fue por el cupo del día, la pausa vale para todos
export async function aiPauseIf(c, e) { pauseIf(String(e?.message || e)); await sharePause(c); }
// La misma IA y la misma pausa, para los subtítulos (subtr.js)
export const aiPaused = () => Date.now() < st.pauseUntil;
export async function aiRun(c, messages, max) {
  try {
    return await c.env.AI.run(MODEL, { messages, temperature: 0.2, max_completion_tokens: max, chat_template_kwargs: { enable_thinking: false } });
  } catch (e) { pauseIf(String(e?.message || e)); await sharePause(c); throw e; }
}

async function translateBatch(c, items, context) {
  const input = {};
  items.forEach((it, i) => { input[`${it.kind}${i}`] = it.src; });
  st.calls++;
  const r = await c.env.AI.run(MODEL, {
    messages: [
      { role: 'system', content: SYSTEM },
      { role: 'user', content: `${context}\n\n${JSON.stringify(input)}` },
    ],
    temperature: 0.2,
    max_completion_tokens: 6000,
    chat_template_kwargs: { enable_thinking: false },
  });
  st.inTokens += r?.usage?.prompt_tokens || 0;
  st.outTokens += r?.usage?.completion_tokens || 0;
  const out = parseOut(r);
  // Muestra de la última respuesta (para revisar en /v1/status si algo no calza)
  st.lastRaw = JSON.stringify(r).slice(0, 600);
  if (!out) throw new Error('respuesta sin JSON');
  const res = {};
  items.forEach((it, i) => {
    const t = sane(it.src, out[`${it.kind}${i}`]);
    if (t) res[it.src] = t;
  });
  st.lastBatch = { pedidos: items.length, claves: Object.keys(out).length, aceptadas: Object.keys(res).length };
  return res;
}

// Traduce lo pendiente de una ficha (de fondo) y lo pone en la ficha guardada. key = clave de la ficha en kv
export async function translateDetails(c, type, id, key) {
  if (!c.env?.AI || busy.has(id) || Date.now() < st.pauseUntil) return;
  // Un título ya intentado en esta instancia no se vuelve a intentar antes de 30 min (no gastar en cada pedido)
  if (Date.now() - (tried.get(id) || 0) < 30 * 60000) return;
  if (tried.size > 2000) tried.clear();
  tried.set(id, Date.now());
  busy.add(id);
  try {
    await new Promise((r) => setTimeout(r, 300)); // la ficha recién armada termina de guardarse
    const meta = await c.cache.get(key);
    const d = meta?.value;
    if (!d?.trPending?.length || (await aiOff(c))) return;
    const trKey = `tr1:${type}:${id}`;
    const map = (await c.cache.get(trKey).catch(() => null))?.value || {};
    applyTranslations(d, map);
    const todo = [];
    const seen = new Set();
    for (const [path, src] of d.trPending || []) {
      if (seen.has(src) || todo.length >= PER_PASS) continue;
      seen.add(src);
      todo.push({ src, kind: path === 'title' || path.endsWith(':t') ? 't' : 'd' });
    }
    const fresh = {};
    if (todo.length) {
      const context = `${type === 'movie' ? 'Película' : 'Serie'}: ${d.title}${d.year ? ` (${d.year})` : ''}`;
      const batches = [];
      for (let i = 0; i < todo.length; i += BATCH) batches.push(todo.slice(i, i + BATCH));
      for (let i = 0; i < batches.length; i += 3) {
        const res = await Promise.allSettled(batches.slice(i, i + 3).map((b) => translateBatch(c, b, context)));
        for (const x of res) {
          if (x.status === 'fulfilled') Object.assign(fresh, x.value);
          else {
            st.failed++;
            st.lastError = { at: new Date().toISOString(), id, error: String(x.reason?.message || x.reason).slice(0, 200) };
            pauseIf(st.lastError.error);
            await sharePause(c);
          }
        }
        if (Date.now() < st.pauseUntil) break;
      }
    }
    const n = Object.keys(fresh).length;
    if (n) {
      st.done += n;
      st.lastOk = { at: new Date().toISOString(), id, n };
      Object.assign(map, fresh);
      await c.cache.set(trKey, map, FOREVER);
    }
    if (n) {
      // Se pone en la ficha guardada tal como está ahora (pudo rearmarse mientras se traducía): 1 lectura + 1 escritura
      const now = await c.cache.get(key);
      const cur = now?.value;
      if (cur && applyTranslations(cur, map)) {
        await c.cache.set(key, cur, Math.max(60000, now.fresh - Date.now()), Math.max(60000, now.expires - Date.now()));
        // El nombre traducido de un título que TMDB no conoce pasa también a las filas (1 escritura, por clave primaria)
        if (cur.trTitle && cur.title && !cur.trPending?.some(([p]) => p === 'title')) {
          await c.db.prepare('UPDATE titles SET title = ? WHERE type = ? AND id = ? AND title != ?').bind(cur.title, type, id, cur.title).run().catch(() => {});
        }
      }
    }
  } catch (e) {
    st.failed++;
    st.lastError = { at: new Date().toISOString(), id, error: String(e?.message || e).slice(0, 200) };
  } finally {
    busy.delete(id);
  }
}
