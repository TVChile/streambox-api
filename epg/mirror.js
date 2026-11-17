// Copias de las imágenes de la guía y de los logos de los canales en Cloudflare Pages (pedido del usuario, 17-11:
// «que en lugar de depender de un servidor tercero, Cloudflare lo guarde y entregue lo más rápido posible»).
//
// Cada imagen de un programa (de los canales que usa la app) se baja UNA vez de su servidor (mi.tv, Movistar por
// http, reportv…), se achica a lo más 960x540 sin recortar y se guarda en WebP (~30–60 KB, antes 100–300 KB) en
// public/app/epg/img/<huella>.webp; la guía apunta a esa copia (https://tvchile.pages.dev/epg/img/…). Los logos por
// dirección de los canales de /tv van igual a public/app/epg/logo/<huella>.webp (con transparencia, a lo más 512 px
// por lado). La huella es el SHA-1 de la dirección original (16 letras): la app la calcula igual (tv/LogoMirror.kt) y
// si la copia aún no existe usa la dirección original.
//
// Las copias ya hechas no se vuelven a hacer: GitHub Actions guarda la carpeta entre vueltas (actions/cache) y, si
// falta, se baja la copia ya publicada en Pages. Solo se publican las que se usan: las viejas desaparecen solas.
// Sin ffmpeg (no se instaló) se deja todo con sus direcciones originales.
// Consumo (REGLA 1): corre en GitHub Actions; 0 Worker, 0 D1. A cada servidor de imágenes, 1 pedido por imagen nueva.

import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const WEB_URL = process.env.WEB_URL || 'https://tvchile.pages.dev';
const PARALLEL = 12;

export const hashOf = (url) => createHash('sha1').update(url).digest('hex').slice(0, 16);

function ffmpeg(args, ms) {
  return new Promise((ok) => {
    let p;
    try { p = spawn('ffmpeg', ['-v', 'error', '-y', ...args], { stdio: ['ignore', 'ignore', 'ignore'] }); } catch { ok(false); return; }
    const t = setTimeout(() => p.kill('SIGKILL'), ms);
    p.on('error', () => { clearTimeout(t); ok(false); });
    p.on('close', (c) => { clearTimeout(t); ok(c === 0); });
  });
}

const hasFfmpeg = () => new Promise((r) => { const p = spawn('ffmpeg', ['-version'], { stdio: 'ignore' }); p.on('error', () => r(false)); p.on('close', (c) => r(c === 0)); });

// La copia ya publicada en Pages (si una vuelta anterior la hizo y la caché de GitHub no la trae)
async function fromPages(rel, file) {
  try {
    const r = await fetch(`${WEB_URL}/epg/${rel}`);
    // Pages responde la página de inicio (HTML, 200) a lo que no existe: solo vale si es una imagen
    if (!r.ok || !(r.headers.get('content-type') || '').startsWith('image/')) return false;
    const b = Buffer.from(await r.arrayBuffer());
    if (b.length < 100) return false;
    writeFileSync(file, b);
    return true;
  } catch { return false; }
}

// Wikipedia/Wikimedia rechaza (429) a quien no dice quién es («Mozilla/5.0» o el de Android): pide un nombre propio con
// una dirección de contacto (su política de User-Agent). Pasó con el logo de TVN (17-11: no se copiaba y en la app no
// salía). A los demás sitios se les sigue pidiendo como navegador, que es lo que ya funcionaba.
const WIKI_UA = 'TVChileGuia/1.0 (+https://tvchile.pages.dev/epg)';
export function agentFor(u) {
  return /^https?:\/\/([a-z0-9-]+\.)*(wikimedia|wikipedia)\.org\//i.test(u) ? WIKI_UA : 'Mozilla/5.0';
}

// Hace las copias que falten. kind 'img' (fotos) o 'logo' (con transparencia). Devuelve Map dirección → nombre.
async function mirrorAll(urls, dir, kind) {
  mkdirSync(dir, { recursive: true });
  const out = new Map();
  const todo = [];
  for (const u of urls) {
    const name = `${hashOf(u)}.webp`;
    if (existsSync(join(dir, name)) && statSync(join(dir, name)).size > 0) out.set(u, name);
    else todo.push([u, name]);
  }
  let made = 0; let reused = 0; let failed = 0;
  let i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < todo.length) {
      const [u, name] = todo[i++];
      const file = join(dir, name);
      if (await fromPages(`${kind}/${name}`, file)) { out.set(u, name); reused++; continue; }
      const vf = kind === 'logo'
        ? ['-vf', "scale='min(512,iw)':'min(512,ih)':force_original_aspect_ratio=decrease", '-pix_fmt', 'yuva420p', '-lossless', '1']
        : ['-vf', "scale='min(960,iw)':'min(540,ih)':force_original_aspect_ratio=decrease", '-quality', '72'];
      const ok = await ffmpeg(['-user_agent', agentFor(u), '-i', u, ...vf, '-frames:v', '1', '-c:v', 'libwebp', file], 25000);
      if (ok && existsSync(file) && statSync(file).size > 0) { out.set(u, name); made++; } else { rmSync(file, { force: true }); failed++; }
    }
  }));
  // Fuera las copias que ya no se usan (no se publican ni ocupan la caché)
  const keep = new Set(out.values());
  for (const f of readdirSync(dir)) if (!keep.has(f)) rmSync(join(dir, f), { force: true });
  console.log(`[epg] copias ${kind}: ${out.size} en uso (${made} nuevas, ${reused} de Pages, ${failed} sin poder copiar)`);
  return out;
}

// grids: parrillas de los canales de la app (se cambian las direcciones de sus imágenes por las copias).
// logos: direcciones de los logos de /tv (solo se copian; la app arma la dirección de la copia con la huella).
export async function mirrorImages(grids, logos, outDir) {
  if (!(await hasFfmpeg())) { console.error('[epg] sin ffmpeg: las imágenes quedan con sus direcciones originales'); return; }
  const urls = [...new Set(grids.flatMap((g) => Object.values(g).flat().map((p) => p.image)).filter((u) => /^https?:\/\//.test(u || '')))];
  const imgs = await mirrorAll(urls, join(outDir, 'img'), 'img');
  for (const g of grids) for (const p of Object.values(g).flat()) {
    const n = p.image && imgs.get(p.image);
    if (n) p.image = `${WEB_URL}/epg/img/${n}`;
  }
  // Sin la lista de canales (la API no respondió) no se tocan las copias de logos que ya hay
  if (logos.length) await mirrorAll([...new Set(logos.filter((u) => /^https?:\/\//.test(u || '')))], join(outDir, 'logo'), 'logo');
}
