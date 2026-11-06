// Ayudas para limpiar las imágenes de la EPG: varias fuentes entregan imágenes que NO son del
// programa (su logo o un fondo genérico cuando el programa no tiene foto, o una dirección rota que
// da 404). Pedido del usuario (06-11): quitarlas; así, si otra fuente tiene la imagen real se usa
// esa, y si no, la app muestra la imagen o el logo del canal.
//
// Corre en GitHub Actions (build de la EPG), nunca en el Worker (REGLA 1). Cada imagen distinta se
// revisa una vez por vuelta del build, de a pocas a la vez.

import { createHash } from 'node:crypto';

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';

// Corre fn sobre items con como mucho 'n' a la vez
export async function pool(items, n, fn) {
  const out = new Array(items.length);
  let i = 0;
  const worker = async () => { while (i < items.length) { const k = i++; out[k] = await fn(items[k], k); } };
  await Promise.all(Array.from({ length: Math.min(n, items.length) }, worker));
  return out;
}

// Baja una imagen (o solo su cabecera con head=true) y devuelve { ok, type, size, etag, hash }.
export async function probe(url, { head = false } = {}) {
  try {
    const res = await fetch(url, { method: head ? 'HEAD' : 'GET', headers: { 'User-Agent': UA, Accept: 'image/*' } });
    const type = (res.headers.get('content-type') || '').split(';')[0].trim();
    const etag = res.headers.get('etag') || '';
    if (head) return { ok: res.ok && type.startsWith('image/'), type, size: Number(res.headers.get('content-length')) || 0, etag };
    const buf = Buffer.from(await res.arrayBuffer());
    return { ok: res.ok && type.startsWith('image/'), type, size: buf.length, etag, hash: createHash('md5').update(buf).digest('hex') };
  } catch (e) {
    return { ok: false, type: '', size: 0, etag: '', error: e.message };
  }
}

// Quita la imagen de los programas cuya imagen esté en 'bad' (Set de direcciones). Devuelve cuántas quitó.
export function dropImages(channels, bad) {
  let n = 0;
  for (const ch of channels) for (const list of Object.values(ch.grid)) for (const p of list) {
    if (p.image && bad.has(p.image)) { p.image = null; n++; }
  }
  return n;
}
