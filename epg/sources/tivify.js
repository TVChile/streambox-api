// Fuente EPG: Tivify (tivify.tv, plataforma de TVUP). Sirve para canales internacionales que Tivify
// emite: hoy Love The Planet y DW en español.
//
// De dónde: la misma guía que usa su web sin iniciar sesión (visitante anónimo). Es un JSON por día
// (fecha UTC) en su CDN, con TODOS sus canales (~300) y mucha información por programa:
//   https://mediasync.tvup.cloud/media/carrier/<carrier anónimo>/epg/<año>/<mes>/<día>.json
//   [{ channelName, title, beginTime, endTime (UTC), synopsis, synopsisLong, season, episode,
//      episodeTitle, year, actors, directors, ageCode, moviePictures: { photo, background, poster,
//      photoSrc, … } }, …]
// Las imágenes relativas van sobre https://media.tvup.cloud. Hay ~3 días (hoy, mañana y pasado).
// El carrier anónimo y las direcciones salen del código de su web (assets/index-*.js).
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). 3 descargas por vuelta del
// build (una por día, ~10-16 MB cada una, porque traen todos sus canales); de cada archivo se usan
// solo los canales de la lista de abajo. Si un día no responde, se usan los demás.

export const id = 'tivify';
export const name = 'Tivify';

const TZ = 'America/Santiago';
const CARRIER = '5ea94948bf8cbb0072c89fa6'; // visitante anónimo de Tivify
const CDN = 'https://mediasync.tvup.cloud';
const MEDIA = 'https://media.tvup.cloud';
const DAYS = 3; // hoy, mañana y pasado (fechas UTC)

// 'channelName' es el nombre interno del canal en la guía de Tivify; 'id' el id EPG (channels.json).
const CHANNELS = [
  { id: 'lovetheplanet', channelName: 'lovenature', name: 'Love The Planet' },
  { id: 'dw', channelName: 'INT20', name: 'DW en español' },
];

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';
const DOW = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
const fmt = new Intl.DateTimeFormat('en-US', { timeZone: TZ, weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });

// Fecha ISO (UTC) → { day: 1..7 (lunes..domingo), hm: "HH:MM" } en hora de Chile
function local(iso) {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return null;
  const p = Object.fromEntries(fmt.formatToParts(d).map((x) => [x.type, x.value]));
  return { day: DOW[p.weekday], hm: `${p.hour.padStart(2, '0')}:${p.minute}` };
}

const clean = (s) => (typeof s === 'string' ? s.replace(/\s+/g, ' ').trim() : '');

// La imagen más útil del programa (apaisada, para el recuadro de arriba y la franja): la foto 16:9
// propia del programa si la hay; si no, el fondo. La genérica del canal no se usa (no es del programa).
function imageOf(p) {
  if (!p) return null;
  for (const u of [p.photoSrc, p.backgroundSrc]) if (typeof u === 'string' && u.startsWith('https://')) return u;
  // Sin la imagen genérica del canal (/canales/generic_…): no es del programa (pedido del usuario, 06-11)
  for (const u of [p.photo, p.background]) if (typeof u === 'string' && u.startsWith('/') && !u.startsWith('/canales/generic_')) return MEDIA + u;
  return null;
}

// Descripción: temporada/episodio (solo si es de verdad una serie: no "Temporada 1, episodio 1" en un
// documental de un capítulo) + la sinopsis larga (o la corta)
function descOf(e) {
  const syn = clean(e.synopsisLong) || clean(e.synopsis);
  const se = Number(e.season) || 0; const en = Number(e.episode) || 0;
  const ep = en > 0 && (se > 1 || en > 1) ? (se > 0 ? `Temporada ${se}, episodio ${en}` : `Episodio ${en}`) : '';
  return [ep, syn].filter(Boolean).join('. ') || null;
}

async function fetchDay(date) {
  const path = `${date.getUTCFullYear()}/${date.getUTCMonth() + 1}/${date.getUTCDate()}`;
  const res = await fetch(`${CDN}/media/carrier/${CARRIER}/epg/${path}.json`, {
    headers: { 'User-Agent': UA, Accept: 'application/json', Origin: 'https://www.tivify.tv', Referer: 'https://www.tivify.tv/' },
  });
  if (!res.ok) throw new Error(`día ${path} HTTP ${res.status}`);
  const data = await res.json();
  if (!Array.isArray(data)) throw new Error(`día ${path}: formato inesperado`);
  return data;
}

export async function fetchSource() {
  const wanted = new Map(CHANNELS.map((c) => [c.channelName, c]));
  const byChan = new Map(CHANNELS.map((c) => [c.id, new Map()])); // id -> (inicio UTC -> programa)
  let okDays = 0;
  for (let i = 0; i < DAYS; i++) {
    const d = new Date(Date.now() + i * 86400000);
    let events;
    try {
      events = await fetchDay(d);
      okDays++;
    } catch (e) {
      console.error(`[epg] tivify: ${e.message} (se omite ese día)`);
      continue;
    }
    for (const e of events) {
      const ch = wanted.get(e.channelName);
      if (!ch || !e.beginTime) continue;
      byChan.get(ch.id).set(e.beginTime, e); // sin repetidos entre días
    }
    events = null; // liberar memoria (cada día pesa varios MB)
  }
  if (!okDays) throw new Error('tivify: ningún día respondió');

  const channels = [];
  for (const ch of CHANNELS) {
    const grid = {};
    let n = 0;
    for (const e of byChan.get(ch.id).values()) {
      const title = clean(e.title);
      const b = local(e.beginTime); const f = local(e.endTime);
      if (!title || !b) continue;
      (grid[b.day] ||= []).push({ start: b.hm, stop: f ? f.hm : undefined, title, desc: descOf(e), image: imageOf(e.moviePictures) });
      n++;
    }
    if (n) channels.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid });
    else console.error(`[epg] tivify ${ch.channelName}: sin programas (se omite)`);
  }
  if (!channels.length) throw new Error('tivify: ningún canal con programas');
  return channels;
}
