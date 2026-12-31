import { dbDown } from './dbguard.js';
import { sha1 } from './cache.js';
import { parseMkvHeader } from './mkv-info.js';

// IPTV (paneles Xtream de Addon Latam): EXCLUIDOS, no cuentan como video reproducible (pedido del usuario,
// 19-10: muy inestables y lentos; 1 conexión por cuenta, 509 al volver, http por el proxy). Se reconocen por
// la dirección: IP directa, sslip.io (health.js la usa para las IP), servidores con "iptv" en el nombre
// (vod.xuperiptv.com, vod-r2.lioniptv.us…), /live/play/…, /movie|series/<usuario>/<clave>/<id>
const IPTV_RE = /^https?:\/\/(\d{1,3}(\.\d{1,3}){3}|[\w-]+\.sslip\.io|[^/]*iptv[^/]*)(:\d+)?\/|\/live\/play\/|\/(movie|series|live)\/[^/]+\/[^/]+\/\d+/i;
// Excepción pedida por el usuario (16-11): iptvperu.tv sí se acepta. Lo usa lacancha.tv para canales En Vivo con un
// m3u8 abierto (Wowza, sin usuario/clave ni token): no es un panel Xtream, solo cae en la regla por llevar "iptv" en
// el nombre. La excepción es solo por el nombre del host; los paneles con /live/play/ o /usuario/clave/id siguen fuera.
const IPTV_ALLOW = /(^|\.)iptvperu\.tv(:|\/|$)/i;
export const isIptv = (url) => { const u = String(url || ''); return !IPTV_ALLOW.test(u) && IPTV_RE.test(u); };

// Enlaces que usan cuentas AJENAS (11-11, pedido del usuario: nunca): agregadores que pasan sus propias cuentas de
// debrid (Latinobrid de AMOKIN) o una cuenta de Nuve+ que no es nuestra. Ninguna fuente los trae al play ni al catálogo
const FOREIGN_RE = /latinobrid\.|nuvehub\.|real-?debrid\.|premiumize\.|torbox\.|alldebrid\.|debrid-link\./i;
export const isForeignAccount = (url) => FOREIGN_RE.test(String(url || ''));

// Fuentes marcadas "+latino" en SOURCES_PUBLIC (p. ej. NoTorrent, que mezcla inglés, turco y castellano): solo
// cuentan sus enlaces latinos (REGLA 2: un título no aparece por un enlace sin latino)
const LATINO_RE = /🇲🇽|\blatino\b|\blat\b|es-419|\blatam\b/i;
export function streamAllowed(pool, s) {
  if (!s?.url || isIptv(s.url) || isForeignAccount(s.url)) return false;
  if (pool?.latinoOnly) return LATINO_RE.test(`${s.name || ''} ${s.title || ''} ${s.description || ''}`);
  return true;
}

const HEADER_BYTES = 65536; // lo que se lee al verificar (alcanza para el encabezado del MKV)

const VIDEO_TYPES = [
  'video/',
  'application/octet-stream',
  'application/vnd.apple.mpegurl',
  'application/x-mpegurl',
  'audio/mpegurl',
  'application/dash+xml',
  'binary/octet-stream',
];

// Rutas típicas de videos de aviso / límite / error
const DECOY_PATH = /\/(notice|notices|limit|limited|quota|blocked|banned|denied|error|errors|captcha|warning|aviso)(\/|\.|$)/i;
// Cabeceras propias que anuncian un límite (ej. X-Nuve-Play-Limit). Se excluyen los contadores X-RateLimit-*
const LIMIT_HEADER = /^x-(?!ratelimit)[\w-]*(limit|quota|blocked)/i;
const MAX_HOPS = 6;

// Cloudflare no deja a un Worker conectarse a una IP directa (error 1003), y muchos servidores IPTV redirigen
// a una (http://158.51.207.117/...). Con un nombre de sslip.io (DNS público: 158-51-207-117.sslip.io apunta a
// esa misma IP) la conexión sí se permite. Así se verifican y la web los ve por el proxy, como cualquier http.
export function reachable(url) {
  try {
    const u = new URL(url);
    if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(u.hostname)) return url;
    u.hostname = `${u.hostname.replace(/\./g, '-')}.sslip.io`;
    return u.href;
  } catch {
    return url;
  }
}

// fetch siguiendo redirecciones a mano, pasando por reachable() en cada salto
export async function fetchReachable(url, init = {}, maxHops = MAX_HOPS) {
  let current = reachable(url);
  for (let hop = 0; ; hop++) {
    const res = await fetch(current, { ...init, redirect: 'manual' });
    const loc = res.status >= 300 && res.status < 400 && res.headers.get('location');
    if (!loc || hop >= maxHops) return res;
    res.body?.cancel().catch(() => {});
    current = reachable(new URL(loc, current).href);
  }
}

const checking = new Map(); // url -> promesa: una sola verificación aunque la pidan varias peticiones
const noHttps = new Set(); // servidores que no aceptan https (memoria de la instancia: no se reintenta)

// Si el video quedó en http, se prueba la misma dirección en https (1 byte): desde la web, un http se
// bloquea y habría que pasarlo por el proxy (caro). Si responde con video, se entrega esa.
async function httpsVersion(url, headers) {
  const u = new URL(url);
  if (u.protocol !== 'http:' || noHttps.has(u.hostname)) return null;
  u.protocol = 'https:';
  if (u.port === '80' || u.port === '8080') u.port = '';
  try {
    const res = await fetch(u.href, { headers: { ...headers, Range: 'bytes=0-0' }, signal: AbortSignal.timeout(3000) });
    res.body?.cancel().catch(() => {});
    const type = (res.headers.get('content-type') || '').toLowerCase();
    if ((res.status === 200 || res.status === 206) && res.url.startsWith('https:') && VIDEO_TYPES.some((t) => type.startsWith(t))) return res.url;
    return null;
  } catch {
    noHttps.add(u.hostname); // sin https (conexión rechazada o sin respuesta)
    return null;
  }
}

function base64urlDecode(s) {
  const b64 = s.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(s.length / 4) * 4, '=');
  return atob(b64);
}

// Hasta cuándo dura el límite. Nunca menos de LIMIT_MIN_PAUSE: el límite de Nuve+ es una ventana
// que se renueva con cada intento, así que reintentar pronto lo alarga (y gasta reproducciones).
function findResetAt(cfg, res, location) {
  return Math.max(Date.now() + cfg.limitMinPause, rawResetAt(cfg, res, location));
}

function rawResetAt(cfg, res, location) {
  const now = Date.now();
  const retryAfter = Number(res.headers.get('retry-after'));
  if (retryAfter > 0) return now + retryAfter * 1000;
  const reset = Number(res.headers.get('ratelimit-reset') || res.headers.get('x-ratelimit-reset'));
  if (reset > 1e9) return reset * 1000;
  if (reset > 0) return now + reset * 1000;
  if (location) {
    try {
      const decoded = base64urlDecode(location.pathname.split('/').pop().replace(/\.\w+$/, ''));
      const ts = Number(/\b(1\d{9})\b/.exec(decoded)?.[1]);
      if (ts * 1000 > now && ts * 1000 < now + 24 * 3600 * 1000) return ts * 1000;
    } catch {
      // no era base64
    }
  }
  return now + cfg.limitCooldown;
}

const limitedResult = (cfg, reason, res, location) => ({
  ok: false,
  decoy: true,
  limited: true,
  reason,
  resetAt: findResetAt(cfg, res, location),
});

function totalSize(res) {
  const range = res.headers.get('content-range');
  const total = range && Number(range.split('/')[1]);
  if (total > 0) return total;
  if (res.status === 200) return Number(res.headers.get('content-length')) || null;
  return null;
}

// Verifica que el enlace da video real: sigue redirecciones a mano (para detectar avisos de límite),
// pide solo 4 KB y revisa tipo, tamaño y huella del archivo.
// quick (fuentes cuyos enlaces siempre funcionan salvo por el límite, como Nuve+): basta con lo que responde
// la fuente. Si no avisa límite y redirige a otro servidor, ese es el video: no se descarga nada de él.
// light (cosecha de enlaces fijos): pide 1 byte y revisa solo estado, tipo y tamaño.
async function probe(c, stream, titleKey, quick = false, light = false, playlists = false) {
  const { cfg, db } = c;
  const started = Date.now();
  const headers = {
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36',
    ...(stream.behaviorHints?.proxyHeaders?.request || {}),
    Range: light ? 'bytes=0-0' : `bytes=0-${HEADER_BYTES - 1}`,
  };
  const signal = AbortSignal.timeout(cfg.checkTimeoutMs);

  if (isIptv(stream.url)) return { ok: false, reason: 'IPTV (excluido)' };
  let url = reachable(stream.url);
  let res;
  for (let hop = 0; ; hop++) {
    res = await fetch(url, { headers, redirect: 'manual', signal });
    const limitHeader = [...res.headers.keys()].find((h) => LIMIT_HEADER.test(h));
    if (limitHeader) {
      res.body?.cancel().catch(() => {});
      const loc = res.headers.get('location');
      return limitedResult(cfg, `la fuente avisa límite (${limitHeader}: ${res.headers.get(limitHeader).slice(0, 40)})`, res, loc && new URL(loc, url));
    }
    if (res.status === 429 || res.headers.get('ratelimit-remaining') === '0') {
      res.body?.cancel().catch(() => {});
      return limitedResult(cfg, 'demasiadas peticiones a la fuente', res);
    }
    if (res.status >= 300 && res.status < 400 && res.headers.get('location')) {
      res.body?.cancel().catch(() => {});
      const next = new URL(res.headers.get('location'), url);
      if (DECOY_PATH.test(next.pathname)) return limitedResult(cfg, 'redirige a un video de aviso', res, next);
      if (quick && next.host !== new URL(stream.url).host) {
        return { ok: true, quick: true, latencyMs: Date.now() - started, contentType: null, finalUrl: next.href };
      }
      if (hop >= MAX_HOPS) return { ok: false, reason: 'demasiadas redirecciones' };
      // Redirige a un IPTV: excluido (no cuenta como reproducible)
      if (isIptv(next.href)) return { ok: false, reason: 'IPTV (excluido)' };
      url = reachable(next.href);
      continue;
    }
    break;
  }

  try {
    if (res.status !== 200 && res.status !== 206) return { ok: false, reason: `HTTP ${res.status}` };

    const type = (res.headers.get('content-type') || '').toLowerCase();
    const isPlaylist = /mpegurl/.test(type) || /\.m3u8(\?|$)/i.test(url);
    if (!isPlaylist && !VIDEO_TYPES.some((t) => type.startsWith(t))) {
      return { ok: false, reason: `contenido no es video (${type || 'sin tipo'})` };
    }
    if (light) {
      const size = totalSize(res);
      if (isPlaylist && playlists) return { ok: true, light: true, playlist: true, contentType: type, finalUrl: url, latencyMs: Date.now() - started };
      if (isPlaylist || (size && size < cfg.minVideoBytes)) return { ok: false, reason: 'no es un archivo de video completo' };
      return { ok: true, light: true, contentType: type, size, finalUrl: (await httpsVersion(url, headers)) || url, latencyMs: Date.now() - started };
    }

    // Se leen hasta 64 KB: alcanza para el encabezado del MKV (pistas, duración) en la misma petición
    const reader = res.body.getReader();
    const parts = [];
    let got = 0;
    while (got < HEADER_BYTES) {
      const { done, value: chunk } = await reader.read();
      if (done || !chunk) break;
      parts.push(chunk);
      got += chunk.length;
    }
    reader.cancel().catch(() => {});
    const value = new Uint8Array(Math.min(got, HEADER_BYTES));
    let o = 0;
    for (const part of parts) {
      const n = Math.min(part.length, value.length - o);
      value.set(part.subarray(0, n), o);
      o += n;
      if (o >= value.length) break;
    }
    if (value.length === 0) return { ok: false, reason: 'respuesta vacía' };

    if (isPlaylist) {
      if (!new TextDecoder().decode(value).trimStart().startsWith('#EXTM3U')) {
        return { ok: false, reason: 'playlist HLS inválida' };
      }
      return { ok: true, latencyMs: Date.now() - started, contentType: type, finalUrl: (await httpsVersion(url, headers)) || url };
    }

    // Una película o episodio real pesa cientos de MB; un aviso pesa muy poco
    const size = totalSize(res);
    if (size && size < cfg.minVideoBytes) {
      return { ok: false, decoy: true, reason: `archivo demasiado pequeño (${(size / 1048576).toFixed(1)} MB)` };
    }

    // Huella: el mismo archivo en títulos distintos es un señuelo
    const head = value.subarray(0, 4096);
    const buf = new Uint8Array(head.length + 20);
    buf.set(head);
    buf.set(new TextEncoder().encode(String(size).padEnd(20)), head.length);
    const fp = (await sha1(buf)).slice(0, 20);
    if (await isDecoyFp(db, fp)) return { ok: false, decoy: true, reason: 'video señuelo conocido' };
    if (titleKey) {
      // INSERT OR IGNORE: solo escribe la primera vez que se ve esa huella para ese título
      const [, count] = await db.batch([
        db.prepare('INSERT OR IGNORE INTO fingerprints (fp, title_key) VALUES (?, ?)').bind(fp, titleKey),
        db.prepare('SELECT COUNT(*) AS n FROM fingerprints WHERE fp = ?').bind(fp),
      ]);
      if (count.results[0].n >= 2) {
        await db.prepare('INSERT OR IGNORE INTO decoys (fp) VALUES (?)').bind(fp).run();
        return { ok: false, decoy: true, reason: 'mismo video en títulos distintos (señuelo)' };
      }
    }
    // Información del archivo para los clientes: pistas, duración y tasa de bits (para elegir calidad)
    const media = /matroska|x-mkv|octet-stream/.test(type) ? parseMkvHeader(value) : null;
    if (media?.durationSec && size) media.bitrateKbps = Math.round((size * 8) / media.durationSec / 1000);
    return { ok: true, latencyMs: Date.now() - started, contentType: type, size, finalUrl: (await httpsVersion(url, headers)) || url, fingerprint: fp, media };
  } finally {
    res.body?.cancel?.().catch(() => {});
  }
}

// Para la cosecha de enlaces fijos y la verificación: sin caché y sin gastar más que 1 byte del video.
// playlists: acepta HLS (se puede ver, pero no es un archivo fijo que guardar).
export function lightCheck(c, stream, { playlists = false } = {}) {
  // error: no se pudo saber (red, tiempo agotado): no significa que el enlace esté caído
  return probe(c, stream, null, false, true, playlists).catch((err) => ({ ok: false, error: true, reason: err.message }));
}

export async function isDecoyFp(db, fp) {
  if (!fp) return false;
  return Boolean(await db.prepare('SELECT 1 FROM decoys WHERE fp = ?').bind(fp).first().catch((e) => { if (dbDown()) return null; throw e; }));
}

// Verificación con caché. shouldRun se evalúa justo antes de verificar (ej. cuenta en pausa).
export async function checkStream(c, stream, { force = false, titleKey, shouldRun, quick = false } = {}) {
  if (!stream.url) return { ok: false, reason: 'sin enlace HTTP' };
  const key = `check:${(await sha1(stream.url)).slice(0, 24)}`;
  if (!force) {
    const cached = await c.cache.get(key);
    if (cached) return cached.value;
  }
  if (checking.has(key)) return checking.get(key);

  const job = (async () => {
    if (shouldRun && !shouldRun()) return { ok: false, skipped: true, reason: 'cuenta en pausa, no se verificó' };
    const result = await probe(c, stream, titleKey, quick).catch((err) => ({
      ok: false,
      reason: err.name === 'TimeoutError' ? 'tiempo de espera agotado' : err.message,
    }));
    result.checkedAt = Date.now();
    // Lo saltado o limitado no se guarda: se reintenta cuando la cuenta se libere
    if (!result.limited) {
      const ttl = result.ok ? c.cfg.checkCacheTtl : Math.min(c.cfg.checkCacheTtl, 120000);
      await c.cache.set(key, result, ttl).catch(() => {});
    }
    return result;
  })().finally(() => checking.delete(key));

  checking.set(key, job);
  return job;
}
