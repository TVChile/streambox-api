// Copia del inicio y de sus pósters en Cloudflare Pages (22-11, optimización extrema). Corre en cada publicación de la
// web (scripts/deploy-web.mjs): no agrega publicaciones de Pages.
//  - home/home.json: el inicio tal como lo entrega la API. La app lo usa SOLO si la API no responde y no tiene nada
//    guardado (primera vez sin API): la API sigue mandando (REGLA 2: lo que deja de poder verse sale de la API al
//    instante; esta copia puede tener horas).
//  - home/p/<id>.webp: el póster oficial de Cinemeta de cada título del inicio, achicado al tamaño de las tarjetas
//    (300x450, WebP, ~15–25 KB en vez de ~60 KB del JPEG de 500x750): menos datos y menos trabajo para mostrarlo en
//    una TV lenta. home/p/list.json dice cuáles hay; la app usa la copia solo para esos y si falla, el original.
// Las copias se guardan entre vueltas (actions/cache) o se vuelven a bajar de Pages; solo se hacen las que faltan.
// Consumo: 1 petición a la API por publicación; 0 D1 extra (el inicio sale de su memoria); pósters nuevos: 1 vez cada uno.
import { copyFileSync, existsSync, mkdirSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { spawn } from 'node:child_process';

const WEB_URL = process.env.WEB_URL || 'https://tvchile.pages.dev';
const PARALLEL = 10;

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

async function fromPages(rel, file) {
  try {
    const r = await fetch(`${WEB_URL}/${rel}`);
    if (!r.ok || !(r.headers.get('content-type') || '').startsWith('image/')) return false; // lo que no existe: HTML
    const b = Buffer.from(await r.arrayBuffer());
    if (b.length < 500) return false;
    writeFileSync(file, b);
    return true;
  } catch { return false; }
}

/** Escribe home/ en outDir (la web que se publica). keepDir: dónde quedan los pósters entre vueltas. */
export async function snapshotHome(apiBase, apiKey, outDir, keepDir = '.home-copias/p') {
  let home;
  try {
    const r = await fetch(`${apiBase.replace(/\/$/, '')}/v1/home?limit=20&key=${encodeURIComponent(apiKey)}`, { headers: { Accept: 'application/json' } });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    home = await r.json();
    if (!Array.isArray(home?.rows) || !home.rows.length) throw new Error('sin filas');
  } catch (err) {
    console.warn('[inicio] sin copia del inicio:', err.message);
    return;
  }
  mkdirSync(join(outDir, 'home'), { recursive: true });
  writeFileSync(join(outDir, 'home', 'home.json'), JSON.stringify(home));

  const ids = [...new Set(home.rows.flatMap((r) => (r.items || []).filter((i) => /^tt\d+$/.test(i.id || '') && !i.posterEdited).map((i) => i.id)))];
  if (process.env.HOME_SNAPSHOT_MAX) ids.length = Math.min(ids.length, Number(process.env.HOME_SNAPSHOT_MAX)); // solo pruebas
  if (!(await hasFfmpeg())) { console.warn('[inicio] sin ffmpeg: sin copias de pósters'); return; }
  mkdirSync(keepDir, { recursive: true });
  const have = new Set();
  const todo = [];
  for (const id of ids) {
    const f = join(keepDir, `${id}.webp`);
    if (existsSync(f) && statSync(f).size > 0) have.add(id); else todo.push(id);
  }
  let made = 0, reused = 0, failed = 0, i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < todo.length) {
      const id = todo[i++];
      const file = join(keepDir, `${id}.webp`);
      if (await fromPages(`home/p/${id}.webp`, file)) { have.add(id); reused++; continue; }
      const src = `https://images.metahub.space/poster/medium/${id}/img`;
      const ok = await ffmpeg(['-user_agent', 'Mozilla/5.0', '-i', src, '-vf', 'scale=300:450:force_original_aspect_ratio=increase,crop=300:450',
        '-frames:v', '1', '-c:v', 'libwebp', '-quality', '78', file], 25000);
      if (ok && existsSync(file) && statSync(file).size > 500) { have.add(id); made++; } else { rmSync(file, { force: true }); failed++; }
    }
  }));
  // Fuera las copias de títulos que ya no están en el inicio (no se publican ni ocupan la caché)
  for (const f of readdirSync(keepDir)) if (!have.has(f.replace(/\.webp$/, ''))) rmSync(join(keepDir, f), { force: true });
  const pub = join(outDir, 'home', 'p');
  mkdirSync(pub, { recursive: true });
  for (const id of have) copyFileSync(join(keepDir, `${id}.webp`), join(pub, `${id}.webp`));
  writeFileSync(join(pub, 'list.json'), JSON.stringify({ ids: [...have].sort() }));
  console.log(`[inicio] copia del inicio (${home.rows.length} filas) y ${have.size} pósters (${made} nuevos, ${reused} de Pages, ${failed} sin poder copiar)`);
}
