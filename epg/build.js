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
    stop: sorted[(i + 1) % sorted.length].start,
    title: p.title,
    image: p.image || null,
    desc: p.desc || null,
  }));
}

export async function buildEpg() {
  mkdirSync(outDir, { recursive: true });
  const updated = new Date().toISOString();
  const channelsOut = [];
  const okSources = [];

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
      let programs = 0;
      for (const ch of channels) {
        const grid = {};
        for (const day of Object.keys(ch.grid)) {
          grid[day] = withStops(ch.grid[day]);
          programs += grid[day].length;
        }
        const match = cfg.match[ch.id] || {};
        writeFileSync(
          join(outDir, `${ch.id}.json`),
          JSON.stringify({ id: ch.id, name: ch.name, source: srcName, tz: ch.tz, updated, grid }),
        );
        channelsOut.push({
          id: ch.id,
          name: ch.name,
          source: srcName,
          tz: ch.tz,
          url: `${ch.id}.json`,
          tvgId: match.tvgId || [],
          urlHas: match.urlHas || [],
        });
      }
      okSources.push(srcName);
      console.log(`[epg] ${srcName}: ${channels.length} canal(es), ${programs} programas`);
    } catch (e) {
      console.error(`[epg] fuente ${srcName} falló: ${e.message} (se omite en esta vuelta)`);
    }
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
