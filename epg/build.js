// Construye la EPG (guía de TV) juntando todas las fuentes de epg/sources/ y la deja como
// archivos estáticos en public/app/epg/, que Cloudflare Pages sirve gratis (sin gastar nada del
// Worker ni de D1: ver REGLA 1). Corre en GitHub Actions (workflow "Publicar"), no en el Worker.
//
// Salida:
//   public/app/epg/index.json   -> lista de canales con guía + emparejamiento con /tv + fecha
//   public/app/epg/<id>.json    -> parrilla SEMANAL de ese canal (7 días), con inicio/fin por programa
//
// El cliente (app/web) toma el día de la semana y la hora de AHORA (zona del canal, Chile) y busca
// el programa en curso y el siguiente; por eso no hace falta regenerar esto cada hora (la parrilla
// semanal cambia poco). Cada programa trae 'start' y 'stop' en HH:MM (24 h, hora de Chile); 'stop'
// menor que 'start' significa que termina de madrugada del día siguiente.
//
// Uso: node epg/build.js   (desde la raíz del repo). No recibe argumentos.

import { readFileSync, writeFileSync, mkdirSync, existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..');
const outDir = join(root, 'public/app/epg');
const cfg = JSON.parse(readFileSync(join(here, 'channels.json'), 'utf8'));

// minutos desde medianoche para ordenar y calcular el fin
const mins = (hhmm) => {
  const [h, m] = hhmm.split(':').map(Number);
  return h * 60 + m;
};

// Calcula 'stop' de cada programa = inicio del siguiente del mismo día. El último del día termina
// en el inicio del primer programa del día (normalmente de madrugada): stop < start = día siguiente.
function withStops(items) {
  const sorted = [...items].sort((a, b) => mins(a.start) - mins(b.start));
  return sorted.map((p, i) => ({
    start: p.start,
    // Fin real si la fuente lo trae (pantallazo); si no, el inicio del siguiente
    stop: p.stop || sorted[(i + 1) % sorted.length].start,
    title: p.title,
    image: p.image || null,
    desc: p.desc || null,
  }));
}

// Título normalizado para emparejar el mismo programa entre fuentes ("Meganoticias Ahora (RR)" ≈
// "meganoticias ahora"): minúsculas, sin tildes, sin "(RR)"/"repetición", solo letras y números.
const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '')
  .replace(/\(rr\)|\brepeticion\b/g, ' ').replace(/[^a-z0-9]+/g, ' ').trim();

// Palabras importantes de un título (sin conectores): "Carmen Gloria Fuerte & Claro" y "Carmen Gloria:
// Fuerte y claro" dan las mismas → {carmen, gloria, fuerte, claro}
const STOP = new Set(['y', 'e', 'de', 'del', 'la', 'el', 'los', 'las', 'en', 'a', 'al', 'con', 'por', 'para', 'un', 'una']);
const words = (s) => new Set(norm(s).split(' ').filter((w) => w && !STOP.has(w)));

// ¿Son el mismo programa? Mismas palabras importantes, o las de uno están todas en el otro (así
// "Meganoticias Ahora" ≈ "Meganoticias Ahora PM"); al menos 1 palabra de 3+ letras en común.
function sameTitle(a, b) {
  const A = words(a); const B = words(b);
  if (!A.size || !B.size) return false;
  const [small, big] = A.size <= B.size ? [A, B] : [B, A];
  for (const w of small) if (!big.has(w)) return false;
  return [...small].some((w) => w.length >= 3);
}

// Busca en 'list' (mismo día, otra fuente) el mismo programa que 'p': mismo título (ver sameTitle)
// y a menos de 2 h de diferencia; el más cercano en hora. Sin título parecido no se empareja (si no,
// se le pondría la descripción de otro programa).
function findMatch(p, list) {
  const m = mins(p.start);
  let best = null; let bestD = Infinity;
  for (const q of list) {
    if (!sameTitle(p.title, q.title)) continue;
    const d = Math.abs(mins(q.start) - m); const dd = Math.min(d, 1440 - d);
    if (dd <= 120 && dd < bestD) { best = q; bestD = dd; }
  }
  return best;
}

// Une un canal que viene de varias fuentes (en el orden de 'sources' de channels.json: la primera
// manda). La principal pone los horarios; las de respaldo COMPLETAN lo que le falte a cada programa
// (imagen, descripción) y los días que la principal no trae. Si la principal falló, la siguiente que
// respondió pasa a ser la principal (entra completa).
function mergeChannel(entries) {
  const [first, ...rest] = entries;
  const grid = {};
  for (const d of Object.keys(first.ch.grid)) grid[d] = first.ch.grid[d].map((p) => ({ ...p }));
  let filled = 0;
  for (const { ch } of rest) {
    for (const d of Object.keys(ch.grid)) {
      if (!grid[d]) { grid[d] = ch.grid[d].map((p) => ({ ...p })); continue; }
      for (const p of grid[d]) {
        if (p.image && p.desc) continue;
        const q = findMatch(p, ch.grid[d]);
        if (!q) continue;
        if (!p.image && q.image) { p.image = q.image; filled++; }
        if (!p.desc && q.desc) { p.desc = q.desc; filled++; }
      }
    }
    // La imagen y la descripción son del PROGRAMA, no del día: lo que siga faltando se toma del mismo
    // programa (mismo título) en cualquier otro día del respaldo
    const all = Object.values(ch.grid).flat();
    for (const p of Object.values(grid).flat()) {
      if (p.image && p.desc) continue;
      if (!p.image) { const q = all.find((x) => x.image && sameTitle(p.title, x.title)); if (q) { p.image = q.image; filled++; } }
      if (!p.desc) { const q = all.find((x) => x.desc && sameTitle(p.title, x.title)); if (q) { p.desc = q.desc; filled++; } }
    }
  }
  return { ch: { ...first.ch, grid }, sources: entries.map((e) => e.src), filled };
}

export async function buildEpg() {
  mkdirSync(outDir, { recursive: true });
  const updated = new Date().toISOString();
  const channelsOut = [];
  const okSources = [];

  // 1) Bajar todas las fuentes (en orden de prioridad) y juntar sus canales por id
  const byId = new Map(); // id -> [{ src, ch }] en orden de prioridad
  for (const srcName of cfg.sources) {
    let mod;
    try {
      mod = await import(`./sources/${srcName}.js`);
    } catch (e) {
      console.error(`[epg] no se pudo cargar la fuente ${srcName}: ${e.message}`);
      continue;
    }
    try {
      const channels = await mod.fetchSource();
      for (const ch of channels) {
        if (!byId.has(ch.id)) byId.set(ch.id, []);
        byId.get(ch.id).push({ src: srcName, ch });
      }
      okSources.push(srcName);
      console.log(`[epg] ${srcName}: ${channels.length} canal(es)`);
    } catch (e) {
      console.error(`[epg] fuente ${srcName} falló: ${e.message} (se omite en esta vuelta; si tenía respaldo, lo cubre otra fuente)`);
    }
  }

  // 2) Un archivo por canal: la fuente principal + lo que completan las de respaldo
  for (const [id, entries] of byId) {
    const { ch, sources, filled } = mergeChannel(entries);
    const grid = {};
    let programs = 0;
    for (const day of Object.keys(ch.grid)) {
      grid[day] = withStops(ch.grid[day]);
      programs += grid[day].length;
    }
    const match = cfg.match[id] || {};
    writeFileSync(
      join(outDir, `${id}.json`),
      JSON.stringify({ id, name: ch.name, source: sources[0], sources, tz: ch.tz, updated, grid }),
    );
    channelsOut.push({
      id,
      name: ch.name,
      source: sources[0],
      sources,
      tz: ch.tz,
      url: `${id}.json`,
      tvgId: match.tvgId || [],
      urlHas: match.urlHas || [],
    });
    console.log(`[epg]   ${id}: ${programs} programas de ${sources.join(' + ')}${filled ? ` (${filled} datos completados por el respaldo)` : ''}`);
  }

  // Si NINGUNA fuente respondió y ya hay un index publicado localmente, no lo pisamos con uno vacío
  // (así una caída puntual de la fuente no borra la guía que ya estaba). Si no hay nada previo, se
  // escribe un index vacío válido.
  const indexPath = join(outDir, 'index.json');
  if (!channelsOut.length && existsSync(indexPath)) {
    console.error('[epg] ninguna fuente respondió; se mantiene el index.json anterior');
    return;
  }
  writeFileSync(indexPath, JSON.stringify({ updated, sources: okSources, channels: channelsOut }));
  console.log(`[epg] escrito index.json con ${channelsOut.length} canal(es) en ${outDir}`);
}

// Si se ejecuta directo (node epg/build.js) corre el build. Si se importa (desde deploy-web.mjs),
// solo exporta buildEpg(). Nunca tiramos el proceso: un fallo de la EPG no debe tumbar el deploy.
if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  buildEpg().catch((e) => {
    console.error(`[epg] error general (se continúa sin actualizar la guía): ${e.message}`);
  });
}
