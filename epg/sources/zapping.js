// Fuente EPG: Zapping (OTT chileno, pedido del usuario 08-11).
//
// HISTORIA (importante para no repetir callejones sin salida):
//   - guia.zappingtv.com (la guía web, con descripción/imagen y ~30 h) BLOQUEA POR PAÍS y, además, los
//     frontales regionales de Zapping (cl/br/ec-apig.zappingtv.com) devuelven 502 para ese host web:
//     sirven el API JSON, no el sitio de la guía. Confirmado en el build del 08-11 (curl 22 / 502). Por eso
//     NO se raspa el HTML de la guía: es inalcanzable desde GitHub Actions.
//   - El API JSON `nowplaying` (host charly.zappingtv.com) SÍ se alcanza por los frontales regionales con
//     `curl --connect-to` (conserva Host y SNI de charly; TLS validado; SIN cuenta ni token). Entrega, por
//     canal, el programa anterior, el actual y los siguientes, con inicio/fin ABSOLUTOS, título e imagen.
//     Es una ventana corta (ahora + próximos), no una parrilla de varios días.
//   - La lista de canales con nombre/logo (host alquinta.zappingtv.com, `channelswithurl`) se pide igual por
//     frontal regional (sin token). Da el nombre, el logo y la clave («image») con que `nowplaying` indexa.
//
// Método de los frontales regionales tomado de la implementación pública de referencia (SPxMM3R1/lista-m3u).
//
// POR QUÉ ES ÚTIL IGUAL: va ÚLTIMA en `sources` (complemento). Para los canales que ya trae otra fuente, dona
// la imagen del programa en curso; para canales que ninguna otra fuente tiene, al menos llena AHORA / A
// CONTINUACIÓN alrededor de la hora del build (se republica cada 3 h). No gasta nada del Worker/D1/cuentas.
//
// NOTA: no se pudo probar al escribirla (el entorno de la sesión bloquea ese enrutamiento). La prueba es el
// log del build en Actions («[epg] Zapping: …»). Si no responde, build.js la omite y mantiene la guía anterior.
// Lleva un registro de diagnóstico («Zapping/diag») para afinar el emparejamiento con datos reales.
//
// Consumo (REGLA 1): corre en GitHub Actions, no en el Worker ni D1. 2 pedidos por vuelta (lista + nowplaying)
// a un API público gratis. 0 subpeticiones del Worker, 0 lecturas/escrituras D1, 0 cuentas de fuentes.

import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileA = promisify(execFile);

export const id = 'zapping';
export const name = 'Zapping';

const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
// Frontales regionales públicos de Zapping (sirven el API JSON). Chile primero (para el lineup chileno).
const CONNECT_HOSTS = ['cl-apig.zappingtv.com', 'br-apig.zappingtv.com', 'ec-apig.zappingtv.com'];
const NOWPLAYING_URL = 'https://charly.zappingtv.com/v3/webplayer/nowplaying';
const CHANNELS_URL = 'https://alquinta.zappingtv.com/v31/webplayer/channelswithurl';
const SKIP = /playboy|venus|private|hot ?go|sextreme|adult|xxx|penthouse|sexy/i;

const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const slugify = (s) => norm(s).replace(/\+/g, ' mas ').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');

// --- Red: POST JSON por frontales regionales (y directo como último recurso) ---
async function apiPost(url, body) {
  const host = new URL(url).hostname;
  const errs = [];
  // 1) Frontales regionales (el acceso directo a charly se corta y a alquinta da otro país).
  for (const gw of CONNECT_HOSTS) {
    try {
      const { stdout } = await execFileA('curl', [
        '--fail', '--silent', '--show-error', '--location', '--max-time', '30',
        '--connect-to', `${host}:443:${gw}:443`,
        '--user-agent', UA,
        '--header', 'Content-Type: application/x-www-form-urlencoded',
        '--header', 'Accept: application/json,*/*',
        '--data', body,
        url,
      ], { maxBuffer: 16_000_000, timeout: 35_000, encoding: 'utf8' });
      const json = JSON.parse(stdout);
      return { json, via: gw };
    } catch (e) { errs.push(`${gw}: ${String(e.message || e).split('\n')[0]}`); }
  }
  // 2) Directo (puede no servir fuera de Chile; se intenta por si el build corre desde Chile).
  try {
    const res = await fetch(url, { method: 'POST', headers: { 'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded', Accept: 'application/json,*/*' }, body });
    if (res.ok) return { json: await res.json(), via: 'directo' };
    errs.push(`directo: HTTP ${res.status}`);
  } catch (e) { errs.push(`directo: ${e.message}`); }
  throw new Error(`${host}: ${errs.join(' | ')}`);
}

// --- Fecha de Chile (día ISO 1=Lun…7=Dom, HH:MM 24h) de un epoch en segundos ---
const chileFmt = new Intl.DateTimeFormat('en-GB', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
export function chileParts(sec) {
  const p = Object.fromEntries(chileFmt.formatToParts(new Date(sec * 1000)).map((x) => [x.type, x.value]));
  const day = ((new Date(Date.UTC(+p.year, +p.month - 1, +p.day)).getUTCDay() + 6) % 7) + 1;
  return { day, hhmm: `${p.hour}:${p.minute}`, ymd: `${p.year}${p.month}${p.day}` };
}

// --- Programa de nowplaying → entrada de parrilla ---
const IMG = (w) => (w ? `https://davinci.zappingtv.com/epg/${w}?w=500` : null);
function progOf(card) {
  const start = Number(card?.start_time);
  const stop = Number(card?.end_time);
  if (!start || !stop || stop <= start) return null;
  const title = String(card.title || card.program_title || '').trim();
  if (!title) return null;
  const epTitle = card.episode_info?.title ? String(card.episode_info.title).trim() : '';
  return { start, stop, title, image: IMG(card.image_wide || card.parent_image_wide), desc: epTitle && norm(epTitle) !== norm(title) ? epTitle : null };
}

// Parrilla semanal { "1".."7":[...] } a partir de programas con inicio/fin absolutos (máx. 7 días).
export function gridFromCards(cards) {
  const seen = new Set();
  const progs = [];
  for (const c of cards) {
    const p = progOf(c);
    if (!p) continue;
    const k = `${p.start}-${p.stop}`;
    if (seen.has(k)) continue;
    seen.add(k);
    progs.push(p);
  }
  progs.sort((a, b) => a.start - b.start);
  const grid = {};
  const days = new Set();
  for (const p of progs) {
    const s = chileParts(p.start);
    if (!days.has(s.ymd) && days.size >= 7) continue;
    days.add(s.ymd);
    (grid[s.day] ||= []).push({ start: s.hhmm, stop: chileParts(p.stop).hhmm, title: p.title, image: p.image, desc: p.desc });
  }
  return grid;
}

// Nombre (normalizado) de un canal de Zapping → id EPG de un canal que ya trae otra fuente, para que
// Zapping lo COMPLEMENTE en vez de duplicarlo. Los demás usan su propio slug.
const ALIAS = {
  'tvn': 'tvn', 'tvn hd': 'tvn', 'tvn chile': 'tvn', 'television nacional': 'tvn',
  'mega': 'mega', 'mega hd': 'mega', 'megavision': 'mega',
  'mega 2': 'mega2', 'mega2': 'mega2',
  'chilevision': 'chv', 'chv': 'chv', 'chilevision hd': 'chv',
  'canal 13': 'canal13', '13': 'canal13', 'canal 13 hd': 'canal13',
  'tv+': 'tvmas', 'tv mas': 'tvmas', 'tvmas': 'tvmas',
  '24 horas': '24horas', '24horas': '24horas', 'tvn 24 horas': '24horas',
  't13': 't13', 't13 hd': 't13',
  'tv chile': 'tvchile', 'tvchile': 'tvchile',
  'biobio tv': 'biobiotv', 'bio bio tv': 'biobiotv',
  'chv noticias': 'chvnoticias', 'chilevision noticias': 'chvnoticias',
  'tv senado': 'tvsenado', 'senado': 'tvsenado',
  'camara de diputados': 'cddtv',
  '13c': '13c', '13 cable': '13c', 'canal 13c': '13c',
  'meganoticias': 'meganoticias',
  'dw': 'dw', 'dw espanol': 'dw', 'dw en espanol': 'dw',
  'love nature': 'lovetheplanet', 'love the planet': 'lovetheplanet', 'lovenature': 'lovetheplanet',
};
const epgIdFor = (chName, alias) => ALIAS[norm(chName)] || slugify(chName) || alias;

// El «track» del m3u8 de un canal (ringeling…/v1/<track>/…): clave alterna con que nowplaying puede indexar.
const trackOf = (url) => /\/v1\/([^/]+)\//.exec(url || '')?.[1] || null;

// --- Punto de entrada ---
export async function fetchSource() {
  // 1) Lista de canales (nombre, logo, clave «image»). Si falla, se sigue solo con lo que traiga nowplaying.
  let list = null; let listVia = '';
  try {
    const r = await apiPost(CHANNELS_URL, 'token=&quality=auto&hevc=0&is3g=0&lowLatency=0');
    list = r.json?.data && typeof r.json.data === 'object' ? Object.values(r.json.data) : null;
    listVia = r.via;
  } catch (e) {
    console.log(`[epg] Zapping/diag: channelswithurl falló (${String(e.message).slice(0, 160)})`);
  }

  // Índice alias → { name, logo }. nowplaying indexa por «image» (principal) y a veces por el track (respaldo).
  const byAlias = new Map();
  if (list) {
    for (const ch of list) {
      const info = { name: String(ch.name || '').trim(), logo: ch.image ? `https://davinci.zappingtv.com/gato/media/62/canales/white/${ch.image}.png` : null, image: ch.image };
      const track = trackOf(ch.url);
      if (track && !byAlias.has(track)) byAlias.set(track, info);
      if (ch.image) byAlias.set(ch.image, info); // «image» es único y gana
    }
    const sample = list.slice(0, 6).map((c) => `${c.name}[${c.image}]`).join(', ');
    const looksEC = list.filter((c) => /ec$/i.test(c.image || '')).length;
    console.log(`[epg] Zapping/diag: channelswithurl ${list.length} canales vía ${listVia} (${looksEC} con sufijo "ec"). Muestra: ${sample}`);
  }

  // 2) nowplaying: programación actual por alias.
  const r = await apiPost(NOWPLAYING_URL, 'data=');
  const schedule = r.json?.data?.schedule;
  if (!schedule || typeof schedule !== 'object') throw new Error('nowplaying sin schedule');
  const aliases = Object.keys(schedule);
  console.log(`[epg] Zapping/diag: nowplaying ${aliases.length} canales vía ${r.via}. Muestra: ${aliases.slice(0, 10).join(', ')}`);

  const channels = [];
  const usedId = new Set();
  for (const alias of aliases) {
    const entry = schedule[alias];
    if (!entry || typeof entry !== 'object') continue;
    const cards = [];
    for (const k of ['past', 'now', 'next']) {
      const v = entry[k];
      if (Array.isArray(v)) cards.push(...v.filter((x) => x && typeof x === 'object'));
      else if (v && typeof v === 'object') cards.push(v);
    }
    const grid = gridFromCards(cards);
    if (!Object.keys(grid).length) continue;

    const info = byAlias.get(alias);
    const chName = info?.name || alias.replace(/[_-]+/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase());
    if (SKIP.test(chName) || SKIP.test(alias)) continue;
    const cid = epgIdFor(chName, alias);
    if (!cid || usedId.has(cid)) continue;
    usedId.add(cid);

    channels.push({
      id: cid,
      name: chName,
      tz: TZ,
      source: id,
      grid,
      tvgId: [...new Set([cid, cid.replace(/-/g, ''), alias, chName])],
      ...(info?.logo ? { logo: info.logo } : {}),
    });
  }

  if (!channels.length) throw new Error('Zapping: nowplaying no dejó ningún canal con programación');
  console.log(`[epg] Zapping: ${channels.length} canales con programación (ahora + próximos)`);
  return channels.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
