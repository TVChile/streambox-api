// Fuente EPG: EPGCL (guía XMLTV pública en GitHub, pedido del usuario 07-11). Fuente "integral":
// ~660 canales (los de Chile, nacionales, regionales, de cable y los "13 …" / "Mega …" de streaming,
// más canales de otros países de Latinoamérica), con una semana por delante, inicio y fin exactos,
// descripción e imagen. Trae canales que no tiene ninguna otra fuente: Meganoticias, Megatiempo,
// 13 Viajes, 13 Cultura, Telecanal, UCV, etc.
//
// De dónde: https://raw.githubusercontent.com/Puticastillo/EPGCL/main/Publico/guia-de-programacion.xml.gz
// (~6 MB comprimido, ~55 MB de XML; se actualiza a diario). 1 descarga por vuelta del build.
//
// Limpieza (sin cosas que no son del programa): la imagen genérica (fallback.jpg / <id>_fallback.jpg) y
// el texto "La información de este programa no se encuentra disponible." se quitan.
//
// Se guardan 4 días (desde hoy a las 00:00 de Chile): la parrilla del cliente es por día de la semana y
// así los archivos quedan chicos. Los canales que ya trae otra fuente usan su mismo id (ALIAS); los
// demás, su nombre en minúsculas y con guiones (igual que los slugs de mi.tv: "la-red", "ucv-tv"), que
// sirve como tvg-id. Se saltan los de adultos (XXX…) y los de relleno (0000–0002).
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). La app no baja estos canales
// salvo los que usa algún canal de /tv (index.json; ver build.js).

import { gunzipSync } from 'node:zlib';

export const id = 'epgcl';
export const name = 'EPGCL';

const URL = 'https://raw.githubusercontent.com/Puticastillo/EPGCL/main/Publico/guia-de-programacion.xml.gz';
const TZ = 'America/Santiago';
const DAYS_KEPT = 4;

// id de EPGCL → id EPG de un canal que ya trae otra fuente (mismo canal)
const ALIAS = {
  '0103': 'tvmas', '0104': 'tvn', '0105': 'mega', '0106': 'chv', '0107': 'canal13', '0109': 'mega2',
  '0113': '13c', '0116': 'tvchile', '0142': 'tvsenado', '0143': 'cddtv', '0201': '24horas',
  '0203': 'biobiotv', '0205': 'dw', '0207': 'chvnoticias', '0214': 't13',
};
const SKIP = /^(XXX|000[012]$)/;
const NO_INFO = /La información de este programa no se encuentra disponible\.?/gi;

const decode = (s) => String(s || '')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();
const slug = (s) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/\+/g, ' mas ')
  .replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');

// "20261106120000 -0300" → milisegundos UTC
function toMs(t) {
  const m = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?\s*([+-])(\d{2})(\d{2})$/.exec(String(t || '').trim());
  if (!m) return NaN;
  const off = (m[7] === '-' ? -1 : 1) * (Number(m[8]) * 60 + Number(m[9]));
  return Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +(m[6] || 0)) - off * 60000;
}
// milisegundos → { day: 1..7 (lunes..domingo), hm: 'HH:MM', date: 'AAAA-MM-DD' } en hora de Chile
const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}`, date: `${p.year}-${p.month}-${p.day}` };
}

export async function fetchSource() {
  const res = await fetch(URL, { headers: { 'User-Agent': 'epg-build' } });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const xml = gunzipSync(Buffer.from(await res.arrayBuffer())).toString('utf8');

  // Canales
  const chans = new Map(); // id EPGCL → { id, name, tvgId, grid }
  const usedIds = new Set();
  for (const m of xml.matchAll(/<channel id="([^"]+)">([\s\S]*?)<\/channel>/g)) {
    const xid = m[1];
    if (SKIP.test(xid)) continue;
    const name = decode(/<display-name[^>]*>([\s\S]*?)<\/display-name>/.exec(m[2])?.[1]);
    if (!name) continue;
    let cid = ALIAS[xid] || slug(name.replace(/\s*•\s*/g, ' '));
    if (!cid || usedIds.has(cid)) cid = `${cid || 'canal'}-${xid.toLowerCase()}`;
    usedIds.add(cid);
    chans.set(xid, { id: cid, name, tvgId: [...new Set([cid, cid.replace(/-/g, ''), name])], grid: {}, n: 0 });
  }

  // Programas de hoy (00:00 de Chile) a DAYS_KEPT días
  const today = local(Date.now()).date;
  const to = Date.now() + DAYS_KEPT * 86400000;
  for (const m of xml.matchAll(/<programme start="([^"]+)" stop="([^"]+)" channel="([^"]+)">([\s\S]*?)<\/programme>/g)) {
    const ch = chans.get(m[3]);
    if (!ch) continue;
    const s = toMs(m[1]); const e = toMs(m[2]);
    if (!(s < to)) continue;
    const b = local(s); const f = local(e);
    // De ayer, solo lo que sigue en curso pasada la medianoche (el resto se pisaría con el mismo día de la
    // semana que viene)
    if (b.date < today && (f.date < today || f.hm === '00:00')) continue;
    const body = m[4];
    const title = decode(/<title[^>]*>([\s\S]*?)<\/title>/.exec(body)?.[1]);
    if (!title || /^Sin información$/i.test(title)) continue;
    // La descripción viene como "Capítulo 3 | texto": se quita el aviso de "sin información"
    const desc = decode(/<desc[^>]*>([\s\S]*?)<\/desc>/.exec(body)?.[1]).replace(NO_INFO, '')
      .split('|').map((x) => x.trim()).filter((x) => x && x.toLowerCase() !== title.toLowerCase()).join(' · ') || null;
    const img = /<icon src="([^"]+)"/.exec(body)?.[1] || null;
    const image = img && img.startsWith('https://') && !/fallback\.(jpe?g|png)$/i.test(img) ? img : null;
    (ch.grid[b.day] ||= []).push({ start: b.hm, stop: f.hm, title, desc, image });
    ch.n++;
  }

  const out = [];
  for (const ch of chans.values()) {
    if (!ch.n) continue;
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid: ch.grid, tvgId: ch.tvgId });
  }
  if (!out.length) throw new Error('sin programas (¿cambió el archivo?)');
  console.log(`[epg] EPGCL: ${out.length} canales con programación (de ${chans.size})`);
  return out;
}
