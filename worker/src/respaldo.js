// Copia de respaldo de lo esencial de D1 (31-12, pedido del usuario: «quiero que funcione prácticamente todo igual con la
// base caída»). Cuando D1 se queda sin lecturas del día (dbguard.js), las consultas de la lista de abajo se responden con
// esta copia en vez de fallar: canales en vivo, Mi fuente (enlaces pegados y Telegram), los cambios de /mifuente,
// los videos guardados de cada título (emb:, REGLA 6), «30 filas más» y algunos datos chicos. Lo que no está en la copia
// sigue como antes (se arma en el momento o responde error); nada se escribe.
//   - GET /v1/respaldo: la API arma la copia (comprimida y CIFRADA con su propio secreto: el archivo público no sirve sin
//     él) como mucho 1 vez cada 2 h. La publicación de la web la guarda en Pages (`respaldo/datos.bin`); si ese momento la
//     base está caída, se vuelve a publicar la última buena (scripts/deploy-web.mjs).
//   - Sin base, la API la baja de Pages (1 subpetición cada 12 h por instancia) y la usa en memoria.
// Consumo: armarla, ~1 lectura por fila copiada (canales ~100, Mi fuente ~400, emb: según los títulos vistos, filas de
// «más» ~160) como mucho cada 2 h y 1 escritura; con la base andando, 0 en lo demás.
import { dbDown } from './dbguard.js';

const EVERY = 2 * 3600 * 1000;
const FAR = 9e15;
// Sin cuentas ni claves (ni cifradas): el archivo queda en una dirección pública. Sin base no hay Nuve+ ni los buckets de
// Mi fuente (sus videos pegados como enlace y los de Telegram sí)
const KV_KEYS = ['snap:edits', 'snap:mine', 'epmap:recent'];
const KV_PREFIXES = ['emb:', 'mas1:'];
const STATE_KEYS = ['editsv'];
const LIVE_COLS = 'id, name, category, url, logo, logo_ver, tvg_id, image_ver, wlogo_ver, wsvg_ver, wsvg_src, description, resolved_url, resolved_at, drm, logo_flat, wlogo_scale, headers, volume, backups, hidden, load_bg';

const seed = (env) => env.INTERNAL_KEY || env.API_KEY || 'local';
async function aes(env) {
  const raw = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(`respaldo:${seed(env)}`));
  return crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt']);
}
const pipe = async (bytes, stream) => new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(stream)).arrayBuffer());

// ---------- Armar (con la base andando) ----------

// 01-01: «pronto» (304) solo si quien pide YA tiene una copia (`have`): si no, la publicación de la web se quedaba sin
// nada que publicar cuando otro había pedido la copia hace menos de 2 h. Sin copia, como mucho una cada 15 min.
export async function respaldoMake(c, have = true) {
  if (dbDown()) return null;
  const at = Number(await c.db.prepare("SELECT value FROM state WHERE key = 'respaldo:at'").first('value').catch(() => 0)) || 0;
  if (Date.now() - at < (have ? EVERY : 15 * 60 * 1000)) return 'pronto';
  const like = KV_PREFIXES.map(() => '(key >= ? AND key < ?)').join(' OR ');
  const range = KV_PREFIXES.flatMap((p) => [p, p.slice(0, -1) + String.fromCharCode(p.charCodeAt(p.length - 1) + 1)]);
  const [kv, st, videos, live] = await c.db.batch([
    c.db.prepare(`SELECT key, value FROM kv WHERE key IN (${KV_KEYS.map(() => '?').join(',')}) OR ${like} LIMIT 40000`).bind(...KV_KEYS, ...range),
    c.db.prepare(`SELECT key, value FROM state WHERE key IN (${STATE_KEYS.map(() => '?').join(',')})`).bind(...STATE_KEYS),
    c.db.prepare('SELECT title_key, bucket, path, name FROM my_videos'),
    c.db.prepare(`SELECT ${LIVE_COLS} FROM live_channels ORDER BY pos, id`),
  ]);
  const data = {
    at: Date.now(),
    kv: (kv.results || []).map((r) => [r.key, r.value]),
    state: (st.results || []).map((r) => [r.key, r.value]),
    my_videos: videos.results || [],
    live_channels: live.results || [],
  };
  const zipped = await pipe(new TextEncoder().encode(JSON.stringify(data)), new CompressionStream('gzip'));
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, await aes(c.env), zipped));
  const out = new Uint8Array(12 + ct.length);
  out.set(iv); out.set(ct, 12);
  await c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('respaldo:at', ?)").bind(String(data.at)).run().catch(() => {});
  return out;
}

// ---------- Usar (sin base) ----------

let copy = null; // { at, v, p }
export async function respaldoLoad(env, cfg) {
  if (copy?.v && Date.now() - copy.at < 12 * 3600 * 1000) return copy.v;
  if (copy?.p) return copy.p;
  if (copy && !copy.v && Date.now() - copy.at < 60000) return null; // recién falló
  const base = String(cfg?.recUrl || 'https://tvchile.pages.dev/rec').replace(/\/rec$/, '');
  const p = fetch(`${base}/respaldo/datos.bin`, { signal: AbortSignal.timeout(8000) })
    .then(async (r) => {
      if (!r.ok || (r.headers.get('content-type') || '').includes('html')) throw new Error(`HTTP ${r.status}`);
      const all = new Uint8Array(await r.arrayBuffer());
      const zipped = new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-GCM', iv: all.slice(0, 12) }, await aes(env), all.slice(12)));
      const d = JSON.parse(new TextDecoder().decode(await pipe(zipped, new DecompressionStream('gzip'))));
      const v = { at: d.at, kv: new Map(d.kv), state: new Map(d.state), my_videos: d.my_videos, live_channels: d.live_channels };
      copy = { at: Date.now(), v };
      return v;
    })
    .catch((e) => { console.error('[respaldo]', e.message); copy = { at: Date.now(), v: copy?.v || null }; return copy.v; });
  copy = { at: Date.now(), v: copy?.v || null, p };
  return p;
}

const kvRow = (b, key) => (b.kv.has(key) ? { key, value: b.kv.get(key), fresh: FAR, expires: FAR } : null);
// Las consultas que sabe responder (texto exacto o forma), con sus parámetros → filas. null = no la conoce
const HANDLERS = [
  [/^SELECT (key, )?value(, fresh)?(, expires)? FROM kv WHERE key = \?$/, (b, [k]) => [kvRow(b, k)].filter(Boolean)],
  [/^SELECT key, value(, fresh, expires)? FROM kv WHERE key IN \([?, ]+\)$/, (b, keys) => keys.map((k) => kvRow(b, k)).filter(Boolean)],
  [/^SELECT value FROM state WHERE key = '(\w+)'$/, (b, a, m) => (b.state.has(m[1]) ? [{ value: b.state.get(m[1]) }] : [])],
  [/^SELECT value FROM state WHERE key = \?$/, (b, [k]) => (b.state.has(k) ? [{ value: b.state.get(k) }] : [])],
  // Mi fuente: sin buckets (no se copian sus claves); los videos pegados como enlace (bucket 0) y los de Telegram siguen
  [/^SELECT id, name, host, region, kind, bucket, key_id, secret FROM my_buckets ORDER BY id$/, () => []],
  [/^SELECT bucket, path FROM my_videos WHERE title_key = \?$/, (b, [k]) => b.my_videos.filter((r) => r.title_key === k)],
  [/^SELECT bucket, path FROM my_videos WHERE title_key >= \? AND title_key < \? LIMIT 3$/, (b, [lo, hi]) => b.my_videos.filter((r) => r.title_key >= lo && r.title_key < hi).slice(0, 3)],
  [/^SELECT title_key, bucket, path, name FROM my_videos$/, (b) => b.my_videos],
  [/^SELECT id, name, category, url, .* FROM live_channels ORDER BY pos, id$/, (b) => b.live_channels],
  // snap.js sin la copia en kv (se acababa de soltar): se arma con lo copiado
  [/^SELECT json_group_array\(json_array\(title_key, bucket\)\) AS value FROM \(SELECT title_key, bucket FROM my_videos ORDER BY title_key\)$/,
    (b) => [{ value: JSON.stringify(b.my_videos.map((r) => [r.title_key, r.bucket]).sort((x, y) => (x[0] < y[0] ? -1 : x[0] > y[0] ? 1 : 0))) }]],
];
const flat = (sql) => sql.replace(/\s+/g, ' ').trim();

/** Respuesta de la copia a una consulta, o null si no la conoce (o no hay copia). */
export async function respaldoAnswer(env, cfg, sql, args) {
  const s = flat(sql);
  const h = HANDLERS.find(([re]) => re.test(s));
  if (!h) return null;
  const b = await respaldoLoad(env, cfg);
  if (!b) return null;
  return h[1](b, args, s.match(h[0])) || [];
}

/** ¿Hay copia a mano? (para decidir si una ruta puede seguir sin base) */
export const respaldoReady = async (env, cfg) => Boolean(await respaldoLoad(env, cfg));
