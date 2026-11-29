// Fuente EPG: canales simulados 24/7 (29-11, pedido del usuario: canal de Heidi con todos los capítulos en orden).
// La grilla del canal es public/app/sim/<nombre>.json (la misma que lee la app, SimChannel.kt): capítulos en orden con su
// duración y `epoch` = comienzo del capítulo 1; la vuelta se repite sin parar. Como todo sale del reloj, la guía es EXACTA:
// se arma desde las 00:00 de hoy (hora de Chile) por 3 días, con nombre, sinopsis e imagen de cada capítulo. Así cambia
// solo una vez al día (no obliga a publicar en cada vuelta del cron).
//
// Consumo (REGLA 1): 0 descargas (se arma con el archivo del repositorio).

import { readFileSync, readdirSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

export const id = 'sim';
export const name = 'Canales simulados 24/7';

const TZ = 'America/Santiago';
const DAYS = 3;
const dir = join(dirname(fileURLToPath(import.meta.url)), '../../public/app/sim');

const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}` };
}

// Medianoche de hoy en Chile (ms): se retrocede desde ahora la hora y los minutos locales
function midnight(now) {
  const { hm } = local(now);
  const [h, m] = hm.split(':').map(Number);
  return Math.floor((now - (h * 60 + m) * 60000) / 60000) * 60000;
}

export function buildGrid(sched, now = Date.now()) {
  const items = sched.items;
  const total = items.reduce((a, x) => a + x.dur, 0);
  if (!items.length || !total) return null;
  const from = midnight(now);
  let pos = (((from - sched.epoch) % total) + total) % total;
  let i = 0;
  while (pos >= items[i].dur) { pos -= items[i].dur; i++; }
  let t = from - pos; // comienzo del capítulo que iba a las 00:00
  const end = from + DAYS * 86400000;
  const grid = {};
  for (let n = 0; t < end && n < 1000; n++) {
    const it = items[i];
    const s = local(t); const e = local(t + it.dur);
    // `full` (Mundo Natural): el nombre ya dice la serie y el capítulo; la temporada y el episodio van en la descripción
    const title = it.full ? it.t : `T${it.s}:E${it.e} · ${it.t}`;
    const desc = it.full && !it.movie ? `Temporada ${it.s}, episodio ${it.e}.${it.d ? ` ${it.d}` : ''}` : (it.d || null);
    (grid[s.day] ||= []).push({ start: s.hm, stop: e.hm, title, desc, image: it.img || null });
    t += it.dur; i = (i + 1) % items.length;
  }
  return grid;
}

export async function fetchSource() {
  const out = [];
  for (const f of readdirSync(dir).filter((x) => x.endsWith('.json'))) {
    const nm = f.replace(/\.json$/, '');
    try {
      const sched = JSON.parse(readFileSync(join(dir, f), 'utf8'));
      const grid = buildGrid(sched);
      if (grid) out.push({ id: `sim-${nm}`, name: sched.name || nm, tz: TZ, source: id, grid, tvgId: [`sim-${nm}`] });
    } catch (e) { console.error(`[epg] Simulado ${nm}: ${e.message}`); }
  }
  return out;
}
