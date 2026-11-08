// Fuente EPG: ADN (canal ADN TV = la radio ADN en video, mismo contenido; pedido del usuario 08-11).
// ADN TV no estaba en ninguna otra fuente. La programación sale de la página de la radio
// https://www.adnradio.cl/programacion/ : cada programa trae su horario SEMANAL en texto
// ("De Lunes a Viernes de 07:00 a 09:00", "Sábados de 12.00 a 13.00 hrs"…). Se arma la parrilla
// semanal (que es lo que usa el cliente). 1 descarga por vuelta; corre en GitHub Actions (no Worker/D1).
//
// OJO: el texto del horario es irregular (mezcla 24 h con a.m./p.m., puntos y dos puntos, varias
// franjas, alguna errata). El parser las cubre; donde la radio no nombra programa (música), queda hueco
// y el cliente muestra "Programación". Un solo canal (id 'adn'); se conecta en /tv o en la página /epg.

import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileA = promisify(execFile);

export const id = 'adn';
export const name = 'ADN';

const URL = 'https://www.adnradio.cl/programacion/';
const TZ = 'America/Santiago';

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const decodeEnt = (s) => String(s || '')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/&aacute;/g, 'á').replace(/&eacute;/g, 'é')
  .replace(/&iacute;/g, 'í').replace(/&oacute;/g, 'ó').replace(/&uacute;/g, 'ú').replace(/&ntilde;/g, 'ñ')
  .replace(/\s+/g, ' ').trim();

// Día (singular/plural, con erratas) → ISO 1..7
const DAY = { lunes: 1, martes: 2, miercoles: 3, jueves: 4, viernes: 5, sabado: 6, domingo: 7, somingo: 7 };
const DAY_RE = /lunes|martes|miercoles|jueves|viernes|sabados?|domingos?|somingo/g;
const dayNum = (w) => DAY[w.replace(/s$/, '')] ?? DAY[w];

// Lista de días ISO a partir del texto antes de una franja horaria. Soporta rango ("lunes a viernes",
// "de martes a sabado") y lista ("sabados y domingos").
function daysOf(text) {
  const t = norm(text);
  const found = [...t.matchAll(DAY_RE)].map((m) => m[0]);
  if (!found.length) return [];
  // ¿rango "X a Y"? (dos días con " a "/" al " en medio y sin "y"/",")
  const range = /\b(lunes|martes|miercoles|jueves|viernes|sabados?|domingos?)\s+a(?:l)?\s+(lunes|martes|miercoles|jueves|viernes|sabados?|domingos?)\b/.exec(t);
  if (range && !/\by\b|,/.test(t)) {
    let a = dayNum(range[1]); let b = dayNum(range[2]); const out = [];
    for (let d = a; ; d = (d % 7) + 1) { out.push(d); if (d === b) break; if (out.length > 7) break; }
    return out;
  }
  return [...new Set(found.map(dayNum))].filter(Boolean);
}

// "HH[:.]MM" (+ a.m./p.m. opcional) o "HH" suelto → minutos desde medianoche.
function toMin(h, m, ap) {
  let hh = Number(h); const mm = Number(m || 0);
  const p = (ap || '').replace(/[.\s]/g, '').toLowerCase();
  // a.m./p.m. solo aplica a horas de reloj 1–12; 0 (medianoche) y 13–23 (ya en 24 h) se dejan igual
  if (p === 'pm' && hh >= 1 && hh <= 11) hh += 12;
  if (p === 'am' && hh === 12) hh = 0;
  if (hh >= 24) hh -= 24;
  return hh * 60 + mm;
}
const hm = (min) => `${String(Math.floor(((min % 1440) + 1440) % 1440 / 60)).padStart(2, '0')}:${String(((min % 60) + 60) % 60).padStart(2, '0')}`;

const HOUR = String.raw`(\d{1,2})(?:[:.](\d{2}))?\s*(a\.?\s?m\.?|p\.?\s?m\.?)?`;
// separador inicio–fin: " a " (con espacios) o un guion
const RANGE_RE = new RegExp(`${HOUR}\\s*(?:hrs?\\.?|horas)?\\s*(?:\\sa\\s|[-–—])\\s*${HOUR}`, 'gi');

// Parsea un horario_programa en franjas [{days:[1..7], start:'HH:MM', stop:'HH:MM'}].
export function parseHorario(textRaw) {
  const text = norm(decodeEnt(textRaw));
  const out = [];
  let last = 0;
  for (const m of text.matchAll(RANGE_RE)) {
    const days = daysOf(text.slice(last, m.index)); // los días están en el texto antes de la franja
    last = m.index + m[0].length;
    if (!days.length) continue;
    const start = toMin(m[1], m[2], m[3]);
    const stop = toMin(m[4], m[5], m[6]);
    const dur = (((stop - start) % 1440) + 1440) % 1440;
    // Descarta franjas absurdas (p. ej. "09:00 a 11:00 pm" mal escrito → 14 h): un programa de radio
    // no pasa de ~5 h (Trasnoche 01:00–06:00). Sin franja, el hueco lo cubre otra fuente o "Programación".
    if (dur === 0 || dur > 360) continue;
    out.push({ days, start: hm(start), stop: hm(stop) });
  }
  return out;
}

export async function fetchSource() {
  // El WAF del sitio rechaza (403) el fetch de Node (undici) por su huella TLS, pero deja pasar a curl
  // (está en el runner). Argumentos fijos, sin shell.
  const { stdout: html } = await execFileA('curl', [
    '--fail', '--silent', '--show-error', '--location', '--compressed', '--max-time', '30',
    '--user-agent', UA,
    '--header', 'Accept: text/html,application/xhtml+xml,*/*',
    '--header', 'Accept-Language: es-CL,es;q=0.9',
    URL,
  ], { maxBuffer: 16_000_000, timeout: 35_000, encoding: 'utf8' });
  if (!html) throw new Error('ADN: respuesta vacía');

  // Objetos de programa embebidos: cada uno con su título y su horario semanal.
  const grid = {};
  const seen = new Set();
  let n = 0;
  for (const m of html.matchAll(/"horario_programa":"([^"]*)"/g)) {
    const horario = m[1];
    if (!horario.trim()) continue;
    // El título va cerca (antes) en el mismo objeto.
    const before = html.slice(Math.max(0, m.index - 800), m.index);
    const title = decodeEnt([...before.matchAll(/"titulo_programa":"([^"]*)"/g)].pop()?.[1] || '');
    if (!title || title === '?') continue;
    for (const slot of parseHorario(horario)) {
      for (const d of slot.days) {
        const key = `${d}|${slot.start}|${norm(title)}`;
        if (seen.has(key)) continue;
        seen.add(key);
        (grid[d] ||= []).push({ start: slot.start, stop: slot.stop, title, desc: null, image: null });
        n++;
      }
    }
  }
  if (!n) throw new Error('ADN: no se pudo leer la parrilla (¿cambió la página?)');
  const channels = [{
    id, name, tz: TZ, source: id, grid,
    tvgId: ['adn', 'adn-tv', 'adntv', 'adnradio', 'ADN', 'ADN TV', 'ADN Radio'],
  }];
  console.log(`[epg] ADN: ${n} franjas en la parrilla semanal`);
  return channels;
}
