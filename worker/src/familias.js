// Familias y perfiles como Netflix (14-12, pedido del usuario). Detalle y decisiones en PERFILES.md.
//
// Sin correos ni contraseñas:
//  - Cada equipo inventa al instalarse un id y una llave al azar y los manda en la cabecera X-Dev: «<id>.<llave>».
//    La API guarda solo la huella de la llave (SHA-256). Sin familia, la app funciona como siempre.
//  - Un equipo entra a una familia: 1) muestra un QR / código de 6 números y alguien de la familia lo aprueba desde su
//    celular (o el administrador desde su panel); 2) escribe un código de invitación que le dio el administrador.
//  - Visitas: una TV muestra su QR, el celular de OTRA familia lo aprueba y sus perfiles aparecen en esa TV unas horas.
//  - Perfiles: hasta 5 por familia; el 1.º se llama «Casa» y no puede tener PIN. PIN opcional de 4 números.
//    20-12 (pedido del usuario: «quiero poder cambiar el perfil de casa, cambiarle el nombre»): el de la casa se reconoce
//    por `house`, no por el nombre, así que se puede llamar como se quiera; sigue sin PIN y sin poder borrarse.
//  - Cada perfil guarda en la API su Continuar viendo, Mi lista y su historial (lo usa el algoritmo: recomienda.js).
//
// Consumo (REGLA 1): abrir la app = 1 petición (`hello`) con 2–4 lecturas y como mucho 1 escritura cada 12 h por equipo;
// el estado de un perfil = 1 lectura (304 si no cambió); guardar (al salir del reproductor, al tocar Mi lista) = 1 lectura
// + 1 escritura. Los códigos y el panel, solo cuando se usan. Nada en el cron salvo limpiar códigos vencidos.

import { explain, lastHome } from './recomienda.js';

const DAY = 24 * 3600 * 1000;
const SEEN_EVERY = 12 * 3600 * 1000; // cada cuánto se anota «abierta hoy» (1 escritura)
const MAX_PROFILES = 5;
const PAIR_MS = 10 * 60 * 1000; // QR / código de un equipo nuevo o de una visita
const INVITE_MS = 7 * DAY; // invitación del panel
const VISIT_HOURS = [4, 24, 72];
const TRIES = 5; // códigos o PIN equivocados seguidos…
const TRY_WAIT = 15 * 60 * 1000; // …y se espera esto
const WEB = 'https://tvchile.pages.dev';
const MAX_CW = 40, MAX_LIST = 200, MAX_HIST = 400, MAX_Q = 30, TOMB_MS = 30 * DAY;

const enc = new TextEncoder();
async function sha256(s) {
  const b = new Uint8Array(await crypto.subtle.digest('SHA-256', enc.encode(String(s))));
  let h = '';
  for (const x of b) h += x.toString(16).padStart(2, '0');
  return h;
}
const rand = (n) => { const b = crypto.getRandomValues(new Uint8Array(n)); let h = ''; for (const x of b) h += x.toString(16).padStart(2, '0'); return h; };
const nonce = () => btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(15)))).replace(/\+/g, '-').replace(/\//g, '_');
const six = () => String(100000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000));
const clean = (s, max = 40) => String(s ?? '').replace(/[\u0000-\u001f<>]/g, '').replace(/\s+/g, ' ').trim().slice(0, max);
const err = (status, message) => ({ status, body: { error: { code: 'fam', message } } });
const ok = (body) => ({ status: 200, body });
const secret = (c) => c.env.INTERNAL_KEY || c.cfg.apiKey || 'tvchile';

// ---------- Equipos ----------

const devMemo = new Map(); // id → { row, at } (60 s por instancia)
function forgetDevice(id) { devMemo.delete(id); }

// El equipo que pide (cabecera X-Dev). null si no viene, está mal o la llave no calza
export async function deviceOf(c, req) {
  const raw = req.headers.get('x-dev') || '';
  const m = /^([0-9a-f]{32})\.([0-9a-f]{64})$/.exec(raw);
  if (!m) return null;
  const hit = devMemo.get(m[1]);
  let row = hit && Date.now() - hit.at < 60_000 ? hit.row : null;
  if (!row) {
    row = await c.db.prepare('SELECT * FROM fam_devices WHERE id = ?').bind(m[1]).first();
    if (row) devMemo.set(m[1], { row, at: Date.now() });
    if (devMemo.size > 500) devMemo.delete(devMemo.keys().next().value);
  }
  const hash = await sha256(m[2]);
  if (row && row.key_hash !== hash) return null;
  return row || { id: m[1], key_hash: hash, isNew: true };
}

async function touch(c, dev, body, req) {
  const now = Date.now();
  const name = clean(body?.name, 40) || dev.name || '';
  const kind = /^(tv|phone|lg|samsung)$/.test(body?.kind) ? body.kind : dev.kind || '';
  const app = clean(body?.app, 20) || dev.app || '';
  const city = clean(req.cf?.city || '', 40) || dev.city || '';
  if (dev.isNew) {
    await c.db.prepare('INSERT OR IGNORE INTO fam_devices (id, key_hash, family_id, name, kind, app, city, first_at, seen_at) VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?)')
      .bind(dev.id, dev.key_hash, name, kind, app, city, now, now).run();
    forgetDevice(dev.id);
    return { ...dev, isNew: false, family_id: null, name, kind, app, city, first_at: now, seen_at: now };
  }
  // Solo se escribe si cambió algo o pasaron 12 h (REGLA 1)
  if (name !== dev.name || kind !== dev.kind || app !== dev.app || city !== dev.city || now - dev.seen_at > SEEN_EVERY) {
    await c.db.prepare('UPDATE fam_devices SET name = ?, kind = ?, app = ?, city = ?, seen_at = ? WHERE id = ?').bind(name, kind, app, city, now, dev.id).run();
    forgetDevice(dev.id);
    return { ...dev, name, kind, app, city, seen_at: now };
  }
  return dev;
}

// ---------- Estado en vivo e historial de cada equipo (15-12) ----------

const LOG_MAX = 150;
const PRESENCE_WRITE = 9 * 60 * 1000; // con la app abierta, «sigue conectado» se anota cada ~10 min
const ONLINE_MS = 16 * 60 * 1000; // sin aviso en 16 min (avisa cada 5 y anota cada 10): desconectado
const parseJson = (s, d) => { if (!s) return d; try { return JSON.parse(s) ?? d; } catch { return d; } };
// Lo que ve el equipo: t «v» película/serie o «l» canal, k la clave (movie:tt…, series:tt…, canal:<id>), n el nombre,
// ep «T1:E3 · nombre», p el perfil, at/m cuándo empezó y cuántos minutos (solo en el historial)
function cleanItem(x, current) {
  if (!x || typeof x !== 'object') return null;
  const t = x.t === 'l' ? 'l' : x.t === 'v' ? 'v' : null;
  const k = clean(x.k, 90), n = clean(x.n, 80);
  if (!t || !k || !n) return null;
  const o = { t, k, n };
  const ep = clean(x.ep, 90); if (ep) o.ep = ep;
  const p = clean(x.p, 40); if (p) o.p = p;
  if (!current) {
    o.at = Math.min(Date.now(), Number(x.at) || 0);
    o.m = Math.max(1, Math.min(24 * 60, Math.round(Number(x.m) || 1)));
    if (!o.at) return null;
  }
  return o;
}

// ---------- Familias y perfiles ----------

const profView = (p) => ({ id: p.id, name: p.name, avatar: p.avatar ?? null, pin: !!p.pin_hash, house: !!p.house, pos: p.pos });
async function familyView(c, familyId) {
  if (!familyId) return null;
  const [fam, prof] = await Promise.all([
    c.db.prepare('SELECT id, name, ver FROM fam_families WHERE id = ?').bind(familyId).first(),
    c.db.prepare('SELECT * FROM fam_profiles WHERE family_id = ? ORDER BY pos, created_at').bind(familyId).all(),
  ]);
  if (!fam) return null;
  return { id: fam.id, name: fam.name, ver: fam.ver, profiles: (prof.results || []).map(profView) };
}

// Lo que la app necesita al abrir: su familia con perfiles, las visitas en esta TV y, en un celular, las TV ajenas
// donde su familia está de visita (para poder terminarlas)
async function snapshot(c, dev) {
  const now = Date.now();
  const [family, guestRows, awayRows] = await Promise.all([
    familyView(c, dev.family_id),
    c.db.prepare('SELECT family_id, until FROM fam_visits WHERE device_id = ? AND until > ?').bind(dev.id, now).all(),
    dev.family_id
      ? c.db.prepare('SELECT v.device_id, v.until, d.name FROM fam_visits v JOIN fam_devices d ON d.id = v.device_id WHERE v.family_id = ? AND v.until > ?').bind(dev.family_id, now).all()
      : Promise.resolve({ results: [] }),
  ]);
  const guests = (await Promise.all((guestRows.results || []).map(async (v) => {
    const f = await familyView(c, v.family_id);
    return f && f.id !== dev.family_id ? { family: { id: f.id, name: f.name }, until: v.until, profiles: f.profiles } : null;
  }))).filter(Boolean);
  return {
    device: { id: dev.id, name: dev.name, kind: dev.kind },
    family,
    guests,
    visiting: (awayRows.results || []).map((v) => ({ device: { id: v.device_id, name: v.name }, until: v.until })),
    avatars: await avatarsVer(c),
  };
}

async function bumpFamily(c, familyId) {
  await c.db.prepare('UPDATE fam_families SET ver = ver + 1 WHERE id = ?').bind(familyId).run();
}

async function newFamily(c, name) {
  const id = rand(12), pid = rand(12), now = Date.now();
  await c.db.batch([
    c.db.prepare('INSERT INTO fam_families (id, name, ver, created_at) VALUES (?, ?, 1, ?)').bind(id, name, now),
    c.db.prepare('INSERT INTO fam_profiles (id, family_id, name, avatar, pin_hash, pos, house, created_at) VALUES (?, ?, ?, NULL, NULL, 0, 1, ?)').bind(pid, id, 'Casa', now),
  ]);
  return id;
}

async function setDeviceFamily(c, deviceId, familyId) {
  await c.db.batch([
    c.db.prepare('UPDATE fam_devices SET family_id = ? WHERE id = ?').bind(familyId, deviceId),
    // Una TV que cambia de familia deja de tener las visitas de antes
    c.db.prepare('DELETE FROM fam_visits WHERE device_id = ?').bind(deviceId),
  ]);
  forgetDevice(deviceId);
}

// ¿Puede este equipo usar este perfil? (de su familia o de una visita vigente). Devuelve la fila del perfil
const profMemo = new Map();
export async function profileFor(c, dev, pid, ticket) {
  // 14-12 (el usuario: «incluso un usuario sin familia se le debe adaptar el feed»): «dev» = el perfil propio del
  // equipo (sin familia o sin perfil elegido). Lo suyo se guarda como «dev:<equipo>» y lo ve solo ese equipo
  if (pid === 'dev') return dev && !dev.isNew ? { id: `dev:${dev.id}`, family_id: null, house: 0, isDevice: true } : null;
  if (!dev || dev.isNew || !/^[0-9a-f]{24}$/.test(pid || '')) return null;
  const hit = profMemo.get(pid);
  let p = hit && Date.now() - hit.at < 30_000 ? hit.p : null;
  if (!p) {
    p = await c.db.prepare('SELECT * FROM fam_profiles WHERE id = ?').bind(pid).first();
    if (!p) return null;
    profMemo.set(pid, { p, at: Date.now() });
    if (profMemo.size > 300) profMemo.delete(profMemo.keys().next().value);
  }
  if (p.family_id !== dev.family_id) {
    const v = await c.db.prepare('SELECT until FROM fam_visits WHERE device_id = ? AND family_id = ?').bind(dev.id, p.family_id).first();
    if (!v || v.until < Date.now()) return null;
  }
  // Perfil con PIN: hace falta el pase que se entrega al escribir bien el PIN en ESTE equipo
  if (p.pin_hash && ticket !== (await pinTicket(c, p, dev.id))) return { ...p, locked: true };
  return p;
}
const pinTicket = async (c, p, deviceId) => (await sha256(`${p.id}|${deviceId}|${p.pin_hash}|${secret(c)}`)).slice(0, 32);
const pinHash = (pid, pin) => sha256(`pin|${pid}|${pin}`);

// Intentos equivocados (códigos y PIN): 5 seguidos → 15 min de espera. Solo se escribe al equivocarse
async function blocked(c, k) {
  const r = await c.db.prepare('SELECT n, until FROM fam_tries WHERE k = ?').bind(k).first();
  if (r && r.n >= TRIES && r.until > Date.now()) return Math.ceil((r.until - Date.now()) / 60000);
  return 0;
}
async function wrong(c, k) {
  const now = Date.now();
  await c.db.prepare('INSERT INTO fam_tries (k, n, until) VALUES (?, 1, ?) ON CONFLICT(k) DO UPDATE SET n = CASE WHEN until < ? THEN 1 ELSE n + 1 END, until = ?')
    .bind(k, now + TRY_WAIT, now, now + TRY_WAIT).run();
}
const right = (c, k) => c.db.prepare('DELETE FROM fam_tries WHERE k = ?').bind(k).run();

// ---------- Códigos ----------

async function newCode(c, kind, { deviceId = null, familyId = null, ms }) {
  const now = Date.now();
  await c.db.prepare('DELETE FROM fam_codes WHERE expires < ?').bind(now).run(); // la tabla es chica
  if (deviceId) await c.db.prepare("DELETE FROM fam_codes WHERE device_id = ? AND kind = ? AND state = 'open'").bind(deviceId, kind).run();
  for (let i = 0; i < 6; i++) {
    const code = six(), n = nonce();
    try {
      await c.db.prepare('INSERT INTO fam_codes (code, nonce, kind, device_id, family_id, state, hours, expires, created_at) VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?)')
        .bind(code, n, kind, deviceId, familyId, 'open', now + ms, now).run();
      const tag = kind === 'invite' ? 'i' : kind === 'visit' ? 'v' : 'p';
      return { code, nonce: n, qr: `${WEB}/f/#${tag}=${n}`, expires: now + ms };
    } catch { /* código repetido: otro */ }
  }
  throw new Error('No se pudo crear el código, intenta de nuevo');
}

// Un código por sus 6 números o por lo que trae el QR (la dirección entera también sirve)
async function findCode(c, body) {
  const raw = String(body?.code || body?.nonce || body?.qr || '').trim();
  const qr = /[#&?]([piv])=([A-Za-z0-9_-]{20})/.exec(raw) || /^()([A-Za-z0-9_-]{20})$/.exec(raw);
  const digits = raw.replace(/\D/g, '');
  const row = qr
    ? await c.db.prepare('SELECT * FROM fam_codes WHERE nonce = ?').bind(qr[2]).first()
    : digits.length === 6 ? await c.db.prepare('SELECT * FROM fam_codes WHERE code = ?').bind(digits).first() : null;
  if (!row || row.state !== 'open' || row.expires < Date.now()) return null;
  return row;
}

// ---------- Acciones de la app (POST /v1/fam, cabecera X-Dev) ----------

const appActions = {
  // Al abrir la app (y al volver a Configuración): se registra el equipo y recibe su familia
  async hello(c, dev, body, req) {
    dev = await touch(c, dev, body, req);
    return ok(await snapshot(c, dev));
  },

  // 15-12: «Conectado / desconectado» y lo que se ve (panel /familias). La app lo manda cada 5 min mientras está abierta,
  // cuando empieza a ver otra cosa y una vez al cerrarse (`on: false`). Se escribe solo si algo cambió o pasaron 9 min
  // (REGLA 1: ~6 escrituras por hora con la app abierta, 0 con la app cerrada). Devuelve el pedido del panel, si hay
  async presence(c, dev, body, req) {
    const now = Date.now();
    const row = await c.db.prepare('SELECT seen_at, live, log, cmd, app FROM fam_devices WHERE id = ?').bind(dev.id).first();
    if (!row) return err(401, 'Equipo no registrado: llama primero a hello');
    const on = body?.on !== false;
    const w = cleanItem(body?.w, true);
    // El perfil con que se usa la app en este momento (nombre; sin familia o sin perfil elegido: vacío)
    const prof = clean(body?.p, 40);
    const live = JSON.stringify({ on, p: prof || undefined, w: w ? { ...w, since: Math.max(now - DAY, Math.min(now, Number(body?.w?.since) || now)) } : null });
    const old = parseJson(row.live, {});
    const same = old && old.on === on && (old.p || '') === prof && (old.w?.k || '') === (w?.k || '') && (old.w?.ep || '') === (w?.ep || '');
    const done = (Array.isArray(body?.done) ? body.done : []).slice(0, 60).map((x) => cleanItem(x, false)).filter(Boolean);
    let log = null;
    if (done.length) {
      const list = parseJson(row.log, []);
      const seen = new Set(list.map((x) => `${x.at}|${x.k}`));
      done.sort((a, b) => a.at - b.at);
      for (const x of done) {
        if (seen.has(`${x.at}|${x.k}`)) continue;
        // Lo mismo seguido (una pausa, volver a la app) se junta en una sola línea con los minutos sumados
        const last = list[list.length - 1];
        if (last && last.k === x.k && (last.ep || '') === (x.ep || '') && x.at >= last.at && x.at - (last.at + last.m * 60000) < 15 * 60000) last.m = Math.min(24 * 60, last.m + x.m);
        else list.push(x);
      }
      list.sort((a, b) => a.at - b.at);
      log = JSON.stringify(list.slice(-LOG_MAX));
    }
    const cmd = parseJson(row.cmd, null);
    const give = cmd && !cmd.got ? cmd : null;
    const app = clean(body?.app, 20) || row.app || '';
    if (log || !same || give || app !== row.app || now - row.seen_at > PRESENCE_WRITE) {
      await c.db.prepare('UPDATE fam_devices SET seen_at = ?, live = ?, app = ?, log = COALESCE(?, log), cmd = ? WHERE id = ?')
        .bind(now, live, app, log, give ? JSON.stringify({ ...give, got: now }) : row.cmd, dev.id).run();
      forgetDevice(dev.id);
    }
    return ok({ ok: true, cmd: give ? { t: give.t, at: give.at } : null });
  },

  async create(c, dev, body) {
    if (dev.family_id) return err(409, 'Este equipo ya está en una familia');
    const name = clean(body?.name, 40);
    if (!name) return err(400, 'Escribe un nombre para la familia');
    const id = await newFamily(c, name);
    await setDeviceFamily(c, dev.id, id);
    return ok(await snapshot(c, { ...dev, family_id: id }));
  },

  async leave(c, dev) {
    if (!dev.family_id) return ok(await snapshot(c, dev));
    await setDeviceFamily(c, dev.id, null);
    return ok(await snapshot(c, { ...dev, family_id: null }));
  },

  // Un equipo quiere entrar a una familia: muestra QR + código. Una TV con familia lo usa para recibir una visita
  async pairStart(c, dev, body) {
    const visit = body?.kind === 'visit';
    if (visit && !dev.family_id) return err(409, 'Primero une esta TV a tu familia');
    if (!visit && dev.family_id) return err(409, 'Este equipo ya está en una familia');
    return ok(await newCode(c, visit ? 'visit' : 'pair', { deviceId: dev.id, ms: PAIR_MS }));
  },

  // Espera a que lo aprueben (como mucho ~20 s por pedido: la app vuelve a llamar mientras la pantalla está abierta)
  async pairWait(c, dev, body) {
    const n = String(body?.nonce || '');
    const end = Date.now() + 20_000;
    for (;;) {
      const r = await c.db.prepare('SELECT state, expires, device_id FROM fam_codes WHERE nonce = ?').bind(n).first();
      if (!r || r.device_id !== dev.id || r.expires < Date.now()) return ok({ state: 'expired' });
      if (r.state === 'done') {
        forgetDevice(dev.id);
        const fresh = await c.db.prepare('SELECT * FROM fam_devices WHERE id = ?').bind(dev.id).first();
        return ok({ state: 'done', ...(await snapshot(c, fresh || dev)) });
      }
      if (Date.now() > end) return ok({ state: 'waiting' });
      await new Promise((r2) => setTimeout(r2, 2500));
    }
  },

  // Lo que el celular muestra antes de aprobar: «¿Agregar esta TV a Familia Soto?»
  async peek(c, dev, body) {
    const k = `code:${dev.id}`;
    const wait = await blocked(c, k);
    if (wait) return err(429, `Demasiados códigos equivocados. Prueba en ${wait} min`);
    const code = await findCode(c, body);
    if (!code || code.kind === 'invite') { await wrong(c, k); return err(404, 'Ese código no existe o ya venció'); }
    const target = await c.db.prepare('SELECT id, name, kind, city, family_id FROM fam_devices WHERE id = ?').bind(code.device_id).first();
    if (!target) return err(404, 'Ese equipo ya no existe');
    const fam = code.kind === 'visit' ? await c.db.prepare('SELECT name FROM fam_families WHERE id = ?').bind(target.family_id).first() : null;
    return ok({ kind: code.kind, device: { name: target.name, kind: target.kind, city: target.city }, family: fam?.name || null, hours: VISIT_HOURS });
  },

  // Aprobar desde un equipo de la familia: un equipo nuevo entra a mi familia, o mi familia visita esa TV
  async approve(c, dev, body) {
    if (!dev.family_id) return err(409, 'Este equipo no está en una familia');
    const k = `code:${dev.id}`;
    const wait = await blocked(c, k);
    if (wait) return err(429, `Demasiados códigos equivocados. Prueba en ${wait} min`);
    const code = await findCode(c, body);
    if (!code || code.kind === 'invite') { await wrong(c, k); return err(404, 'Ese código no existe o ya venció'); }
    if (code.kind === 'pair') {
      await setDeviceFamily(c, code.device_id, dev.family_id);
    } else {
      const tv = await c.db.prepare('SELECT family_id FROM fam_devices WHERE id = ?').bind(code.device_id).first();
      if (tv?.family_id === dev.family_id) return err(409, 'Esa TV ya es de tu familia');
      const hours = VISIT_HOURS.includes(Number(body?.hours)) ? Number(body.hours) : 24;
      await c.db.prepare('INSERT OR REPLACE INTO fam_visits (device_id, family_id, until) VALUES (?, ?, ?)').bind(code.device_id, dev.family_id, Date.now() + hours * 3600_000).run();
    }
    await c.db.prepare("UPDATE fam_codes SET state = 'done', family_id = ? WHERE code = ?").bind(dev.family_id, code.code).run();
    return ok({ ok: true, kind: code.kind });
  },

  // Código de invitación del panel (6 números o la imagen del QR)
  async join(c, dev, body) {
    if (dev.family_id) return err(409, 'Este equipo ya está en una familia');
    const k = `code:${dev.id}`;
    const wait = await blocked(c, k);
    if (wait) return err(429, `Demasiados códigos equivocados. Prueba en ${wait} min`);
    const code = await findCode(c, body);
    if (!code || code.kind !== 'invite') { await wrong(c, k); return err(404, 'Ese código no existe o ya venció'); }
    await c.db.prepare("UPDATE fam_codes SET state = 'done', device_id = ? WHERE code = ?").bind(dev.id, code.code).run();
    await setDeviceFamily(c, dev.id, code.family_id);
    return ok(await snapshot(c, { ...dev, family_id: code.family_id }));
  },

  // Terminar una visita: la TV (todas o una familia) o el celular de la familia visitante (esa TV)
  async visitEnd(c, dev, body) {
    if (body?.device && dev.family_id) {
      await c.db.prepare('DELETE FROM fam_visits WHERE device_id = ? AND family_id = ?').bind(String(body.device), dev.family_id).run();
    } else if (body?.family) {
      await c.db.prepare('DELETE FROM fam_visits WHERE device_id = ? AND family_id = ?').bind(dev.id, String(body.family)).run();
    } else {
      await c.db.prepare('DELETE FROM fam_visits WHERE device_id = ?').bind(dev.id).run();
    }
    return ok(await snapshot(c, dev));
  },

  // Crear o editar un perfil (de mi familia). Uno con PIN se edita sabiendo su PIN (`cur`)
  async profileSave(c, dev, body) {
    if (!dev.family_id) return err(409, 'Este equipo no está en una familia');
    const name = clean(body?.name, 20);
    if (!name) return err(400, 'Escribe un nombre');
    const avatar = body?.avatar == null || body.avatar === '' ? null : Number(body.avatar) || null;
    const pin = body?.pin == null ? undefined : String(body.pin);
    if (pin !== undefined && pin !== '' && !/^\d{4}$/.test(pin)) return err(400, 'El PIN son 4 números');
    // 14-12 (el usuario: tocar «Guardar» varias veces creó varios perfiles iguales): dos perfiles de una familia no
    // pueden llamarse igual (así un toque repetido no crea otro). 1 lectura de los perfiles de la familia
    const same = (await c.db.prepare('SELECT id, name FROM fam_profiles WHERE family_id = ?').bind(dev.family_id).all()).results || [];
    const norm = (x) => String(x).normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().trim();
    if (same.some((r) => r.id !== body?.id && norm(r.name) === norm(name))) return err(409, `Ya hay un perfil llamado «${name}»`);
    if (body?.id) {
      const p = await c.db.prepare('SELECT * FROM fam_profiles WHERE id = ? AND family_id = ?').bind(String(body.id), dev.family_id).first();
      if (!p) return err(404, 'Ese perfil ya no existe');
      if (p.pin_hash) {
        const bad = await checkPin(c, dev, p, body?.cur);
        if (bad) return bad;
      }
      if (p.house && pin) return err(400, 'El perfil «Casa» no puede tener PIN');
      const ph = pin === undefined ? p.pin_hash : pin ? await pinHash(p.id, pin) : null;
      await c.db.prepare('UPDATE fam_profiles SET name = ?, avatar = ?, pin_hash = ? WHERE id = ?').bind(name, avatar, ph, p.id).run();
      profMemo.delete(p.id);
    } else {
      const { results = [] } = await c.db.prepare('SELECT pos FROM fam_profiles WHERE family_id = ?').bind(dev.family_id).all();
      if (results.length >= MAX_PROFILES) return err(409, `Cada familia puede tener hasta ${MAX_PROFILES} perfiles`);
      const id = rand(12);
      const pos = results.reduce((m, r) => Math.max(m, r.pos), 0) + 1;
      // Atómico: si dos toques llegan a la vez, el 2.º no inserta (D1 hace las escrituras de a una)
      const r = await c.db.prepare('INSERT INTO fam_profiles (id, family_id, name, avatar, pin_hash, pos, house, created_at) SELECT ?, ?, ?, ?, ?, ?, 0, ? WHERE NOT EXISTS (SELECT 1 FROM fam_profiles WHERE family_id = ? AND lower(name) = lower(?))')
        .bind(id, dev.family_id, name, avatar, pin ? await pinHash(id, pin) : null, pos, Date.now(), dev.family_id, name).run();
      if (!r.meta?.changes) return err(409, `Ya hay un perfil llamado «${name}»`);
    }
    await bumpFamily(c, dev.family_id);
    return ok(await snapshot(c, dev));
  },

  async profileDelete(c, dev, body) {
    if (!dev.family_id) return err(409, 'Este equipo no está en una familia');
    const p = await c.db.prepare('SELECT * FROM fam_profiles WHERE id = ? AND family_id = ?').bind(String(body?.id || ''), dev.family_id).first();
    if (!p) return err(404, 'Ese perfil ya no existe');
    if (p.house) return err(400, 'El perfil «Casa» no se puede borrar');
    if (p.pin_hash) {
      const bad = await checkPin(c, dev, p, body?.cur);
      if (bad) return bad;
    }
    await deleteProfiles(c, [p.id]);
    await bumpFamily(c, dev.family_id);
    return ok(await snapshot(c, dev));
  },

  // PIN al entrar a un perfil: si está bien, un pase para este equipo (vale hasta que se cambie el PIN)
  async pin(c, dev, body) {
    const p = await profileFor(c, dev, String(body?.profile || ''), null);
    if (!p) return err(404, 'Ese perfil no está disponible en este equipo');
    if (!p.pin_hash) return ok({ ok: true, ticket: '' });
    const bad = await checkPin(c, dev, p, body?.pin);
    if (bad) return bad;
    return ok({ ok: true, ticket: await pinTicket(c, p, dev.id) });
  },
};

async function checkPin(c, dev, p, pin) {
  const k = `pin:${dev.id}:${p.id}`;
  const wait = await blocked(c, k);
  if (wait) return err(429, `Demasiados intentos. Prueba en ${wait} min`);
  if ((await pinHash(p.id, String(pin ?? ''))) !== p.pin_hash) {
    await wrong(c, k);
    return err(403, 'PIN incorrecto');
  }
  await right(c, k);
  return null;
}

async function deleteProfiles(c, ids) {
  if (!ids.length) return;
  const q = ids.map(() => '?').join(',');
  await c.db.batch([
    c.db.prepare(`DELETE FROM fam_profiles WHERE id IN (${q})`).bind(...ids),
    c.db.prepare(`DELETE FROM fam_pstate WHERE profile_id IN (${q})`).bind(...ids),
  ]);
  for (const id of ids) profMemo.delete(id);
}

export async function famApp(c, req, body) {
  const dev = await deviceOf(c, req);
  if (!dev) return err(401, 'Falta la identificación del equipo');
  const fn = appActions[body?.action];
  if (!fn) return err(400, 'Acción desconocida');
  if (dev.isNew && body.action !== 'hello') return err(401, 'Equipo no registrado: llama primero a hello');
  try {
    return await fn(c, dev, body, req);
  } catch (e) {
    console.error('[familias]', body.action, e.message);
    return err(400, e.message || 'No se pudo');
  }
}

// ---------- Estado de cada perfil: Continuar viendo, Mi lista, historial y búsquedas ----------

function emptyState() { return { v: 1, cw: [], cwDel: {}, list: [], listDel: {}, hist: {}, q: [] }; }

export async function readState(c, pid) {
  const r = await c.db.prepare('SELECT data, ver FROM fam_pstate WHERE profile_id = ?').bind(pid).first();
  if (!r) return { s: emptyState(), ver: 0 };
  try { return { s: { ...emptyState(), ...JSON.parse(r.data) }, ver: r.ver }; } catch { return { s: emptyState(), ver: r.ver }; }
}

const KEY_RE = /^(movie|series):(tt\d+|[\w.~-]{1,80})$/;
const num = (v) => (Number.isFinite(Number(v)) ? Number(v) : 0);
const opaque = (o) => (o && typeof o === 'object' && JSON.stringify(o).length <= 4000 ? o : null);

// Junta los cambios que manda un equipo (cada uno con su hora: gana el más nuevo, así dos equipos no se pisan)
export function mergeEvents(s, events, now = Date.now()) {
  const touched = new Set();
  for (const e of Array.isArray(events) ? events.slice(0, 200) : []) {
    const at = Math.min(num(e?.at) || now, now + 60_000);
    if (e?.t === 'q') {
      const q = clean(e.q, 60).toLowerCase();
      if (q.length >= 2) { s.q = [{ q, at }, ...s.q.filter((x) => x.q !== q)].slice(0, MAX_Q); }
      continue;
    }
    const k = String(e?.k || (e?.t === 'cword' ? 'movie:x' : ''));
    if (!KEY_RE.test(k)) continue;
    if (e.t === 'prog') {
      // Progreso al salir del reproductor (o al terminar). `cw`: la entrada de Continuar viendo tal como la guarda la
      // app (null = sale de Continuar viendo, p. ej. película terminada)
      if (!((s.cwDel[k] || 0) > at)) {
        const prev = s.cw.find((x) => x.k === k);
        if (!prev || prev.at <= at) {
          s.cw = s.cw.filter((x) => x.k !== k);
          if (e.cw) s.cw.unshift({ k, at, e: opaque(e.cw) || {} });
          else s.cwDel[k] = at;
        }
      }
      const h = (s.hist[k] ||= { f: at, l: at, mc: 0, ef: [], es: [], s: 0 });
      if (e.title) h.n = clean(e.title, 80);
      if (e.poster) h.p = String(e.poster).slice(0, 300);
      if (e.year) h.y = num(e.year) || h.y;
      const pos = num(e.pos), dur = num(e.dur);
      const comp = dur > 0 ? Math.min(1, pos / dur) : 0;
      if (at - (h.l || 0) > 30 * 60 * 1000) h.s = (h.s || 0) + 1; // otra sesión (más de 30 min después)
      h.l = Math.max(h.l || 0, at);
      if (e.ep && /^\d{1,3}:\d{1,4}$/.test(e.ep)) {
        if (!h.es.includes(e.ep)) h.es = [...h.es, e.ep].slice(-120);
        if (comp >= 0.85 || e.done) { if (!h.ef.includes(e.ep)) h.ef = [...h.ef, e.ep].slice(-200); }
        h.lc = comp; // cuánto vio del último capítulo
      } else {
        h.mc = Math.max(h.mc || 0, e.done ? 1 : comp);
      }
      touched.add(k);
    } else if (e.t === 'cwdel') {
      // Quitado a mano de Continuar viendo: si se había visto poco, cuenta como «no me interesó» (algoritmo)
      s.cw = s.cw.filter((x) => !(x.k === k && x.at <= at));
      s.cwDel[k] = Math.max(s.cwDel[k] || 0, at);
      const h = s.hist[k];
      if (h && (h.mc || 0) < 0.5 && (h.ef?.length || 0) < 2) h.neg = at;
    } else if (e.t === 'cwset') {
      // Orden o anclado de Continuar viendo (entrada entera de la app)
      const prev = s.cw.find((x) => x.k === k);
      if (prev && prev.at <= at && e.cw) { prev.e = opaque(e.cw) || prev.e; prev.at = at; }
    } else if (e.t === 'cword') {
      // Orden de Continuar viendo tal como lo deja la app (movido o anclado a mano): la lista de claves en orden
      if (at >= (s.cwOrdAt || 0) && Array.isArray(e.keys)) { s.cwOrd = e.keys.map(String).filter((x) => KEY_RE.test(x)).slice(0, MAX_CW); s.cwOrdAt = at; }
    } else if (e.t === 'list') {
      const prev = s.list.find((x) => x.k === k);
      if (e.on) {
        if (!((s.listDel[k] || 0) > at) && (!prev || prev.at < at)) {
          s.list = [{ k, at, e: opaque(e.item) || prev?.e || {} }, ...s.list.filter((x) => x.k !== k)].slice(0, MAX_LIST);
          delete s.listDel[k];
        }
        const h = (s.hist[k] ||= { f: at, l: 0, mc: 0, ef: [], es: [], s: 0 });
        h.li = at;
        if (e.item?.title) h.n ||= clean(e.item.title, 80);
        if (e.item?.poster) h.p ||= String(e.item.poster).slice(0, 300);
        if (e.item?.year) h.y ||= num(e.item.year);
        touched.add(k);
      } else if (!prev || prev.at <= at) {
        s.list = s.list.filter((x) => x.k !== k);
        s.listDel[k] = at;
        if (s.hist[k]) s.hist[k].li = 0;
      }
    }
  }
  // Topes: Continuar viendo 40, Mi lista 200, historial 400 (se van los más viejos), borrados recordados 30 días
  s.cw.sort((a, b) => b.at - a.at);
  s.cw = s.cw.slice(0, MAX_CW);
  for (const m of [s.cwDel, s.listDel]) for (const [k, t] of Object.entries(m)) if (now - t > TOMB_MS) delete m[k];
  const keys = Object.keys(s.hist);
  if (keys.length > MAX_HIST) {
    keys.sort((a, b) => (s.hist[b].l || s.hist[b].li || 0) - (s.hist[a].l || s.hist[a].li || 0));
    for (const k of keys.slice(MAX_HIST)) delete s.hist[k];
  }
  return touched;
}

// Continuar viendo en el orden de la app (cwOrd); lo que no está en ese orden (visto en otro equipo después) va primero
function orderedCw(s) {
  const pos = new Map((s.cwOrd || []).map((k, i) => [k, i]));
  return s.cw.slice().sort((a, b) => {
    const pa = pos.has(a.k) && a.at <= (s.cwOrdAt || 0) ? pos.get(a.k) : -1, pb = pos.has(b.k) && b.at <= (s.cwOrdAt || 0) ? pos.get(b.k) : -1;
    return pa !== pb ? pa - pb : b.at - a.at;
  });
}
const publicState = (pid, ver, s) => ({ profile: pid, ver, cw: orderedCw(s).map((x) => ({ k: x.k, at: x.at, e: x.e })), list: s.list.map((x) => ({ k: x.k, at: x.at, e: x.e })), cwDel: s.cwDel, listDel: s.listDel });

// GET /v1/fam/state?p=<perfil>&t=<pase del PIN>: lo del perfil para la app (con huella: 304 si no cambió)
export async function famStateGet(c, req, q) {
  const dev = await deviceOf(c, req);
  const p = await profileFor(c, dev, q.get('p'), q.get('t'));
  if (!p) return err(404, 'Ese perfil no está disponible en este equipo');
  if (p.locked) return err(403, 'Falta el PIN');
  const { s, ver } = await readState(c, p.id);
  return { status: 200, text: JSON.stringify(publicState(p.id, ver, s)), etag: `"fs-${p.id}-${ver}"` };
}

// POST /v1/fam/state {p, t, events}: guarda lo que cambió y devuelve el estado juntado (sin otro pedido).
// `features` busca de una vez los géneros, países y personas de cada título nuevo del historial (para el algoritmo)
export async function famStatePush(c, req, body, features) {
  const dev = await deviceOf(c, req);
  const p = await profileFor(c, dev, String(body?.p || ''), body?.t);
  if (!p) return err(404, 'Ese perfil no está disponible en este equipo');
  if (p.locked) return err(403, 'Falta el PIN');
  const { s, ver } = await readState(c, p.id);
  // 20-12 (el usuario: «me uní a una familia y se pasó todo lo que tengo guardado con el perfil de la familia, cosas que
  // ellos no vieron»): lo aprendido por el equipo sin familia ya NO pasa a ningún perfil (antes se copiaba al primer
  // perfil sin historial). Cada perfil aprende solo de lo suyo
  const touched = mergeEvents(s, body?.events);
  if (features) await features(s, touched).catch((e) => console.error('[familias] rasgos', e.message));
  const now = Date.now();
  await c.db.prepare('INSERT INTO fam_pstate (profile_id, data, ver, updated_at) VALUES (?, ?, ?, ?) ON CONFLICT(profile_id) DO UPDATE SET data = excluded.data, ver = excluded.ver, updated_at = excluded.updated_at')
    .bind(p.id, JSON.stringify(s), ver + 1, now).run();
  // El equipo sin familia no necesita que le devuelvan su estado (Continuar viendo y Mi lista quedan en el equipo)
  if (p.isDevice) return ok({ profile: 'dev', ver: ver + 1 });
  return ok(publicState(p.id, ver + 1, s));
}

// ---------- Imágenes de perfil (las sube el administrador) ----------

let avMemo = { at: 0, list: null, ver: 0 };
async function avatarList(c) {
  if (avMemo.list && Date.now() - avMemo.at < 60_000) return avMemo;
  const { results = [] } = await c.db.prepare('SELECT id, grp, pos, hidden, updated FROM fam_avatars ORDER BY pos, id').all();
  avMemo = { at: Date.now(), list: results, ver: results.reduce((m, r) => Math.max(m, r.updated), 0) };
  return avMemo;
}
const avatarsVer = async (c) => (await avatarList(c)).ver;

// GET /v1/fam/avatars: los grupos y sus imágenes, en orden (con huella)
export async function famAvatars(c) {
  const { list } = await avatarList(c);
  const groups = [];
  for (const a of list) {
    if (a.hidden) continue;
    let g = groups.find((x) => x.name === a.grp);
    if (!g) groups.push((g = { name: a.grp, items: [] }));
    g.items.push({ id: a.id, url: `/v1/fam/avatar/${a.id}?v=${a.updated}` });
  }
  return JSON.stringify({ groups });
}

const avImg = new Map();
export async function famAvatarImage(c, id, ver) {
  let img = avImg.get(id);
  if (!img || (ver && img.updated !== ver)) {
    const r = await c.db.prepare('SELECT type, data, updated FROM fam_avatars WHERE id = ?').bind(id).first();
    if (!r) return new Response('Sin imagen', { status: 404, headers: { 'Cache-Control': 'no-store' } });
    img = { type: r.type, bin: Uint8Array.from(atob(r.data), (ch) => ch.charCodeAt(0)), updated: Number(r.updated) };
    if (avImg.size > 80) avImg.delete(avImg.keys().next().value);
    avImg.set(id, img);
  }
  const exact = ver && img.updated === ver;
  return new Response(img.bin, { headers: { 'Content-Type': img.type, 'Cache-Control': exact ? 'public, max-age=31536000, immutable' : 'no-cache', 'Access-Control-Allow-Origin': '*' } });
}

// ---------- Panel del administrador (POST /v1/famadmin, cabecera X-Admin) ----------

async function adminOf(c, req) {
  const key = req.headers.get('x-admin') || '';
  if (!/^[0-9a-f]{64}$/.test(key)) return null;
  const h = await sha256(key);
  const r = await c.db.prepare('SELECT key_hash, seen_at FROM fam_admins WHERE key_hash = ?').bind(h).first();
  if (r && Date.now() - r.seen_at > DAY) await c.db.prepare('UPDATE fam_admins SET seen_at = ? WHERE key_hash = ?').bind(Date.now(), h).run();
  return r;
}

async function newAdmin(c, name) {
  const key = rand(32), now = Date.now();
  await c.db.prepare('INSERT INTO fam_admins (key_hash, name, created_at, seen_at) VALUES (?, ?, ?, ?)').bind(await sha256(key), clean(name, 40), now, now).run();
  return key;
}

const adminActions = {
  // Todo lo del panel en un pedido
  async list(c) {
    const now = Date.now();
    const [fams, profs, devs, codes, admins, av, visits] = await Promise.all([
      c.db.prepare('SELECT id, name, created_at FROM fam_families ORDER BY created_at').all(),
      c.db.prepare('SELECT * FROM fam_profiles ORDER BY pos, created_at').all(),
      c.db.prepare('SELECT id, family_id, name, kind, app, city, first_at, seen_at, live, cmd FROM fam_devices WHERE family_id IS NOT NULL OR seen_at > ? ORDER BY seen_at DESC LIMIT 300').bind(now - 60 * DAY).all(),
      c.db.prepare("SELECT code, nonce, kind, family_id, expires FROM fam_codes WHERE kind = 'invite' AND state = 'open' AND expires > ?").bind(now).all(),
      c.db.prepare('SELECT name, created_at, seen_at FROM fam_admins ORDER BY created_at').all(),
      avatarList(c),
      c.db.prepare('SELECT device_id, family_id, until FROM fam_visits WHERE until > ?').bind(now).all(),
    ]);
    const families = (fams.results || []).map((f) => ({
      id: f.id, name: f.name, created: f.created_at,
      profiles: (profs.results || []).filter((p) => p.family_id === f.id).map(profView),
      devices: (devs.results || []).filter((d) => d.family_id === f.id).map(devView),
      invites: (codes.results || []).filter((x) => x.family_id === f.id).map((x) => ({ code: x.code, qr: `${WEB}/f/#i=${x.nonce}`, expires: x.expires })),
      visits: (visits.results || []).filter((v) => v.family_id === f.id).map((v) => ({ device: v.device_id, until: v.until })),
    }));
    return ok({
      families,
      loose: (devs.results || []).filter((d) => !d.family_id).map(devView),
      admins: admins.results || [],
      avatars: av.list.map((a) => ({ id: a.id, grp: a.grp, pos: a.pos, hidden: !!a.hidden, url: `/v1/fam/avatar/${a.id}?v=${a.updated}` })),
    });
  },

  async addAdmin(c, a, body) {
    const key = await newAdmin(c, body?.name || 'Otro equipo');
    return ok({ key, link: `${WEB}/familias/#a=${key}` });
  },

  async famCreate(c, a, body) {
    const name = clean(body?.name, 40);
    if (!name) return err(400, 'Escribe un nombre');
    return ok({ id: await newFamily(c, name) });
  },
  async famRename(c, a, body) {
    const name = clean(body?.name, 40);
    if (!name) return err(400, 'Escribe un nombre');
    await c.db.prepare('UPDATE fam_families SET name = ?, ver = ver + 1 WHERE id = ?').bind(name, String(body?.id || '')).run();
    return ok({ ok: true });
  },
  async famDelete(c, a, body) {
    const id = String(body?.id || '');
    const { results = [] } = await c.db.prepare('SELECT id FROM fam_profiles WHERE family_id = ?').bind(id).all();
    await deleteProfiles(c, results.map((r) => r.id));
    await c.db.batch([
      c.db.prepare('UPDATE fam_devices SET family_id = NULL WHERE family_id = ?').bind(id),
      c.db.prepare('DELETE FROM fam_visits WHERE family_id = ?').bind(id),
      c.db.prepare('DELETE FROM fam_codes WHERE family_id = ?').bind(id),
      c.db.prepare('DELETE FROM fam_families WHERE id = ?').bind(id),
    ]);
    devMemo.clear();
    return ok({ ok: true });
  },
  // Juntar dos familias (alguien creó dos por error): equipos y perfiles pasan a `into` (sin pasar de 5 perfiles)
  async famMerge(c, a, body) {
    const from = String(body?.from || ''), into = String(body?.into || '');
    if (!from || !into || from === into) return err(400, 'Elige dos familias distintas');
    const { results = [] } = await c.db.prepare('SELECT id, family_id, house FROM fam_profiles WHERE family_id IN (?, ?)').bind(from, into).all();
    const moving = results.filter((p) => p.family_id === from && !p.house);
    if (results.filter((p) => p.family_id === into).length + moving.length > MAX_PROFILES) return err(409, `Juntas tendrían más de ${MAX_PROFILES} perfiles: borra alguno primero`);
    const fromHouse = results.find((p) => p.family_id === from && p.house);
    await c.db.batch([
      c.db.prepare('UPDATE fam_profiles SET family_id = ?, pos = pos + 10 WHERE family_id = ? AND house = 0').bind(into, from),
      c.db.prepare('UPDATE fam_devices SET family_id = ? WHERE family_id = ?').bind(into, from),
      c.db.prepare('DELETE FROM fam_visits WHERE family_id = ?').bind(from),
      c.db.prepare('UPDATE fam_codes SET family_id = ? WHERE family_id = ?').bind(into, from),
      c.db.prepare('DELETE FROM fam_families WHERE id = ?').bind(from),
      c.db.prepare('UPDATE fam_families SET ver = ver + 1 WHERE id = ?').bind(into),
    ]);
    if (fromHouse) await deleteProfiles(c, [fromHouse.id]);
    profMemo.clear(); devMemo.clear();
    return ok({ ok: true });
  },

  // Pasar un equipo a una familia (o sacarlo: family = null)
  async devAssign(c, a, body) {
    const fam = body?.family ? String(body.family) : null;
    if (fam && !(await c.db.prepare('SELECT 1 FROM fam_families WHERE id = ?').bind(fam).first())) return err(404, 'Esa familia no existe');
    await setDeviceFamily(c, String(body?.device || ''), fam);
    return ok({ ok: true });
  },
  async devRename(c, a, body) {
    await c.db.prepare('UPDATE fam_devices SET name = ? WHERE id = ?').bind(clean(body?.name, 40), String(body?.device || '')).run();
    forgetDevice(String(body?.device || ''));
    return ok({ ok: true });
  },
  async devForget(c, a, body) {
    const id = String(body?.device || '');
    await c.db.batch([
      c.db.prepare('DELETE FROM fam_devices WHERE id = ?').bind(id),
      c.db.prepare('DELETE FROM fam_visits WHERE device_id = ?').bind(id),
      c.db.prepare('DELETE FROM fam_pstate WHERE profile_id = ?').bind(`dev:${id}`),
    ]);
    forgetDevice(id);
    return ok({ ok: true });
  },

  // 15-12: pedirle a uno o varios equipos que se actualicen. La app lo recibe en su próximo aviso (máx. 5 min si está
  // abierta; si no, al abrirla) y ofrece instalar la versión nueva. 1 escritura por equipo
  async devUpdate(c, a, body) {
    const ids = (Array.isArray(body?.devices) ? body.devices : [body?.device]).map((x) => String(x || '')).filter((x) => /^[0-9a-f]{32}$/.test(x)).slice(0, 100);
    if (!ids.length) return err(400, 'Falta el equipo');
    const cmd = JSON.stringify({ t: 'update', at: Date.now(), got: 0 });
    await c.db.batch(ids.map((id) => c.db.prepare('UPDATE fam_devices SET cmd = ? WHERE id = ?').bind(cmd, id)));
    return ok({ ok: true, n: ids.length });
  },
  async devCancel(c, a, body) {
    await c.db.prepare('UPDATE fam_devices SET cmd = NULL WHERE id = ?').bind(String(body?.device || '')).run();
    return ok({ ok: true });
  },
  // El historial de un equipo (canales, películas y series vistas 1 min o más), lo más nuevo primero. 1 lectura
  async devHistory(c, a, body) {
    const r = await c.db.prepare('SELECT log, live, seen_at FROM fam_devices WHERE id = ?').bind(String(body?.device || '')).first();
    if (!r) return err(404, 'Ese equipo no existe');
    return ok({ items: parseJson(r.log, []).reverse() });
  },

  // Escaneaste con el panel el QR de un equipo (o escribiste su código): entra a esa familia
  async scanAssign(c, a, body) {
    const code = await findCode(c, body);
    if (!code || code.kind !== 'pair') return err(404, 'Ese código no existe o ya venció');
    const fam = String(body?.family || '');
    if (!(await c.db.prepare('SELECT 1 FROM fam_families WHERE id = ?').bind(fam).first())) return err(404, 'Esa familia no existe');
    await setDeviceFamily(c, code.device_id, fam);
    await c.db.prepare("UPDATE fam_codes SET state = 'done', family_id = ? WHERE code = ?").bind(fam, code.code).run();
    return ok({ ok: true });
  },

  // Invitación para una familia: código de 6 números + QR (imagen para mandar). Una vez, 7 días
  async invite(c, a, body) {
    const fam = String(body?.family || '');
    if (!(await c.db.prepare('SELECT 1 FROM fam_families WHERE id = ?').bind(fam).first())) return err(404, 'Esa familia no existe');
    return ok(await newCode(c, 'invite', { familyId: fam, ms: INVITE_MS }));
  },
  async inviteDelete(c, a, body) {
    await c.db.prepare("DELETE FROM fam_codes WHERE code = ? AND kind = 'invite'").bind(String(body?.code || '')).run();
    return ok({ ok: true });
  },

  // Lo que el algoritmo sabe de un perfil, en palabras (para revisar por qué recomienda lo que recomienda)
  // `device`: lo aprendido de un equipo sin familia. Trae también las filas del último inicio que se le armó
  async taste(c, a, body) {
    const pid = body?.device ? `dev:${String(body.device)}` : String(body?.profile || '');
    const { s, ver } = await readState(c, pid);
    return ok({ ver, cw: s.cw.length, list: s.list.length, ...explain(s), inicio: await lastHome(c, pid) });
  },

  async pinClear(c, a, body) {
    await c.db.prepare('UPDATE fam_profiles SET pin_hash = NULL WHERE id = ?').bind(String(body?.profile || '')).run();
    profMemo.delete(String(body?.profile || ''));
    return ok({ ok: true });
  },
  // Cambiar el nombre de un perfil (también el de la casa). 1 lectura de la familia + 1–2 escrituras
  async profileRename(c, a, body) {
    const name = clean(body?.name, 20);
    if (!name) return err(400, 'Escribe un nombre');
    const p = await c.db.prepare('SELECT id, family_id FROM fam_profiles WHERE id = ?').bind(String(body?.profile || '')).first();
    if (!p) return err(404, 'Ese perfil ya no existe');
    const same = (await c.db.prepare('SELECT id, name FROM fam_profiles WHERE family_id = ?').bind(p.family_id).all()).results || [];
    const norm = (x) => String(x).normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().trim();
    if (same.some((r) => r.id !== p.id && norm(r.name) === norm(name))) return err(409, `Ya hay un perfil llamado «${name}»`);
    await c.db.prepare('UPDATE fam_profiles SET name = ? WHERE id = ?').bind(name, p.id).run();
    profMemo.delete(p.id);
    await bumpFamily(c, p.family_id);
    return ok({ ok: true });
  },
  async profileDelete(c, a, body) {
    const p = await c.db.prepare('SELECT id, family_id, house FROM fam_profiles WHERE id = ?').bind(String(body?.profile || '')).first();
    if (!p) return ok({ ok: true });
    if (p.house) return err(400, 'El perfil «Casa» no se puede borrar');
    await deleteProfiles(c, [p.id]);
    await bumpFamily(c, p.family_id);
    return ok({ ok: true });
  },

  // Imágenes de perfil: el panel las achica a 256x256 (WebP o PNG) antes de subirlas
  async avatarAdd(c, a, body) {
    const m = /^data:(image\/(?:webp|png|jpeg));base64,([A-Za-z0-9+/=]+)$/.exec(String(body?.data || ''));
    if (!m) return err(400, 'La imagen debe ser WebP, PNG o JPG');
    if (m[2].length > 160_000) return err(400, 'La imagen es muy grande (máximo ~120 KB)');
    const now = Date.now();
    const { results = [] } = await c.db.prepare('SELECT MAX(pos) AS p FROM fam_avatars').all();
    const r = await c.db.prepare('INSERT INTO fam_avatars (grp, pos, hidden, type, data, updated) VALUES (?, ?, 0, ?, ?, ?)')
      .bind(clean(body?.grp, 30), (results[0]?.p || 0) + 1, m[1], m[2], now).run();
    avMemo.at = 0;
    return ok({ ok: true, id: r.meta?.last_row_id });
  },
  async avatarUpdate(c, a, body) {
    const id = Number(body?.id);
    const sets = [], vals = [];
    if (body?.grp != null) { sets.push('grp = ?'); vals.push(clean(body.grp, 30)); }
    if (body?.hidden != null) { sets.push('hidden = ?'); vals.push(body.hidden ? 1 : 0); }
    if (!sets.length) return ok({ ok: true });
    sets.push('updated = ?'); vals.push(Date.now());
    await c.db.prepare(`UPDATE fam_avatars SET ${sets.join(', ')} WHERE id = ?`).bind(...vals, id).run();
    avMemo.at = 0;
    return ok({ ok: true });
  },
  async avatarOrder(c, a, body) {
    const ids = (Array.isArray(body?.ids) ? body.ids : []).map(Number).filter(Boolean).slice(0, 500);
    const now = Date.now();
    if (ids.length) await c.db.batch(ids.map((id, i) => c.db.prepare('UPDATE fam_avatars SET pos = ?, updated = ? WHERE id = ? AND pos != ?').bind(i + 1, now, id, i + 1)));
    avMemo.at = 0;
    return ok({ ok: true });
  },
  // Al borrar una imagen, los perfiles que la usaban quedan con la inicial (la app pone su color)
  async avatarDelete(c, a, body) {
    const id = Number(body?.id);
    await c.db.batch([
      c.db.prepare('DELETE FROM fam_avatars WHERE id = ?').bind(id),
      c.db.prepare('UPDATE fam_profiles SET avatar = NULL WHERE avatar = ?').bind(id),
    ]);
    avMemo.at = 0; avImg.delete(id); profMemo.clear();
    return ok({ ok: true });
  },
};

// 15-12: además, si está conectado ahora (`online`), qué está viendo (`now`) y el pedido de actualizar (`cmd`). `live`
// null = una versión de la app que todavía no avisa su estado (solo se sabe cuándo se abrió por última vez)
const devView = (d) => {
  const live = parseJson(d.live, null), cmd = parseJson(d.cmd, null);
  const online = !!(live && live.on && Date.now() - d.seen_at < ONLINE_MS);
  return { id: d.id, name: d.name, kind: d.kind, app: d.app, city: d.city, first: d.first_at, seen: d.seen_at,
    live: !!live, online, profile: live?.p || '', now: online ? live.w || null : null, cmd: cmd ? { t: cmd.t, at: cmd.at, got: cmd.got || 0 } : null };
};

export async function famAdmin(c, req, body) {
  // El primer administrador: solo mientras no haya ninguno (se hace una vez al publicar; ver PERFILES.md)
  if (body?.action === 'claim') {
    const any = await c.db.prepare('SELECT 1 FROM fam_admins LIMIT 1').first();
    if (any) return err(409, 'Ya hay un administrador');
    return ok({ key: await newAdmin(c, clean(body?.name, 40) || 'Administrador') });
  }
  const a = await adminOf(c, req);
  if (!a) return err(401, 'Este equipo no es de administrador');
  const fn = adminActions[body?.action];
  if (!fn) return err(400, 'Acción desconocida');
  try {
    return await fn(c, a, body);
  } catch (e) {
    console.error('[familias admin]', body.action, e.message);
    return err(400, e.message || 'No se pudo');
  }
}

// 20-12 (el usuario: «me uní a una familia y se pasó todo lo que tengo guardado con el perfil de la familia y es
// horrible, cosas que ellos no vieron»): una sola vez se quita de cada perfil lo que llegó COPIADO de un equipo de su
// familia al unirse (lo que pasaba la app: Continuar viendo y Mi lista; lo que copiaba la API: el historial que usa el
// algoritmo y las búsquedas). Se reconoce porque es idéntico a lo del equipo (misma clave y misma hora o la misma
// entrada); lo que el perfil vio después no se toca. Consumo: una sola vez, las filas de las familias (decenas) y
// 1 escritura por perfil limpiado + 1 de la marca
export function undoCopied(s, d) {
  let n = 0;
  const eq = (a, b) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null);
  const dcw = new Map(d.cw.map((x) => [x.k, x]));
  s.cw = s.cw.filter((x) => {
    const y = dcw.get(x.k);
    const copy = y && (x.at === y.at || (x.e && y.e && x.e.at != null && x.e.at === y.e.at && x.e.pos === y.e.pos));
    if (!copy) return true;
    s.cwDel[x.k] = Math.max(s.cwDel[x.k] || 0, x.at + 1);
    n++;
    return false;
  });
  const dl = new Map(d.list.map((x) => [x.k, x]));
  const gone = new Set();
  s.list = s.list.filter((x) => {
    const y = dl.get(x.k);
    if (!y || !(x.at === y.at || eq(x.e, y.e))) return true;
    s.listDel[x.k] = Math.max(s.listDel[x.k] || 0, x.at + 1);
    gone.add(x.k);
    n++;
    return false;
  });
  for (const [k, h] of Object.entries(s.hist)) {
    const y = d.hist[k];
    if (y && h.f === y.f) { delete s.hist[k]; n++; } // copiado del equipo (la misma primera vez)
    else if (gone.has(k)) { if (!(h.l > 0)) { delete s.hist[k]; n++; } else h.li = 0; } // solo estaba por Mi lista
  }
  const dq = new Set(d.q.map((x) => `${x.q}|${x.at}`));
  const q0 = s.q.length;
  s.q = s.q.filter((x) => !dq.has(`${x.q}|${x.at}`));
  n += q0 - s.q.length;
  return n;
}

export async function famUndoAdopt(c) {
  const FLAG = 'famfix:undoadopt1';
  if (await c.db.prepare('SELECT 1 FROM kv WHERE key = ?').bind(FLAG).first()) return null;
  const devs = (await c.db.prepare('SELECT id, family_id FROM fam_devices WHERE family_id IS NOT NULL').all()).results || [];
  const profs = (await c.db.prepare('SELECT id, family_id FROM fam_profiles').all()).results || [];
  const now = Date.now();
  const writes = [];
  let cleaned = 0;
  for (const fam of new Set(devs.map((x) => x.family_id))) {
    const dstates = [];
    for (const x of devs.filter((y) => y.family_id === fam)) {
      const d = await readState(c, `dev:${x.id}`).catch(() => null);
      if (d?.ver) dstates.push(d.s);
    }
    if (!dstates.length) continue;
    for (const p of profs.filter((y) => y.family_id === fam)) {
      const { s, ver } = await readState(c, p.id);
      if (!ver) continue;
      let n = 0;
      for (const d of dstates) n += undoCopied(s, d);
      if (!n) continue;
      cleaned += n;
      writes.push(c.db.prepare('UPDATE fam_pstate SET data = ?, ver = ?, updated_at = ? WHERE profile_id = ?').bind(JSON.stringify(s), ver + 1, now, p.id));
    }
  }
  writes.push(c.db.prepare('INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES (?, ?, ?, ?)').bind(FLAG, JSON.stringify({ at: now, cleaned }), now + 3650 * DAY, now + 3650 * DAY));
  await c.db.batch(writes);
  return { cleaned, profiles: writes.length - 1 };
}

// Cron: códigos y visitas vencidos (tablas chicas; solo si hay algo que borrar)
export async function famCleanup(c) {
  const now = Date.now();
  await c.db.batch([
    c.db.prepare('DELETE FROM fam_codes WHERE expires < ?').bind(now - DAY),
    c.db.prepare('DELETE FROM fam_visits WHERE until < ?').bind(now),
    c.db.prepare('DELETE FROM fam_tries WHERE until < ?').bind(now),
    // Lo aprendido de un equipo sin familia que no se usa hace 6 meses (por la clave: solo lee esas filas)
    c.db.prepare("DELETE FROM fam_pstate WHERE profile_id >= 'dev:' AND profile_id < 'dev;' AND updated_at < ?").bind(now - 180 * DAY),
  ]);
  const r = await famUndoAdopt(c).catch((e) => ({ error: e.message }));
  if (r) console.log('[familias] copiado al unirse, quitado', JSON.stringify(r));
}
