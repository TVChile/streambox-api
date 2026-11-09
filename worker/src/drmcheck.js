// Endpoint administrativo para probar canales con DRM desde fuera de Chile.
// El contenedor del operador no ve los CDN chilenos (geo); el Worker sí puede alcanzarlos
// desde los nodos de Cloudflare. Solo lo usa el operador con INTERNAL_KEY, a mano, para
// armar la lista de canales buenos (0 subpeticiones si nadie llama; ~1 por canal probado).
//
// POST /v1/internal/drmcheck
// Cabecera x-internal-key: INTERNAL_KEY
// Cuerpo: { url, headers?, maxBytes? }  (maxBytes por defecto 512 KiB, tope 2 MiB)
// Devuelve: { status, bodyB64, contentType, size } o { status, error }
//
// No persiste nada. No lee D1. No entra a `saved_links`. Es una herramienta puntual.

const MAX_BYTES = 2 * 1024 * 1024;
const DEFAULT_MAX = 512 * 1024;
const TIMEOUT_MS = 8000;

export async function drmCheck(c, req) {
  if (req.method !== 'POST' || !c.env.INTERNAL_KEY || req.headers.get('x-internal-key') !== c.env.INTERNAL_KEY) {
    return new Response(JSON.stringify({ error: 'not_found' }), { status: 404 });
  }
  let body;
  try { body = await req.json(); } catch { return json({ error: 'bad_json' }, 400); }
  const url = body.url;
  if (!url || !/^https?:\/\//.test(url)) return json({ error: 'bad_url' }, 400);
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
    // Lee hasta maxBytes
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
    // base64 de buf
    let b64 = '';
    const BAT = 0x8000;
    for (let i = 0; i < off; i += BAT) {
      b64 += String.fromCharCode(...buf.subarray(i, Math.min(i + BAT, off)));
    }
    return json({ status: r.status, contentType: ct, size: off, bodyB64: btoa(b64) });
  } catch (e) {
    clearTimeout(timer);
    return json({ error: e?.name || 'fetch_error', message: String(e?.message || '').slice(0, 200) }, 200);
  }
}

function json(obj, status = 200) {
  return new Response(JSON.stringify(obj), { status, headers: { 'Content-Type': 'application/json' } });
}
