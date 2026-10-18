// Proxy de video firmado. Solo se usa si el CDN de la fuente no permite que el navegador
// lea el archivo (CORS), que es lo que necesita el motor de audio de la web.
// Coste: 1 petición al Worker por cada bloque que pide el navegador (4 MB desde el motor MKV; con <video>
// el navegador lo pide de corrido, pocas peticiones). También para videos http, que la web (https) no puede leer.
// Solo acepta URLs firmadas por esta API, para no ser un proxy abierto.
import { fetchReachable } from './health.js';

const keys = new WeakMap();

async function hmacKey(env) {
  if (keys.has(env)) return keys.get(env);
  const secret = env.MEDIA_SECRET || `media:${env.SOURCES || ''}`;
  const key = await crypto.subtle.importKey('raw', new TextEncoder().encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  keys.set(env, key);
  return key;
}

const b64url = (bytes) => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const fromB64url = (s) => atob(s.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(s.length / 4) * 4, '='));

async function sign(env, payload) {
  const sig = await crypto.subtle.sign('HMAC', await hmacKey(env), new TextEncoder().encode(payload));
  return b64url(new Uint8Array(sig)).slice(0, 32);
}

export async function mediaPath(env, url) {
  const payload = b64url(new TextEncoder().encode(url));
  return `/v1/media/${payload}/${await sign(env, payload)}`;
}

export async function proxyMedia(env, req, payload, sig, cors) {
  if ((await sign(env, payload)) !== sig) return new Response('Firma inválida', { status: 403, headers: cors });
  const url = new TextDecoder().decode(Uint8Array.from(fromB64url(payload), (ch) => ch.charCodeAt(0)));
  if (!/^https?:\/\//.test(url)) return new Response('URL inválida', { status: 400, headers: cors });

  const headers = { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36' };
  if (req.headers.get('range')) headers.Range = req.headers.get('range');
  const upstream = await fetchReachable(url, { headers }); // redirecciones a una IP: por sslip.io (health.js)

  const out = new Headers(cors);
  for (const h of ['content-type', 'content-length', 'content-range', 'accept-ranges', 'last-modified', 'etag']) {
    if (upstream.headers.get(h)) out.set(h, upstream.headers.get(h));
  }
  out.set('Access-Control-Expose-Headers', 'Content-Length, Content-Range, Accept-Ranges');
  out.set('Cache-Control', 'no-store');
  return new Response(upstream.body, { status: upstream.status, headers: out });
}
