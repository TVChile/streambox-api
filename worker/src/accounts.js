import { sha1 } from './cache.js';
import { dbDown } from './dbguard.js';

// Estado compartido por la instancia (gratis) para no leer D1 en cada petición
const ids = new Map(); // url -> id
const failures = new Map(); // id -> fallos seguidos (solo memoria: no gasta escrituras)
const rateLeft = new Map(); // id -> { remaining, until }: peticiones que informa la fuente (memoria)
let states = { at: 0, rows: new Map() };
const STATES_MEMO_MS = 15000;
// Si una cuenta vuelve a avisar límite poco después de salir de una pausa, la fuente sigue limitada
// y reintentar la castiga más: cada repetición dobla la pausa (5, 10, 20, 40… min), hasta 6 h.
const REPEAT_WINDOW_MS = 30 * 60 * 1000;
const MAX_PAUSE_MS = 6 * 3600 * 1000;

export async function fetchJson(url, timeoutMs) {
  const res = await fetch(url, { signal: AbortSignal.timeout(timeoutMs), headers: { Accept: 'application/json' } });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

// Una cuenta = una URL de manifest de un addon (con su token)
class Account {
  constructor(c, def, manifest, state) {
    this.c = c;
    this.id = def.id;
    this.index = def.index;
    this.label = def.label;
    this.latinoOnly = Boolean(def.latinoOnly);
    this.playOnly = Boolean(def.playOnly);
    this.baseUrl = def.url.replace(/\/manifest\.json$/, '');
    this.manifest = manifest;
    this.pausedUntil = state?.paused_until || 0;
    this.strikes = state?.failures || 0; // límites seguidos (columna failures de D1)
    this.lastError = state?.last_error || null;
  }

  get name() {
    return `${this.manifest?.name || 'Fuente'} · ${this.label || `cuenta ${this.index + 1}`}`;
  }

  // Peticiones que le quedan según la fuente (Infinity si no informa o ya pasó su ventana)
  get remaining() {
    const r = rateLeft.get(this.id);
    return r && Date.now() < r.until ? r.remaining : Infinity;
  }

  get available() {
    return Boolean(this.manifest) && Date.now() >= this.pausedUntil;
  }

  // Pausa la cuenta hasta resetAt (o más, si el límite se repite). Escribe solo si el estado cambia.
  limit(resetAt, reason) {
    if (resetAt <= this.pausedUntil) return;
    const now = Date.now();
    this.strikes = this.pausedUntil && now - this.pausedUntil < REPEAT_WINDOW_MS ? this.strikes + 1 : 0;
    resetAt = Math.max(resetAt, now + Math.min(MAX_PAUSE_MS, this.c.cfg.limitMinPause * 2 ** this.strikes));
    this.pausedUntil = resetAt;
    this.lastError = reason;
    this.save();
    console.warn(`[fuentes] ${this.name} en pausa ${Math.round((resetAt - now) / 1000)}s (vez ${this.strikes + 1}): ${reason}`);
  }

  // Fallos de red o lentitud (no es un límite de la cuenta): pausa corta y fija, sin ir duplicándola. Una
  // fuente lenta un rato no debe quedar fuera por horas (sus títulos saldrían sin enlaces)
  cooldown(ms, reason) {
    const until = Date.now() + ms;
    if (until <= this.pausedUntil) return;
    this.pausedUntil = until;
    this.lastError = reason;
    this.save();
    console.warn(`[fuentes] ${this.name} en pausa ${Math.round(ms / 1000)}s: ${reason}`);
  }

  // La cuenta volvió a reproducir: se olvida la pausa anterior y los límites seguidos
  // (1 escritura, solo la primera vez tras una pausa)
  recovered() {
    if (!this.strikes && !this.pausedUntil) return;
    this.strikes = 0;
    this.pausedUntil = 0;
    this.save();
  }

  save() {
    states.rows.set(this.id, { id: this.id, paused_until: this.pausedUntil, failures: this.strikes, last_error: this.lastError });
    this.c.ctx.waitUntil(
      this.c.db
        .prepare('INSERT OR REPLACE INTO accounts (id, paused_until, failures, last_error) VALUES (?, ?, ?, ?)')
        .bind(this.id, this.pausedUntil, this.strikes, this.lastError)
        .run()
        .catch(() => {}),
    );
  }

  // Frena antes de agotar el límite de peticiones que informa la fuente
  watchRateLimit(headers) {
    const raw = headers.get('ratelimit-remaining') ?? headers.get('x-ratelimit-remaining');
    if (raw === null) return;
    const remaining = Number(raw);
    // Lo que queda, para que tareas de fondo (verify.js) no se coman el cupo que necesitan los play
    const resetRaw = Number(headers.get('ratelimit-reset') ?? headers.get('x-ratelimit-reset'));
    rateLeft.set(this.id, { remaining, until: resetRaw > 1e9 ? resetRaw * 1000 : Date.now() + (resetRaw > 0 ? resetRaw * 1000 : 60000) });
    if (!Number.isFinite(remaining) || remaining > this.c.cfg.rateLimitReserve) return;
    const reset = Number(headers.get('ratelimit-reset') ?? headers.get('x-ratelimit-reset'));
    const resetAt = reset > 1e9 ? reset * 1000 : Date.now() + (reset > 0 ? reset * 1000 : 60000);
    this.limit(resetAt, `quedan ${remaining} peticiones`);
  }

  async request(path, timeoutMs = this.c.cfg.sourceTimeoutMs) {
    if (!this.available) throw new Error('cuenta en pausa o sin manifest');
    const { cfg } = this.c;
    try {
      const res = await fetch(`${this.baseUrl}${path}`, {
        signal: AbortSignal.timeout(timeoutMs),
        headers: { Accept: 'application/json' },
      });
      this.watchRateLimit(res.headers);
      if (res.status === 429) {
        this.limit(Date.now() + (Number(res.headers.get('retry-after')) * 1000 || cfg.limitCooldown), 'HTTP 429');
        throw new Error('HTTP 429');
      }
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data = await res.json();
      failures.delete(this.id);
      return data;
    } catch (err) {
      // Tope de subpeticiones de esta invocación del Worker: es nuestro, no de la fuente (no la pausa)
      if (/too many subrequests/i.test(err.message)) throw err;
      const n = (failures.get(this.id) || 0) + 1;
      failures.set(this.id, n);
      if (n >= cfg.sourceMaxFailures) {
        failures.delete(this.id);
        this.cooldown(cfg.sourceCooldown, `fallos seguidos: ${err.message}`);
      }
      throw err;
    }
  }

  status() {
    return {
      account: this.label || `cuenta ${this.index + 1}`,
      loaded: Boolean(this.manifest),
      paused: Date.now() < this.pausedUntil,
      pausedForSeconds: Math.max(0, Math.round((this.pausedUntil - Date.now()) / 1000)),
      lastError: this.lastError,
      // Solo el servidor (nunca la ruta: lleva el token de la cuenta), para saber contra qué falla
      host: (() => { try { return new URL(this.baseUrl).host; } catch { return null; } })(),
    };
  }
}

// Todas las cuentas del mismo addon: se turnan y, si una falla o está en pausa, se usa otra
class Pool {
  constructor(id) {
    this.id = id;
    this.accounts = [];
  }

  get manifest() {
    return this.accounts.find((a) => a.manifest)?.manifest || null;
  }

  get name() {
    return this.manifest?.name || this.id;
  }

  get available() {
    return this.accounts.some((a) => a.available);
  }

  // Fuente marcada "+latino" (config.js): solo sus enlaces latinos
  get latinoOnly() {
    return this.accounts.some((a) => a.latinoOnly);
  }

  // Fuente marcada "+play" (config.js): solo al reproducir, nunca para mostrar títulos
  get playOnly() {
    return this.accounts.some((a) => a.playOnly);
  }

  supports(resource, type, id) {
    const m = this.manifest;
    if (!m) return false;
    const res = (m.resources || []).find((r) => (typeof r === 'string' ? r : r.name) === resource);
    if (!res) return false;
    const types = (typeof res === 'object' && res.types) || m.types || [];
    if (!types.includes(type)) return false;
    const prefixes = (typeof res === 'object' && res.idPrefixes) || m.idPrefixes;
    if (id && prefixes?.length) return prefixes.some((p) => id.startsWith(p));
    return true;
  }

  // Una cuenta a la vez, siempre en el mismo orden: se usa la primera hasta que llega a su límite y
  // recién entonces la siguiente. Repartir entre todas las desgastaba juntas (las 3 caían a la vez);
  // así las demás quedan enteras de reserva.
  rotation(exclude = new Set()) {
    return this.accounts.filter((a) => a.available && !exclude.has(a));
  }

  async request(path, exclude, timeoutMs) {
    let lastErr = new Error('todas las cuentas en pausa o caídas');
    for (const account of this.rotation(exclude)) {
      try {
        return { data: await account.request(path, timeoutMs), account };
      } catch (err) {
        lastErr = err;
      }
    }
    throw lastErr;
  }

  status() {
    return { id: this.id, name: this.name, available: this.available, accounts: this.accounts.map((a) => a.status()) };
  }
}

async function loadStates(db) {
  if (Date.now() - states.at < STATES_MEMO_MS) return states.rows;
  const { results } = await db.prepare('SELECT id, paused_until, failures, last_error FROM accounts').all().catch((e) => { if (dbDown()) return { results: [...states.rows.values()] }; throw e; });
  states = { at: Date.now(), rows: new Map(results.map((r) => [r.id, r])) };
  return states.rows;
}

// Construye los grupos de cuentas para esta petición (manifests y estados desde caché)
export function getPools(c) {
  if (c.pools) return Promise.resolve(c.pools);
  // Varios lo piden a la vez al empezar un play: se arma una sola vez
  return (c.poolsJob ||= buildPools(c).finally(() => (c.poolsJob = null)));
}

async function buildPools(c) {
  const defs = await Promise.all(
    c.cfg.sources.map(async (s) => {
      if (!ids.has(s.url)) ids.set(s.url, (await sha1(s.url)).slice(0, 12));
      return { ...s, id: ids.get(s.url) }; // index: posición en su secreto ("cuenta 2"…)
    }),
  );
  const rowsJob = loadStates(c.db); // a la vez que los manifests (29-12)
  rowsJob.catch(() => {});
  const accounts = await Promise.all(
    defs.map(async (d) => {
      const manifest = await c.cache
        .swr(`manifest:${d.id}`, c.cfg.manifestTtl, () => fetchJson(d.url, c.cfg.sourceTimeoutMs))
        .catch(() => null);
      return new Account(c, d, manifest, (await rowsJob).get(d.id));
    }),
  );
  const pools = [];
  for (const a of accounts) {
    if (!a.manifest) continue;
    const id = a.manifest.id || a.baseUrl;
    let pool = pools.find((p) => p.id === id);
    if (!pool) pools.push((pool = new Pool(id)));
    pool.accounts.push(a);
  }
  c.pools = pools;
  return pools;
}
