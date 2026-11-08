// Fuente EPG: Claro TV (https://migracion.clarochilepromociones.com/claro-tv-responsivo/programacion-tv/,
// pedido del usuario 08-11). Es la grilla pública de la TV de pago de Claro Chile: ~132 canales, casi todo
// cable (Discovery, Nick, Disney, HBO, ESPN, Fox/Star, TNT, NatGeo, History…) más los chilenos abiertos
// (TVN, Mega, CHV, Canal 13, La Red, 24 Horas, CNN Chile, Vía X, Zona Latina).
//
// De dónde (sin cuenta ni clave): su página carga cada día por JSONP desde
//   https://migracion.clarochilepromociones.com/claro-tv-responsivo/html_out/MMDDYYYY.php
// (mes y día con cero, año de 4 cifras; p. ej. 11082026.php = 8 de noviembre de 2026). La respuesta es
// ({"content":"<html de la grilla>"}); cada canal es un <ul class="canal …" data-canal="N"> con un <li>
// por programa que trae <p>título</p> y <span>HH:MM  HH:MMhrs.</span> (inicio Y fin reales, hora de Chile).
// El servidor ofrece de ayer a +2 (≈4 días); se baja esa ventana. El HTML viene con los acentos mal
// codificados (UTF-8 leído como latin-1, «espÃ­as»): se arregla igual que en tuves.js.
//
// Es una fuente de RESPALDO (va antes que mi.tv porque trae la hora de fin real): pantallazo/mega/epgcl ya
// ponen los horarios y descripciones de los canales chilenos; Claro completa los días que falten y aporta
// canales de cable que las otras no tengan. Los canales que ya trae otra fuente usan su mismo id (ALIAS); los
// demás, el nombre en minúsculas con guiones (igual que los slugs de mi.tv/EPGCL/tuves, así se complementan).
// Se saltan los de adultos.
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). ~4 descargas (~770 KB cada una) por
// vuelta, 3 a la vez. La app no baja estos canales salvo los que usa algún canal de /tv (index.json; ver build.js).

import { pool } from '../images.js';

export const id = 'claro';
export const name = 'Claro TV';

const BASE = 'https://migracion.clarochilepromociones.com/claro-tv-responsivo';
const REFERER = `${BASE}/programacion-tv/`;
const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const SKIP = /venus|playboy|private|hot ?go|sextreme|sexy|adult/i;
// Días a bajar: de ayer a +3 relativos a hoy (el servidor suele tener de ayer a +2). Se quedan los que respondan.
const OFFSETS = [-1, 0, 1, 2, 3];

// Nombre del canal (en minúsculas) → id EPG de un canal que ya trae otra fuente, para que se complementen
const ALIAS = {
  tvn: 'tvn', mega: 'mega', chv: 'chv', 'canal 13': 'canal13', 'la red': 'la-red',
  'canal 24 horas': '24horas', '24 horas': '24horas', 'cnn chile': 'cnn-chile',
  'via x': 'via-x', 'zona latina': 'zona-latina', 'cnn espanol': 'cnn-en-espanol',
};
// Siglas que se dejan en mayúsculas al poner el nombre bonito
const ACR = /^(hbo|cnn|tnt|fx|axn|mtv|tcm|tve|rcn|tyc|espn\d?|a&e|natgeo|tvn|chv|dw|rcn|axn)$/i;

const ENT = { aacute: 'á', eacute: 'é', iacute: 'í', oacute: 'ó', uacute: 'ú', Aacute: 'Á', Eacute: 'É', Iacute: 'Í', Oacute: 'Ó', Uacute: 'Ú', ntilde: 'ñ', Ntilde: 'Ñ', uuml: 'ü', Uuml: 'Ü', amp: '&', quot: '"', apos: "'", lt: '<', gt: '>', nbsp: ' ', iexcl: '¡', iquest: '¿', ordm: 'º', ordf: 'ª', deg: '°' };
// Partes de la página traen UTF-8 que se leyó como latin-1 («espÃ­as», «TeletÃ³n»): se arregla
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
const norm = (s) => decode(s).toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
// Nombre base para el id: sin «HD»/«SD» (las dos versiones de un canal dan la misma programación)
const baseName = (s) => norm(s).replace(/\b(hd|sd|full ?hd)\b/g, ' ').replace(/\s+/g, ' ').trim();
const slug = (s) => s.replace(/\+/g, ' mas ').replace(/&/g, ' and ').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
const pretty = (s) => decode(s).replace(/\b(HD|SD|Full ?HD)\b/gi, ' ').toLowerCase().split(/\s+/).filter(Boolean)
  .map((w) => (ACR.test(w) ? w.toUpperCase() : w.charAt(0).toUpperCase() + w.slice(1))).join(' ');

// Día de la semana (1 = lunes … 7 = domingo) de una fecha del calendario
const isoDay = (y, m, d) => ((new Date(Date.UTC(y, m - 1, d)).getUTCDay() + 6) % 7) + 1;
// Fecha de Chile de hoy + un desfase de días: { y, m, d, file: 'MMDDYYYY' }
function chileDay(offset) {
  const p = Object.fromEntries(new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(new Date()).map((x) => [x.type, x.value]));
  const base = Date.UTC(+p.year, +p.month - 1, +p.day);
  const dt = new Date(base + offset * 86400000);
  const y = dt.getUTCFullYear(), m = dt.getUTCMonth() + 1, d = dt.getUTCDate();
  const pad = (n) => String(n).padStart(2, '0');
  return { y, m, d, file: `${pad(m)}${pad(d)}${y}` };
}

async function fetchDay(day) {
  const res = await fetch(`${BASE}/html_out/${day.file}.php`, { headers: { 'User-Agent': UA, Referer: REFERER } });
  if (!res.ok) throw new Error(`${day.file} HTTP ${res.status}`);
  const raw = (await res.text()).trim();
  // Desenvolver el JSONP: ({"content":"…"});
  const json = JSON.parse(raw.replace(/^[^({]*\(/, '').replace(/\)\s*;?\s*$/, ''));
  const html = json.content || '';
  // Nombres de canal (del carrusel de arriba): data-canal -> alt
  const names = {};
  for (const m of html.matchAll(/data-canal="(\d+)"[^>]*><img[^>]*alt="([^"]*)"/g)) names[m[1]] = decode(m[2]);
  const wd = isoDay(day.y, day.m, day.d);
  const out = []; // { num, name, progs:[{start,stop,title}] }
  for (const cm of html.matchAll(/<ul class="canal [^"]*" data-num="\d+" data-canal="(\d+)"[\s\S]*?<\/ul>/g)) {
    const num = cm[1];
    const seen = new Set();
    const progs = [];
    for (const pm of cm[0].matchAll(/<li[^>]*id="(p\d+)"[^>]*>[\s\S]*?<p>([\s\S]*?)<\/p>\s*<span>(\d{2}):(\d{2})\s+(\d{2}):(\d{2})\s*hrs/g)) {
      if (seen.has(pm[1])) continue;
      seen.add(pm[1]);
      const title = decode(pm[2]);
      if (!title) continue;
      progs.push({ start: `${pm[3]}:${pm[4]}`, stop: `${pm[5]}:${pm[6]}`, title });
    }
    if (progs.length) out.push({ num, name: names[num] || `Canal ${num}`, wd, progs });
  }
  if (!out.length) throw new Error(`${day.file}: sin canales (¿cambió la página?)`);
  return out;
}

export async function fetchSource() {
  const days = OFFSETS.map(chileDay);
  // Baja cada día; los que no existan (404) se omiten
  const byNum = new Map(); // num -> { name, grid: { wd: [progs] } }
  let okDays = 0;
  await pool(days, 3, async (day) => {
    let channels;
    try { channels = await fetchDay(day); } catch { return; }
    okDays++;
    for (const ch of channels) {
      let e = byNum.get(ch.num);
      if (!e) { e = { name: ch.name, grid: {} }; byNum.set(ch.num, e); }
      if (ch.name && ch.name.length > e.name.length) e.name = ch.name; // el nombre más completo
      e.grid[ch.wd] = ch.progs; // cada día es un día de la semana distinto (ventana de ≤5 días seguidos)
    }
  });
  if (!okDays) throw new Error('Claro: ningún día respondió');

  const channels = [];
  const usedId = new Set();
  for (const [num, e] of byNum) {
    if (SKIP.test(e.name)) continue;
    const bn = baseName(e.name);
    const cid = ALIAS[bn] || slug(bn);
    if (!cid || usedId.has(cid)) continue; // evita dos archivos con el mismo id
    usedId.add(cid);
    const label = pretty(e.name);
    channels.push({ id: cid, name: label, tz: TZ, source: id, grid: e.grid, tvgId: [...new Set([cid, cid.replace(/-/g, ''), label])] });
  }
  if (!channels.length) throw new Error('Claro: sin canales útiles');
  console.log(`[epg] Claro TV: ${channels.length} canales con programación (${okDays} de ${days.length} días)`);
  return channels.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
