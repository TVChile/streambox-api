// Fuente EPG: EPGShare (guía XMLTV pública, pedido del usuario 08-11). Archivo de Chile (CL1) del
// agregador epgshare01.online: ~90 canales chilenos (nacionales y mucho cable: HBO, TNT, Cinemax,
// CNN, Discovery, Disney…), con inicio y fin exactos, título, descripción e imagen. Misma forma que
// EPGCL (XMLTV .gz): complementa cobertura y metadatos.
//
// De dónde: https://epgshare01.online/epgshare01/epg_ripper_CL1.xml.gz (~260 KB comprimido). 1 descarga
// por vuelta del build. Corre en GitHub Actions (no en el Worker ni D1).
//
// Ids: los canales se emparejan con los ya existentes por su nombre (ALIAS para los nacionales; el
// resto por slug del nombre, que coincide solo con hbo/tnt/cinemax/nickelodeon…). Los que no casen con
// nada entran como canal propio (slug del nombre).

import { gunzipSync } from 'node:zlib';

export const id = 'epgshare';
export const name = 'EPGShare';

const URL = 'https://epgshare01.online/epgshare01/epg_ripper_CL1.xml.gz';
const TZ = 'America/Santiago';
const DAYS_KEPT = 4;

// slug del nombre limpio → id EPG de un canal que ya trae otra fuente (mismo canal)
const ALIAS = {
  tvn: 'tvn', mega: 'mega', chilevision: 'chv', '13-de-chile': 'canal13', 'canal-13': 'canal13',
  'la-red': 'la-red', 'cnn-chile': 'cnnchile', '24-horas': '24horas', t13: 't13', 'tv-mas': 'tvmas',
  'mega-2': 'mega2', 'chv-noticias': 'chvnoticias', 'bio-bio-tv': 'biobiotv', 'tv-chile': 'tvchile',
  meganoticias: 'meganoticias', 'la-red-chile': 'la-red',
};
const SKIP = /xxx|adult|playboy|venus|penthouse/i;
const NO_INFO = /La información de este programa no se encuentra disponible\.?/gi;

const decode = (s) => String(s || '')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();
// Quita el prefijo "Canal " y los paréntesis de país/señal del nombre de EPGShare.
const clean = (n) => decode(n).replace(/^Canal\s+/i, '').replace(/\s*\((?:Chile|Latinoam[eé]rica|CHV|TBN|HD|SD)\)\s*/gi, ' ').replace(/\s+/g, ' ').trim();
const slug = (s) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/\+/g, ' mas ')
  .replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');

// "20261107001700 -0600" → ms UTC (el desfase del archivo da igual: se pasa a UTC absoluto)
function toMs(t) {
  const m = /^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?\s*([+-])(\d{2})(\d{2})$/.exec(String(t || '').trim());
  if (!m) return NaN;
  const off = (m[7] === '-' ? -1 : 1) * (Number(m[8]) * 60 + Number(m[9]));
  return Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +(m[6] || 0)) - off * 60000;
}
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

  const chans = new Map(); // id XMLTV → { id, name, tvgId, grid, n }
  const usedIds = new Set();
  for (const m of xml.matchAll(/<channel id="([^"]+)">([\s\S]*?)<\/channel>/g)) {
    const xid = m[1];
    const rawName = /<display-name[^>]*>([\s\S]*?)<\/display-name>/.exec(m[2])?.[1];
    const nm = clean(rawName);
    if (!nm || SKIP.test(nm)) continue;
    let cid = ALIAS[slug(nm)] || slug(nm);
    if (!cid || usedIds.has(cid)) cid = `${cid || 'canal'}-${slug(xid)}`;
    usedIds.add(cid);
    chans.set(xid, { id: cid, name: nm, tvgId: [...new Set([cid, cid.replace(/-/g, ''), nm])], grid: {}, n: 0 });
  }

  const today = local(Date.now()).date;
  const to = Date.now() + DAYS_KEPT * 86400000;
  for (const m of xml.matchAll(/<programme start="([^"]+)" stop="([^"]+)" channel="([^"]+)">([\s\S]*?)<\/programme>/g)) {
    const ch = chans.get(m[3]);
    if (!ch) continue;
    const s = toMs(m[1]); const e = toMs(m[2]);
    if (!(s < to)) continue;
    const b = local(s); const f = local(e);
    if (b.date < today && (f.date < today || f.hm === '00:00')) continue;
    const body = m[4];
    const title = decode(/<title[^>]*>([\s\S]*?)<\/title>/.exec(body)?.[1]);
    if (!title) continue;
    const desc = decode(/<desc[^>]*>([\s\S]*?)<\/desc>/.exec(body)?.[1]).replace(NO_INFO, '').trim() || null;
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
  console.log(`[epg] EPGShare: ${out.length} canales con programación (de ${chans.size})`);
  return out;
}
