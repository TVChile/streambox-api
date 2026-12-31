// Mi fuente (pedido del usuario, 30-10): videos propios guardados en buckets R2, B2 o cualquier otro compatible
// con S3. Se administran desde la página /mifuente de la web: se agrega el bucket (endpoint, nombre y claves), se
// listan sus archivos y a cada video se le dice qué película o episodio es (id de IMDb).
//
// - Sin claves ni secretos nuevos (pedido del usuario): la página abre directo, protegida solo como el resto de la
//   API (API_KEY y ALLOWED_ORIGINS). Las claves de los buckets se guardan cifradas (AES-GCM) con un secreto que el
//   Worker ya tiene (INTERNAL_KEY o, si falta, API_KEY) y nunca se devuelven.
// - El bucket puede seguir privado: el play entrega un enlace firmado (s3.js) que vale al menos 1 día. Lleva
//   firma, así que nunca se guarda en saved_links (regla 12b): no hace falta, el video ya está guardado aquí.
// - También se puede pegar un enlace de video directo a un título (sin bucket: my_videos con bucket 0).
// - Desde la página se suben videos al bucket (por partes, del navegador directo al bucket: nunca por la API), se
//   ve cuánto ocupa (listándolo: 1 subpetición por cada 1000 archivos) y se borran archivos.
// - REGLA 2: un video se acepta solo si responde con video (1 byte, lightCheck); la verificación del cron lo
//   vuelve a probar cada 7 días como a las demás fuentes. Sin límite de reproducciones: sirve de respaldo.
// Consumo: play y verificación de un título que no es de Mi fuente, 0 (la lista de títulos vive en memoria 5 min);
// de uno que sí, 1 lectura por índice y 1 subpetición de 1 byte. Escrituras solo al administrar (asignar o quitar un video: 1-4 filas).
import { addTitles, cinemetaPage, getDetails } from './catalog.js';
import { search } from './search.js';
import { normalize } from './text.js';
import { videoapiSearch } from './videoapi.js';
import { describe } from './streams.js';
import { isIptv, lightCheck } from './health.js';
import { snapDrop, snapGet, snapRows } from './snap.js';
import { setPlayable, TRUSTED } from './verify.js';
import { abortMultipart, completeMultipart, createMultipart, deleteObject, listObjects, parseEndpoint, presignGet, presignParts, setCors, probePart } from './s3.js';
import { editActions } from './edits.js';

export const MIFUENTE_ID = 'mifuente';
const VIDEO_EXT = /\.(mkv|mp4|m4v|webm|mov|avi|ts|m2ts)$/i;
const MEMO_MS = 5 * 60 * 1000;
// keys: los títulos que tienen algo en Mi fuente ("movie:tt…", "series:tt…:T:E" y "series:tt…"). Así el play y la
// verificación de un título que no es de Mi fuente no leen nada (antes, 1 lectura de D1 en cada uno)
let memo = { at: 0, list: [], links: false, rows: null, keys: new Set() };
// Enlaces directos (pegados a mano, sin bucket): van en my_videos con bucket 0 y la dirección en path
const LINKS = 0;
// Videos guardados en Telegram (01-12, telegram.js): bucket -1 y path "tg:<id del canal>:<id del mensaje>/<archivo>".
// Una película de más de 2 GB (límite de Telegram sin Premium) va partida en varios mensajes, en orden:
// "tg:<canal>:<m1>+<m2>+…/<archivo>" (la sube la app, 1.9.313); la app las une al reproducir.
// El id del mensaje de un canal no cambia nunca: el video se encuentra igual aunque el canal tenga miles. Solo la app
// los reproduce (tg=1: cada equipo con su propia sesión, aprobada por la API); el video va de Telegram al equipo
const TELEGRAM = -1;
const TG_PATH = /^tg:(\d{1,15}):(\d{1,12}(?:\+\d{1,12}){0,15})(?:\/(.*))?$/;

// Material del cifrado de las claves de los buckets: secretos que ya existen (si cambian, hay que volver a
// agregar los buckets)
const cipherSeed = (c) => c.env.INTERNAL_KEY || c.cfg.apiKey || 'local';

// ---------- Claves cifradas ----------

async function aesKey(c) {
  const raw = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(`mifuente:${cipherSeed(c)}`));
  return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);
}

export async function encrypt(c, text) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, await aesKey(c), new TextEncoder().encode(text)));
  return btoa(String.fromCharCode(...iv, ...ct));
}

export async function decrypt(c, b64) {
  const all = Uint8Array.from(atob(b64), (ch) => ch.charCodeAt(0));
  const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: all.slice(0, 12) }, await aesKey(c), all.slice(12));
  return new TextDecoder().decode(pt);
}

// ---------- Buckets (en memoria de la instancia) ----------

async function buckets(c, fresh = false) {
  // Vacío: se vuelve a mirar al minuto (otra instancia pudo agregar el primero). Con algo: cada 5 min
  const ttl = memo.list.length || memo.links ? MEMO_MS : 60000;
  if (!fresh && Date.now() - memo.at < ttl) return memo.list;
  const [{ results }, snap] = await c.db.batch([
    c.db.prepare('SELECT id, name, host, region, kind, bucket, key_id, secret FROM my_buckets ORDER BY id'),
    // Lo asignado a mano, entero cada 5 min por instancia: viene en UNA fila (snap.js; antes ~345 lecturas)
    snapGet(c.db, 'mine'),
  ]);
  const links = await snapRows(c.db, 'mine', snap.results?.[0]); // [título, bucket]
  const list = await Promise.all(
    results.map(async (r) => {
      // Si el secreto del Worker cambió, la clave del bucket ya no se puede leer: el bucket queda sin usar (hay que
      // volver a agregarlo)
      const secret = await decrypt(c, r.secret).catch(() => null);
      return { id: r.id, name: r.name, host: r.host, region: r.region, kind: r.kind, bucket: r.bucket, keyId: r.key_id, secret };
    }),
  );
  const keys = new Set();
  for (const [key] of links) {
    keys.add(key);
    keys.add(key.split(':').slice(0, 2).join(':')); // la serie entera, para la verificación
  }
  memo = { at: Date.now(), list, links: links.some(([, b]) => b === LINKS || b === TELEGRAM), rows: null, keys };
  return list;
}

const usable = (list) => list.filter((b) => b.secret);
// ¿Hay algo que buscar? Sin buckets ni enlaces, el play y la verificación no leen nada
async function active(c) {
  const list = usable(await buckets(c));
  return list.length || memo.links ? list : null;
}

// Dirección del video: el enlace tal cual, o el archivo del bucket con firma
async function urlOf(list, r) {
  if (r.bucket === TELEGRAM) {
    const m = TG_PATH.exec(r.path);
    if (!m) return null;
    const msgs = m[2].split('+').map(Number);
    return { url: `tg:${m[1]}/${m[2]}`, name: 'Telegram', file: m[3] || '', tg: { channel: m[1], chat: `-100${m[1]}`, msg: msgs[0], ...(msgs.length > 1 ? { msgs } : {}) } };
  }
  if (r.bucket === LINKS) return { url: r.path, name: 'enlace', file: decodeURIComponent(new URL(r.path).pathname.split('/').pop() || '') };
  const b = list.find((x) => x.id === r.bucket);
  return b ? { url: await presignGet(b, r.path), name: b.name, file: r.path.split('/').pop() } : null;
}

// ---------- Play y verificación ----------

const MINE_SRC = { id: MIFUENTE_ID, available: true, limit() {}, recovered() {} };
const MINE_POOL = { id: MIFUENTE_ID, name: 'Mi fuente', available: true };

// Videos de un título: película "movie:tt…", episodio "series:tt…:T:E"; con anyEpisode, cualquier episodio de la
// serie (para la verificación, que mira si la serie tiene algo que reproducir). Lectura por índice.
async function videosOf(c, titleKey, anyEpisode = false) {
  const stmt = anyEpisode
    ? c.db.prepare('SELECT bucket, path FROM my_videos WHERE title_key >= ? AND title_key < ? LIMIT 3').bind(`${titleKey}:`, `${titleKey};`)
    : c.db.prepare('SELECT bucket, path FROM my_videos WHERE title_key = ?').bind(titleKey);
  return (await stmt.all()).results;
}

// Candidatos para el play (streams.js). Preferencia: PRIMERO (antes de Nuve+, que queda de respaldo; orden en autoPlay).
export async function mifuenteCandidates(c, type, id, { tg = false } = {}) {
  const list = await active(c);
  if (!list || !memo.keys.has(`${type}:${id}`)) return []; // no es de Mi fuente: 0 lecturas
  const rows = await videosOf(c, `${type}:${id}`);
  const out = [];
  for (const r of rows) {
    const v = await urlOf(list, r).catch(() => null);
    if (!v || isIptv(v.url)) continue;
    if (v.tg) {
      // Telegram: solo la app (tg=1) sabe reproducirlo; se comprobó al asignarlo (el Worker no baja video). Partido en
      // varios mensajes: solo la app que sabe unirlos (tg=2, 1.9.313+)
      if (!tg || (v.tg.msgs && tg < 2)) continue;
      out.push({
        stream: { url: v.url, name: 'Mi fuente · Telegram', title: v.file },
        info: describe({ name: v.file }),
        accountId: MINE_SRC.id,
        src: MINE_SRC,
        pool: MINE_POOL,
        priority: -1,
        mine: true,
        tgExtract: v.tg,
        noSave: true,
        check: { ok: true, checkedAt: Date.now(), finalUrl: v.url, contentType: 'video/mp4' },
      });
      continue;
    }
    out.push({
      stream: { url: v.url, name: `Mi fuente · ${v.name}`, title: v.file },
      info: describe({ name: v.file }), // calidad y códec por el nombre del archivo ("… 1080p x265.mkv")
      accountId: MINE_SRC.id,
      src: MINE_SRC,
      pool: MINE_POOL,
      priority: -1,
      mine: true,
    });
  }
  return out;
}

// 1 = algún video propio responde, 0 = no hay o ninguno responde, null = no se supo (red)
export async function mifuenteCheck(c, type, id) {
  // 08-12 (Mr. Bean quedó oculto aunque estaba en Mi fuente): la lista en memoria puede tener hasta 5 min. Si dice
  // que no, igual se mira la tabla por índice (1 lectura, solo en la verificación): una copia de la API que aún no
  // supo de un video recién asignado lo ocultaba.
  const list = usable(await buckets(c));
  const rows = await videosOf(c, `${type}:${id}`, type === 'series');
  if (rows.length && !memo.keys.has(`${type}:${id}`)) memo.at = 0; // estaba atrasada: se vuelve a leer en el próximo pedido
  let unknown = false;
  for (const r of rows) {
    const v = await urlOf(list, r).catch(() => null);
    if (!v || isIptv(v.url)) continue;
    // Telegram: comprobado al asignarlo desde /mifuente (el navegador vio el video en el canal). El Worker no lo puede
    // volver a mirar sin bajar nada; si el mensaje se borra, el play falla en la app y el título se oculta (/dead)
    if (v.tg) return 1;
    // playlists: un enlace pegado a mano puede ser HLS (m3u8)
    const check = await lightCheck(c, { url: v.url }, { playlists: true });
    if (check.ok) return 1;
    if (check.error) unknown = true;
  }
  return unknown ? null : 0;
}

// Filas "Mi fuente" del inicio (pedido del usuario: lo agregado a mano no está en las filas de populares de
// Cinemeta y no se veía). Una por tipo. Se arman con la tabla pequeña my_videos y las fichas de titles (por clave
// primaria) y quedan en memoria con la lista de buckets. Sin nada agregado, 0 lecturas.
const ROW_TITLES = { movie: 'Mi fuente: películas', series: 'Mi fuente: series' };
export const isMifuenteCatalog = (id) => /^mifuente~(movie|series)$/.test(id);

export async function mifuenteRows(c) {
  if (!(await active(c))) return [];
  if (memo.rows) return memo.rows;
  const keys = [...memo.keys].filter((k) => k.split(':').length === 2).map((k) => { // de memoria: 0 lecturas
    const [type, id] = k.split(':');
    return { type, id };
  });
  const items = [];
  for (let k = 0; k < keys.length; k += 40) {
    const part = keys.slice(k, k + 40); // D1: hasta 100 parámetros por consulta
    const { results: t } = await c.db
      .prepare(`SELECT type, id, title, year, poster FROM titles WHERE (type, id) IN (VALUES ${part.map(() => '(?, ?)').join(', ')}) AND ok = 1`)
      .bind(...part.flatMap((i) => [i.type, i.id]))
      .all();
    items.push(...t);
  }
  items.sort((a, b) => a.title.localeCompare(b.title, 'es'));
  memo.rows = ['movie', 'series']
    .map((type) => ({ id: `mifuente~${type}`, type, title: ROW_TITLES[type], items: items.filter((i) => i.type === type) }))
    .filter((r) => r.items.length);
  return memo.rows;
}

export async function mifuenteCatalogPage(c, catalogId) {
  const row = (await mifuenteRows(c)).find((r) => r.id === catalogId);
  return { id: catalogId, page: 1, hasMore: false, items: row?.items || [] };
}

export async function mifuenteStatus(c) {
  const list = await buckets(c);
  if (!list.length && !memo.links) return null;
  const { results } = await c.db.prepare('SELECT bucket, COUNT(*) AS n FROM my_videos GROUP BY bucket').all();
  const count = new Map(results.map((r) => [r.bucket, r.n]));
  const links = count.get(LINKS) || 0;
  const tgCount = count.get(TELEGRAM) || 0;
  return {
    id: MIFUENTE_ID,
    name: 'Mi fuente',
    available: usable(list).length > 0 || links > 0 || tgCount > 0,
    accounts: [
      ...(tgCount ? [{ account: `Telegram (${tgCount} videos)`, loaded: true, paused: false, pausedForSeconds: 0, available: true, lastError: null }] : []),
      ...(links ? [{ account: `Enlaces directos (${links})`, loaded: true, paused: false, pausedForSeconds: 0, available: true, lastError: null }] : []),
      ...list.map((b) => ({
      account: `${b.name} (${count.get(b.id) || 0} videos)`,
      loaded: Boolean(b.secret),
      paused: false,
      pausedForSeconds: 0,
      available: Boolean(b.secret),
      lastError: b.secret ? null : 'no se pueden leer sus claves (¿cambió un secreto del Worker?): vuelve a agregarlo',
    })),
    ],
  };
}

// ---------- Administración (página /mifuente) ----------

// Tipo e id del título elegido (con temporada y episodio si es serie)
function titleOf(body) {
  const type = body.type === 'series' ? 'series' : 'movie';
  const id = String(body.id || '');
  // 10-12: también los títulos de videoapi.la sin IMDb (va-movie-1824935…): el play busca Mi fuente por id, así que
  // un video propio asignado a ellos va primero igual (REGLA 5)
  if (!/^tt\d{5,}$/.test(id) && !/^va-(movie|tv|anime|novel|wwe)-\d+$/.test(id)) throw new Error('Elige el título (id de IMDb, ej. tt0111161)');
  if (type === 'series' && !(Number(body.season) >= 0 && Number(body.episode) >= 1)) throw new Error('Falta la temporada o el episodio');
  return { type, id };
}

// Guarda el video del título y lo deja visible (ya respondió con video: REGLA 2)
async function save(c, body, bucket, path) {
  const { type, id } = titleOf(body);
  const key = titleKeyOf({ type, id, season: body.season, episode: body.episode });
  const title = String(body.title || '').slice(0, 200) || id;
  await c.db.batch([
    c.db.prepare('INSERT OR REPLACE INTO my_videos (title_key, bucket, path, name) VALUES (?, ?, ?, ?)').bind(key, bucket, path, title),
    snapDrop(c.db, 'mine'),
  ]);
  await addTitles(c, [{ type, id, title, year: Number(body.year) || null, poster: body.poster || null }]);
  await setPlayable(c, type, id, 1, true);
  return key;
}

const titleKeyOf = ({ type, id, season, episode }) => (type === 'series' ? `series:${id}:${Number(season)}:${Number(episode)}` : `movie:${id}`);

// Al quitar un video, el título se vuelve a verificar en la próxima vuelta del cron (si otra fuente lo tiene,
// sigue; si no, se oculta). Los de Nuve+ no se tocan (siempre reproducibles).
async function recheck(c, keys) {
  const titles = [...new Set(keys.map((k) => k.split(':').slice(0, 2).join(':')))];
  if (!titles.length) return;
  await c.db.batch(titles.map((t) => {
    const [type, id] = t.split(':');
    return c.db.prepare('UPDATE titles SET checked = 0 WHERE type = ? AND id = ? AND checked < ?').bind(type, id, TRUSTED); // los de confianza (Nuve+) no se vuelven a revisar
  }));
}

function publicBucket(b) {
  return { id: b.id, name: b.name, kind: b.kind, host: b.host, bucket: b.bucket, ok: Boolean(b.secret) };
}

async function bucketById(c, id) {
  const b = (await buckets(c, true)).find((x) => x.id === Number(id));
  if (!b) throw new Error('Ese bucket ya no está');
  if (!b.secret) throw new Error('No se pueden leer las claves de este bucket: quítalo y vuelve a agregarlo');
  return b;
}

// «null» (la app de TV) no es una web: con él B2 rechazaba la regla entera
const corsOrigins = (c) => { const l = c.cfg.allowedOrigins.filter((o) => /^https?:/.test(o)); return l.length ? l : ['*']; };

// ---------- Espacio por cuenta ----------
// Lo gratis es por CUENTA, no por bucket (R2 y B2: 10 GB). Dos buckets de la misma cuenta comparten esos 10 GB:
// R2 lleva la cuenta en el endpoint (<cuenta>.r2.cloudflarestorage.com); en B2 el Key ID de una clave de aplicación
// es "00x" + la cuenta (12 letras) + 10 más, y la clave maestra es la cuenta misma
const FREE = { r2: 10e9, b2: 10e9 };
const MARGIN = 50e6; // se deja un poco libre
const ROOMY = 500e6; // «queda holgado»: se prefiere un bucket así (la suma de archivos no cuenta todo lo que cobra el proveedor)
function accountOf(b) {
  if (b.kind === 'r2') return `r2:${String(b.host).split('.')[0]}`;
  if (b.kind === 'b2') {
    const k = String(b.keyId || '');
    return `b2:${k.length === 25 ? k.slice(3, 15) : k}`;
  }
  return `s3:${b.host}:${b.keyId}`;
}

// Cuánto ocupa cada bucket. Lista los buckets pedidos a la vez (1 subpetición por cada 1000 archivos; el tope se
// reparte para no pasar de ~40 en total). Solo al abrir un bucket o al empezar una subida
async function sizes(list) {
  const cap = Math.max(1, Math.floor(40 / Math.max(1, list.length)));
  return Promise.all(
    list.map(async (b) => {
      let bytes = 0, files = 0, videos = 0, videoBytes = 0, token, pages = 0;
      try {
        do {
          const r = await listObjects(b, { token });
          for (const f of r.files) {
            bytes += f.size;
            files++;
            if (VIDEO_EXT.test(f.path)) (videos++, (videoBytes += f.size));
          }
          token = r.next;
        } while (token && ++pages < cap);
      } catch (err) {
        return { b, error: err.message, bytes: 0, files: 0, videos: 0, videoBytes: 0, partial: true };
      }
      return { b, bytes, files, videos, videoBytes, partial: Boolean(token) };
    }),
  );
}

// Cuentas con lo usado (más lo que se está subiendo ahora: `pending` = { idBucket: bytes }) y lo que queda libre
function accountsOf(rows, pending = {}) {
  const acc = new Map();
  for (const r of rows) {
    const key = accountOf(r.b);
    const a = acc.get(key) || { key, kind: r.b.kind, bytes: 0, pending: 0, free: FREE[r.b.kind] ?? null, buckets: [] };
    a.bytes += r.bytes;
    a.pending += Math.max(0, Number(pending[r.b.id]) || 0);
    a.buckets.push(r.b.name);
    acc.set(key, a);
  }
  for (const a of acc.values()) a.left = a.free == null ? Infinity : a.free - a.bytes - a.pending;
  return acc;
}

const actions = {
  // Buckets y videos asignados (la tabla es pequeña: solo lo que el usuario asigna a mano)
  async state(c) {
    const list = await buckets(c, true);
    const { results } = await c.db.prepare('SELECT title_key, bucket, path, name FROM my_videos').all();
    return { buckets: list.map(publicBucket), videos: results };
  },

  // Prueba las claves listando el bucket (1 subpetición) y configura CORS (1 más). Solo guarda si funcionan.
  async addBucket(c, body) {
    const ep = parseEndpoint(String(body.endpoint || '').trim(), String(body.region || '').trim());
    const b = {
      ...ep,
      bucket: String(body.bucket || '').trim(),
      keyId: String(body.keyId || '').trim(),
      secret: String(body.secret || '').trim(),
      name: String(body.name || '').trim().slice(0, 40) || String(body.bucket || '').trim(),
    };
    if (!b.bucket || !b.keyId || !b.secret) throw new Error('Faltan datos: nombre del bucket, Key ID y secreto');
    await listObjects(b);
    let cors = null;
    try {
      await setCors(b, corsOrigins(c));
      cors = true;
    } catch (err) {
      cors = err.message;
    }
    await c.db
      .prepare('INSERT INTO my_buckets (name, host, region, kind, bucket, key_id, secret, added) VALUES (?, ?, ?, ?, ?, ?, ?, ?)')
      .bind(b.name, b.host, b.region, b.kind, b.bucket, b.keyId, await encrypt(c, b.secret), Date.now())
      .run();
    memo.at = 0;
    return { ok: true, cors, origins: corsOrigins(c) };
  },

  async removeBucket(c, body) {
    const id = Number(body.bucket);
    const { results } = await c.db.prepare('SELECT title_key FROM my_videos WHERE bucket = ?').bind(id).all();
    await c.db.batch([
      c.db.prepare('DELETE FROM my_videos WHERE bucket = ?').bind(id),
      snapDrop(c.db, 'mine'),
      c.db.prepare('DELETE FROM my_buckets WHERE id = ?').bind(id),
    ]);
    memo.at = 0;
    await recheck(c, results.map((r) => r.title_key));
    return { ok: true };
  },

  // Vuelve a intentar poner CORS (por si se cambiaron los permisos de las claves)
  async cors(c, body) {
    const b = await bucketById(c, body.bucket);
    try {
      await setCors(b, corsOrigins(c));
      return { ok: true, cors: true, origins: corsOrigins(c) };
    } catch (err) {
      return { ok: true, cors: err.message, origins: corsOrigins(c) };
    }
  },

  // Archivos de video del bucket (1 subpetición por página de 1000)
  async list(c, body) {
    const b = await bucketById(c, body.bucket);
    const { files, next } = await listObjects(b, { token: body.token || undefined, prefix: body.prefix || undefined });
    return { files: files.filter((f) => VIDEO_EXT.test(f.path)), next, skipped: files.filter((f) => !VIDEO_EXT.test(f.path)).length };
  },

  // Qué contesta de verdad la nube al bajar un archivo (29-12: DemoSimps listaba bien y no entregaba ningún video). 1 subpetición
  async check(c, body) {
    const b = await bucketById(c, body.bucket);
    const t = Date.now();
    const res = await fetch(await presignGet(b, String(body.path || '')), { headers: { range: 'bytes=0-1023' }, signal: AbortSignal.timeout(15000) });
    const text = res.ok ? '' : await res.text().catch(() => '');
    if (res.ok) await res.arrayBuffer().catch(() => null);
    return { ok: res.ok, status: res.status, ms: Date.now() - t, message: /<Message>([^<]*)/.exec(text)?.[1] || text.slice(0, 200) || null };
  },

  // Buscar el título en Cinemeta (todo IMDb), 1 subpetición
  async find(c, body) {
    const q = String(body.q || '').trim();
    if (q.length < 2) return { results: [] };
    if (/^tt\d{5,}$/.test(q)) return { results: [{ id: q, type: body.type === 'series' ? 'series' : 'movie', title: q, year: null, poster: null }] };
    const type = body.type === 'series' ? 'series' : 'movie';
    // 02-12 (el usuario: «Amor y prejuicio» no aparecía): primero lo que ve la app, con el nombre en español —el
    // índice del catálogo (1 consulta a D1) y, para cambiar datos, videoapi.la (sus novelas no tienen id de IMDb;
    // en memoria 30 min)—; después Cinemeta (todo IMDb, en inglés) para lo que aún no está en el catálogo
    const [idx, va, cm] = await Promise.all([
      search(c, q, { type, limit: 8 }).then((r) => r.results || []).catch(() => []),
      body.edit ? videoapiSearch(c, q, [type]).catch(() => []) : [],
      cinemetaPage(c, type, 'top', 0, `search=${encodeURIComponent(q)}`).catch(() => []),
    ]);
    const seen = new Set();
    const results = [...idx, ...va.map(({ trusted, ...i }) => i), ...cm]
      .filter((r) => r?.id && r.type === type && !seen.has(r.id) && seen.add(r.id))
      .map((r) => ({ id: r.id, type: r.type, title: r.title || r.name, year: r.year || null, poster: r.poster || null }));
    // Lo que más se parece a lo escrito, primero (nombre igual → empieza igual → tiene todas las palabras); si no, el orden de arriba
    const nq = normalize(q);
    const words = nq.split(' ').filter(Boolean);
    const rank = (r) => { const n = normalize(r.title || ''); return n === nq ? 0 : n.startsWith(nq) ? 1 : words.every((w) => n.split(' ').includes(w)) ? 2 : 3; };
    results.sort((a, b) => rank(a) - rank(b));
    return { results: results.slice(0, 12) };
  },

  // Todos los capítulos de una serie, para pegarle un enlace a cada uno. Sale de la misma ficha que usa la app
  // (en caché 6 h): casi siempre 0 subpeticiones
  async episodes(c, body) {
    const id = String(body.id || '');
    if (!/^tt\d{5,}$/.test(id)) throw new Error('Elige la serie');
    const d = await getDetails(c, 'series', id);
    if (!d?.seasons?.length) throw new Error('No encontré los capítulos de esta serie');
    return { seasons: d.seasons.map((s) => ({ number: s.number, episodes: (s.episodes || []).map((e) => ({ episode: e.episode, title: e.title || '' })) })) };
  },

  // Asigna un archivo a una película o episodio. Se acepta solo si responde con video (1 subpetición de 1 byte)
  async assign(c, body) {
    const b = await bucketById(c, body.bucket);
    const path = String(body.path || '');
    titleOf(body);
    if (!path) throw new Error('Falta el archivo');
    const check = await lightCheck(c, { url: await presignGet(b, path) });
    if (!check.ok) {
      const hint = /^HTTP 403/.test(check.reason || '') ? ' (las claves no pueden leer archivos: dales permiso de lectura)' : '';
      throw new Error(`El archivo no responde como video: ${check.reason}${hint}`);
    }
    return { ok: true, titleKey: await save(c, body, b.id, path), sizeBytes: check.size || null };
  },

  // Un enlace de video pegado a mano (sin bucket). Se acepta solo si responde con video o HLS (1 subpetición)
  async assignUrl(c, body) {
    const url = String(body.url || '').trim();
    let u;
    try {
      u = new URL(url);
    } catch {
      throw new Error('Pega un enlace completo (https://…)');
    }
    if (!/^https?:$/.test(u.protocol) || url.length > 2000) throw new Error('El enlace debe empezar con https:// o http://');
    if (isIptv(url)) throw new Error('Los enlaces de IPTV no se aceptan (son inestables)');
    titleOf(body);
    const check = await lightCheck(c, { url }, { playlists: true });
    if (!check.ok) throw new Error(`El enlace no responde como video: ${check.reason}`);
    const key = await save(c, body, LINKS, url);
    memo.at = 0;
    return {
      ok: true,
      titleKey: key,
      sizeBytes: check.size || null,
      warning: u.protocol === 'http:' ? 'Es http: la app lo reproduce directo, pero la web tiene que pasarlo por la API (gasta mucho). Si existe la versión https, mejor usa esa.' : null,
    };
  },

  // Un video de un canal de Telegram (01-12). Lo comprueba el navegador en /mifuente (ve el mensaje con el video en el
  // canal con su propia sesión); aquí solo se guarda: 1–2 escrituras, 0 subpeticiones
  async assignTelegram(c, body) {
    const channel = String(body.channel || '').replace(/^-100/, '');
    // Un mensaje, o varios en orden (`msgs`) si el video va partido (más de 2 GB)
    const list = Array.isArray(body.msgs) && body.msgs.length ? body.msgs.map(String) : [String(body.msg || '')];
    if (!/^\d{1,15}$/.test(channel) || list.length > 16 || !list.every((m) => /^\d{1,12}$/.test(m))) throw new Error('Falta el canal o el mensaje de Telegram');
    titleOf(body);
    const file = String(body.file || '').replace(/[\r\n]/g, ' ').slice(0, 200);
    const key = await save(c, body, TELEGRAM, `tg:${channel}:${list.join('+')}${file ? `/${file}` : ''}`);
    memo.at = 0;
    return { ok: true, titleKey: key };
  },

  // ---------- Almacenamiento ----------
  // Cuánto ocupa el bucket: lo lista entero (1 subpetición por cada 1000 archivos, tope 40) y suma. Solo al abrirlo
  async usage(c, body) {
    const b = await bucketById(c, body.bucket);
    // Los demás buckets de la misma cuenta también cuentan (comparten lo gratis)
    const same = (await buckets(c)).filter((x) => x.secret && accountOf(x) === accountOf(b));
    const rows = await sizes(same);
    const mine = rows.find((r) => r.b.id === b.id);
    if (mine.error) throw new Error(mine.error);
    const a = accountsOf(rows).get(accountOf(b));
    return {
      bytes: mine.bytes, files: mine.files, videos: mine.videos, videoBytes: mine.videoBytes,
      partial: rows.some((r) => r.partial), free: a.free, kind: b.kind,
      account: { bytes: a.bytes, buckets: a.buckets },
    };
  },

  // Borra un archivo del bucket (1 subpetición). Si estaba asignado, se quita y sus títulos se vuelven a verificar
  async deleteFile(c, body) {
    const b = await bucketById(c, body.bucket);
    const path = String(body.path || '');
    if (!path) throw new Error('Falta el archivo');
    await deleteObject(b, path);
    const { results } = await c.db.prepare('SELECT title_key FROM my_videos WHERE bucket = ? AND path = ?').bind(b.id, path).all();
    if (results.length) {
      await c.db.batch([c.db.prepare('DELETE FROM my_videos WHERE bucket = ? AND path = ?').bind(b.id, path), snapDrop(c.db, 'mine')]);
      memo.at = 0;
      await recheck(c, results.map((r) => r.title_key));
    }
    return { ok: true, unassigned: results.length };
  },

  // ---------- Subir videos (del navegador directo al bucket) ----------
  // Abre la subida por partes. Vuelve a poner CORS (con PUT: los buckets agregados antes solo tenían GET/HEAD).
  // 2 subpeticiones; 0 lecturas y escrituras de D1 aparte de leer el bucket
  async uploadStart(c, body) {
    let b = await bucketById(c, body.bucket);
    const name = String(body.name || '').split(/[\\/]/).pop().replace(/[\u0000-\u001f]/g, '').trim();
    if (!VIDEO_EXT.test(name)) throw new Error('Solo videos: .mkv, .mp4, .m4v, .webm, .mov, .avi, .ts o .m2ts');
    const folder = String(body.folder || '').replace(/\\/g, '/').split('/').map((x) => x.trim()).filter((x) => x && x !== '.' && x !== '..').join('/');
    const key = (folder ? `${folder}/` : '') + name;
    if (key.length > 900) throw new Error('El nombre es demasiado largo');
    const size = Number(body.size) || 0;
    if (size <= 0) throw new Error('El archivo está vacío');
    // Partes de 32 MB o más (máximo 10.000 partes por archivo en S3)
    const partSize = Math.max(32 * 1024 * 1024, Math.ceil(size / 9000 / 1048576) * 1048576);
    const parts = Math.ceil(size / partSize);
    // Si no cabe en la cuenta del bucket elegido, va solo a otro bucket que sí tenga espacio (pedido del usuario:
    // sin preguntar). Se elige la cuenta con más espacio libre; buckets sin límite conocido (otro S3) al final.
    // 27-12: la suma de los archivos puede ser menos de lo que cuenta el proveedor (DemoSimps: 9,70 GB sumados y ya en su
    // tope): se prefiere uno que quede holgado y, antes de entregarlo, se comprueba que reciba (probePart)
    const all = (await buckets(c)).filter((x) => x.secret);
    const acc = accountsOf(await sizes(all), body.pending || {});
    const left = (x) => acc.get(accountOf(x)).left;
    // Buckets que ya rechazaron esta subida (los manda la app): ni ellos ni los de su misma cuenta
    const avoid = new Set((Array.isArray(body.avoid) ? body.avoid : []).map(Number));
    const fullAcc = new Set(all.filter((x) => avoid.has(x.id)).map(accountOf));
    const rank = (x) => (left(x) - ROOMY >= size ? 0 : 1) * 4 + (x.id === b.id ? 0 : left(x) === Infinity ? 2 : 1);
    const order = all
      .filter((x) => left(x) - MARGIN >= size)
      .sort((x, y) => rank(x) - rank(y) || (left(x) === left(y) ? 0 : left(y) - left(x)));
    const asked = b;
    let uploadId = null, cors = true, why = null;
    for (const x of order) {
      if (fullAcc.has(accountOf(x))) continue;
      try {
        cors = await setCors(x, corsOrigins(c));
      } catch (err) {
        cors = err.message;
      }
      let id = null, bad;
      try {
        id = await createMultipart(x, key, String(body.type || '') || null);
        bad = await probePart(x, key, id);
      } catch (err) {
        bad = { message: err.message };
      }
      if (!bad) { b = x; uploadId = id; break; }
      if (id) await abortMultipart(x, key, id).catch(() => false);
      if (bad.full) fullAcc.add(accountOf(x));
      else why = `${x.name}: ${bad.message}`;
    }
    if (!uploadId) {
      const most = Math.max(0, ...all.filter((x) => !fullAcc.has(accountOf(x))).map((x) => (left(x) === Infinity ? 0 : left(x) - MARGIN)));
      const full = all.filter((x) => fullAcc.has(accountOf(x))).map((x) => x.name);
      throw new Error(why ? `Ningún bucket recibió el video (${why})`
        : `No queda espacio en tus buckets: el video pesa ${(size / 1e9).toFixed(2)} GB y lo más libre que queda es ${(most / 1e9).toFixed(2)} GB${full.length ? ` (${full.join(', ')}: lleno)` : ''}. Agrega otro bucket o borra algo.`);
    }
    const moved = b.id === asked.id ? null : asked.name;
    return { key, uploadId, partSize, parts, cors, bucket: b.id, bucketName: b.name, moved };
  },

  // Enlaces firmados de las partes (hasta 50 por vez). 0 subpeticiones
  async uploadUrls(c, body) {
    const b = await bucketById(c, body.bucket);
    const from = Math.max(1, Number(body.from) || 1);
    const to = Math.min(10000, Number(body.to) || from, from + 49);
    if (!body.key || !body.uploadId) throw new Error('Falta la subida');
    return { from, urls: await presignParts(b, String(body.key), String(body.uploadId), from, to) };
  },

  // Junta las partes (1 subpetición). El archivo queda en el bucket, listo para asignarle un título
  async uploadDone(c, body) {
    const b = await bucketById(c, body.bucket);
    const parts = (Array.isArray(body.parts) ? body.parts : []).map(([n, e]) => [Number(n), String(e)]).filter(([n, e]) => n > 0 && e);
    if (!parts.length) throw new Error('No llegó ninguna parte');
    parts.sort((x, y) => x[0] - y[0]);
    await completeMultipart(b, String(body.key), String(body.uploadId), parts);
    return { ok: true, path: String(body.key) };
  },

  // Se canceló: el bucket borra las partes ya subidas (si no, ocupan espacio sin verse). 1 subpetición
  async uploadAbort(c, body) {
    const b = await bucketById(c, body.bucket);
    await abortMultipart(b, String(body.key), String(body.uploadId)).catch(() => false);
    return { ok: true };
  },

  async unassign(c, body) {
    const key = String(body.titleKey || '');
    await c.db.batch([c.db.prepare('DELETE FROM my_videos WHERE title_key = ? AND bucket = ? AND path = ?').bind(key, Number(body.bucket), String(body.path || '')), snapDrop(c.db, 'mine')]);
    await recheck(c, [key]);
    memo.at = 0;
    return { ok: true };
  },
};

// POST /v1/mifuente { action, ... }
export async function mifuenteAdmin(c, body) {
  // Cambiar los datos de un título (edits.js, 19-11) también se hace desde /mifuente
  const fn = actions[body?.action] || editActions[body?.action];
  if (!fn) return { status: 400, body: { error: { code: 'bad_action', message: 'Acción desconocida' } } };
  try {
    return { status: 200, body: await fn(c, body) };
  } catch (err) {
    return { status: 400, body: { error: { code: 'failed', message: err.name === 'TimeoutError' ? 'El bucket tardó demasiado en responder' : err.message } } };
  }
}
