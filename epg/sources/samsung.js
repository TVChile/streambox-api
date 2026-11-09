// Fuente EPG: Samsung TV Plus España (canales gratis de Samsung, pedido del usuario 09-11: guía con IMAGEN para el
// Grjngo de Samsung, «Grjngo - Películas Del Oeste», que va de respaldo del Grjngo de Plex). Se lee la guía XMLTV
// pública que publica i.mjh.nz (Matt Huisman) en GitHub, sin cuenta ni clave:
//   https://i.mjh.nz/SamsungTVPlus/es.xml.gz  (~180 KB, ~190 canales en español)
// Trae inicio y fin exactos, título, descripción e IMAGEN de cada programa, pero solo unas horas hacia adelante
// (~5–8 programas por canal); como la guía se rearma cada 3 h, alcanza.
//
// Ids: `samsung-<nombre con guiones>` (no chocan con los de otras fuentes); el Grjngo de Samsung usa `grjngo-samsung`
// (ALIAS) y se empareja solo por su dirección (`urlHas` en channels.json). Los demás se conectan desde /epg.
//
// Consumo (REGLA 1): corre en GitHub Actions (0 Worker/D1/cuentas): 1 descarga chica por vuelta.

import { gunzipSync } from 'node:zlib';

export const id = 'samsung';
export const name = 'Samsung TV Plus';

const URL = 'https://i.mjh.nz/SamsungTVPlus/es.xml.gz';
const TZ = 'America/Santiago';
const DAYS_KEPT = 4;

// id de Samsung → id EPG fijo (para emparejar solo con su canal de /tv)
const ALIAS = {
  ESBC2700002LO: 'grjngo-samsung', // Grjngo - Películas Del Oeste (Samsung-es_GrjngoPeliculasDelOeste)
};

const decode = (s) => String(s || '')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();
const slug = (s) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/\+/g, ' mas ')
  .replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
const attr = (tag, n) => decode(new RegExp(`\\b${n}="([^"]*)"`).exec(tag)?.[1]);

// "20261106120000 +0000" → milisegundos UTC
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
  const res = await fetch(URL, { headers: { 'User-Agent': 'epg-build' }, redirect: 'follow' });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const xml = gunzipSync(Buffer.from(await res.arrayBuffer())).toString('utf8');

  const chans = new Map(); // id de Samsung → { id, name, logo, tvgId, progs: Map(inicio → programa) }
  const usedIds = new Set();
  for (const m of xml.matchAll(/<channel id="([^"]+)">([\s\S]*?)<\/channel>/g)) {
    const sid = m[1];
    const name = decode(/<display-name[^>]*>([\s\S]*?)<\/display-name>/.exec(m[2])?.[1]);
    if (!name) continue;
    let cid = ALIAS[sid] || `samsung-${slug(name)}`;
    if (usedIds.has(cid)) cid = `${cid}-${sid.toLowerCase().slice(-6)}`;
    usedIds.add(cid);
    const logo = /<icon src="([^"]+)"/.exec(m[2])?.[1] || null;
    chans.set(sid, { id: cid, name, logo, tvgId: [...new Set([cid, sid, name])], progs: new Map() });
  }

  const today = local(Date.now()).date;
  const to = Date.now() + DAYS_KEPT * 86400000;
  for (const m of xml.matchAll(/<programme\b([^>]*)>([\s\S]*?)<\/programme>/g)) {
    const ch = chans.get(attr(m[1], 'channel'));
    if (!ch) continue;
    const s = toMs(attr(m[1], 'start')); const e = toMs(attr(m[1], 'stop'));
    if (!(s < to) || !(e > s) || ch.progs.has(s)) continue;
    const b = local(s); const f = local(e);
    if (b.date < today && (f.date < today || f.hm === '00:00')) continue;
    const title = decode(/<title[^>]*>([\s\S]*?)<\/title>/.exec(m[2])?.[1]);
    if (!title) continue;
    const sub = decode(/<sub-title[^>]*>([\s\S]*?)<\/sub-title>/.exec(m[2])?.[1]);
    const desc = [sub && sub.toLowerCase() !== title.toLowerCase() ? sub : '', decode(/<desc[^>]*>([\s\S]*?)<\/desc>/.exec(m[2])?.[1])]
      .filter(Boolean).join(' · ') || null;
    const img = /<icon src="([^"]+)"/.exec(m[2])?.[1] || null;
    ch.progs.set(s, { s, b, f, title, desc, image: img && img.startsWith('https://') ? img : null });
  }

  const out = [];
  for (const ch of chans.values()) {
    if (!ch.progs.size) continue;
    const grid = {};
    for (const p of [...ch.progs.values()].sort((a, b) => a.s - b.s)) {
      (grid[p.b.day] ||= []).push({ start: p.b.hm, stop: p.f.hm, title: p.title, desc: p.desc, image: p.image });
    }
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid, tvgId: ch.tvgId, ...(ch.logo ? { logo: ch.logo } : {}) });
  }
  if (!out.length) throw new Error('sin programas (¿cambió el archivo?)');
  console.log(`[epg] Samsung TV Plus: ${out.length} canales con programación`);
  return out;
}
