// Fuente EPG: mi.tv (guía de TV de Chile con ~200 canales). Se usa para los canales que no traen
// las demás fuentes; hoy solo 13C (13 Cultura), pedido del usuario (07-11).
//
// De dónde: el mismo trozo de HTML que su página pide para llenar la lista de un canal:
//   https://mi.tv/cl/async/channel/<slug>[/<día>]/<desfase>
// <día> vacío = hoy, "manana" o una fecha AAAA-MM-DD; <desfase> = minutos respecto de UTC (Chile:
// -180 en verano, -240 en invierno), así las horas ya vienen en hora de Chile. Cada día empieza ~06:00
// y sigue hasta la madrugada del día siguiente. Trae título, capítulo, sinopsis e imagen; no trae la
// hora de fin (build.js la calcula con el inicio del siguiente). Sin cuenta ni clave.
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). 3 descargas por canal y por
// vuelta del build (~25 KB cada una). Si un día no responde, se omite y quedan los demás.

export const id = 'mitv';
export const name = 'mi.tv';

const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';

// 'id' es el id EPG (con el que se emparejan los canales de /tv en channels.json); 'slug', el de mi.tv
const CHANNELS = [
  { id: '13c', slug: 'canal-13-c', name: '13C' },
];

const DAYS = { lunes: 1, martes: 2, miercoles: 3, jueves: 4, viernes: 5, sabado: 6, domingo: 7 };
const norm = (s) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const decode = (s) => String(s || '')
  .replace(/<[^>]+>/g, ' ')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&#039;|&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();

// Desfase actual de Chile respecto de UTC, en minutos (-180 / -240)
function chileOffset() {
  const now = new Date();
  const p = Object.fromEntries(new Intl.DateTimeFormat('en-US', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).formatToParts(now).map((x) => [x.type, x.value]));
  const local = Date.UTC(+p.year, +p.month - 1, +p.day, +p.hour, +p.minute);
  return Math.round((local - now.getTime()) / 900000) * 15; // en cuartos de hora (sin los segundos)
}
// Fecha AAAA-MM-DD de la lista de mi.tv dentro de 'plus' días. Su "hoy" va de 06:00 a 06:00 (hora de
// Chile): a la 01:00 del sábado, "hoy" todavía es el viernes.
function listDate(plus) {
  return new Intl.DateTimeFormat('en-CA', { timeZone: TZ }).format(new Date(Date.now() - 6 * 3600000 + plus * 86400000));
}

async function fetchDay(ch, day, offset) {
  const url = `https://mi.tv/cl/async/channel/${ch.slug}${day ? `/${day}` : ''}/${offset}`;
  const res = await fetch(url, { headers: { 'User-Agent': UA, 'Accept-Language': 'es-CL,es;q=0.9' } });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const html = await res.text();
  // Día de la semana de la lista: "<h1>Programación 13C <span>Viernes 6 de noviembre</span></h1>"
  const head = /<h1>[^<]*<span>\s*([^\s<]+)/.exec(html);
  let wd = head ? DAYS[norm(head[1])] : 0;
  if (!wd) throw new Error('no se encontró el día de la lista (¿cambió la página?)');
  const out = [];
  let last = -1;
  for (const li of html.match(/<li(?: class="[^"]*")?\s*>\s*<a href="\/cl\/programas\/[\s\S]*?<\/li>/g) || []) {
    const time = /class="time">\s*(\d{1,2}):(\d{2})/.exec(li);
    const title = decode(/<h2>([\s\S]*?)<\/h2>/.exec(li)?.[1]);
    if (!time || !title) continue;
    const m = Number(time[1]) * 60 + Number(time[2]);
    if (last >= 0 && m < last) wd = (wd % 7) + 1; // pasó la medianoche: día siguiente
    last = m;
    const sub = decode(/class="sub-title">([\s\S]*?)<\/span>/.exec(li)?.[1]);
    const syn = decode(/class="synopsis">([\s\S]*?)<\/p>/.exec(li)?.[1]);
    const desc = [sub && norm(sub) !== norm(title) ? sub : '', syn].filter(Boolean).join(' · ') || null;
    // Sin la imagen genérica de mi.tv (fallback_…): no es del programa
    const img = /background-image:\s*url\('([^']+)'\)/.exec(li)?.[1] || null;
    const image = img && img.startsWith('https://') && !/\/fallback_/.test(img) ? img : null;
    out.push({ day: wd, start: `${time[1].padStart(2, '0')}:${time[2]}`, title, desc, image });
  }
  if (!out.length) throw new Error('sin programas (¿cambió la página?)');
  return out;
}

async function fetchChannel(ch) {
  const offset = chileOffset();
  const grid = {};
  const seen = new Set();
  let ok = 0;
  for (const day of ['', listDate(1), listDate(2)]) {
    try {
      for (const p of await fetchDay(ch, day, offset)) {
        const k = `${p.day} ${p.start}`;
        if (seen.has(k)) continue; // la madrugada puede venir en dos listas
        seen.add(k);
        (grid[p.day] ||= []).push({ start: p.start, title: p.title, desc: p.desc, image: p.image });
      }
      ok++;
    } catch (e) {
      console.error(`[epg] mi.tv ${ch.slug} ${day || 'hoy'}: ${e.message} (se omite ese día)`);
    }
  }
  if (!ok) throw new Error('ningún día respondió');
  return grid;
}

export async function fetchSource() {
  const channels = [];
  for (const ch of CHANNELS) {
    try {
      channels.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid: await fetchChannel(ch) });
    } catch (e) {
      console.error(`[epg] mi.tv ${ch.slug}: ${e.message} (se omite)`);
    }
  }
  if (!channels.length) throw new Error('mi.tv: ningún canal respondió');
  return channels;
}
