// Nuve+ "en el dispositivo" (pedido del usuario, 02-11). Le deshabilitaron las cuentas y pidió, explícitamente, que a
// Nuve+ no se le pida nada fuera de tocar Reproducir. Antes el Worker usaba sus cuentas todo el día desde servidores
// de Cloudflare (catálogo cada 5 min, búsquedas, listas al abrir fichas) y una misma cuenta aparecía en muchas IPs.
//
// Ahora el Worker NO usa sus cuentas para nada (config.js las saca de la lista de fuentes): ni catálogo, ni búsqueda,
// ni fichas, ni verificación, ni play. Al reproducir, la app de Android de la casa (1.8.1+, avisa con nv=1) recibe el
// enlace de la cuenta y le pide la lista a Nuve+ ella misma, desde la IP de la casa, como cualquier persona: una
// petición por play, una sola cuenta (sin turnos). Sigue la redirección una vez (eso es la reproducción) y le pasa
// a ExoPlayer la dirección final del video, para que los saltos no vuelvan a pasar por Nuve+ (Nuve.kt).
//
// Consumo (REGLA 1): 0 subpeticiones a Nuve+; 1 lectura de D1 cada 5 min por instancia (la cuenta guardada) y 1
// escritura al guardarla. REGLA 2: sin catálogo de
// Nuve+, sus títulos ya no se dan por buenos (migración 0008): solo se muestran los que otra fuente confirma, y al
// reproducirlos se prueba primero Nuve+. Nunca se guarda su enlace (lleva la cuenta).

import { decrypt, encrypt } from './mifuente.js';

export const NUVE_ID = 'app.nuvehub.plus';

// ---------- La cuenta (sin entrar a Cloudflare) ----------
// Pedido del usuario (02-11): no quiere entrar a Cloudflare a pegar secretos. La cuenta se guarda en D1 (tabla kv),
// cifrada con el secreto que ya existe (INTERNAL_KEY o API_KEY, como los buckets de Mi fuente), con POST /v1/nuve.
// Nunca se devuelve en /v1/status ni en otra lista: solo va en el play, a la app. Si no hay ninguna guardada, se usa
// la de los secretos (config.js: nuveUrl). Guardarla NO le pide nada a Nuve+ (solo se revisa que tenga forma de enlace).
// Respaldo (pedido del usuario, 04-11): una segunda cuenta en 'nuve:backup'. Va justo detrás de la principal en el
// play: la app la usa solo si la principal avisa límite, rechaza la cuenta o no lo tiene (attempt siguiente).
const KV_KEYS = ['nuve:account', 'nuve:backup'];
// Descanso (REGLA 4 de AGENTS.md): la app avisa (action "report") cuando una cuenta da límite o la rechaza, y la API
// deja de mandarla hasta que pase. Se lee en la misma consulta que las cuentas (0 lecturas más) y se escribe solo
// cuando llega un aviso
const PAUSE_KEY = 'nuve:pause';
const LIMIT_PAUSE_MS = 2 * 3600_000;
const MAX_PAUSE_MS = 24 * 3600_000;
const FOREVER = 9e15; // la limpieza del cron borra lo vencido: esto no vence
const MEMO_MS = 5 * 60 * 1000; // 1 lectura de D1 cada 5 min por instancia (solo en plays de la app)
let memo = { at: 0, urls: [], saved: [false, false], slots: [], pause: {} };
const reset = () => (memo = { at: 0, urls: [], saved: [false, false], slots: [], pause: {} });

// Las cuentas en orden: [principal, respaldo]. Una sola lectura de D1 (las dos claves juntas)
export async function nuveAccounts(c) {
  if (Date.now() - memo.at < MEMO_MS) return memo.urls;
  const { results = [] } = await c.db
    .prepare('SELECT key, value FROM kv WHERE key IN (?, ?, ?)')
    .bind(...KV_KEYS, PAUSE_KEY)
    .all()
    .catch(() => ({ results: [] }));
  const saved = await Promise.all(KV_KEYS.map(async (k) => {
    const row = results.find((r) => r.key === k);
    return row ? decrypt(c, JSON.parse(row.value)).catch(() => null) : null;
  }));
  const all = [saved[0] || c.cfg.nuveUrl || null, saved[1] || null];
  const pauseRow = results.find((r) => r.key === PAUSE_KEY);
  const pause = pauseRow ? JSON.parse(pauseRow.value) : {};
  const urls = [];
  const slots = [];
  all.forEach((u, i) => u && !urls.includes(u) && (urls.push(u), slots.push(i)));
  memo = { at: Date.now(), urls, slots, saved: saved.map(Boolean), pause };
  return memo.urls;
}

export async function nuveAccount(c) {
  return (await nuveAccounts(c))[0] || null;
}

// ¿La cuenta (0 principal, 1 respaldo) está descansando? Cuánto le falta, en ms
const pausedFor = (slot) => Math.max(0, (memo.pause[slot]?.until || 0) - Date.now());

// La cuenta principal para bajar el catálogo (nuvecat.js, 1.9.196, pedido del usuario): null si no hay o descansa
export async function nuveCatalogAccount(c) {
  const urls = await nuveAccounts(c);
  const i = memo.slots.indexOf(0);
  if (i < 0 || pausedFor(0)) return null;
  return urls[i];
}

const ACCOUNT_URL = /^https:\/\/[^/?#]*nuvehub[^/?#]*\/[^?#\s]+\/manifest\.json$/i;

// POST /v1/nuve { action: "set", url, backup? } | { action: "remove", backup? } | { action: "status" }.
// backup: true = la cuenta de respaldo. Nunca devuelve el enlace
export async function nuveAdmin(c, body) {
  const action = body?.action;
  const key = KV_KEYS[body?.backup ? 1 : 0];
  if (action === 'set') {
    const url = String(body.url || '').trim();
    if (!ACCOUNT_URL.test(url)) return { status: 400, body: { ok: false, error: 'No parece un enlace de Nuve+ (https://…nuvehub…/…/manifest.json)' } };
    // Cuenta nueva en ese lugar: sin descanso pendiente
    await nuveAccounts(c);
    const pause = { ...memo.pause };
    delete pause[body?.backup ? 1 : 0];
    await c.db.batch([
      c.db
        .prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)')
        .bind(key, JSON.stringify(await encrypt(c, url.replace(/\/manifest\.json$/i, ''))), FOREVER, FOREVER),
      c.db.prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)').bind(PAUSE_KEY, JSON.stringify(pause), FOREVER, FOREVER),
    ]);
    reset();
    return { status: 200, body: { ok: true, saved: true, backup: Boolean(body.backup) } };
  }
  if (action === 'remove') {
    await c.db.prepare('DELETE FROM kv WHERE key = ?').bind(key).run();
    reset();
    return { status: 200, body: { ok: true, saved: false, backup: Boolean(body.backup) } };
  }
  // La app avisa: { action: "report", slot: 0|1, state: "limit"|"rejected" }. Límite: 2 h, doblando hasta 24 h si
  // se repite; rechazo de la cuenta: 24 h. Mientras, el play no la manda (no se le pide nada a esa cuenta)
  if (action === 'report') {
    const slot = Number(body.slot) === 1 ? 1 : 0;
    const state = body.state === 'rejected' ? 'rejected' : body.state === 'limit' ? 'limit' : null;
    if (!state) return { status: 400, body: { ok: false, error: 'state: limit | rejected' } };
    await nuveAccounts(c);
    const pause = { ...memo.pause };
    const prev = pause[slot];
    if (prev && prev.until > Date.now()) return { status: 200, body: { ok: true, pausedForSeconds: Math.round((prev.until - Date.now()) / 1000) } }; // ya descansa: no se escribe
    const ms = state === 'rejected' ? MAX_PAUSE_MS : Math.min(MAX_PAUSE_MS, prev?.ms && Date.now() - prev.until < MAX_PAUSE_MS ? prev.ms * 2 : LIMIT_PAUSE_MS);
    pause[slot] = { until: Date.now() + ms, ms, state, at: new Date().toISOString() };
    await c.db
      .prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)')
      .bind(PAUSE_KEY, JSON.stringify(pause), FOREVER, FOREVER)
      .run();
    reset();
    return { status: 200, body: { ok: true, pausedForSeconds: Math.round(ms / 1000) } };
  }
  if (action === 'status') {
    const urls = await nuveAccounts(c);
    return { status: 200, body: { ok: true, saved: memo.saved[0], account: Boolean(urls[0]), backup: memo.saved[1], accounts: urls.length } };
  }
  return { status: 400, body: { ok: false, error: 'acción desconocida' } };
}

// Candidatos del play (streams.js): siempre los primeros (Nuve+ es la mejor fuente), la principal y luego el
// respaldo. La app pide la lista; si Nuve+ no lo tiene o avisa límite, pide la siguiente opción (attempt).
export async function nuveCandidate(c, type, id) {
  if (!c.cfg.nuveDevice) return [];
  const [titleId] = id.split(':');
  if (!/^tt\d+$/.test(titleId)) return []; // Nuve+ es por IMDb
  const all = await nuveAccounts(c);
  // Las que descansan no van (no se le pide nada a una cuenta con límite). next: cuántas de Nuve+ quedan detrás,
  // para que la app las salte si Nuve+ no tiene el título (es el mismo catálogo: no se le pide al respaldo)
  const ready = all.map((base, i) => ({ base, slot: memo.slots[i] })).filter((a) => !pausedFor(a.slot));
  return ready.map(({ base, slot }, i) => ({
    stream: { url: `${base}/`, name: slot ? 'Nuve+ (respaldo, en el dispositivo)' : 'Nuve+ (en el dispositivo)' },
    info: { quality: 0, codec: null, hdr: 'SDR', languages: ['es'] },
    accountId: `${NUVE_ID}#${slot}`,
    src: { id: NUVE_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NUVE_ID, name: 'Nuve+', available: true },
    priority: -1,
    nuve: true,
    nvExtract: { base, type, id, slot, next: ready.length - i - 1 },
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${base}/`, contentType: null },
  }));
}

// ---------- /v1/status ----------
// Sin pedirle nada a Nuve+: solo dice si hay una cuenta puesta
export async function nuveStatus(c) {
  await nuveAccounts(c);
  const on = memo.slots.some((i) => !pausedFor(i));
  return {
    id: NUVE_ID,
    name: 'Nuve+ (solo al reproducir, desde la app de la casa)',
    available: on,
    accounts: ['Nuve+ (principal)', 'Nuve+ (respaldo)'].map((account, i) => {
      const has = memo.slots.includes(i);
      const left = pausedFor(i);
      const p = memo.pause[i];
      return {
        account,
        loaded: has,
        paused: left > 0,
        pausedForSeconds: Math.round(left / 1000),
        available: has && !left,
        lastError: !has ? `sin cuenta (guardarla con POST /v1/nuve${i ? ' y backup: true' : ''})` : p ? `${p.state === 'rejected' ? 'rechazó la cuenta' : 'límite'} (${p.at})` : null,
      };
    }),
  };
}
