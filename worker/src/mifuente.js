// Mi fuente (pedido del usuario, 30-10): videos propios guardados en buckets R2, B2 o cualquier otro compatible
// con S3. Se administran desde la página /mifuente de la web: se agrega el bucket (endpoint, nombre y claves), se
// listan sus archivos y a cada video se le dice qué película o episodio es (id de IMDb).
//
// - Sin secretos nuevos (pedido del usuario): la clave de la página se crea en la misma página la primera vez que
//   se entra y se guarda en D1 solo como resumen (PBKDF2, tabla state "mifuente_pass"): no se puede leer. Si se
//   olvida, se borra esa fila en D1 y se crea otra. Las claves de los buckets se guardan cifradas (AES-GCM) con un
//   secreto que el Worker ya tiene (INTERNAL_KEY o, si falta, API_KEY).
// - El bucket puede seguir privado: el play entrega un enlace firmado (s3.js) que vale al menos 1 día. Lleva
//   firma, así que nunca se guarda en saved_links (regla 12b): no hace falta, el video ya está guardado aquí.
// - También se puede pegar un enlace de video directo a un título (sin bucket: my_videos con bucket 0).
// - REGLA 2: un video se acepta solo si responde con video (1 byte, lightCheck); la verificación del cron lo
//   vuelve a probar cada 7 días como a las demás fuentes. Sin límite de reproducciones: sirve de respaldo.
// Consumo: play y verificación, 1 lectura por índice (0 si no hay buckets: la lista vive en memoria 5 min) y
// 1 subpetición de 1 byte. Escrituras solo al administrar (asignar o quitar un video: 1-4 filas).
import { addTitles, cinemetaPage } from './catalog.js';
import { describe } from './streams.js';
import { isIptv, lightCheck } from './health.js';
import { setPlayable } from './verify.js';
import { listObjects, parseEndpoint, presignGet, setCors } from './s3.js';

export const MIFUENTE_ID = 'mifuente';
const VIDEO_EXT = /\.(mkv|mp4|m4v|webm|mov|avi|ts|m2ts)$/i;
const MEMO_MS = 5 * 60 * 1000;
let memo = { at: 0, list: [], links: false };
// Enlaces directos (pegados a mano, sin bucket): van en my_videos con bucket 0 y la dirección en path
const LINKS = 0;

// Material del cifrado de las claves de los buckets: secretos que ya existen (si cambian, hay que volver a
// agregar los buckets)
const cipherSeed = (c) => c.env.INTERNAL_KEY || c.cfg.apiKey || 'local';
const PASS_KEY = 'mifuente_pass';

// ---------- Clave de la página ----------

const b64 = (bytes) => btoa(String.fromCharCode(...new Uint8Array(bytes)));
async function passHash(pass, salt) {
  const key = await crypto.subtle.importKey('raw', new TextEncoder().encode(pass), 'PBKDF2', false, ['deriveBits']);
  // Pocas vueltas: el Worker tiene 10 ms de CPU por petición. Adivinar por la red igual es lento
  return b64(await crypto.subtle.deriveBits({ name: 'PBKDF2', hash: 'SHA-256', salt, iterations: 2000 }, key, 256));
}

async function storedPass(c) {
  const row = await c.db.prepare('SELECT value FROM state WHERE key = ?').bind(PASS_KEY).first();
  return row ? JSON.parse(row.value) : null;
}

// Comparación sin atajos (no deja medir cuántos caracteres coinciden)
const same = (a, b) => a.length === b.length && [...a].reduce((d, ch, i) => d | (ch.charCodeAt(0) ^ b.charCodeAt(i)), 0) === 0;
// Que no se confundan con los de Nuve+ (TRUSTED en verify.js): esos nunca se tocan al quitar un video
const TRUSTED_FROM = 8e15;

// ---------- Claves cifradas ----------

async function aesKey(c) {
  const raw = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(`mifuente:${cipherSeed(c)}`));
  return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);
}

async function encrypt(c, text) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, await aesKey(c), new TextEncoder().encode(text)));
  return btoa(String.fromCharCode(...iv, ...ct));
}

async function decrypt(c, b64) {
  const all = Uint8Array.from(atob(b64), (ch) => ch.charCodeAt(0));
  const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: all.slice(0, 12) }, await aesKey(c), all.slice(12));
  return new TextDecoder().decode(pt);
}

// ---------- Buckets (en memoria de la instancia) ----------

async function buckets(c, fresh = false) {
  // Vacío: se vuelve a mirar al minuto (otra instancia pudo agregar el primero). Con algo: cada 5 min
  const ttl = memo.list.length || memo.links ? MEMO_MS : 60000;
  if (!fresh && Date.now() - memo.at < ttl) return memo.list;
  const [{ results }, links] = await c.db.batch([
    c.db.prepare('SELECT id, name, host, region, kind, bucket, key_id, secret FROM my_buckets ORDER BY id'),
    c.db.prepare('SELECT 1 FROM my_videos WHERE bucket = ? LIMIT 1').bind(LINKS),
  ]);
  const list = await Promise.all(
    results.map(async (r) => {
      // Si el secreto del Worker cambió, la clave del bucket ya no se puede leer: el bucket queda sin usar (hay que
      // volver a agregarlo)
      const secret = await decrypt(c, r.secret).catch(() => null);
      return { id: r.id, name: r.name, host: r.host, region: r.region, kind: r.kind, bucket: r.bucket, keyId: r.key_id, secret };
    }),
  );
  memo = { at: Date.now(), list, links: links.results.length > 0 };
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

// Candidatos para el play (streams.js). Preferencia: antes que las fuentes configuradas, a igual calidad.
export async function mifuenteCandidates(c, type, id) {
  const list = await active(c);
  if (!list) return [];
  const rows = await videosOf(c, `${type}:${id}`);
  const out = [];
  for (const r of rows) {
    const v = await urlOf(list, r).catch(() => null);
    if (!v || isIptv(v.url)) continue;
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
  const list = await active(c);
  if (!list) return 0;
  const rows = await videosOf(c, `${type}:${id}`, type === 'series');
  let unknown = false;
  for (const r of rows) {
    const v = await urlOf(list, r).catch(() => null);
    if (!v || isIptv(v.url)) continue;
    // playlists: un enlace pegado a mano puede ser HLS (m3u8)
    const check = await lightCheck(c, { url: v.url }, { playlists: true });
    if (check.ok) return 1;
    if (check.error) unknown = true;
  }
  return unknown ? null : 0;
}

export async function mifuenteStatus(c) {
  const list = await buckets(c);
  if (!list.length && !memo.links) return null;
  const { results } = await c.db.prepare('SELECT bucket, COUNT(*) AS n FROM my_videos GROUP BY bucket').all();
  const count = new Map(results.map((r) => [r.bucket, r.n]));
  const links = count.get(LINKS) || 0;
  return {
    id: MIFUENTE_ID,
    name: 'Mi fuente',
    available: usable(list).length > 0 || links > 0,
    accounts: [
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
  if (!/^tt\d{5,}$/.test(id)) throw new Error('Elige el título (id de IMDb, ej. tt0111161)');
  if (type === 'series' && !(Number(body.season) >= 0 && Number(body.episode) >= 1)) throw new Error('Falta la temporada o el episodio');
  return { type, id };
}

// Guarda el video del título y lo deja visible (ya respondió con video: REGLA 2)
async function save(c, body, bucket, path) {
  const { type, id } = titleOf(body);
  const key = titleKeyOf({ type, id, season: body.season, episode: body.episode });
  const title = String(body.title || '').slice(0, 200) || id;
  await c.db
    .prepare('INSERT OR REPLACE INTO my_videos (title_key, bucket, path, name) VALUES (?, ?, ?, ?)')
    .bind(key, bucket, path, title)
    .run();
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
    return c.db.prepare('UPDATE titles SET checked = 0 WHERE type = ? AND id = ? AND checked < ?').bind(type, id, TRUSTED_FROM);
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

const corsOrigins = (c) => (c.cfg.allowedOrigins.length ? c.cfg.allowedOrigins : ['*']);

const actions = {
  // Cambiar la clave de la página (ya se comprobó la actual)
  async changePass(c, body) {
    const next = String(body.newPass || '');
    if (next.length < 8) throw new Error('La clave nueva debe tener al menos 8 caracteres');
    const salt = crypto.getRandomValues(new Uint8Array(16));
    await c.db.prepare('UPDATE state SET value = ? WHERE key = ?').bind(JSON.stringify({ salt: b64(salt), hash: await passHash(next, salt) }), PASS_KEY).run();
    return { ok: true };
  },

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

  // Buscar el título en Cinemeta (todo IMDb), 1 subpetición
  async find(c, body) {
    const q = String(body.q || '').trim();
    if (q.length < 2) return { results: [] };
    if (/^tt\d{5,}$/.test(q)) return { results: [{ id: q, type: body.type === 'series' ? 'series' : 'movie', title: q, year: null, poster: null }] };
    const type = body.type === 'series' ? 'series' : 'movie';
    const results = await cinemetaPage(c, type, 'top', 0, `search=${encodeURIComponent(q)}`);
    return { results: results.slice(0, 8) };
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

  async unassign(c, body) {
    const key = String(body.titleKey || '');
    await c.db.prepare('DELETE FROM my_videos WHERE title_key = ? AND bucket = ? AND path = ?').bind(key, Number(body.bucket), String(body.path || '')).run();
    await recheck(c, [key]);
    memo.at = 0;
    return { ok: true };
  },
};

// POST /v1/mifuente { pass, action, ... }. La primera vez (sin clave guardada) solo se puede crear la clave.
export async function mifuenteAdmin(c, body) {
  const pass = typeof body?.pass === 'string' ? body.pass : '';
  const stored = await storedPass(c);
  if (!stored) {
    if (body?.action !== 'setup') return { status: 401, body: { error: { code: 'setup', message: 'Todavía no hay clave: crea una' } } };
    if (pass.length < 8) return { status: 400, body: { error: { code: 'short', message: 'La clave debe tener al menos 8 caracteres' } } };
    const salt = crypto.getRandomValues(new Uint8Array(16));
    // INSERT OR IGNORE: si dos la crean a la vez, gana la primera
    await c.db.prepare('INSERT OR IGNORE INTO state (key, value) VALUES (?, ?)').bind(PASS_KEY, JSON.stringify({ salt: b64(salt), hash: await passHash(pass, salt) })).run();
    return { status: 200, body: { ok: true } };
  }
  const salt = Uint8Array.from(atob(stored.salt), (ch) => ch.charCodeAt(0));
  if (!pass || !same(await passHash(pass, salt), stored.hash)) return { status: 401, body: { error: { code: 'bad_pass', message: 'Clave incorrecta' } } };
  const fn = actions[body.action];
  if (!fn) return { status: 400, body: { error: { code: 'bad_action', message: 'Acción desconocida' } } };
  try {
    return { status: 200, body: await fn(c, body) };
  } catch (err) {
    return { status: 400, body: { error: { code: 'failed', message: err.name === 'TimeoutError' ? 'El bucket tardó demasiado en responder' : err.message } } };
  }
}
