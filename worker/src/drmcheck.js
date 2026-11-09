// Endpoint administrativo para probar canales con DRM desde fuera de Chile.
// El contenedor del operador no ve los CDN chilenos (geo); el Worker sí puede alcanzarlos
// desde los nodos de Cloudflare. Lo usa el operador a mano, con INTERNAL_KEY (vía principal)
// o con un `admin_tokens.drmcheck` que la propia API se siembra (ver adminToken más abajo).
// Protegido también con lista blanca de hosts (CDN OTT latam conocidos): no es proxy abierto.
//
// POST /v1/internal/drmcheck
// Cabecera: x-internal-key: INTERNAL_KEY   (o)   x-admin-token: <token sembrado>
// Cuerpo: { url, headers?, maxBytes? }  (maxBytes por defecto 512 KiB, tope 2 MiB)
// Devuelve: { status, bodyB64, contentType, size } o { status, error }
//
// POST /v1/internal/admin-token  (requiere API_KEY)
// Si ya existe el token guardado, devuelve `{ exists: true }` SIN revelarlo (la sesión que lo
// perdió tiene que borrarlo manualmente desde D1 antes de pedir otro). Si no existe, genera un
// UUID aleatorio, lo guarda y lo devuelve UNA sola vez: `{ token }`.
//
// No gasta: no lee D1 salvo 1 SELECT por llamada a drmcheck; no escribe (REGLA 1).

const MAX_BYTES = 2 * 1024 * 1024;
const DEFAULT_MAX = 512 * 1024;
const TIMEOUT_MS = 8000;

// Sufijos de hosts permitidos: CDN conocidos de proveedores de TV en vivo latam.
const ALLOWED_SUFFIXES = [
  'mundogo.cl', 'gtd.cl', 'vtrplay.com', 'edzeta.cl', 'tustreaming.cl', 'arkeo.cl',
  'izzigo.tv', 'flow.com.ar', 'flow.com.py', 'cvattv.com.ar', 'solparaguay.qvixprimary.com',
  'aiv-cdn.net', 'amazonaws.com', 'akamaized.net', 'akamaihd.net', 'cloudfront.net',
  'boldmss.com', 'telefonica.com', 'telecentro.net.ar', 'rudo.video', 'dps.live',
  'mdstrm.com', 'bitel.com.pe', 'secure2.footprint.net', 'klowdtv.net', 'pop-app.live',
  'otteravision.com', 'dpsgo.com', 'cdnz.cl', 'streamlock.net', 'bozztv.com',
  'opencaster.com', 'blserver.cl', 'janusmedia.tv', 'dmcdn.net', 'amagi.tv',
  'ultrabase.net', 'mediainbox.net', 'enetres.net', 'jmp2.uk', 'wurl.tv',
];

function hostAllowed(host) {
  host = (host || '').toLowerCase();
  return ALLOWED_SUFFIXES.some((s) => host === s || host.endsWith('.' + s));
}

async function checkAuth(c, req) {
  const ik = c.env.INTERNAL_KEY;
  if (ik && req.headers.get('x-internal-key') === ik) return true;
  const at = req.headers.get('x-admin-token');
  if (!at || at.length < 16) return false;
  try {
    const row = await c.db.prepare('SELECT token FROM admin_tokens WHERE name = ?').bind('drmcheck').first();
    return !!row && row.token === at;
  } catch { return false; }
}

export async function drmCheck(c, req) {
  if (req.method !== 'POST') return json({ error: 'method_not_allowed' }, 405);
  if (!(await checkAuth(c, req))) return json({ error: 'unauthorized' }, 401);
  let body;
  try { body = await req.json(); } catch { return json({ error: 'bad_json' }, 400); }
  const url = body.url;
  if (!url || !/^https?:\/\//.test(url)) return json({ error: 'bad_url' }, 400);
  let host;
  try { host = new URL(url).hostname; } catch { return json({ error: 'bad_url' }, 400); }
  if (!hostAllowed(host)) return json({ error: 'host_not_allowed', host }, 403);
  const maxBytes = Math.min(Math.max(1, +body.maxBytes || DEFAULT_MAX), MAX_BYTES);
  const headers = { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36' };
  if (body.headers && typeof body.headers === 'object') {
    for (const [k, v] of Object.entries(body.headers)) {
      if (typeof v === 'string' && v.length < 1024) headers[k] = v;
    }
  }
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), TIMEOUT_MS);
  try {
    const r = await fetch(url, { headers, signal: ctl.signal, redirect: 'follow' });
    clearTimeout(timer);
    const ct = r.headers.get('content-type') || '';
    const reader = r.body?.getReader();
    const chunks = [];
    let total = 0;
    if (reader) {
      while (total < maxBytes) {
        const { value, done } = await reader.read();
        if (done) break;
        chunks.push(value);
        total += value.byteLength;
      }
      try { await reader.cancel(); } catch {}
    }
    const buf = new Uint8Array(total);
    let off = 0;
    for (const ch of chunks) {
      const take = Math.min(ch.byteLength, maxBytes - off);
      buf.set(ch.subarray(0, take), off);
      off += take;
      if (off >= maxBytes) break;
    }
    let bin = '';
    const BAT = 0x8000;
    for (let i = 0; i < off; i += BAT) {
      bin += String.fromCharCode(...buf.subarray(i, Math.min(i + BAT, off)));
    }
    return json({ status: r.status, contentType: ct, size: off, bodyB64: btoa(bin) });
  } catch (e) {
    clearTimeout(timer);
    return json({ error: e?.name || 'fetch_error', message: String(e?.message || '').slice(0, 200) }, 200);
  }
}

// Siembra del token admin. Requiere API_KEY. Si ya existe, no lo revela.
export async function adminToken(c, req) {
  if (req.method !== 'POST') return json({ error: 'method_not_allowed' }, 405);
  const apiKey = req.headers.get('x-api-key');
  if (!c.cfg.apiKey || apiKey !== c.cfg.apiKey) return json({ error: 'unauthorized' }, 401);
  const existing = await c.db.prepare('SELECT 1 FROM admin_tokens WHERE name = ?').bind('drmcheck').first();
  if (existing) return json({ exists: true });
  const token = crypto.randomUUID() + '-' + crypto.randomUUID();
  await c.db.prepare('INSERT INTO admin_tokens (name, token, created_at) VALUES (?, ?, ?)').bind('drmcheck', token, Math.floor(Date.now() / 1000)).run();
  return json({ token });
}

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), { status, headers: { 'Content-Type': 'application/json' } });
}
