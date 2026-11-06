// Fuente EPG: Mega (Chile). Canales "Mega" y "Mega 2".
//
// De dónde salen los datos: la propia página pública https://www.mega.cl/programacion/
// trae la parrilla SEMANAL dentro del HTML (no hace falta ninguna cuenta, clave ni API privada).
// Cada canal tiene 7 bloques de día (Lunes a Domingo) y dentro cada programa es:
//   <div class="title">Nombre</div> <div class="date">HH:MM</div>  (+ una imagen opcional)
// La hora es la de INICIO; el fin de un programa es el inicio del siguiente (lo calcula build.js).
//
// Es una parrilla semanal que se repite por día de la semana (no por fecha), así que el cliente
// (app/web) toma el día de la semana y la hora de AHORA (zona de Chile) y busca el programa en curso.
//
// Consumo (REGLA 1): 1 sola descarga HTTP a mega.cl por ejecución del build (el build corre en
// GitHub Actions, NO en el Worker ni en D1: no gasta nada de los límites de Cloudflare ni de las
// cuentas de las fuentes). Si mega.cl no responde, se lanza un error y build.js simplemente omite
// esta fuente en esa vuelta (la EPG anterior publicada se mantiene).

export const id = 'mega';
export const name = 'Mega';

const URL = 'https://www.mega.cl/programacion/';
const TZ = 'America/Santiago';

// Nombre interno de cada pestaña -> datos del canal EPG.
// El id es el "slug" con el que la app/web piden la guía (epg/<id>.json) y el que se empareja
// con el tvg-id del canal en /tv (ver epg/channels.json).
const CHANNELS = {
  mega: { id: 'mega', name: 'Mega' },
  megados: { id: 'mega2', name: 'Mega 2' },
};

function decode(s) {
  return s
    .replace(/<[^>]+>/g, '')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#0?39;|&apos;/g, "'")
    .replace(/&aacute;/g, 'á').replace(/&eacute;/g, 'é').replace(/&iacute;/g, 'í')
    .replace(/&oacute;/g, 'ó').replace(/&uacute;/g, 'ú').replace(/&ntilde;/g, 'ñ')
    .replace(/&nbsp;/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

// Extrae los <article> de un bloque de día y devuelve [{start, title, image, link}, ...]
function parseDay(body) {
  const out = [];
  for (const m of body.matchAll(/<article class="item[^]*?<\/article>/g)) {
    const art = m[0];
    const t = art.match(/<div class="title">([^]*?)<\/div>/);
    const d = art.match(/<div class="date">\s*(\d{1,2}:\d{2})\s*<\/div>/);
    if (!t || !d) continue;
    const img = art.match(/data-src="([^"?]+)/);
    const link = art.match(/<a href="([^"]+)"/);
    out.push({
      start: d[1].padStart(5, '0'),
      title: decode(t[1]),
      image: img ? img[1] : null,
      link: link ? link[1] : null,
    });
  }
  return out;
}

export async function fetchSource() {
  const res = await fetch(URL, {
    headers: {
      // Como un navegador normal (no mandar datos personales del usuario).
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36',
      'Accept-Language': 'es-CL,es;q=0.9',
    },
  });
  if (!res.ok) throw new Error(`mega.cl respondió ${res.status}`);
  const html = await res.text();

  const channels = {};
  for (const key of Object.keys(CHANNELS)) {
    const info = CHANNELS[key];
    channels[info.id] = { id: info.id, name: info.name, tz: TZ, source: id, grid: {} };
  }

  // Cada bloque de día: id="day-<canal>-<N>" ... hasta el próximo id="day-..." (o el fin).
  // N: 1=Lunes ... 7=Domingo (coincide con el día ISO de JS/Kotlin).
  const re = /id="day-(mega|megados)-([1-7])"[^>]*>([^]*?)(?=id="day-(?:mega|megados)-[1-7]"|$)/g;
  let count = 0;
  for (const m of html.matchAll(re)) {
    const info = CHANNELS[m[1]];
    if (!info) continue;
    const day = m[2];
    const items = parseDay(m[3]);
    if (items.length) {
      channels[info.id].grid[day] = items;
      count += items.length;
    }
  }
  if (!count) throw new Error('mega.cl: no se encontró ningún programa (¿cambió el HTML?)');

  return Object.values(channels).filter((c) => Object.keys(c.grid).length);
}
