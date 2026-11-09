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

import { pool, probe, dropImages } from '../images.js';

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
  // OJO (08-11): mega.cl arma cada día como día de TRANSMISIÓN (de la mañana hasta la madrugada siguiente): en la
  // columna del domingo, después de la noche vienen «00:00 …», «02:00 Dale Play»… que son de la madrugada del LUNES.
  // Antes se ponían en la madrugada del mismo día y la app mostraba «Dale Play» el domingo a las 2:55 cuando Mega
  // daba «Meganoticias Ahora». Ahora, cuando la hora vuelve a empezar dentro de una columna, lo que sigue va al día
  // siguiente. Si ese día ya trae en su propia columna un programa a la misma hora, manda el de su columna.
  const own = {}; const overflow = {};
  let count = 0;
  for (const m of html.matchAll(re)) {
    const info = CHANNELS[m[1]];
    if (!info) continue;
    const items = parseDay(m[3]);
    const col = Number(m[2]);
    const mins = items.map((it) => { const [hh, mi] = it.start.split(':').map(Number); return hh * 60 + mi; });
    // OJO 2 (09-11, Mega 2): su columna viene ORDENADA POR HORA del reloj, con la madrugada ARRIBA: en la del domingo,
    // «02:00 Familia por el Mundo» es la madrugada del LUNES (la página lo marcaba en vivo el lunes a las 2:13 y el
    // usuario lo vio en la TV; la app decía «Genios de la carne», que es la madrugada del martes). Si una columna no
    // da la vuelta (siempre sube) y empieza antes de las 8:00 (cuando arranca el día de Mega 2), lo que va antes del
    // primer programa de las 8:00 o más es del día siguiente.
    const ascending = mins.every((t, i) => i === 0 || t >= mins[i - 1]);
    const firstDay = mins.findIndex((t) => t >= 8 * 60);
    const earlyNext = ascending && mins.length && mins[0] < 8 * 60 && firstDay > 0 ? firstDay : 0;
    let d = col; let last = -1;
    for (const [i, it] of items.entries()) {
      const t = mins[i];
      if (i < earlyNext) { d = (col % 7) + 1; } else if (i === earlyNext && earlyNext > 0) { d = col; last = -1; }
      if (last >= 0 && t < last) d = (d % 7) + 1;
      last = t;
      const bucket = d === col ? own : overflow;
      ((bucket[info.id] ||= {})[d] ||= []).push(it);
      count++;
    }
  }
  for (const cid of Object.keys(channels)) {
    for (let d = 1; d <= 7; d++) {
      const mine = own[cid]?.[d] || [];
      const starts = new Set(mine.map((p) => p.start));
      const extra = (overflow[cid]?.[d] || []).filter((p) => !starts.has(p.start));
      if (mine.length || extra.length) channels[cid].grid[String(d)] = [...extra, ...mine];
    }
  }
  if (!count) throw new Error('mega.cl: no se encontró ningún programa (¿cambió el HTML?)');

  const out = Object.values(channels).filter((c) => Object.keys(c.grid).length);
  await cleanImages(out);
  return out;
}

// Quita las imágenes que no son del programa (pedido del usuario, 06-11). mega.cl pone a muchos
// programas sin foto un fondo genérico (bloques azules, un fondo rosado…) y algunas direcciones dan 404.
// Cada imagen distinta se baja en tamaño chico (?d=300x169, ~4-20 KB) y se descarta si:
//   1) no es una imagen (404 u otra cosa),
//   2) el MISMO contenido está en programas con títulos distintos (fondo genérico reutilizado), o
//   3) pesa menos de 5 KB en ese tamaño: son fondos de colores planos; la imagen real más simple que
//      se vio (el cartel de "Meganoticias Ahora", solo texto) pesa ~6,4 KB.
// Consumo: ~60 imágenes chicas (~0,5 MB) por vuelta del build, en GitHub Actions.
const MIN_BYTES = 5000;
async function cleanImages(chans) {
  const titles = new Map(); // dirección -> títulos que la usan
  for (const ch of chans) for (const list of Object.values(ch.grid)) for (const p of list) {
    if (!p.image) continue;
    if (!titles.has(p.image)) titles.set(p.image, new Set());
    titles.get(p.image).add(p.title.toLowerCase());
  }
  const urls = [...titles.keys()];
  const info = await pool(urls, 6, (u) => probe(`${u}?d=300x169`));
  const byHash = new Map(); // contenido -> títulos
  urls.forEach((u, i) => {
    const r = info[i]; if (!r.ok) return;
    if (!byHash.has(r.hash)) byHash.set(r.hash, new Set());
    for (const t of titles.get(u)) byHash.get(r.hash).add(t);
  });
  const bad = new Set();
  urls.forEach((u, i) => {
    const r = info[i];
    if (!r.ok || r.size < MIN_BYTES || byHash.get(r.hash).size > 1) bad.add(u);
  });
  const n = dropImages(chans, bad);
  console.log(`[epg] mega: ${bad.size} de ${urls.length} imágenes no son del programa (quitadas de ${n} programas)`);
}
