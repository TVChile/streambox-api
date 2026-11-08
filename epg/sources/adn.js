// Fuente EPG: ADN (canal ADN TV = la radio ADN en video, mismo contenido; pedido del usuario 08-11).
// ADN TV no estaba en ninguna otra fuente. La programación sale de la misma API que usa la página
// https://www.adnradio.cl/programacion/ para armar la parrilla de cada día:
//   /pf/api/v3/content/fetch/radio-api-program-schedules?query={"radioStationId":"022000","date":…}
// Trae el día completo con inicio y fin exactos, sin huecos (los espacios sin programa propio vienen
// como "Actualidad, Deportes, Noticias", igual que en la página) y con la descripción de cada programa.
// Antes (08-11) se leía el horario en texto de cada programa: dejaba huecos (domingo 16–22 h vacío) y la
// app mostraba un programa que ya había terminado.
//
// Se piden 7 días (hoy y los 6 siguientes: uno por cada día de la semana) → la parrilla semanal que usa
// el cliente. 7 descargas chicas (~2 KB) por vuelta; corre en GitHub Actions (0 Worker/D1/cuentas).
// La imagen que trae es la misma genérica de la radio para todos los programas: no se usa.

import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileA = promisify(execFile);

export const id = 'adn';
export const name = 'ADN';

const API = 'https://www.adnradio.cl/pf/api/v3/content/fetch/radio-api-program-schedules';
const STATION = '022000';
const TZ = 'America/Santiago';
const DAYS = 7;

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const DOW = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
const fmt = new Intl.DateTimeFormat('en-US', { timeZone: TZ, weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const ymd = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit' });
const offFmt = new Intl.DateTimeFormat('en-US', { timeZone: TZ, timeZoneName: 'longOffset' });

// Fecha → { day: 1..7 (lunes..domingo), hm: "HH:MM" } en hora de Chile
function local(iso) {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return null;
  const p = Object.fromEntries(fmt.formatToParts(d).map((x) => [x.type, x.value]));
  return { day: DOW[p.weekday], hm: `${p.hour.padStart(2, '0')}:${p.minute}` };
}

const clean = (s) => (typeof s === 'string' ? s.replace(/\s+/g, ' ').trim() : '');

// "2026-11-08T00:00:00-03:00": medianoche de ese día en Chile, con el desfase de ese momento
function dayParam(d) {
  const off = (offFmt.formatToParts(d).find((x) => x.type === 'timeZoneName')?.value || 'GMT-03:00').replace('GMT', '') || '+00:00';
  return `${ymd.format(d)}T00:00:00${off}`;
}

async function fetchDay(d) {
  const query = JSON.stringify({ radioStationId: STATION, date: dayParam(d), deviceType: 'web', withAudios: false });
  // Con curl, como la página: el WAF del sitio rechaza (403) el fetch de Node (undici) por su huella TLS.
  // Argumentos fijos, sin shell.
  const { stdout } = await execFileA('curl', [
    '--fail', '--silent', '--show-error', '--location', '--compressed', '--max-time', '20',
    '--user-agent', UA,
    '--header', 'Accept: application/json',
    '--header', 'Referer: https://www.adnradio.cl/programacion/',
    `${API}?query=${encodeURIComponent(query)}`,
  ], { maxBuffer: 4_000_000, timeout: 25_000, encoding: 'utf8' });
  const data = JSON.parse(stdout);
  if (!Array.isArray(data)) throw new Error('formato inesperado');
  return data;
}

export async function fetchSource() {
  const byStart = new Map(); // inicio (ms) -> programa, sin repetidos entre días
  let okDays = 0;
  for (let i = 0; i < DAYS; i++) {
    const d = new Date(Date.now() + i * 86400000);
    try {
      for (const p of await fetchDay(d)) {
        const t = new Date(p.dateStart).getTime();
        if (!Number.isNaN(t)) byStart.set(t, p);
      }
      okDays++;
    } catch (e) {
      console.error(`[epg] ADN: día ${ymd.format(d)}: ${e.message} (se omite ese día)`);
    }
  }
  if (!okDays) throw new Error('ADN: ningún día respondió');

  const grid = {};
  let n = 0;
  for (const p of [...byStart.values()].sort((a, b) => new Date(a.dateStart) - new Date(b.dateStart))) {
    const title = clean(p.description);
    const b = local(p.dateStart);
    if (!title || !b) continue;
    // El último programa del día termina "23:59": se lleva a medianoche (sin un minuto suelto)
    let stop = local(p.dateEnd)?.hm;
    if (stop === '23:59') stop = '00:00';
    const presenter = clean(p.presenter);
    const desc = [clean(p.comment), presenter ? `Con ${presenter}.` : ''].filter(Boolean).join(' ') || null;
    const day = (grid[b.day] ||= []);
    const prev = day[day.length - 1];
    // Bloques seguidos del mismo programa (la página corta "Actualidad, Deportes, Noticias" en dos): uno solo
    if (prev && prev.title === title && prev.stop === b.hm) { prev.stop = stop; continue; }
    day.push({ start: b.hm, stop, title, desc, image: null });
    n++;
  }
  if (!n) throw new Error('ADN: no se pudo leer la parrilla (¿cambió la página?)');
  const channels = [{
    id, name, tz: TZ, source: id, grid,
    tvgId: ['adn', 'adn-tv', 'adntv', 'adnradio', 'ADN', 'ADN TV', 'ADN Radio'],
  }];
  console.log(`[epg] ADN: ${n} programas en ${okDays} días`);
  return channels;
}
