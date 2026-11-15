// Imágenes VERTICALES (y VACÍAS, 15-11) en la guía (pedido del usuario, 15-11: «TV Chile muestra imágenes verticales; que sean menos
// prioritarias y se prioricen las anchas, en general»). Algunas fuentes (p. ej. tvpassport, que trae epgshare) entregan
// un póster vertical dentro de una imagen ancha de 960x540 con franjas negras a los lados: en la app se ve un póster
// angosto con negro alrededor. Se reconoce por su forma: las franjas de los lados son de un solo tono (sin detalle) y
// el centro tiene detalle (medido el 15-11: las de franjas dan ≤ 1 de variación en los lados; las fotos anchas, ≥ 10).
//
// Qué se hace: en los canales que usa la app, a cada programa con una imagen así se le busca la del MISMO programa en
// las otras fuentes del canal (mismo día y horario, o el mismo título en otro día) que sea ancha de verdad, y se cambia.
// Si ninguna fuente trae una ancha, queda la vertical (es lo último, pero mejor que nada).
//
// Cómo: cada imagen se baja una vez (con agente de navegador: tvpassport no la entrega a ffmpeg directo) y ffmpeg la
// deja en 64x36 gris. El resultado se guarda en /epg/images-state.json (se publica con la web y se relee la vuelta
// siguiente). Sin ffmpeg no se cambia nada. Consumo (REGLA 1): corre en GitHub Actions; 0 Worker, 0 D1, 0 de la app.

import { spawn } from 'node:child_process';
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';

const STATE = 'images-state.json'; // 15-11: antes portrait-state.json (sin la marca de vacías: se revisan todas de nuevo una vez)
const WEB_URL = 'https://tvchile.pages.dev';
const UA = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36';

function gray64(bytes) {
  return new Promise((ok) => {
    let p;
    try { p = spawn('ffmpeg', ['-v', 'error', '-i', '-', '-vf', 'scale=64:36,format=gray', '-f', 'rawvideo', '-'], { stdio: ['pipe', 'pipe', 'ignore'] }); }
    catch { ok(null); return; }
    const parts = [];
    const t = setTimeout(() => p.kill('SIGKILL'), 20000);
    p.stdout.on('data', (d) => parts.push(d));
    p.on('error', () => { clearTimeout(t); ok(null); });
    p.on('close', () => { clearTimeout(t); const b = Buffer.concat(parts); ok(b.length === 64 * 36 ? b : null); });
    p.stdin.on('error', () => {});
    p.stdin.end(bytes);
  });
}

async function pixels(url) {
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(15000) });
    if (!r.ok) return null;
    return await gray64(Buffer.from(await r.arrayBuffer()));
  } catch { return null; }
}

const colStd = (px, x) => {
  let s = 0; for (let y = 0; y < 36; y++) s += px[y * 64 + x];
  const m = s / 36; let v = 0; for (let y = 0; y < 36; y++) v += (px[y * 64 + x] - m) ** 2;
  return [Math.sqrt(v / 36), m];
};

// true si es un póster vertical con franjas: los 12 primeros y 12 últimos de 64 columnas casi sin detalle, del mismo
// tono a los dos lados, y el centro con detalle
export function isPillarbox(px) {
  const side = [];
  for (let x = 0; x < 12; x++) side.push(colStd(px, x));
  for (let x = 52; x < 64; x++) side.push(colStd(px, x));
  let det = 0; for (let x = 24; x < 40; x++) det += colStd(px, x)[0];
  const flat = side.reduce((a, [s]) => a + s, 0) / side.length;
  const lm = side.slice(0, 12).reduce((a, [, m]) => a + m, 0) / 12;
  const rm = side.slice(12).reduce((a, [, m]) => a + m, 0) / 12;
  return flat < 4 && det / 16 > 10 && Math.abs(lm - rm) < 25;
}

// true si la imagen está VACÍA: de un solo color (blanca, negra o de cualquier tono), sin nada adentro (15-11: «Antena 3D»
// de La Red venía de Zapping toda blanca). Medido: la blanca da 0,6 de variación; una foto real, decenas
export function isBlank(px) {
  let s = 0; for (const v of px) s += v;
  const m = s / px.length; let v2 = 0; for (const v of px) v2 += (v - m) ** 2;
  return Math.sqrt(v2 / px.length) < 4;
}

async function loadState(outDir) {
  const local = join(outDir, STATE);
  try { if (existsSync(local)) return JSON.parse(readFileSync(local, 'utf8')); } catch { /* sigue */ }
  try { const r = await fetch(`${WEB_URL}/epg/${STATE}`); if (r.ok) return await r.json(); } catch { /* primera vez */ }
  return {};
}

/**
 * channels: [{ grid, entries }] (grid ya armado del canal; entries = las fuentes del canal [{ ch: { grid } }]).
 * findMatch(p, list) y sameTitle(a, b): los de build.js. skip(url): imágenes que no sirven (relleno).
 * Devuelve cuántos programas pasaron a una imagen ancha.
 */
export async function preferWide(channels, outDir, { findMatch, sameTitle, skip = () => false }) {
  const ok = await new Promise((r) => { const p = spawn('ffmpeg', ['-version'], { stdio: 'ignore' }); p.on('error', () => r(false)); p.on('close', (c) => r(c === 0)); });
  if (!ok) { console.error('[epg] sin ffmpeg: no se revisan las imágenes verticales'); return 0; }
  const state = await loadState(outDir); // url → 1 (vertical con franjas) | 0 (ancha)
  const seen = new Set(); // imágenes revisadas o en uso en esta vuelta: solo esas se guardan en el estado
  const check = async (urls) => {
    urls.forEach((u) => u && seen.add(u));
    const todo = [...new Set(urls)].filter((u) => u && !(u in state));
    let i = 0;
    await Promise.all(Array.from({ length: 6 }, async () => {
      while (i < todo.length) {
        const u = todo[i++];
        const px = await pixels(u);
        // 2 = vacía (un solo color), 1 = vertical con franjas, 0 = ancha. Si no se pudo bajar, se reintenta la próxima vuelta
        if (px) state[u] = isBlank(px) ? 2 : isPillarbox(px) ? 1 : 0;
      }
    }));
  };
  // 1) Las imágenes que hoy tiene la guía de la app
  const progs = channels.flatMap(({ grid }) => Object.values(grid).flat());
  const imgs = progs.map((p) => p.image).filter(Boolean);
  await check(imgs);
  // 2) A las verticales, la del mismo programa en otra fuente que sea ancha
  let changed = 0; let blanks = 0;
  for (const { grid, entries } of channels) {
    const verticals = [];
    for (const [d, list] of Object.entries(grid)) for (const p of list) if (p.image && state[p.image] >= 1) verticals.push([d, p]);
    if (!verticals.length) continue;
    const cands = new Map(); // programa → imágenes candidatas en orden (mismo día/horario primero, luego mismo título)
    for (const [d, p] of verticals) {
      const out = [];
      for (const { ch } of entries) {
        const q = ch.grid?.[d] ? findMatch(p, ch.grid[d]) : null;
        if (q?.image) out.push(q.image);
      }
      for (const { ch } of entries) for (const q of Object.values(ch.grid || {}).flat()) if (q.image && sameTitle(p.title, q.title)) out.push(q.image);
      cands.set(p, [...new Set(out)].filter((u) => u !== p.image && !skip(u)));
    }
    await check([...cands.values()].flat());
    for (const [p, list] of cands) {
      const wide = list.find((u) => state[u] === 0);
      if (wide) { p.image = wide; changed++; }
      // Vacía y sin otra: mejor sin imagen (la app pone la del canal o su logo) que un recuadro blanco
      else if (state[p.image] === 2) { p.image = list.find((u) => state[u] === 1) || null; blanks++; }
    }
  }
  // Solo se guardan las que se usan o se revisaron como candidatas en esta vuelta (el archivo no crece sin fin)
  const keep = Object.fromEntries(Object.entries(state).filter(([u]) => seen.has(u)));
  try { writeFileSync(join(outDir, STATE), JSON.stringify(keep)); } catch { /* sin estado */ }
  const left = channels.flatMap(({ grid }) => Object.values(grid).flat()).filter((p) => p.image && state[p.image] === 1).length;
  console.log(`[epg] imágenes verticales o vacías: ${changed} programa(s) pasaron a una imagen ancha; ${left} siguen con la vertical (ninguna fuente trae otra); ${blanks} vacía(s) quitada(s) sin reemplazo`);
  return changed;
}
