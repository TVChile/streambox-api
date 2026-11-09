// Fuente EPG: Zapping (OTT chileno, pedido del usuario 08-11).
//
// HISTORIA (importante para no repetir callejones sin salida):
//   - guia.zappingtv.com (la guía web, con descripción/imagen y ~30 h) BLOQUEA POR PAÍS y, además, los
//     frontales regionales de Zapping (cl/br/ec-apig.zappingtv.com) devuelven 502 para ese host web:
//     sirven el API JSON, no el sitio de la guía. Confirmado en el build del 08-11 (curl 22 / 502). Por eso
//     NO se raspa el HTML de la guía: es inalcanzable desde GitHub Actions.
//   - El API JSON `nowplaying` (host charly.zappingtv.com) SÍ se alcanza por los frontales regionales con
//     `curl --connect-to` (conserva Host y SNI de charly; TLS validado; SIN cuenta ni token). Entrega, por
//     canal, el programa anterior, el actual y los siguientes, con inicio/fin ABSOLUTOS, título e imagen,
//     indexado por el «alias» del canal (slug tipo `tvn`, `hbofamily`, `cnnchile`). Es una ventana corta
//     (ahora + próximos), no una parrilla de varios días. Vía cl-apig entrega el lineup CHILENO (~180 canales).
//   - La lista con nombres (host alquinta, `channelswithurl`) sin cuenta solo da el lineup GRATIS de Ecuador
//     (9 canales, comprobado 08-11): NO sirve para los nombres chilenos. Por eso el nombre se arma del alias
//     (diccionario `NAMES` para los reconocibles; el resto, `prettify`). Los nacionales igual se emparejan con
//     su canal ya existente (ALIAS), así que su nombre lo pone la fuente principal.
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
const SKIP = /playboy|venus|private|hot ?go|sextreme|adult|xxx|penthouse|sexy/i;

const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');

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
  // Descripción del programa (09-11, pedido del usuario: la guía de Zapping la muestra y la app no la tenía). El nombre
  // del campo no se pudo ver desde la sesión (Zapping no responde ahí): se toma el primero que venga con texto
  const txt = (v) => (typeof v === 'string' ? v.replace(/\s+/g, ' ').trim() : '');
  const syn = [card.description, card.synopsis, card.short_description, card.long_description, card.program_description,
    card.episode_info?.description, card.episode_info?.synopsis, card.parent_description].map(txt).find((x) => x.length > 15) || '';
  const ep = epTitle && norm(epTitle) !== norm(title) ? epTitle : '';
  const desc = [ep, syn].filter(Boolean).join('. ') || null;
  return { start, stop, title, image: IMG(card.image_wide || card.parent_image_wide), desc };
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

// La lista channelswithurl, sin cuenta, solo devuelve el lineup GRATIS de Ecuador (9 canales,
// comprobado 08-11), inútil para los nombres de los ~180 canales chilenos de nowplaying. Así que el
// nombre sale del propio alias: diccionario para los reconocibles y, el resto, armado del alias.
const NAMES = {
  '13cable': '13 Cable', a3cine: 'A3 Cine', a3int: 'Antena 3 Internacional', a3series: 'A3 Series',
  aande: 'A&E', adultswim: 'Adult Swim', amcseries: 'AMC', animalplanet: 'Animal Planet',
  arirang: 'Arirang', bbcnews: 'BBC News', cnnchile: 'CNN Chile', cnnespanol: 'CNN en Español',
  cnni: 'CNN Internacional', comedy: 'Comedy Central', 'd-science': 'Discovery Science',
  'd-theater': 'Discovery Theater', 'd-world1': 'Discovery World', discoverykids: 'Discovery Kids',
  disneychannel: 'Disney Channel', disneyjr: 'Disney Junior', dreamworks: 'DreamWorks',
  dwe: 'DW Español', elgourmet: 'elGourmet', espn2: 'ESPN 2', espn3: 'ESPN 3', espn4: 'ESPN 4',
  europaeuropa: 'Europa Europa', filmandarts: 'Film & Arts', food: 'Food Network',
  fr24es: 'France 24 Español', golf: 'Golf Channel', goldenplus: 'Golden Plus', hbo2: 'HBO 2',
  hbofamily: 'HBO Family', hbomundi: 'HBO Mundi', hboplus: 'HBO Plus', hbopop: 'HBO Pop',
  hbosignature: 'HBO Signature', hboxtreme: 'HBO Xtreme', holatv: '¡Hola! TV', homeandgarden: 'Home & Garden',
  homeandhealth: 'Discovery Home & Health', investigation: 'Investigation Discovery', lared: 'La Red',
  lasestrellas: 'Las Estrellas', lovenaturecl: 'Love Nature', nickjr: 'Nick Jr.', ntn24: 'NTN24',
  nhk: 'NHK World', rec: 'REC TV', redbulltv: 'Red Bull TV', rt: 'RT', rtes: 'RT en Español',
  sbt: 'SBT', senpaitv: 'Senpai TV', sonymovies: 'Sony Movies', syfy: 'Syfy', telefecl: 'Telefe',
  tntnovelas: 'TNT Novelas', tntseries: 'TNT Series', tntsports3: 'TNT Sports 3', tntsportshd: 'TNT Sports',
  travelxp: 'Travelxp', turbo: 'Discovery Turbo', tvbrasilint: 'TV Brasil', tvn3: 'TVN 3',
  tvmas2: 'TV+ 2', tycsports: 'TyC Sports', universal: 'Universal TV', veplus: 'Ve Plus',
  cdo: 'CDO', etc: 'ETC', tvu: 'TVU', ucv3: 'UCV 3', biobio: 'Bío Bío TV', camara: 'Cámara de Diputados',
  meganoticias: 'Meganoticias', megatiempo: 'Mega Tiempo', megaficcion: 'Mega Ficción', mega4k: 'Mega 4K',
  rec2: 'REC 2', nickelodeon: 'Nickelodeon', filmzone: 'FilmZone', zonalatinacl: 'Zona Latina',
  aljazeeracl: 'Al Jazeera', espn5cl: 'ESPN 5', espn6cl: 'ESPN 6', espn7cl: 'ESPN 7',
  espnpremiumcl: 'ESPN Premium', hbo2b: 'HBO 2', chvcontigocl: 'CHV Contigo', puranoticiacl: 'Pura Noticia',
  lanuestracl: 'La Nuestra', 'music-chile': 'Zapping Music', kanaldedramacl: 'Kanal D Drama',
};
// Acrónimos que van en MAYÚSCULA al armar un nombre del alias.
const ACRON = new Set(['tv', 'hd', 'cnn', 'hbo', 'espn', 'tnt', 'amc', 'mtv', 'tlc', 'dw', 'rt', 'bbc', 'nhk', 'sbt', 'ntn24', 'cdo', 'rec', 'uc', 'ucv', 'vtv', 'isb', 'suc', 'etc', 'nba', 'id', 'cl']);
// Nombre legible a partir del alias cuando no está en NAMES: quita el sufijo de país, separa los
// números, separa un «tv»/«hd» pegado al final y pone cada palabra con mayúscula (acrónimos enteros).
function prettify(alias) {
  let a = alias.replace(/(?:cl|ec|br)$/, '').replace(/(tv|hd)$/, ' $1');
  a = a.replace(/([a-z])(\d)/g, '$1 $2').replace(/(\d)([a-z])/g, '$1 $2');
  const words = a.split(/[-_ ]+/).filter(Boolean);
  const out = words.map((w) => (ACRON.has(w) ? w.toUpperCase() : w.charAt(0).toUpperCase() + w.slice(1))).join(' ');
  return out || alias;
}

// Nombre (normalizado) de un canal → id EPG de un canal que ya trae otra fuente, para que Zapping lo
// COMPLEMENTE en vez de duplicarlo (emparejamiento por nombre).
const ALIAS = {
  tvn: 'tvn', 'tvn chile': 'tvn', 'television nacional': 'tvn',
  mega: 'mega', megavision: 'mega', 'mega 2': 'mega2',
  chilevision: 'chv', chv: 'chv', 'canal 13': 'canal13',
  'tv+': 'tvmas', 'tv mas': 'tvmas', '24 horas': '24horas',
  t13: 't13', 'tv chile': 'tvchile', 'bio bio tv': 'biobiotv', 'bío bío tv': 'biobiotv',
  'chv noticias': 'chvnoticias', 'tv senado': 'tvsenado', 'camara de diputados': 'cddtv',
  'cámara de diputados': 'cddtv', '13c': '13c', meganoticias: 'meganoticias',
  dw: 'dw', 'dw español': 'dw', 'love nature': 'lovetheplanet',
};
// Algunos alias de Zapping que apuntan a un id ya existente (slug distinto al nombre).
// chvcontigocl → la misma guía que EPGCL (09-11: eran dos y la de la app no tenía descripciones)
const ALIAS_BY_SLUG = { chilevision: 'chv', lared: 'la-red', rec: 'rec-tv', chvcontigocl: 'chilevision-contigo' };
// id EPG: por alias conocido, por nombre conocido, o el propio alias (slug limpio) como último.
const epgIdFor = (alias, chName) => ALIAS_BY_SLUG[norm(alias)] || ALIAS[norm(chName)] || norm(alias);

// --- Punto de entrada ---
export async function fetchSource() {
  const r = await apiPost(NOWPLAYING_URL, 'data=');
  const schedule = r.json?.data?.schedule;
  if (!schedule || typeof schedule !== 'object') throw new Error('nowplaying sin schedule');
  const aliases = Object.keys(schedule);
  console.log(`[epg] Zapping/diag: nowplaying ${aliases.length} canales vía ${r.via}. Muestra: ${aliases.slice(0, 8).join(', ')}`);
  // Diagnóstico (09-11): qué campos trae un programa, para confirmar de dónde sale la descripción
  try {
    const any = Object.values(schedule).map((e) => (Array.isArray(e?.now) ? e.now[0] : e?.now)).find((x) => x && typeof x === 'object');
    if (any) console.log(`[epg] Zapping/diag: campos de un programa: ${Object.keys(any).join(', ')}${any.episode_info ? ` | episode_info: ${Object.keys(any.episode_info).join(', ')}` : ''}`);
  } catch {}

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

    const chName = NAMES[alias] || prettify(alias);
    if (SKIP.test(chName) || SKIP.test(alias)) continue;
    const cid = epgIdFor(alias, chName);
    if (!cid || usedId.has(cid)) continue;
    usedId.add(cid);
    // Diagnóstico (09-11, pedido del usuario: qué dice cada fuente que da ahora Mega 2): el programa en curso y el
    // siguiente según Zapping, en hora de Chile
    if (cid === 'mega2') {
      const fmtT = (sec) => chileParts(Number(sec)).hhmm;
      const one = (v) => (Array.isArray(v) ? v[0] : v);
      const nowC = one(entry.now); const nextC = one(entry.next);
      console.log(`[epg] Zapping/diag Mega 2 (${alias}): AHORA ${nowC ? `${nowC.title || nowC.program_title} ${fmtT(nowC.start_time)}–${fmtT(nowC.end_time)}` : '—'} | SIGUE ${nextC ? `${nextC.title || nextC.program_title} ${fmtT(nextC.start_time)}` : '—'}`);
    }

    channels.push({
      id: cid,
      name: chName,
      tz: TZ,
      source: id,
      grid,
      tvgId: [...new Set([cid, cid.replace(/-/g, ''), alias, chName])],
    });
  }

  if (!channels.length) throw new Error('Zapping: nowplaying no dejó ningún canal con programación');
  console.log(`[epg] Zapping: ${channels.length} canales con programación (ahora + próximos)`);
  return channels.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
