// Logos de los canales DENTRO de la APK (22-11, pedido del usuario: que los logos salgan al instante también la primera
// vez, recién instalada la app). Corre antes de compilar (npm run build:apk): lee la lista de canales de la API y deja
// en android/app/src/main/assets/logos/:
//   w/<id>_<versión>.png  el logo blanco (el mismo nombre que usa WhiteLogos en el equipo)
//   w/<id>_<versión>.svg  el mismo en vector, si lo tiene (07-12)
//   l/<huella>            el logo normal (huella = SHA-1 de su dirección, 16 letras, como LogoMirror.hash); de la copia
//                         liviana de Pages si existe, si no de la dirección original
// La app los usa solo si el equipo todavía no tiene ese logo; lo puesto en /tv sigue mandando: un logo cambiado tiene
// otra dirección (otra huella o versión) y se baja como siempre. Si la API no responde, quedan los que ya había.
// Consumo: 1 petición a la API y ~2 por canal (logos) por cada APK que se compila; 0 en el equipo.
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { join } from 'node:path';

const OUT = 'android/app/src/main/assets/logos';
const WEB = 'https://tvchile.pages.dev';
const MAX = 300 * 1024; // un logo más pesado que esto no entra (no vale la pena agrandar la APK)
// Sin pérdida (los mismos píxeles), más liviano: WebP sin pérdida y, el normal, a lo más 384 px por lado (la app lo
// muestra a lo más a ~340 px). Sin ffmpeg queda tal cual
const HAS_FFMPEG = spawnSync('ffmpeg', ['-version'], { stdio: 'ignore' }).status === 0;
function shrink(file, maxSide) {
  if (!HAS_FFMPEG) return;
  const out = `${file}.tmp.webp`;
  const vf = maxSide ? ['-vf', `scale='min(${maxSide},iw)':'min(${maxSide},ih)':force_original_aspect_ratio=decrease`] : [];
  const r = spawnSync('ffmpeg', ['-v', 'error', '-y', '-i', file, ...vf, '-c:v', 'libwebp', '-lossless', '1', '-compression_level', '6', out], { stdio: 'ignore', timeout: 30000 });
  if (r.status === 0 && existsSync(out) && statSync(out).size > 0 && statSync(out).size < statSync(file).size) writeFileSync(file, readFileSync(out));
  rmSync(out, { force: true });
}
const hash = (u) => createHash('sha1').update(u).digest('hex').slice(0, 16);
const ver = (u) => ((/[?&]v=([^&]+)/.exec(u) || [])[1] || '0').replace(/[^A-Za-z0-9]/g, '') || '0';

async function get(url, ms = 15000) {
  try {
    const r = await fetch(url, { headers: { 'User-Agent': 'Mozilla/5.0' }, signal: AbortSignal.timeout(ms) });
    if (!r.ok || !(r.headers.get('content-type') || '').startsWith('image/')) return null;
    const b = Buffer.from(await r.arrayBuffer());
    return b.length > 100 && b.length <= MAX ? b : null;
  } catch { return null; }
}

async function main() {
  let base, key;
  try {
    const cfg = await (await fetch(`${WEB}/config.js`, { signal: AbortSignal.timeout(15000) })).text();
    base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
    key = /API_KEY\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
  } catch {}
  if (!base || !key) { console.warn('[logos] sin config.js: quedan los logos que ya había'); return; }
  let channels;
  try {
    const r = await fetch(`${base}/v1/live?key=${encodeURIComponent(key)}`, { signal: AbortSignal.timeout(20000) });
    channels = (await r.json()).channels || [];
  } catch (err) { console.warn('[logos] sin lista de canales:', err.message); return; }
  if (!channels.length) { console.warn('[logos] lista vacía: quedan los logos que ya había'); return; }

  const wDir = join(OUT, 'w'), lDir = join(OUT, 'l');
  mkdirSync(wDir, { recursive: true }); mkdirSync(lDir, { recursive: true });
  const keepW = new Set(), keepL = new Set();
  let made = 0, failed = 0;
  let i = 0;
  await Promise.all(Array.from({ length: 8 }, async () => {
    while (i < channels.length) {
      const ch = channels[i++];
      if (ch.whiteLogo) {
        const name = `${ch.id}_${ver(ch.whiteLogo)}.png`;
        keepW.add(name);
        if (!existsSync(join(wDir, name))) {
          const u = new URL(ch.whiteLogo, base); u.searchParams.set('key', key);
          const b = await get(u.toString());
          if (b) { writeFileSync(join(wDir, name), b); shrink(join(wDir, name), 0); made++; } else { keepW.delete(name); failed++; }
        }
      }
      if (ch.whiteLogoSvg) {
        const name = `${ch.id}_${ver(ch.whiteLogoSvg)}.svg`;
        keepW.add(name);
        if (!existsSync(join(wDir, name))) {
          const u = new URL(ch.whiteLogoSvg, base); u.searchParams.set('key', key);
          const b = await get(u.toString());
          if (b) { writeFileSync(join(wDir, name), b); made++; } else { keepW.delete(name); failed++; }
        }
      }
      if (ch.logo && /^https?:\/\//.test(ch.logo)) {
        const h = hash(ch.logo);
        keepL.add(h);
        if (!existsSync(join(lDir, h))) {
          const mirrored = !ch.logo.includes('/v1/live/') && !ch.logo.startsWith(`${WEB}/`);
          const b = (mirrored && (await get(`${WEB}/epg/logo/${h}.webp`))) || (await get(ch.logo));
          if (b) { writeFileSync(join(lDir, h), b); shrink(join(lDir, h), 384); made++; } else { keepL.delete(h); failed++; }
        }
      }
    }
  }));
  // Fuera los de canales que ya no están o cambiaron de logo (no agrandan la APK)
  for (const f of readdirSync(wDir)) if (!keepW.has(f)) rmSync(join(wDir, f));
  for (const f of readdirSync(lDir)) if (!keepL.has(f)) rmSync(join(lDir, f));
  console.log(`[logos] ${keepW.size} blancos y ${keepL.size} normales en la APK (${made} nuevos, ${failed} sin poder bajar)`);
}

await main();
