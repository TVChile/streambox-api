// Telegram como bodega de videos de Mi fuente (01-12, pedido del usuario tras ver TeleDrive; la prueba de velocidad
// dio 11,5 Mb/s por una conexión y 23,7 Mb/s con 4, sin Premium).
//
// La API guarda UNA sesión de la cuenta de Telegram (la crea el navegador en /telegram, cifrada en D1 como la cuenta
// de Nuve+ y la clave de MovieDays: pedido del usuario, nunca entrar a Cloudflare) y la usa SOLO para aprobar a cada
// equipo nuevo: la app pide a Telegram un inicio de sesión por QR (sin mostrarlo), manda el código aquí y la API lo
// aprueba (auth.acceptLoginToken). Así cada equipo queda con su propia sesión (una misma sesión usada desde varios
// lugares a la vez la anula Telegram) y nadie tiene que entrar equipo por equipo. El usuario eligió que sea
// automático siempre (01-12), sabiendo que la clave de la API es pública: por eso se recomienda una cuenta usada
// solo para los videos. El video nunca pasa por la API: va de Telegram directo al equipo.
//
// Consumo: guardar o revisar la sesión, 1 conexión a Telegram; por equipo nuevo, 1 petición y 1 conexión (una vez en
// la vida del equipo); 0 lecturas de D1 por petición salvo 1 cada 5 min por instancia (memoria) y 1 escritura al
// guardar. Nada en el cron.
import { decrypt, encrypt } from './mifuente.js';
import { TgClient, fromBase64, parseSession } from './mtproto.js';

const KEY_KV = 'telegram:cfg';
const FOREVER = 9e15;
let memo = { at: 0, cfg: null };
// Tope de aprobaciones por instancia (por si alguien con la clave pública insiste): 20 por hora
let approvals = [];

async function config(c, fresh = false) {
  if (!fresh && Date.now() - memo.at < 5 * 60000) return memo.cfg;
  const row = await c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(KEY_KV).first().catch(() => null);
  let cfg = null;
  if (row) cfg = await decrypt(c, JSON.parse(row.value)).then(JSON.parse).catch(() => null);
  memo = { at: Date.now(), cfg };
  return cfg;
}

function client(cfg) {
  const { dc, key } = parseSession(cfg.session);
  return new TgClient({ dc, key, apiId: cfg.apiId, device: 'API de la casa' });
}

// Errores de Telegram en palabras simples
function why(e) {
  const m = String(e?.errorMessage || e?.message || e);
  if (/AUTH_KEY_UNREGISTERED|SESSION_REVOKED|AUTH_KEY_UNKNOWN|USER_DEACTIVATED/.test(m)) return 'La sesión de la API se cerró. Vuelve a conectarla en /telegram.';
  if (/AUTH_TOKEN_EXPIRED/.test(m)) return 'El código del equipo venció. El equipo pedirá otro solo.';
  if (/AUTH_TOKEN_INVALID/.test(m)) return 'El código del equipo no es válido.';
  if (/AUTH_TOKEN_ALREADY_ACCEPTED/.test(m)) return 'Ese equipo ya estaba aprobado.';
  if (/FRESH_|SESSION_TOO_FRESH/.test(m)) return 'Telegram no deja aprobar equipos con una sesión recién creada. Prueba de nuevo en unas horas (hasta 24 h).';
  if (/FLOOD_WAIT_(\d+)/.test(m)) return `Telegram pide esperar ${Math.ceil(Number(m.match(/FLOOD_WAIT_(\d+)/)[1]) / 60)} min.`;
  return m;
}

// POST /v1/telegram
//   { action: "setup", apiId, apiHash, session, password? }  guarda la sesión de la API (la comprueba antes)
//   { action: "status" }                                     ¿hay sesión guardada? ¿sigue viva? (check: true)
//   { action: "remove" }
//   { action: "app" }      lo que un equipo necesita para pedir su inicio de sesión: api_id, api_hash y, si la
//                          cuenta tiene verificación en dos pasos, la contraseña (elegido «automático siempre»)
//   { action: "approve", token }  aprueba el inicio de sesión de un equipo (token del tg://login?token=…)
//   { action: "probe" }    prueba que el Worker llega a Telegram (sin sesión guardada: con una clave al azar
//                          Telegram responde «clave desconocida», que basta para saber que la conexión anda)
export async function telegramAdmin(c, body) {
  const action = body?.action;
  if (action === 'setup') {
    const apiId = Number(body.apiId);
    const apiHash = String(body.apiHash || '').trim();
    const session = String(body.session || '').trim();
    const password = String(body.password || '');
    if (!apiId || !/^[0-9a-f]{32}$/i.test(apiHash)) return bad('Faltan el api_id o el api_hash');
    let tg;
    try { tg = client({ session, apiId }); } catch { return bad('La sesión no es válida'); }
    try { await tg.check(); }
    catch (e) { return bad(`Telegram no aceptó la sesión: ${why(e)}`); }
    finally { tg.close(); }
    const cfg = { apiId, apiHash, session, password, at: Date.now() };
    await c.db
      .prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)')
      .bind(KEY_KV, JSON.stringify(await encrypt(c, JSON.stringify(cfg))), FOREVER, FOREVER)
      .run();
    memo = { at: Date.now(), cfg };
    return ok({ saved: true });
  }
  if (action === 'remove') {
    await c.db.prepare('DELETE FROM kv WHERE key = ?').bind(KEY_KV).run();
    memo = { at: Date.now(), cfg: null };
    return ok({ saved: false });
  }
  if (action === 'status') {
    const cfg = await config(c, true);
    if (!cfg) return ok({ saved: false });
    const out = { saved: true, apiId: cfg.apiId, dc: parseSession(cfg.session).dc, since: cfg.at, password: Boolean(cfg.password) };
    if (body.check) {
      const tg = client(cfg);
      try { await tg.check(); out.alive = true; } catch (e) { out.alive = false; out.error = why(e); } finally { tg.close(); }
    }
    return ok(out);
  }
  if (action === 'app') {
    const cfg = await config(c);
    if (!cfg) return { status: 404, body: { ok: false, error: 'Telegram no está conectado (/telegram)' } };
    return ok({ apiId: cfg.apiId, apiHash: cfg.apiHash, ...(cfg.password ? { password: cfg.password } : {}) });
  }
  if (action === 'approve') {
    const cfg = await config(c);
    if (!cfg) return { status: 404, body: { ok: false, error: 'Telegram no está conectado (/telegram)' } };
    let token;
    try {
      const t = String(body.token || '').replace(/^tg:\/\/login\?token=/, '');
      token = fromBase64(t);
      if (token.length < 16 || token.length > 512) throw new Error();
    } catch { return bad('Código no válido'); }
    approvals = approvals.filter((t) => Date.now() - t < 3600000);
    if (approvals.length >= 20) return { status: 429, body: { ok: false, error: 'Demasiados equipos nuevos en una hora' } };
    approvals.push(Date.now());
    const tg = client(cfg);
    try {
      await tg.acceptLoginToken(token);
      return ok({ approved: true });
    } catch (e) {
      if (/AUTH_TOKEN_ALREADY_ACCEPTED/.test(String(e?.errorMessage))) return ok({ approved: true });
      return { status: 502, body: { ok: false, error: why(e), code: String(e?.errorMessage || '') } };
    } finally { tg.close(); }
  }
  if (action === 'probe') {
    const tg = new TgClient({ dc: 2, key: crypto.getRandomValues(new Uint8Array(256)), apiId: 1, timeoutMs: 8000 });
    try { await tg.check(); return ok({ reach: true }); }
    catch (e) { return ok({ reach: /AUTH_KEY|TRANSPORT_404/.test(String(e?.errorMessage || e?.message)), error: String(e?.errorMessage || e?.message) }); }
    finally { tg.close(); }
  }
  return bad('acción desconocida');
}

const ok = (b) => ({ status: 200, body: { ok: true, ...b } });
const bad = (error) => ({ status: 400, body: { ok: false, error } });
