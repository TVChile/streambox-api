// Fuente EPG: On TV Tonight (ontvtonight.com, guía de EE. UU.; 09-12, pedido del usuario: «integra esta fuente para
// TV Chile»). Trae la grilla de TV Chile (la señal internacional de TVN) día por día y, en la ficha de cada programa,
// una foto ancha y una descripción corta en español. Para TV Chile es RESPALDO: sus horarios van corridos (~15 min;
// el 09-12 a las 2:46 daban «Aquelarre» como decía pantallazo y On TV Tonight decía «El Medio Día» hasta las 3:00), así
// que pantallazo manda y esta solo completa fotos y descripciones por el nombre del programa (build.js) y días que falten.
//
// De dónde:
//   - Grilla: https://www.ontvtonight.com/guide/listings/channel/<id>/<slug>.html?dt=AAAA-MM-DD (1 página por día).
//     Las horas vienen en hora central de EE. UU. (America/Chicago: «6:00 pm 24 Horas Central» = 21:00 de Chile);
//     el primer programa puede ser del día anterior (lo marca con la fecha al lado).
//   - Ficha: el enlace de cada programa (/guide/listings/<n>/<slug>/): og:image (foto) y el párrafo de descripción.
//     Algunas fotos no existen (su servidor responde 307 sin imagen): se prueba cada una con HEAD y se descarta.
// Sin cuenta ni clave.
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). Por vuelta: 4 páginas de grilla (~40 KB) +
// 1 ficha y 1 HEAD por programa distinto (~20). 0 en la app.

export const id = 'ontvtonight';
export const name = 'On TV Tonight';

const TZ = 'America/Santiago';
const SRC_TZ = 'America/Chicago';
const BASE = 'https://www.ontvtonight.com';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const DAYS = 4;

// Canales que se toman: página de la grilla → canal de la guía
const WANT = [
  { path: '/guide/listings/channel/69035576/tv-chile.html', id: 'tvchile', name: 'TV Chile' },
];

const decode = (s) => String(s || '')
  .replace(/<[^>]+>/g, ' ')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&#039;|&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();

async function get(url) {
  const r = await fetch(url, { headers: { 'User-Agent': UA, 'Accept-Language': 'es,en;q=0.8' }, signal: AbortSignal.timeout(20000) });
  if (!r.ok) throw new Error(`HTTP ${r.status} ${url}`);
  return r.text();
}

// Hora de pared de una zona → milisegundos (busca el desfase de esa zona en ese momento)
function zonedMs(date, hm, tz) {
  const [y, mo, d] = date.split('-').map(Number); const [h, mi] = hm.split(':').map(Number);
  let ms = Date.UTC(y, mo - 1, d, h, mi);
  for (let i = 0; i < 2; i++) {
    const p = Object.fromEntries(new Intl.DateTimeFormat('en-CA', { timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
      .formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
    const seen = Date.UTC(+p.year, +p.month - 1, +p.day, +p.hour, +p.minute);
    ms += Date.UTC(y, mo - 1, d, h, mi) - seen;
  }
  return ms;
}
const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}`, date: `${p.year}-${p.month}-${p.day}` };
}
const dateIn = (ms, tz) => new Intl.DateTimeFormat('en-CA', { timeZone: tz }).format(new Date(ms));
const addDays = (date, n) => new Date(Date.parse(`${date}T12:00:00Z`) + n * 86400000).toISOString().slice(0, 10);

function to24(t) {
  const m = /(\d{1,2}):(\d{2})\s*(am|pm)/i.exec(t);
  if (!m) return null;
  let h = Number(m[1]) % 12; if (/pm/i.test(m[3])) h += 12;
  return `${String(h).padStart(2, '0')}:${m[2]}`;
}

// Una página de la grilla → [{ ms, title, link }]
function parseDay(html, date) {
  const out = [];
  for (const m of html.matchAll(/<tr>\s*<td class="ott-channel-time-cell">([\s\S]*?)<\/tr>/g)) {
    const row = m[1];
    const hm = to24(/ott-channel-time">([^<]*)</.exec(row)?.[1] || '');
    const a = /ott-channel-show__title">\s*<a href="([^"]+)">([\s\S]*?)<\/a>/.exec(row);
    if (!hm || !a) continue;
    const title = decode(a[2]);
    if (!title) continue;
    const day = /ott-channel-date-note">(\d{4}-\d{2}-\d{2})</.exec(row)?.[1] || date;
    out.push({ ms: zonedMs(day, hm, SRC_TZ), title, link: a[1].replace(/#.*$/, '') });
  }
  return out;
}

// Ficha del programa: foto (solo si existe de verdad) y descripción
async function programInfo(link) {
  const html = await get(link.startsWith('http') ? link : BASE + link);
  let image = /property="og:image" content="([^"]+)"/.exec(html)?.[1] || /og:image" content="([^"]+)"/.exec(html)?.[1] || null;
  if (image && !/prog-images/.test(image)) image = null; // logo genérico del sitio
  if (image) {
    try {
      const r = await fetch(image, { method: 'HEAD', redirect: 'manual', headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(15000) });
      if (r.status !== 200 || !/image/.test(r.headers.get('content-type') || '')) image = null;
    } catch { image = null; }
  }
  // La descripción es el párrafo que no es texto del sitio (en inglés)
  let desc = null;
  for (const m of html.matchAll(/<p[^>]*>([\s\S]*?)<\/p>/g)) {
    const t = decode(m[1]);
    if (t.length < 25 || t.length > 600) continue;
    if (/On TV Tonight|ZIP code|is next on|is on TV|streaming service|Check back|Tap a star|quick overview|listings|airings|cookies|privacy/i.test(t)) continue;
    desc = t; break;
  }
  return { image, desc };
}

export async function fetchSource() {
  const out = [];
  const firstDate = dateIn(Date.now(), SRC_TZ);
  for (const ch of WANT) {
    const rows = [];
    for (let i = 0; i < DAYS; i++) {
      const date = addDays(firstDate, i);
      try { rows.push(...parseDay(await get(`${BASE}${ch.path}?dt=${date}`), date)); } catch (e) { console.error(`[epg] On TV Tonight ${ch.name} ${date}: ${e.message}`); }
    }
    if (!rows.length) continue;
    // Sin repetidos (el último del día y el primero del siguiente pueden ser el mismo) y en orden
    const seen = new Set();
    const list = rows.filter((r) => { const k = `${r.ms}|${r.title}`; if (seen.has(k)) return false; seen.add(k); return true; }).sort((a, b) => a.ms - b.ms);
    // Fichas: una por programa distinto, de a 4
    const links = [...new Set(list.map((r) => r.link))];
    const info = new Map();
    let i = 0;
    await Promise.all([0, 1, 2, 3].map(async () => {
      while (i < links.length) { const l = links[i++]; info.set(l, await programInfo(l).catch(() => ({}))); }
    }));
    const grid = {};
    const today = local(Date.now()).date;
    list.forEach((r, j) => {
      const next = list[j + 1];
      if (!next) return; // sin fin conocido
      const b = local(r.ms); const f = local(next.ms);
      if (b.date < today && f.date < today) return;
      const inf = info.get(r.link) || {};
      if (/^programaci[oó]n pagada$/i.test(r.title)) r.title = 'Infomerciales';
      (grid[b.day] ||= []).push({ start: b.hm, stop: f.hm, title: r.title, desc: inf.desc || null, image: inf.image || null });
    });
    const n = Object.values(grid).flat().length;
    const im = Object.values(grid).flat().filter((p) => p.image).length;
    console.log(`[epg] On TV Tonight: ${ch.name} ${n} programas (${im} con foto)`);
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid, tvgId: [ch.id] });
  }
  if (!out.length) throw new Error('sin programas (¿cambió la página?)');
  return out;
}
