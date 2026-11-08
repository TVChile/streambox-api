// Fuente EPG: TuVes (https://www.tuves.cl/guia-de-programacion/, pedido del usuario 08-11). La guía de TuVes la
// arma reportv.com.ar (su página la trae en un iframe: /finder/index/2354, «alineación» 2354 = la grilla de TuVes
// Chile) y entrega HTML. Son ~160 canales: casi todo cable (HBO, ESPN, Discovery, Fox/Star, Universal…) y los
// chilenos (TVN, Mega, Mega 2, CHV, Canal 13, La Red, TV+, 24 Horas, CHV Noticias, REC TV).
//
// De dónde (POST, sin cuenta ni clave):
//   - Lista de canales: /finder/channelGrid  idAlineacion=2354                        (1 pedido)
//   - Un canal:         /finder/channel      idAlineacion=2354&idSenial=<id>&fecha=AAAA-MM-DD&hora=00:00
//     Trae ~2 días desde la noche anterior, cada programa con «dd-mm HH:MM» (hora de Chile), título e imagen.
//     No trae la hora de fin: es el inicio del siguiente. El HTML viene en latin-1 con entidades (&oacute;…).
//
// Los canales que ya trae otra fuente usan su mismo id (ALIAS); los demás, el nombre en minúsculas con guiones
// sin «HD»/«SD» (igual que los slugs de mi.tv y EPGCL: «espn», «hbo»…), así se complementan. Las versiones SD y HD
// de un mismo canal dan la misma programación: se pide solo una. Se saltan los de adultos.
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). 1 + ~120 pedidos (~50 KB) por vuelta, 3 a la
// vez. La app no baja estos canales salvo los que usa algún canal de /tv (index.json; ver build.js).

import { pool } from '../images.js';

export const id = 'tuves';
export const name = 'TuVes';

const BASE = 'https://www.reportv.com.ar/finder';
const LINEUP = 2354;
const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const SKIP = /venus|playboy|private|hot ?go|sextreme/i;

// Nombre (en minúsculas, sin HD/SD) → id EPG de un canal que ya trae otra fuente
const ALIAS = {
  'tvn chile': 'tvn', 'tvn chile nacional': 'tvn', 'mega': 'mega', 'megavision': 'mega', 'mega 2': 'mega2',
  'chilevision': 'chv', 'canal 13': 'canal13', 'canal 13 chile': 'canal13', 'tv+': 'tvmas', 'tvn 24 hs': '24horas',
  'chv noticias': 'chvnoticias', 'red': 'la-red', 'rec tv': 'rec-tv',
};

const ENT = { aacute: 'á', eacute: 'é', iacute: 'í', oacute: 'ó', uacute: 'ú', Aacute: 'Á', Eacute: 'É', Iacute: 'Í', Oacute: 'Ó', Uacute: 'Ú', ntilde: 'ñ', Ntilde: 'Ñ', uuml: 'ü', Uuml: 'Ü', amp: '&', quot: '"', apos: "'", lt: '<', gt: '>', nbsp: ' ', iexcl: '¡', iquest: '¿', ordm: 'º', ordf: 'ª', deg: '°' };
// Algunas partes de la página traen UTF-8 que se leyó como latin-1 («Â¡Shazam!», «TeletÃ³n»): se arregla
function fixUtf8(s) {
  if (!/[ÃÂ]/.test(s)) return s;
  try { return new TextDecoder('utf-8', { fatal: true }).decode(Uint8Array.from(s, (c) => c.charCodeAt(0) & 0xff)); } catch { return s; }
}
const decode = (s) => fixUtf8(String(s || ''))
  .replace(/<[^>]+>/g, ' ')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&([a-zA-Z]+);/g, (m, n) => ENT[n] ?? m)
  .replace(/\s+/g, ' ').trim();
const norm = (s) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const baseName = (n) => norm(n).replace(/\(.*?\)/g, ' ').replace(/\b(hd|sd|se copia de sd)\b/g, ' ').replace(/\s+/g, ' ').trim();
const slug = (s) => s.replace(/\+/g, ' mas ').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');

async function post(path, body, enc = 'latin1') {
  const res = await fetch(`${BASE}/${path}`, {
    method: 'POST',
    headers: { 'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8', 'X-Requested-With': 'XMLHttpRequest', Referer: `${BASE}/index/${LINEUP}` },
    body: new URLSearchParams(body),
  });
  if (!res.ok) throw new Error(`${path} HTTP ${res.status}`);
  return new TextDecoder(enc).decode(await res.arrayBuffer());
}

// Fecha y hora de Chile de ahora: { y, m, d, ymd }
function chileToday() {
  const p = Object.fromEntries(new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(new Date()).map((x) => [x.type, x.value]));
  return { y: +p.year, m: +p.month, d: +p.day, ymd: `${p.year}-${p.month}-${p.day}` };
}
// Día de la semana (1 = lunes … 7 = domingo) de una fecha del calendario
const isoDay = (y, m, d) => ((new Date(Date.UTC(y, m - 1, d)).getUTCDay() + 6) % 7) + 1;

async function listChannels() {
  // Los nombres del «alt» vienen en UTF-8 (el resto de las páginas, en latin-1)
  const html = await post('channelGrid', { idAlineacion: LINEUP }, 'utf-8');
  const out = [];
  for (const m of html.matchAll(/id='(\d+)'><img[^>]*alt='([^']*)'\s*\/?><span class='titulo'>(\d+)</g)) {
    // El «alt» viene con los acentos mal codificados (UTF-8 leído como latin-1): se arregla
    out.push({ sid: m[1], name: decode(m[2]), num: m[3] });
  }
  if (out.length < 20) throw new Error(`lista de canales con ${out.length} (¿cambió la página?)`);
  return out;
}

async function fetchChannel(c, today) {
  const html = await post('channel', { idAlineacion: LINEUP, idSenial: c.sid, fecha: today.ymd, hora: '00:00' });
  // La página repite la lista (vista de celular y de computador): se toma cada programa una vez, por su id
  // Dos formatos: arriba «Ahora / Próximo» (<div class='… channel-programa …'>, fecha «dd-mm HH:MM») y la lista
  // «Más tarde» (<div class='item item-program …'>, fecha «dd/mm HH:MM», con el nombre del episodio)
  const seen = new Set();
  const items = [];
  const blocks = [
    ...html.matchAll(/<div class='[^']*channel-programa[^']*'\s+id='([^']+)'>([\s\S]*?)<\/div>\s*<\/div>/g),
    ...html.matchAll(/<div class='item item-program[^']*'\s+id='([^']+)'>([\s\S]*?)<\/a><\/div>/g),
  ];
  for (const m of blocks) {
    if (seen.has(m[1])) continue;
    seen.add(m[1]);
    const body = m[2];
    const title = decode(/<p class='evento_titulo texto_a_continuacion[^']*'>([\s\S]*?)<\/p>/.exec(body)?.[1] ?? /<span>([\s\S]*?)<\/span>\s*<br\s*\/?>/.exec(body)?.[1]);
    const when = /(\d{2})[-/](\d{2})\s+(\d{2}):(\d{2})hs/.exec(body);
    if (!title || !when) continue;
    const ep = decode(/class='evento_titulo capitulo'>\s*Episodio:\s*<br\s*\/?>([\s\S]*?)<\/p>/.exec(body)?.[1]);
    const dd = +when[1], mm = +when[2];
    // Año: el de hoy, salvo el cruce de diciembre a enero
    let y = today.y;
    if (mm === 12 && today.m === 1) y--; else if (mm === 1 && today.m === 12) y++;
    const img = /(?:data-src|src)='([^']*\/Programas\/[^']+)'/.exec(body)?.[1] || null;
    items.push({
      key: `${y}${String(mm).padStart(2, '0')}${String(dd).padStart(2, '0')}${when[3]}${when[4]}`,
      day: isoDay(y, mm, dd), start: `${when[3]}:${when[4]}`, title,
      image: img ? img.replace(/^http:/, 'https:') : null,
      desc: ep && norm(ep) !== norm(title) ? ep : null,
    });
  }
  if (!items.length) throw new Error('sin programas');
  items.sort((a, b) => a.key.localeCompare(b.key));
  // Fin = inicio del siguiente (aunque sea del otro día); el último lo calcula build.js. Máximo 7 días distintos.
  const grid = {};
  const days = new Set();
  items.forEach((p, i) => {
    if (!days.has(p.key.slice(0, 8)) && days.size >= 7) return;
    days.add(p.key.slice(0, 8));
    const next = items[i + 1];
    (grid[p.day] ||= []).push({ start: p.start, stop: next ? next.start : undefined, title: p.title, image: p.image, desc: p.desc });
  });
  return grid;
}

export async function fetchSource() {
  const all = await listChannels();
  const today = chileToday();
  // Una sola versión de cada canal (SD y HD traen lo mismo) y sin los de adultos
  const picked = new Map();
  for (const c of all) {
    if (SKIP.test(c.name)) continue;
    const b = baseName(c.name);
    const cid = ALIAS[b] || slug(b);
    if (!cid || picked.has(cid)) continue;
    picked.set(cid, { ...c, cid, label: c.name.replace(/\s*\((?:se copia de sd|\d+\w*)\)\s*/gi, ' ').replace(/\s+HD\s*$/i, '').trim() });
  }
  const channels = [];
  let fails = 0;
  await pool([...picked.values()], 3, async (c) => {
    try {
      const grid = await fetchChannel(c, today);
      channels.push({ id: c.cid, name: c.label, tz: TZ, source: id, grid, tvgId: [...new Set([c.cid, c.cid.replace(/-/g, ''), c.label])] });
    } catch {
      fails++;
    }
  });
  if (!channels.length) throw new Error('TuVes: ningún canal respondió');
  console.log(`[epg] TuVes: ${channels.length} de ${picked.size} canales con programación (${fails} sin datos)`);
  return channels.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
