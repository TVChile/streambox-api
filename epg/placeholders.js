// Imágenes de RELLENO de la guía (pedido del usuario, 11-11, con foto: CHV Contigo mostraba un fondo oscuro con el
// logo «zapping» en vez de la foto de «Mi Familia Chilena»). EPGCL guarda para muchos programas, con el nombre del
// programa, una imagen genérica: un degradado oscuro con un logo al centro (cada una es un archivo distinto, así que
// no se reconoce por la dirección ni por el contenido exacto). Se reconoce por su forma: oscura y SIN NINGÚN
// detalle fuera del centro. Las fotos de programas, aunque sean carteles con texto, tienen detalle (medido: las
// reales dan ≥ 11; el relleno, ≤ 2) o son claras («El menú de Chile» sobre fondo crema se queda).
//
// Cómo: ffmpeg baja la imagen y la deja en 64x36 en gris (2 KB en memoria). Solo se revisan las imágenes de los
// canales que usa la app y cada imagen UNA vez: el resultado se guarda en /epg/placeholders-state.json (se publica
// con la web y se relee en la vuelta siguiente, como el estado de los maratones). Sin ffmpeg no se quita nada.
// Consumo (REGLA 1): corre en GitHub Actions; 0 Worker, 0 D1, 0 peticiones de la app.

import { spawn } from 'node:child_process';
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';

const STATE = 'placeholders-state.json';
const WEB_URL = 'https://tvchile.pages.dev';

// 29-11 (pedido del usuario con foto: El Gourmet «Especial Día de muertos» mostraba el relleno de «zapping»; «esa imagen
// no debe aparecer nunca»): se revisan las imágenes de TODAS las fuentes, no solo las de EPGCL. Cada imagen una sola vez
// (queda en el estado); como mucho MAX_NEW nuevas por vuelta para no alargar la primera.
const CHECKED = /^https?:\/\//;
const MAX_NEW = 2500;

function gray64(url) {
  return new Promise((ok) => {
    let p;
    try { p = spawn('ffmpeg', ['-v', 'error', '-i', url, '-vf', 'scale=64:36,format=gray', '-f', 'rawvideo', '-'], { stdio: ['ignore', 'pipe', 'ignore'] }); }
    catch { ok(null); return; }
    const parts = [];
    const t = setTimeout(() => p.kill('SIGKILL'), 20000);
    p.stdout.on('data', (d) => parts.push(d));
    p.on('error', () => { clearTimeout(t); ok(null); });
    p.on('close', () => { clearTimeout(t); const b = Buffer.concat(parts); ok(b.length === 64 * 36 ? b : null); });
  });
}

// true si es relleno: oscura (brillo medio < 70 de 255) y sin detalle fuera del centro (variación media < 3)
export function isPlaceholder(px) {
  let det = 0; let n = 0; let sum = 0;
  for (let y = 0; y < 36; y++) for (let x = 0; x < 64; x++) {
    const v = px[y * 64 + x]; sum += v;
    if (x === 63 || y === 35 || (x >= 16 && x < 48 && y >= 10 && y < 26)) continue;
    det += Math.abs(px[y * 64 + x + 1] - v) + Math.abs(px[(y + 1) * 64 + x] - v); n++;
  }
  return sum / (64 * 36) < 70 && det / n < 3;
}

async function loadState(outDir) {
  const local = join(outDir, STATE);
  try { if (existsSync(local)) return JSON.parse(readFileSync(local, 'utf8')); } catch { /* sigue */ }
  try { const r = await fetch(`${WEB_URL}/epg/${STATE}`); if (r.ok) return await r.json(); } catch { /* primera vez */ }
  return {};
}

// Quita (image = null) las imágenes de relleno de las parrillas dadas. Devuelve cuántos programas quedaron sin ella.
export async function dropPlaceholders(grids, outDir) {
  const ok = await new Promise((r) => { const p = spawn('ffmpeg', ['-version'], { stdio: 'ignore' }); p.on('error', () => r(false)); p.on('close', (c) => r(c === 0)); });
  if (!ok) { console.error('[epg] sin ffmpeg: no se revisan las imágenes de relleno'); return 0; }
  const state = await loadState(outDir); // url → 1 (relleno) | 0 (foto real)
  const urls = [...new Set(grids.flatMap((g) => Object.values(g).flat().map((p) => p.image)).filter((u) => u && CHECKED.test(u)))];
  const todo = urls.filter((u) => !(u in state)).slice(0, MAX_NEW);
  let i = 0;
  await Promise.all(Array.from({ length: 6 }, async () => {
    while (i < todo.length) {
      const u = todo[i++];
      const px = await gray64(u);
      if (px) state[u] = isPlaceholder(px) ? 1 : 0; // si no se pudo bajar, se reintenta en la próxima vuelta
    }
  }));
  let n = 0;
  for (const g of grids) for (const p of Object.values(g).flat()) if (p.image && state[p.image] === 1) { p.image = null; n++; }
  // Solo se guardan las que siguen en uso (el archivo no crece sin fin)
  const keep = Object.fromEntries(urls.filter((u) => u in state).map((u) => [u, state[u]]));
  try { writeFileSync(join(outDir, STATE), JSON.stringify(keep)); } catch { /* sin estado */ }
  console.log(`[epg] imágenes de relleno: ${todo.length} revisada(s) nuevas, ${n} programa(s) sin la imagen genérica`);
  return n;
}
