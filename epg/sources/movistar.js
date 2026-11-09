// Fuente EPG: Movistar TV Chile (ContentAPI de Telefónica, pedido del usuario 08-11). Es la fuente más
// RICA: ~198 canales (nacionales y mucho cable) con parrilla de varios días, inicio/fin exactos,
// TÍTULO, DESCRIPCIÓN completa, episodio (temporada/capítulo) e imagen del programa.
//
// De dónde (API REST pública, SIN cuenta ni token; base = {host}/{instance}/{catalog}/{language}):
//   - Canales:      GET /contents/all?contentTypes=LCH&ca_active=true&fields=Pid,Name,...   (1 pedido)
//   - Programación: GET /schedules?liveChannelPids=<csv ≤20>&startTime&endTime&fields=...   (1 por lote)
//     Start/End son epoch en SEGUNDOS. Una ventana de 3 días entra en una sola petición por lote.
// Cabeceras Referer/Origin de movistartv.cl (su web las manda). Método de la implementación de
// referencia docdemo404/epg-chile. Corre en GitHub Actions (no en el Worker ni D1).
//
// Consumo (REGLA 1): ~1 + ceil(canales/20) ≈ 11 pedidos por vuelta. Los géneros/elenco/rating llegan
// como PIDs y exigen una 2.ª llamada: NO se piden (se usa título + descripción + imagen + episodio,
// que ya es rico y barato). La app solo baja los canales que usa algún canal de /tv (index.json).

import { pool } from '../images.js';

export const id = 'movistar';
export const name = 'Movistar';

const BASE = 'https://contentapi-cl.cdn.telefonica.com/26/default/es-CL';
const REFERER = 'https://movistartv.cl/';
const TZ = 'America/Santiago';
const WINDOW_H = 72; // la API rechaza (400) lotes grandes con ventanas largas; 10 canales × 72 h sí entra
const BATCH = 10;    // canales por petición de /schedules
const CH_FIELDS = 'Pid,Name,Title,ChannelNumber,images.logo';
const SCH_FIELDS = 'Pid,Title,Description,ShortDescription,LiveChannelPid,Start,End,SeasonNumber,EpisodeNumber,images.videoFrame';

const SKIP = /\b(xxx|adult|playboy|venus|sextreme|penthouse)\b/i;
const ACRON = new Set(['tv', 'hd', 'cnn', 'hbo', 'tnt', 'espn', 'dw', 'rt', 'bbc', 'nhk', 'mtv', 'amc', 'tlc', 'id', 'ntv', 'chv', 'tvn', 'uc', 'ucv', 'cdf', 'cdo', 'rec', 'a3', 'nba', 'fox']);

const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const slug = (s) => norm(s).replace(/\+/g, ' mas ').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
// Imágenes de Movistar: media.gvp.telefonica.com CORTA las conexiones https (se resetean; comprobado el 08-11) y
// solo responde por http, así que esas van por http (la app de Android lo permite: usesCleartextTraffic). Con
// https la app no las podía cargar y quedaba el fondo de color. Las demás direcciones se pasan a https.
const https = (u) => {
  const s = u || '';
  if (/^https?:\/\/media\.gvp\.telefonica\.com\//i.test(s)) return s.replace(/^https:/i, 'http:');
  return s.replace(/^http:/, 'https:');
};

// Nombre de Movistar (MAYÚSCULAS, con "/ … HD", "SPA", etc.) → limpio y legible.
function cleanName(raw) {
  let n = String(raw || '').split('/')[0].trim();
  n = n.replace(/\b(HD|SD|UHD|4K|SPA|SAP|PPV)\b/gi, ' ').replace(/_+/g, ' ').replace(/\s+/g, ' ').trim();
  return n;
}
const pretty = (n) => cleanName(n).toLowerCase().split(' ').filter(Boolean)
  .map((w) => (ACRON.has(w) ? w.toUpperCase() : w.charAt(0).toUpperCase() + w.slice(1))).join(' ');

// nombre normalizado (limpio) → id EPG de un canal que ya trae otra fuente
const ALIAS = {
  tvn: 'tvn', mega: 'mega', chv: 'chv', 'canal 13': 'canal13', 'canal 13 spa': 'canal13',
  '24 horas tvn': '24horas', '24 horas': '24horas', 'cnn chile': 'cnnchile', 'mega 2': 'mega2',
  'red television': 'la-red', 'tv+': 'tvmas', t13: 't13', 'zona latina': 'zonalatinacl', 'via x': 'viaxcl',
  meganoticias: 'meganoticias', 'mega noticias': 'meganoticias', ntv: 'ntv', '13 rec': 'rec',
  // Mega Tiempo: el mismo id que EPGCL y Zapping (09-11: quedaban dos guías, y la app usaba la de Movistar sola)
  'mega tiempo': 'megatiempo',
};
const epgIdFor = (raw) => { const cn = cleanName(raw); return ALIAS[norm(cn)] || slug(cn); };

// epoch (ms) → { day:1..7 (lun..dom), hm:'HH:MM', date:'AAAA-MM-DD' } en hora de Chile
const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}`, date: `${p.year}-${p.month}-${p.day}` };
}

async function getJson(url) {
  const res = await fetch(url, { headers: { 'User-Agent': 'epg-build', Referer: REFERER, Origin: REFERER.replace(/\/$/, ''), Accept: 'application/json,*/*' } });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const j = await res.json();
  const c = j?.Content;
  return Array.isArray(c) ? c : (c?.List ?? []);
}

export async function fetchSource() {
  // 1) Canales. Las variantes HD/SD de un mismo canal (mismo id) se FUNDEN en uno solo (traen la misma
  //    programación): así 'mega' no queda partido entre "MEGA / MEGA HD" y "Mega HD".
  const raw = await getJson(`${BASE}/contents/all?contentTypes=LCH&ca_active=true&orderBy=contentOrder&fields=${encodeURIComponent(CH_FIELDS)}&limit=10000`);
  const byPid = new Map();  // LiveChannelPid → id EPG
  const chans = new Map();  // id EPG → { id, name, logo, grid, n, seen }
  for (const c of raw) {
    if (!c.Pid) continue;
    const cname = pretty(c.Name ?? c.Title ?? c.Pid);
    if (!cname || SKIP.test(cname)) continue;
    const cid = epgIdFor(c.Name ?? c.Title ?? c.Pid);
    if (!cid) continue;
    byPid.set(c.Pid, cid);
    if (!chans.has(cid)) {
      const logo = https(c.Images?.Logo?.[0]?.Url || '');
      chans.set(cid, { id: cid, name: cname, logo: logo || null, grid: {}, n: 0, seen: new Set(), tvgId: [...new Set([cid, cid.replace(/-/g, ''), cname])] });
    }
  }
  if (chans.size < 20) throw new Error(`solo ${chans.size} canales (¿cambió la API?)`);

  // 2) Programación: lotes de BATCH canales (por Pid), una ventana por lote.
  const pids = [...byPid.keys()];
  const batches = [];
  for (let i = 0; i < pids.length; i += BATCH) batches.push(pids.slice(i, i + BATCH));
  const now = Date.now();
  const startSec = Math.floor((now - 4 * 3600_000) / 1000); // 4 h atrás: incluye el programa en curso
  const endSec = Math.floor((now + (WINDOW_H - 4) * 3600_000) / 1000);
  const today = local(now).date;
  const limitMs = now + (WINDOW_H - 4) * 3600_000;

  await pool(batches, 4, async (batch) => {
    let list;
    try {
      list = await getJson(`${BASE}/schedules?liveChannelPids=${batch.join(',')}&startTime=${startSec}&endTime=${endSec}&fields=${encodeURIComponent(SCH_FIELDS)}&limit=10000`);
    } catch { return; }
    for (const s of list) {
      const ch = chans.get(byPid.get(s.LiveChannelPid));
      if (!ch || !s.Start || !s.End || s.End <= s.Start) continue;
      const sMs = s.Start * 1000; const eMs = s.End * 1000;
      if (sMs > limitMs) continue;
      const b = local(sMs); const f = local(eMs);
      if (b.date < today && (f.date < today || f.hm === '00:00')) continue; // de ayer, salvo lo que sigue en curso
      const title = String(s.Title || '').trim();
      if (!title) continue;
      const key = `${b.day}|${b.hm}|${norm(title)}`; // evita duplicar variantes HD/SD del mismo canal
      if (ch.seen.has(key)) continue;
      ch.seen.add(key);
      let desc = String(s.Description || s.ShortDescription || '').replace(/\s+/g, ' ').trim() || null;
      if (desc && norm(desc) === norm(title)) desc = null;
      const image = https(s.Images?.VideoFrame?.[0]?.Url || '') || null;
      (ch.grid[b.day] ||= []).push({ start: b.hm, stop: f.hm, title, desc, image });
      ch.n++;
    }
  });

  const out = [];
  for (const ch of chans.values()) {
    if (!ch.n) continue;
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid: ch.grid, tvgId: ch.tvgId, ...(ch.logo ? { logo: ch.logo } : {}) });
  }
  if (!out.length) throw new Error('Movistar: ningún canal con programación');
  console.log(`[epg] Movistar: ${out.length} canales con programación (de ${chans.size})`);
  return out.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
