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
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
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
  // 31-12: publicar con la API caída (límite diario de D1) dejaba la web SIN esta copia, justo cuando la app la necesita.
  // La última buena queda guardada (.home-copias) y se vuelve a publicar
  mkdirSync(join(outDir, 'home'), { recursive: true });
  mkdirSync(keepDir, { recursive: true });
  const copyOf = async (query, name) => {
    const kept = join(keepDir, '..', name);
    try {
      const r = await fetch(`${apiBase.replace(/\/$/, '')}/v1/home?limit=20${query}&key=${encodeURIComponent(apiKey)}`, { headers: { Accept: 'application/json' } });
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      const h = await r.json();
      if (!Array.isArray(h?.rows) || !h.rows.length) throw new Error('sin filas');
      writeFileSync(kept, JSON.stringify(h));
      writeFileSync(join(outDir, 'home', name), JSON.stringify(h));
      return h;
    } catch (err) {
      let h = null;
      try { h = JSON.parse(readFileSync(kept, 'utf8')); } catch { /* no hay */ }
      if (!h) { // la que está publicada ahora
        try { const r = await fetch(`${WEB_URL}/home/${name}`); if (/json/.test(r.headers.get('content-type') || '')) h = await r.json(); } catch { /* tampoco */ }
      }
      console.warn(`[inicio] ${name}: ${err.message}; ${h?.rows?.length ? 'se publica la última buena' : 'sin copia'}`);
      if (!h?.rows?.length) return null;
      writeFileSync(join(outDir, 'home', name), JSON.stringify(h));
      return h;
    }
  };
  const old = await copyOf('', 'home.json');
  // 14-12: también el de las apps nuevas (v=3: nombres finales de la API; app 1.9.449+ / LG 1.11.31+), 1 pedido más
  const home = old || await copyOf('&v=3', 'home3.json');
  if (old) await copyOf('&v=3', 'home3.json');
  if (!home) return;

  // 01-12 (pedido del usuario: portadas en español): la copia sale de la portada que entrega la API (la española de TMDB
  // cuando existe); si no es de TMDB, de la oficial de Cinemeta. Cada id recuerda de dónde salió (src): si cambia, se rehace
  const srcOf = new Map();
  for (const r of home.rows) for (const i of r.items || []) {
    if (!/^tt\d+$/.test(i.id || '') || i.posterEdited || srcOf.has(i.id)) continue;
    srcOf.set(i.id, /^https:\/\/image\.tmdb\.org\//.test(i.poster || '') ? i.poster.replace(/\/t\/p\/w\d+\//, '/t/p/w342/') : `https://images.metahub.space/poster/medium/${i.id}/img`);
  }
  const ids = [...srcOf.keys()];
  if (process.env.HOME_SNAPSHOT_MAX) ids.length = Math.min(ids.length, Number(process.env.HOME_SNAPSHOT_MAX)); // solo pruebas
  // 16-12 (el usuario: «demoran demasiado en cargar los pósters»): la publicación rápida (cada cambio subido) corre sin
  // ffmpeg y antes se saltaba TODO: la web salía sin las copias y la lista que ya tenía la app (y la guardada en Cloudflare)
  // apuntaba a archivos que ya no existían (Pages respondía su página HTML: la app fallaba y recién pedía el original).
  // Ahora sin ffmpeg se publican igual las copias ya hechas (caché de GitHub o Pages) y la lista dice solo esas
  const canMake = await hasFfmpeg();
  if (!canMake) console.warn('[inicio] sin ffmpeg: solo se publican las copias de pósters ya hechas');
  mkdirSync(keepDir, { recursive: true });
  // De dónde salió cada copia: lo guardado entre vueltas o, si no, la lista ya publicada
  const srcFile = join(keepDir, '..', 'src.json');
  let prev = {};
  try { prev = JSON.parse(readFileSync(srcFile, 'utf8')); } catch {
    try { const r = await fetch(`${WEB_URL}/home/p/list.json`); if (r.ok) prev = (await r.json()).src || {}; } catch {}
  }
  const have = new Set();
  const todo = [];
  for (const id of ids) {
    const f = join(keepDir, `${id}.webp`);
    if (existsSync(f) && statSync(f).size > 0 && prev[id] === srcOf.get(id)) have.add(id);
    else { rmSync(f, { force: true }); todo.push(id); }
  }
  let made = 0, reused = 0, failed = 0, i = 0;
  await Promise.all(Array.from({ length: PARALLEL }, async () => {
    while (i < todo.length) {
      const id = todo[i++];
      const file = join(keepDir, `${id}.webp`);
      const src = srcOf.get(id);
      if (prev[id] === src && (await fromPages(`home/p/${id}.webp`, file))) { have.add(id); reused++; continue; }
      if (!canMake) { failed++; continue; }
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
  const src = Object.fromEntries([...have].sort().map((id) => [id, srcOf.get(id)]));
  writeFileSync(srcFile, JSON.stringify(src));
  writeFileSync(join(pub, 'list.json'), JSON.stringify({ ids: [...have].sort(), src }));
  console.log(`[inicio] copia del inicio (${home.rows.length} filas) y ${have.size} pósters (${made} nuevos, ${reused} de Pages, ${failed} sin poder copiar)`);
}
