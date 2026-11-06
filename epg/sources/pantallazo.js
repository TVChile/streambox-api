// Fuente EPG: pantallazo.cl (Chile). Cubre muchos canales abiertos chilenos (TVN, CHV, Canal 13,
// 24 Horas, T13, TV+, Bío Bío TV, TV Chile, etc.). De dónde: la página pública por canal
// https://pantallazo.cl/programacion-tv/<slug>/ trae la parrilla del DÍA en el HTML, en hora de
// Chile Continental (UTC-3), sin cuenta ni clave. Cada programa:
//   <div class="program-item ..."> ... <span class="time-chip">HH:MM</span> ...
//       <div class="program-name">Nombre</div> <p class="program-desc">Descripción</p>
//       <div class="program-thumb" style="background-image:url('…?epg_img=…')"> (miniatura)
//
// A diferencia de mega.cl (parrilla semanal), pantallazo solo da el DÍA en curso (06:00 → 05:30 del
// día siguiente). Por eso se guarda bajo el día de HOY, y los programas de madrugada (antes de las
// 06:00, que en realidad son del día siguiente) se guardan TAMBIÉN bajo el día de mañana, para que
// de madrugada la guía siga bien. El cliente calcula AHORA/SIGUIENTE con el reloj (zona de Chile).
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). 1 descarga HTTP por canal y
// por vuelta del build. Si un canal no responde (o lo frena un desafío de Cloudflare), se omite ese
// canal y los demás siguen.

export const id = 'pantallazo';
export const name = 'Pantallazo';

const TZ = 'America/Santiago';

// Canales que se piden. 'id' es el id EPG (con el que se emparejan los canales de /tv en channels.json);
// 'slug' es la URL de pantallazo; 'name' el nombre que se muestra.
const CHANNELS = [
  { id: 'tvn', slug: 'tvn', name: 'TVN' },
  { id: 'chv', slug: 'chv', name: 'Chilevisión' },
  { id: 'canal13', slug: 'canal-13', name: 'Canal 13' },
  { id: 'tvmas', slug: 'tv-mas', name: 'TV+' },
  { id: '24horas', slug: '24-horas', name: '24 Horas' },
  { id: 't13', slug: 't13-en-vivo', name: 'T13 En Vivo' },
  { id: 'tvchile', slug: 'tv-chile', name: 'TV Chile' },
  { id: 'biobiotv', slug: 'bio-bio-tv', name: 'Bío Bío TV' },
  // Respaldo de mega.cl (fuente principal de Mega y Mega 2): completa descripción/imagen y, si mega.cl
  // falla, entra con la parrilla de hoy
  { id: 'mega', slug: 'mega', name: 'Mega' },
  { id: 'mega2', slug: 'mega-2', name: 'Mega 2' },
];

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';

function ents(s) {
  return s
    .replace(/<[^>]+>/g, ' ')
    .replace(/&#0?39;|&apos;/g, "'").replace(/&quot;/g, '"').replace(/&amp;/g, '&')
    .replace(/&nbsp;/g, ' ').replace(/&aacute;/gi, 'á').replace(/&eacute;/gi, 'é')
    .replace(/&iacute;/gi, 'í').replace(/&oacute;/gi, 'ó').replace(/&uacute;/gi, 'ú')
    .replace(/&ntilde;/gi, 'ñ').replace(/\s+/g, ' ').trim();
}

// Día ISO (1=lunes … 7=domingo) de HOY en Chile
function isoToday() {
  const name = new Intl.DateTimeFormat('en-US', { timeZone: TZ, weekday: 'long' }).format(new Date());
  return { Monday: 1, Tuesday: 2, Wednesday: 3, Thursday: 4, Friday: 5, Saturday: 6, Sunday: 7 }[name] || 1;
}

function parsePrograms(html) {
  const out = [];
  for (const m of html.matchAll(/<div class="program-item[^"]*"([^]*?)(?=<div class="program-item|<\/section|<\/main)/g)) {
    const seg = m[1];
    const time = seg.match(/time-chip[^>]*>\s*(\d{1,2}:\d{2})/);
    const nameHtml = seg.match(/class="program-name"[^>]*>([^]*?)<\/(?:div|h[1-6]|span)>/);
    if (!time || !nameHtml) continue;
    const descHtml = seg.match(/class="program-desc"[^>]*>([^]*?)<\/p>/);
    const imgRaw = seg.match(/background-image:url\(&#0?39;([^&]+?)&#0?39;/) || seg.match(/background-image:url\(['"]?([^'")]+)/);
    const title = ents(nameHtml[1]);
    if (!title) continue;
    out.push({
      start: time[1].padStart(5, '0'),
      title,
      desc: descHtml ? ents(descHtml[1]) || null : null,
      image: imgRaw ? imgRaw[1].replace(/&amp;/g, '&') : null,
    });
  }
  return out;
}

async function fetchChannel(ch) {
  const res = await fetch(`https://pantallazo.cl/programacion-tv/${ch.slug}/`, {
    headers: { 'User-Agent': UA, 'Accept-Language': 'es-CL,es;q=0.9' },
  });
  if (!res.ok) throw new Error(`${ch.slug} HTTP ${res.status}`);
  const progs = parsePrograms(await res.text());
  if (!progs.length) throw new Error(`${ch.slug}: parrilla vacía (¿cambió el HTML o lo frenó Cloudflare?)`);
  return progs;
}

export async function fetchSource() {
  const today = isoToday();
  const tomorrow = (today % 7) + 1;
  const channels = [];
  for (const ch of CHANNELS) {
    try {
      const progs = await fetchChannel(ch);
      const grid = {};
      grid[today] = progs; // el día completo de hoy
      // Los de madrugada (antes de las 06:00) son en realidad del día siguiente: se guardan también ahí
      const early = progs.filter((p) => p.start < '06:00');
      if (early.length) grid[tomorrow] = early;
      channels.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid });
    } catch (e) {
      console.error(`[epg] pantallazo ${ch.slug}: ${e.message} (se omite)`);
    }
  }
  if (!channels.length) throw new Error('pantallazo: ningún canal respondió');
  return channels;
}
