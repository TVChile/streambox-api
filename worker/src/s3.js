// Firma de peticiones S3 (AWS Signature V4) para buckets compatibles: Cloudflare R2, Backblaze B2 y cualquier
// otro con API S3. Sin librerías: WebCrypto del Worker. Lo usa mifuente.js para listar los archivos, configurar
// CORS, dar enlaces firmados de lectura (el bucket puede seguir privado) y de subida (por partes, desde la página).

const enc = new TextEncoder();
const hex = (buf) => [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
const sha256 = async (data) => hex(await crypto.subtle.digest('SHA-256', typeof data === 'string' ? enc.encode(data) : data));

async function hmac(key, msg) {
  const k = await crypto.subtle.importKey('raw', typeof key === 'string' ? enc.encode(key) : key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return crypto.subtle.sign('HMAC', k, enc.encode(msg));
}

// Codificación estricta de S3: todo menos A-Z a-z 0-9 - _ . ~ (y "/" en la ruta)
function uriEncode(s, keepSlash = false) {
  const out = encodeURIComponent(s).replace(/[!'()*]/g, (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`);
  return keepSlash ? out.replace(/%2F/g, '/') : out;
}

// Endpoint, región y tipo a partir de lo que pega el usuario ("https://<cuenta>.r2.cloudflarestorage.com",
// "s3.us-west-004.backblazeb2.com"…). La región de R2 es "auto"; la de B2 va en el nombre del servidor.
export function parseEndpoint(raw, region) {
  const u = new URL(/^https?:\/\//i.test(raw) ? raw : `https://${raw}`);
  if (u.protocol !== 'https:') throw new Error('El endpoint debe ser https');
  const host = u.host.toLowerCase();
  const b2 = /^s3\.([\w-]+)\.backblazeb2\.com$/.exec(host);
  const kind = /\.r2\.cloudflarestorage\.com$/.test(host) ? 'r2' : b2 ? 'b2' : 's3';
  return { host, kind, region: region || (kind === 'r2' ? 'auto' : b2 ? b2[1] : 'us-east-1') };
}

// Ruta del objeto en estilo "path" (https://host/bucket/archivo): funciona igual en R2 y B2
const objectPath = (b, key = '') => `/${uriEncode(b.bucket)}${key ? `/${uriEncode(key, true)}` : ''}`;

const scope = (b, day) => `${day}/${b.region}/s3/aws4_request`;

async function signingKey(b, day) {
  let k = await hmac(`AWS4${b.secret}`, day);
  k = await hmac(k, b.region);
  k = await hmac(k, 's3');
  return hmac(k, 'aws4_request');
}

const canonicalQuery = (params) =>
  Object.entries(params)
    .map(([k, v]) => [uriEncode(k), uriEncode(String(v))])
    .sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : a[1] < b[1] ? -1 : 1))
    .map(([k, v]) => `${k}=${v}`)
    .join('&');

const amzDate = (ms) => new Date(ms).toISOString().replace(/[-:]/g, '').replace(/\.\d+/, '');

// Enlace firmado para leer un archivo (GET y Range). La fecha se redondea a WINDOW: dentro de esa ventana el
// enlace es siempre el mismo, así la verificación en caché (health.js, por URL) y el navegador lo reutilizan.
// Vale al menos VALID - WINDOW (1 día) desde que se entrega.
const WINDOW = 24 * 3600;
const VALID = 2 * 24 * 3600; // S3 permite hasta 7 días
export async function presignGet(b, key, now = Date.now()) {
  const t = Math.floor(now / 1000 / WINDOW) * WINDOW * 1000;
  return presign(b, 'GET', key, {}, VALID, t);
}

// Enlace firmado genérico (método, archivo, parámetros extra). kd: llave del día ya calculada (para firmar muchos
// trozos de una subida sin repetir las 4 HMAC)
async function presign(b, method, key, extra, expires, t, kd) {
  const date = amzDate(t);
  const day = date.slice(0, 8);
  const path = objectPath(b, key);
  const params = {
    ...extra,
    'X-Amz-Algorithm': 'AWS4-HMAC-SHA256',
    'X-Amz-Credential': `${b.keyId}/${scope(b, day)}`,
    'X-Amz-Date': date,
    'X-Amz-Expires': expires,
    'X-Amz-SignedHeaders': 'host',
  };
  const query = canonicalQuery(params);
  const request = [method, path, query, `host:${b.host}\n`, 'host', 'UNSIGNED-PAYLOAD'].join('\n');
  const toSign = ['AWS4-HMAC-SHA256', date, scope(b, day), await sha256(request)].join('\n');
  const signature = hex(await hmac(kd || (await signingKey(b, day)), toSign));
  return `https://${b.host}${path}?${query}&X-Amz-Signature=${signature}`;
}

// ---------- Subir videos desde el navegador (por partes) ----------
// El video va del navegador DIRECTO al bucket con enlaces firmados (regla 13b: nunca pasa por la API). La API solo
// abre la subida (1 subpetición), firma los enlaces de cada parte (0 subpeticiones) y la cierra (1 subpetición).
// Por partes: aguanta archivos de muchos GB, cortes de red (se reintenta solo la parte) y avanza en paralelo.

export async function createMultipart(b, key, contentType) {
  const res = await s3Fetch(b, 'POST', { key, query: { uploads: '' }, headers: contentType ? { 'content-type': contentType } : {} });
  if (!res.ok) throw new Error(await s3Error(res));
  const id = tag(await res.text(), 'UploadId');
  if (!id) throw new Error('El bucket no abrió la subida');
  return id;
}

// Enlaces firmados (PUT) de las partes from..to. Valen 6 h: si la subida dura más, la página pide otros
const PART_URL_VALID = 6 * 3600;
export async function presignParts(b, key, uploadId, from, to) {
  const t = Date.now();
  const kd = await signingKey(b, amzDate(t).slice(0, 8));
  const out = [];
  for (let n = from; n <= to; n++) out.push(await presign(b, 'PUT', key, { partNumber: n, uploadId }, PART_URL_VALID, t, kd));
  return out;
}

// ¿El bucket recibe de verdad? Manda 4 bytes como parte 1 (la parte 1 real la reemplaza después). Un bucket que llegó a su
// tope abre la subida pero rechaza las partes, y corta la conexión a mitad («Broken pipe» en la app, 27-12). null = recibe
export async function probePart(b, key, uploadId) {
  const res = await s3Fetch(b, 'PUT', { key, query: { partNumber: 1, uploadId }, body: 'test' });
  if (res.ok) return null;
  const text = await res.text().catch(() => '');
  return { full: /cap exceeded|quota|insufficient|storage limit/i.test(text), message: tag(text, 'Message') || `HTTP ${res.status}` };
}

export async function completeMultipart(b, key, uploadId, parts) {
  const xmlEsc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  const body = `<CompleteMultipartUpload>${parts.map(([n, etag]) => `<Part><PartNumber>${n}</PartNumber><ETag>${xmlEsc(etag)}</ETag></Part>`).join('')}</CompleteMultipartUpload>`;
  const res = await s3Fetch(b, 'POST', { key, query: { uploadId }, body, headers: { 'content-type': 'application/xml' }, timeoutMs: 25000 });
  const text = await res.text().catch(() => '');
  // S3 puede responder 200 con un <Error> dentro
  if (!res.ok || /<Error>/.test(text)) throw new Error(`El bucket no pudo juntar las partes: ${tag(text, 'Code') || `HTTP ${res.status}`}`);
  return true;
}

export async function abortMultipart(b, key, uploadId) {
  const res = await s3Fetch(b, 'DELETE', { key, query: { uploadId } });
  return res.ok || res.status === 404;
}

export async function deleteObject(b, key) {
  const res = await s3Fetch(b, 'DELETE', { key });
  if (!res.ok && res.status !== 404) throw new Error(await s3Error(res));
  return true;
}

// Petición firmada en cabeceras (listar, CORS). 1 subpetición.
export async function s3Fetch(b, method, { key = '', query = {}, body = '', headers = {}, timeoutMs = 10000 } = {}) {
  const date = amzDate(Date.now());
  const day = date.slice(0, 8);
  const path = objectPath(b, key);
  const payloadHash = await sha256(body);
  const all = { host: b.host, 'x-amz-content-sha256': payloadHash, 'x-amz-date': date, ...Object.fromEntries(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), v])) };
  const names = Object.keys(all).sort();
  const qs = canonicalQuery(query);
  const request = [method, path, qs, names.map((n) => `${n}:${String(all[n]).trim()}\n`).join(''), names.join(';'), payloadHash].join('\n');
  const toSign = ['AWS4-HMAC-SHA256', date, scope(b, day), await sha256(request)].join('\n');
  const signature = hex(await hmac(await signingKey(b, day), toSign));
  const { host, ...send } = all;
  send.authorization = `AWS4-HMAC-SHA256 Credential=${b.keyId}/${scope(b, day)}, SignedHeaders=${names.join(';')}, Signature=${signature}`;
  return fetch(`https://${b.host}${path}${qs ? `?${qs}` : ''}`, { method, headers: send, body: body || undefined, signal: AbortSignal.timeout(timeoutMs) });
}

const xmlText = (s) => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, '&');
const tag = (xml, name) => {
  const m = new RegExp(`<${name}>([\\s\\S]*?)</${name}>`).exec(xml);
  return m ? xmlText(m[1]) : null;
};

// Mensaje de error de S3 (<Code> y <Message>) en palabras simples
async function s3Error(res) {
  const text = await res.text().catch(() => '');
  const code = tag(text, 'Code');
  const msg = tag(text, 'Message');
  if (res.status === 403 || /AccessDenied|SignatureDoesNotMatch|InvalidAccessKeyId|Unauthorized/i.test(code || '')) {
    return `El bucket rechazó las claves (${code || res.status}): revisa el Key ID, el secreto y que tengan permiso sobre ese bucket`;
  }
  if (res.status === 404 || code === 'NoSuchBucket') return 'No existe un bucket con ese nombre en ese endpoint';
  return `Error del bucket: ${code || `HTTP ${res.status}`}${msg ? ` (${msg.slice(0, 120)})` : ''}`;
}

// Una página de archivos del bucket (hasta 1000). 1 subpetición.
export async function listObjects(b, { token, prefix } = {}) {
  const query = { 'list-type': 2, 'max-keys': 1000 };
  if (token) query['continuation-token'] = token;
  if (prefix) query.prefix = prefix;
  const res = await s3Fetch(b, 'GET', { query });
  if (!res.ok) throw new Error(await s3Error(res));
  const xml = await res.text();
  const files = [...xml.matchAll(/<Contents>([\s\S]*?)<\/Contents>/g)].map((m) => ({ path: tag(m[1], 'Key'), size: Number(tag(m[1], 'Size')) || 0 }));
  return { files, next: tag(xml, 'IsTruncated') === 'true' ? tag(xml, 'NextContinuationToken') : null };
}

// CORS del bucket: que la web pueda leer el video directo (con Range), sin pasar por el proxy de la API (caro,
// regla 13b). 1 subpetición. R2 lo acepta por S3; si un proveedor no, la web muestra cómo ponerlo a mano.
export async function setCors(b, origins) {
  const rule = [
    ...origins.map((o) => `<AllowedOrigin>${o}</AllowedOrigin>`),
    // PUT: subir videos desde la página /mifuente (por partes; el navegador lee el ETag de cada una)
    '<AllowedMethod>GET</AllowedMethod><AllowedMethod>HEAD</AllowedMethod><AllowedMethod>PUT</AllowedMethod><AllowedHeader>*</AllowedHeader>',
    ...['Content-Length', 'Content-Range', 'Content-Type', 'Accept-Ranges', 'ETag'].map((h) => `<ExposeHeader>${h}</ExposeHeader>`),
    '<MaxAgeSeconds>86400</MaxAgeSeconds>',
  ].join('');
  const body = `<CORSConfiguration xmlns="http://s3.amazonaws.com/doc/2006-03-01/"><CORSRule>${rule}</CORSRule></CORSConfiguration>`;
  const md5 = btoa(String.fromCharCode(...new Uint8Array(await crypto.subtle.digest('MD5', enc.encode(body)))));
  const res = await s3Fetch(b, 'PUT', { query: { cors: '' }, body, headers: { 'content-md5': md5, 'content-type': 'application/xml' } });
  if (!res.ok) throw new Error(await s3Error(res));
  return true;
}
