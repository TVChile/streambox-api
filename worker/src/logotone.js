// Elegir el logo del título que SE VEA sobre el fondo oscuro de la app (21-11, pedido del usuario con foto de «El club
// del pie izquierdo»: el logo era negro y no se veía; «debe priorizar los blancos u otros colores menos el negro»;
// eligió que lo decida la API y, si todos son oscuros, que la app lo aclare).
//
// La primera vez que se arma la ficha de un título se miran sus logos de TMDB (logoChoices: latino → español → inglés →
// sin idioma) en el tamaño más chico (w92, unos pocos KB), de a uno y en orden, y se queda con el primero que no sea
// mayormente negro. Si todos lo son, el primero con la marca `logoDark` (la app lo aclara). La elección se guarda para
// siempre (kv `logopick<V>:<id>`): nunca se repite. Consumo: 1–4 subpeticiones a la CDN de imágenes de TMDB (no a su API)
// y 1 escritura, una sola vez en la vida de cada título; después 1 lectura al rearmar la ficha.

const FOREVER = 100 * 365 * 24 * 3600 * 1000;
const MAX_TRIES = 4;
// Más de la mitad de lo visible es negro o gris oscuro: no se ve sobre negro. (Con 40 % caía Spider-Man: Un nuevo
// día, rojo con un borde negro grueso, 42 %, que se ve bien; «El club del pie izquierdo» tiene 64 %)
const DARK_SHARE = 0.5;
// Versión de la elección: al cambiar el criterio se vuelve a elegir (kv logopick<V>, ficha logoPicked = V)
export const LOGO_V = 2;

/** La elección ya guardada (si sigue siendo uno de los candidatos); null si todavía no se eligió. 1 lectura. */
export async function savedLogo(c, id, candidates) {
  const list = (candidates || []).filter(Boolean);
  if (!list.length) return null;
  const saved = await c.cache.get(`logopick${LOGO_V}:${id}`).catch(() => null);
  return saved?.value?.url && list.includes(saved.value.url) ? saved.value : null;
}

/** Elige ahora (subpeticiones a la CDN de TMDB) y lo guarda para siempre. */
export async function pickLogo(c, id, candidates) {
  const list = (candidates || []).filter(Boolean);
  if (!list.length) return null;
  const key = `logopick${LOGO_V}:${id}`;
  let chosen = null;
  let checked = 0;
  for (const url of list.slice(0, MAX_TRIES)) {
    if (!/image\.tmdb\.org\/t\/p\/w\d+\//.test(url)) continue; // solo los de TMDB (tienen tamaño chico)
    const share = await darkShare(url.replace(/\/t\/p\/w\d+\//, '/t/p/w92/')).catch(() => null);
    if (share == null) continue; // no se pudo leer: no cuenta ni a favor ni en contra
    checked++;
    if (share <= DARK_SHARE) { chosen = { url, dark: false }; break; }
  }
  // Ninguno claro: el primero, marcado oscuro (si no se pudo mirar ninguno, el primero sin marca y sin guardar)
  if (!chosen) {
    if (!checked) return { url: list[0], dark: false };
    chosen = { url: list[0], dark: true };
  }
  await c.cache.set(key, chosen, FOREVER).catch(() => {});
  return chosen;
}

async function darkShare(url) {
  const r = await fetch(url, { signal: AbortSignal.timeout(4000) });
  if (!r.ok) return null;
  const img = await decodePng(new Uint8Array(await r.arrayBuffer()));
  return img ? darkShareOf(img) : null;
}

/** De lo visible (alfa ≥ 50 %), qué parte es negro o gris oscuro (los colores, aunque sean oscuros como el rojo, no). */
export function darkShareOf({ width, height, rgba }) {
  let seen = 0;
  let dark = 0;
  for (let i = 0; i < width * height * 4; i += 4) {
    if (rgba[i + 3] < 128) continue;
    const r = rgba[i], g = rgba[i + 1], b = rgba[i + 2];
    const lum = 0.299 * r + 0.587 * g + 0.114 * b;
    const sat = Math.max(r, g, b) - Math.min(r, g, b);
    seen++;
    if (lum < 55 || (lum < 90 && sat < 50)) dark++;
  }
  return seen ? dark / seen : 0;
}

// ---------- PNG mínimo (8 o 16 bits, sin entrelazado): lo justo para leer un logo chico ----------

async function inflate(bytes) {
  const ds = new DecompressionStream('deflate');
  const out = new Response(new Blob([bytes]).stream().pipeThrough(ds));
  return new Uint8Array(await out.arrayBuffer());
}

export async function decodePng(buf) {
  const sig = [137, 80, 78, 71, 13, 10, 26, 10];
  if (buf.length < 33 || sig.some((v, i) => buf[i] !== v)) return null;
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let pos = 8;
  let width = 0, height = 0, depth = 0, type = 0, interlace = 0;
  let palette = null, trns = null;
  const idat = [];
  while (pos + 8 <= buf.length) {
    const len = dv.getUint32(pos);
    const name = String.fromCharCode(buf[pos + 4], buf[pos + 5], buf[pos + 6], buf[pos + 7]);
    const data = buf.subarray(pos + 8, pos + 8 + len);
    if (name === 'IHDR') {
      width = dv.getUint32(pos + 8); height = dv.getUint32(pos + 12);
      depth = data[8]; type = data[9]; interlace = data[12];
    } else if (name === 'PLTE') palette = data;
    else if (name === 'tRNS') trns = data;
    else if (name === 'IDAT') idat.push(data);
    else if (name === 'IEND') break;
    pos += 12 + len;
  }
  if (!width || !height || interlace || width * height > 400000 || ![8, 16].includes(depth) && type !== 3) return null;
  const channels = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[type];
  if (!channels) return null;
  const all = new Uint8Array(idat.reduce((n, d) => n + d.length, 0));
  let o = 0;
  for (const d of idat) { all.set(d, o); o += d.length; }
  const raw = await inflate(all);
  const bitsPP = channels * depth;
  const bpp = Math.max(1, bitsPP >> 3); // bytes por pixel (para los filtros)
  const stride = Math.ceil((width * bitsPP) / 8);
  if (raw.length < (stride + 1) * height) return null;
  const cur = new Uint8Array(stride);
  const prev = new Uint8Array(stride);
  const rgba = new Uint8Array(width * height * 4);
  for (let y = 0; y < height; y++) {
    const f = raw[y * (stride + 1)];
    const line = raw.subarray(y * (stride + 1) + 1, (y + 1) * (stride + 1));
    for (let x = 0; x < stride; x++) {
      const a = x >= bpp ? cur[x - bpp] : 0;
      const b = prev[x];
      const cc = x >= bpp ? prev[x - bpp] : 0;
      let v = line[x];
      if (f === 1) v += a;
      else if (f === 2) v += b;
      else if (f === 3) v += (a + b) >> 1;
      else if (f === 4) { const p = a + b - cc; const pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - cc); v += pa <= pb && pa <= pc ? a : pb <= pc ? b : cc; }
      cur[x] = v & 255;
    }
    for (let x = 0; x < width; x++) {
      const i = (y * width + x) * 4;
      const s = (k) => (depth === 16 ? cur[(x * channels + k) * 2] : cur[x * channels + k]); // 16 bits: el byte alto
      if (type === 6) { rgba[i] = s(0); rgba[i + 1] = s(1); rgba[i + 2] = s(2); rgba[i + 3] = s(3); }
      else if (type === 2) { rgba[i] = s(0); rgba[i + 1] = s(1); rgba[i + 2] = s(2); rgba[i + 3] = 255; }
      else if (type === 4) { rgba[i] = rgba[i + 1] = rgba[i + 2] = s(0); rgba[i + 3] = s(1); }
      else if (type === 0) { rgba[i] = rgba[i + 1] = rgba[i + 2] = s(0); rgba[i + 3] = 255; }
      else {
        // Paleta (1, 2, 4 u 8 bits por pixel)
        const bit = x * depth;
        const idx = depth === 8 ? cur[x] : (cur[bit >> 3] >> (8 - depth - (bit & 7))) & ((1 << depth) - 1);
        if (!palette || idx * 3 + 2 >= palette.length) continue;
        rgba[i] = palette[idx * 3]; rgba[i + 1] = palette[idx * 3 + 1]; rgba[i + 2] = palette[idx * 3 + 2];
        rgba[i + 3] = trns && idx < trns.length ? trns[idx] : 255;
      }
    }
    prev.set(cur);
  }
  return { width, height, rgba };
}
