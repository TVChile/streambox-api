// Fuente EPG: Plex (canales gratis de Plex, pedido del usuario 09-11: guía para Grjngo, que sale de plex.wurl.tv).
// Plex no tiene una guía pública sin cuenta, pero Matt Huisman (i.mjh.nz) publica cada pocas horas la guía XMLTV de
// TODOS los canales gratis de Plex, por región, en GitHub (sin cuenta ni clave):
//   https://i.mjh.nz/Plex/<región>.xml.gz  →  raw.githubusercontent.com/matthuisman/i.mjh.nz/master/Plex/…
// Trae inicio y fin exactos, título y descripción (sin imagen del programa; el logo del canal sí).
//
// Solo los canales en español (Plex tiene ~2900, casi todos en inglés): todos los de México (mx) y España (es), y de
// la lista de EE. UU. (us) solo los que se ven en español por el nombre («… en Español», «Películas …», «Novelas…»;
// ahí está «Grjngo - Películas Del Oeste»). Los repetidos entre regiones se juntan (mismo id de Plex o mismo nombre).
// 3 descargas por vuelta (~4 MB en total). Se guardan 4 días desde hoy (hora de Chile), como EPGCL.
//
// Ids: `plex-<nombre con guiones>` (no chocan con los de otras fuentes); Grjngo en español usa `grjngo` (ALIAS), que
// se empareja solo con su canal de /tv por la dirección (`urlHas: grjngo` en channels.json). Los demás se conectan
// desde https://tvchile.pages.dev/epg («Conectar guía») o con su tvg-id.
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1, sin cuentas). La app solo baja los canales que
// usa algún canal de /tv (index.json; ver build.js).

import { gunzipSync } from 'node:zlib';

export const id = 'plex';
export const name = 'Plex';

const BASE = 'https://i.mjh.nz/Plex/';
const TZ = 'America/Santiago';
const DAYS_KEPT = 4;
// Región → ¿todos sus canales? (si no, solo los que se ven en español por el nombre)
const REGIONS = [['mx', true], ['es', true], ['us', false]];
const SPANISH = /espa[ñn]ol|pel[ií]culas|novelas|telenovela|\bcine\b|latino|cl[aá]sicos?\b|gratis|siempre|en vivo|noticias|deportes/i;

// id de Plex (lo que va tras el guion) → id EPG fijo (para emparejar solo con su canal de /tv)
const ALIAS = {
  '63489eff90b96ef5e0eb3282': 'grjngo', // Grjngo - Películas Del Oeste (el de amogonetworx-grjngo-2-eu.plex.wurl.tv)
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

async function region(r) {
  const res = await fetch(`${BASE}${r}.xml.gz`, { headers: { 'User-Agent': 'epg-build' }, redirect: 'follow' });
  if (!res.ok) throw new Error(`${r}: HTTP ${res.status}`);
  return gunzipSync(Buffer.from(await res.arrayBuffer())).toString('utf8');
}

export async function fetchSource() {
  const chans = new Map(); // id de Plex → { id, name, logo, tvgId, progs: Map(inicio → programa) }
  const byName = new Map(); // nombre normalizado → canal (el mismo canal en otra región)
  const usedIds = new Set();
  let okRegions = 0;
  const today = local(Date.now()).date;
  const to = Date.now() + DAYS_KEPT * 86400000;

  for (const [r, all] of REGIONS) {
    let xml;
    try { xml = await region(r); okRegions++; } catch (e) { console.error(`[epg] Plex: ${e.message} (se omite esa región)`); continue; }
    const local2ch = new Map(); // id de Plex en este archivo → canal (o null si no va)
    for (const m of xml.matchAll(/<channel id="([^"]+)">([\s\S]*?)<\/channel>/g)) {
      const pid = m[1];
      const name = decode(/<display-name[^>]*>([\s\S]*?)<\/display-name>/.exec(m[2])?.[1]);
      if (!name) continue;
      const short = pid.split('-').pop();
      if (!all && !SPANISH.test(name) && !ALIAS[short]) continue;
      let ch = chans.get(pid) || byName.get(slug(name));
      if (!ch) {
        let cid = ALIAS[short] || `plex-${slug(name)}`;
        if (usedIds.has(cid)) cid = `${cid}-${short.slice(-6)}`;
        usedIds.add(cid);
        const logo = /<icon src="([^"]+)"/.exec(m[2])?.[1] || null;
        ch = { id: cid, name, logo, tvgId: [...new Set([cid, pid, short, name])], progs: new Map() };
        byName.set(slug(name), ch);
      }
      chans.set(pid, ch);
      local2ch.set(pid, ch);
    }
    for (const m of xml.matchAll(/<programme\b([^>]*)>([\s\S]*?)<\/programme>/g)) {
      const ch = local2ch.get(attr(m[1], 'channel'));
      if (!ch) continue;
      const s = toMs(attr(m[1], 'start')); const e = toMs(attr(m[1], 'stop'));
      if (!(s < to) || !(e > s) || ch.progs.has(s)) continue; // repetidos (vienen dos veces en el archivo)
      const b = local(s); const f = local(e);
      // De ayer, solo lo que sigue en curso pasada la medianoche (el resto se pisaría con el mismo día de la semana que viene)
      if (b.date < today && (f.date < today || f.hm === '00:00')) continue;
      const title = decode(/<title[^>]*>([\s\S]*?)<\/title>/.exec(m[2])?.[1]);
      if (!title) continue;
      const sub = decode(/<sub-title[^>]*>([\s\S]*?)<\/sub-title>/.exec(m[2])?.[1]);
      const desc = [sub && sub.toLowerCase() !== title.toLowerCase() ? sub : '', decode(/<desc[^>]*>([\s\S]*?)<\/desc>/.exec(m[2])?.[1])]
        .filter(Boolean).join(' · ') || null;
      const img = /<icon src="([^"]+)"/.exec(m[2])?.[1] || null;
      ch.progs.set(s, { s, b, f, title, desc, image: img && img.startsWith('https://') ? img : null });
    }
  }
  if (!okRegions) throw new Error('ninguna región respondió');

  const out = [];
  for (const ch of new Set(chans.values())) {
    if (!ch.progs.size) continue;
    const grid = {};
    for (const p of [...ch.progs.values()].sort((a, b) => a.s - b.s)) {
      (grid[p.b.day] ||= []).push({ start: p.b.hm, stop: p.f.hm, title: p.title, desc: p.desc, image: p.image });
    }
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid, tvgId: ch.tvgId, ...(ch.logo ? { logo: ch.logo } : {}) });
  }
  if (!out.length) throw new Error('sin programas (¿cambió el archivo?)');
  console.log(`[epg] Plex: ${out.length} canales en español con programación (${okRegions}/${REGIONS.length} regiones)`);
  return out;
}
