// Fuente EPG: pantallazo.cl (Chile). Cubre muchos canales chilenos (TVN, CHV, Canal 13, 24 Horas,
// T13, TV+, Bío Bío TV, TV Chile, TV Senado, etc.) y es respaldo de Mega y Mega 2.
//
// De dónde: la misma API JSON que usa su página para llenar la guía y marcar "AHORA":
//   https://tvdaldia.cl/programacion-tv/<ruta>/?epg_json=<slug>
// Devuelve { channel, metadata, events: [{ title, beginTime, endTime, synopsis, pictures[], genre,
// episodeTitle, isLive, ... }] } con ~3 días (desde las 06:00 de hoy), horas con zona de Chile,
// sin cuenta ni clave. (Antes se leía el HTML, que solo trae lo del servidor y le faltaban
// programas que la página agrega después con esta API; p. ej. "La ruta del agua" en Mega 2.)
//
// Cada programa se guarda bajo su día de la semana (hora de Chile) con su inicio y su FIN reales.
// El cliente calcula AHORA/SIGUIENTE con el reloj (zona de Chile).
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). 1 descarga por canal y por
// vuelta del build (~35 KB). Si un canal no responde (o lo frena un desafío de Cloudflare), se
// omite ese canal y los demás siguen.

import { pool, probe, dropImages } from '../images.js';

export const id = 'pantallazo';
export const name = 'Pantallazo';

const TZ = 'America/Santiago';
// 02-01-2027: pantallazo.cl se mudó a tvdaldia.cl (la dirección vieja redirige mal y respondía «canal no encontrado»)
const BASE = 'https://tvdaldia.cl/programacion-tv';

// Canales que se piden. 'id' es el id EPG (con el que se emparejan los canales de /tv en channels.json);
// 'path' es la ruta de la página en pantallazo y 'slug' el nombre del canal en su API.
const CHANNELS = [
  { id: 'tvn', path: 'tvn', slug: 'tvn', name: 'TVN' },
  { id: 'chv', path: 'chv', slug: 'chv', name: 'Chilevisión' },
  { id: 'canal13', path: 'canal-13', slug: 'canal13', name: 'Canal 13' },
  { id: 'tvmas', path: 'tv-mas', slug: 'tvmas', name: 'TV+' },
  { id: '24horas', path: '24-horas', slug: '24horas', name: '24 Horas' },
  { id: 't13', path: 't13-en-vivo', slug: 't13envivo', name: 'T13 En Vivo' },
  { id: 'tvchile', path: 'tv-chile', slug: 'tvchile', name: 'TV Chile' },
  { id: 'biobiotv', path: 'bio-bio-tv', slug: 'biobiotv', name: 'Bío Bío TV' },
  { id: 'chvnoticias', path: 'chv-noticias', slug: 'chvnoticias', name: 'CHV Noticias' },
  // TV Senado y Cámara de Diputados ya no están en el sitio (02-01-2027): las cubren EPGCL, mi.tv y Zapping
  { id: 'tvn-3', path: 'tvn-3', slug: 'tvn3', name: 'TVN3' }, // 09-12: EPGCL solo trae el día de hoy
  // Respaldo de mega.cl (fuente principal de Mega y Mega 2): completa descripción/imagen y, si mega.cl
  // falla, entra con su parrilla
  { id: 'mega', path: 'mega', slug: 'mega', name: 'Mega' },
  { id: 'mega2', path: 'mega-2', slug: 'mega2', name: 'Mega 2' },
];

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36';
const DOW = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
const fmt = new Intl.DateTimeFormat('en-US', { timeZone: TZ, weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });

// Fecha ISO con zona → { day: 1..7 (lunes..domingo), hm: "HH:MM" } en hora de Chile
function local(iso) {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return null;
  const p = Object.fromEntries(fmt.formatToParts(d).map((x) => [x.type, x.value]));
  return { day: DOW[p.weekday], hm: `${p.hour.padStart(2, '0')}:${p.minute}` };
}

const clean = (s) => (typeof s === 'string' ? s.replace(/\s+/g, ' ').trim() : '');

async function fetchChannel(ch) {
  const res = await fetch(`${BASE}/${ch.path}/?epg_json=${ch.slug}`, {
    headers: { 'User-Agent': UA, Accept: 'application/json', 'Accept-Language': 'es-CL,es;q=0.9' },
  });
  if (!res.ok) throw new Error(`${ch.slug} HTTP ${res.status}`);
  const data = await res.json();
  const events = Array.isArray(data?.events) ? data.events : [];
  const grid = {};
  let n = 0;
  for (const e of events) {
    // Bloques de relleno (14-11: «Mega» de 06:00 a 10:00…, con fallback: true y totalEvents 0) cuando
    // pantallazo no tiene la programación: se saltan, así no tapan a Movistar/EPGCL que sí la traen.
    if (e.fallback === true) continue;
    const title = clean(e.title);
    const b = local(e.beginTime); const f = local(e.endTime);
    if (!title || !b) continue;
    // Si el capítulo tiene nombre propio, va delante de la sinopsis
    const ep = clean(e.episodeTitle);
    const syn = clean(e.synopsis);
    const desc = [ep && ep.toLowerCase() !== title.toLowerCase() ? ep : '', syn].filter(Boolean).join(' · ') || null;
    // Sin el logo genérico de pantallazo (viene como ?epg_img=fallback cuando el programa no tiene foto)
    const image = Array.isArray(e.pictures) ? e.pictures.find((u) => typeof u === 'string' && u.startsWith('https://') && !/[?&]epg_img=fallback\b/.test(u)) || null : null;
    (grid[b.day] ||= []).push({ start: b.hm, stop: f ? f.hm : undefined, title, desc, image });
    n++;
  }
  if (!n) throw new Error(`${ch.slug}: sin programas (¿cambió la API o lo frenó Cloudflare?)`);
  return grid;
}

export async function fetchSource() {
  const channels = [];
  for (const ch of CHANNELS) {
    try {
      channels.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid: await fetchChannel(ch) });
    } catch (e) {
      console.error(`[epg] pantallazo ${ch.slug}: ${e.message} (se omite)`);
    }
  }
  if (!channels.length) throw new Error('pantallazo: ningún canal respondió');
  await cleanImages(channels);
  return channels;
}

// Quita las imágenes que no son del programa (pedido del usuario, 06-11). Además de las marcadas
// "fallback", pantallazo entrega su logo genérico con el nombre del programa cuando no tiene foto
// (p. ej. ?epg_img=chvnoticiasinforma). Se pide solo la CABECERA de cada imagen distinta y se descarta
// si no es una imagen o si es idéntica al logo genérico (misma etiqueta, o mismo tipo y tamaño).
// Consumo: ~270 cabeceras (sin bajar las imágenes) por vuelta del build, en GitHub Actions.
async function cleanImages(chans) {
  const fb = await probe(`${BASE}/tvn/?epg_img=fallback`, { head: true });
  if (!fb.ok) { console.error('[epg] pantallazo: no se pudo revisar el logo genérico; las imágenes quedan sin revisar'); return; }
  const urls = [...new Set(chans.flatMap((c) => Object.values(c.grid).flat().map((p) => p.image).filter(Boolean)))];
  const info = await pool(urls, 8, (u) => probe(u, { head: true }));
  const bad = new Set();
  urls.forEach((u, i) => {
    const r = info[i];
    if (!r.ok || (fb.etag && r.etag === fb.etag) || (r.type === fb.type && r.size === fb.size)) bad.add(u);
  });
  const n = dropImages(chans, bad);
  console.log(`[epg] pantallazo: ${bad.size} de ${urls.length} imágenes no son del programa (quitadas de ${n} programas)`);
}
