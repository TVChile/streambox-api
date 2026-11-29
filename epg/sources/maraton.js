// Fuente EPG: canales «maratón» 24/7 que muestran ARRIBA DEL VIDEO qué capítulo va (pedido del usuario 09-11):
// Los Simpson y Futurama (de vaughnsoft.net) y, desde el 29-11, El Chavo del 8 (ver CHANNELS). El video dice, p. ej., «[92/360] 5x11 Homero detective
// 00:16:58/00:21:56»: posición en la lista (que va EN ORDEN y sin pausas entre capítulos: comprobado el 09-11 con
// dos lecturas, el 93 empezó justo cuando terminaba el 92), temporada x capítulo, nombre, cuánto lleva y cuánto dura.
//
// Cómo se arma la guía (cada vez que se rearma la guía, cada 3 h, en GitHub Actions):
//  1. Se sacan 3 imágenes de cada canal (ffmpeg) y se lee el texto de arriba (Tesseract, en 2 versiones de cada
//     imagen); se queda lo que más se repite (la lectura tiene errores sueltos, p. ej. «5x121»). La posición se
//     valida contra el total conocido (360 / 133).
//  2. Con eso se sabe el capítulo de AHORA, a qué hora empezó y cuándo termina; los siguientes van en orden con la
//     duración aprendida de cada capítulo o, si no se sabe, la típica del canal (los capítulos duran casi lo mismo).
//  3. Nombre, descripción e imagen de cada capítulo: de la ficha de la serie en la propia API (TMDB en español
//     latino + imágenes de metahub). Los Simpson: la posición en la lista es el orden de la serie (92 = 5x11).
//     Futurama numera distinto que TMDB (cuenta las películas como capítulos): se empareja por el NOMBRE leído;
//     si no calza, el nombre leído sin imagen.
//  4. Lo aprendido (duración, nombre y SxE de cada posición leída) se guarda en /epg/maraton-state.json (publicado
//     con la web) y se vuelve a leer en la vuelta siguiente: la guía se afina sola con el tiempo.
// Si no hay ffmpeg/Tesseract (p. ej. en un equipo sin ellos) o el video no responde, se usa la última lectura
// guardada (la lista va en orden: se sigue calculando). Si la lectura tiene más de 3 días, el canal queda sin guía.
//
// Consumo (REGLA 1): 0 Worker/D1 salvo 1 petición a /v1/series por serie (fichas en caché de la API) y 1 a
// la propia web (estado); unos segundos de video por canal cada 3 h, desde GitHub. Sin cuentas.

import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdtempSync, rmSync, readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const run = promisify(execFile);

export const id = 'maraton';
export const name = 'Maratón (lectura del video)';

const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const here = dirname(fileURLToPath(import.meta.url));
const outDir = join(here, '../../public/app/epg');
const STATE_FILE = 'maraton-state.json';
const WEB_URL = process.env.WEB_URL || 'https://tvchile.pages.dev';
const HOURS = 26; // cuánto hacia adelante se arma (la guía se rearma cada 3 h; sobra si una vuelta falla)

export const CHANNELS = [
  // tmdb: id de la serie en TMDB. La lista del canal va en el orden de TMDB (temporadas sin especiales): Futurama
  // numera como TMDB (la temporada 6 son los capítulos de 2010, sin las 4 películas), no como IMDb/Cinemeta
  { id: 'maraton-simpson', name: 'Los Simpson', total: 360, imdb: 'tt0096697', tmdb: 456, byPosition: true,
    stream: 'https://stream-cdn-iad.vaughnsoft.net/play/live_simpson_maniahd193.flv' },
  { id: 'maraton-futurama', name: 'Futurama', total: 133, imdb: 'tt0149460', tmdb: 615, byPosition: true,
    stream: 'https://stream-cdn-iad.vaughnsoft.net/play/live_futurama_mania_.flv' },
  // El Chavo del 8 (29-11, pedido del usuario: desde hace poco el canal también escribe el capítulo arriba, en otro
  // formato: «258 Cartas para la Chilindrina» y debajo «00:13:47/00:22:34»; sin total ni temporada x capítulo). La
  // lista no calza con TMDB ni con otra numeración pública: los nombres se aprenden de lo leído (cada 3 h uno más)
  // y lo que todavía no se leyó sale como «El Chavo del 8». Se supone que va en orden (n → n+1), como los otros.
  // id = el de la guía fija (fijo.js), que queda de respaldo si no hay lectura.
  // Nombres, descripción e imagen de los que vienen (29-11): la lista de TVMaze (300 capítulos en orden de emisión, en español) calza con
  // la del canal corrida en un número fijo (el 258 del canal es el 285 de TVMaze: al canal le faltan 27); se alinea
  // por el NOMBRE leído en el video, así un capítulo faltante más adelante se corrige solo en la vuelta siguiente.
  { id: 'chavo-del-8-24h', name: 'El Chavo del 8', total: 273, maxRead: 300, plain: true, byPosition: true, crop: 'iw*0.45:ih*0.11:0:0', tvmaze: 24307,
    stream: 'https://stream-cdn-iad3.vaughnsoft.net/play/live_mega_chavo.flv' },
];

// ---------- Lectura del texto del video ----------
const variants = (crop = 'iw*0.6:ih*0.10:0:0') => [
  `crop=${crop},scale=iw*3:-1,format=gray`,
  `crop=${crop},scale=iw*3:-1,format=gray,lutyuv=y='if(gt(val,200),0,255)'`,
];

const norm = (s) => String(s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^a-z0-9ñ]+/g, ' ').trim();
// ¿Mismo nombre? (iguales, uno contiene al otro, o comparten la mayoría de las palabras: tolera errores de lectura)
export function similar(a, b) {
  const x = norm(a); const y = norm(b);
  if (!x || !y) return false;
  if (x === y || (Math.min(x.length, y.length) >= 6 && (x.includes(y) || y.includes(x)))) return true;
  const wx = new Set(x.split(' ').filter((w) => w.length > 2)); const wy = new Set(y.split(' ').filter((w) => w.length > 2));
  if (!wx.size || !wy.size) return false;
  let both = 0; for (const w of wx) if (wy.has(w)) both++;
  return both / Math.max(wx.size, wy.size) >= 0.6;
}

// Formato del Chavo: «258 Cartas para la Chilindrina 00:13:47/00:22:34» → { p, se: null, title, elapsed, dur }
export function parsePlain(text, total = 999) {
  const t = String(text || '').replace(/\s+/g, ' ');
  const mt = /(\d{2})\s*:\s*(\d{2})\s*\/\s*\d{2}\s*:\s*(\d{2})\s*:\s*(\d{2})/.exec(t);
  if (!mt) return null;
  const mp = /(?:^|\s)(\d{1,3})\s+([A-Za-zÁÉÍÓÚÑáéíóúñ¿¡«"][^]*)$/.exec(t.slice(0, mt.index).trim());
  if (!mp) return null;
  const p = Number(mp[1]);
  const elapsed = Number(mt[1]) * 60 + Number(mt[2]);
  const dur = Number(mt[3]) * 60 + Number(mt[4]);
  if (!(p >= 1 && p <= total) || !(dur >= 10 * 60 && dur <= 45 * 60) || !(elapsed >= 0 && elapsed <= dur)) return null;
  const words = mp[2].replace(/[|_—–=~<>{}\[\]]/g, ' ').split(' ').filter(Boolean);
  while (words.length && !/[A-Za-zÁÉÍÓÚÑáéíóúñ]{2}/.test(words[words.length - 1])) words.pop();
  const title = words.join(' ').trim();
  return { p, se: null, title: title.length >= 3 ? title : null, elapsed, dur };
}

// Texto leído → { p, se, title, elapsed, dur } o null
export function parseOverlay(text, total) {
  const t = String(text || '').replace(/\s+/g, ' ');
  const mp = new RegExp(`(\\d{1,3})\\s*[/|]\\s*${total}`).exec(t);
  const mt = /(\d{2})\s*:\s*(\d{2})\s*\/\s*\d{2}\s*:\s*(\d{2})\s*:\s*(\d{2})/.exec(t);
  if (!mp || !mt) return null;
  const p = Number(mp[1]);
  const elapsed = Number(mt[1]) * 60 + Number(mt[2]);
  const dur = Number(mt[3]) * 60 + Number(mt[4]);
  if (!(p >= 1 && p <= total) || !(dur >= 15 * 60 && dur <= 45 * 60) || !(elapsed >= 0 && elapsed <= dur)) return null;
  const after = t.slice(mp.index + mp[0].length, mt.index);
  const ms = /(\d{1,2})\s*[x×X\-]\s*(\d{2})(?!\d)/.exec(after);
  const se = ms ? `${Number(ms[1])}x${ms[2]}` : null;
  let title = ms ? after.slice(ms.index + ms[0].length) : '';
  // Sin el nombre de la serie, signos sueltos ni palabras sin letras al final (basura de la lectura)
  title = title.replace(/^[^A-Za-zÁÉÍÓÚÑáéíóúñ¿¡]+/, '').replace(/^futurama\s*/i, '').replace(/[|_—–=~<>{}\[\]]/g, ' ');
  const words = title.split(' ').filter(Boolean);
  while (words.length && !/[A-Za-zÁÉÍÓÚÑáéíóúñ]{2}/.test(words[words.length - 1])) words.pop();
  title = words.join(' ').trim();
  return { p, se, title: title.length >= 3 ? title : null, elapsed, dur };
}

async function hasCmd(cmd) {
  try { await run(cmd, ['-version'], { timeout: 10_000 }); return true; } catch {
    try { await run(cmd, ['--version'], { timeout: 10_000 }); return true; } catch { return false; }
  }
}

// Lee el canal: 3 imágenes × 2 versiones → lo que más se repite. { p, start, dur, se, title } o null
async function readChannel(ch) {
  const dir = mkdtempSync(join(tmpdir(), 'maraton-'));
  const reads = [];
  try {
    for (let i = 0; i < 3; i++) {
      const frame = join(dir, `f${i}.png`);
      try {
        await run('ffmpeg', ['-loglevel', 'error', '-y', '-user_agent', UA, '-headers', 'Referer: https://vaughnlive.tv/\r\n',
          '-i', `${ch.stream}?`, '-frames:v', '1', frame], { timeout: 45_000 });
      } catch (e) { console.error(`[epg] Maratón ${ch.name}: no se pudo sacar la imagen ${i + 1} (${e.message.split('\n')[0]})`); continue; }
      const at = Date.now();
      for (const [k, vf] of variants(ch.crop).entries()) {
        const img = join(dir, `f${i}v${k}.png`);
        try {
          await run('ffmpeg', ['-loglevel', 'error', '-y', '-i', frame, '-vf', vf, img], { timeout: 20_000 });
          const { stdout } = await run('tesseract', [img, 'stdout', '--psm', '6', '-l', 'spa'], { timeout: 30_000 });
          const r = ch.plain ? parsePlain(stdout, ch.maxRead || ch.total) : parseOverlay(stdout, ch.total);
          if (r) reads.push({ ...r, start: at - r.elapsed * 1000 });
        } catch { /* esa versión no se pudo leer */ }
      }
      if (i < 2) await new Promise((res) => setTimeout(res, 2000));
    }
  } finally { rmSync(dir, { recursive: true, force: true }); }
  if (!reads.length) return null;
  const mode = (arr) => { const n = new Map(); for (const x of arr) if (x != null) n.set(x, (n.get(x) || 0) + 1); return [...n.entries()].sort((a, b) => b[1] - a[1])[0]?.[0] ?? null; };
  const p = mode(reads.map((r) => r.p));
  const same = reads.filter((r) => r.p === p);
  const starts = same.map((r) => r.start).sort((a, b) => a - b);
  const start = starts[Math.floor(starts.length / 2)];
  const dur = mode(same.map((r) => r.dur));
  const se = mode(same.map((r) => r.se));
  // El nombre: el que más se parece a los demás (los errores de lectura no se repiten igual)
  const titles = same.map((r) => r.title).filter(Boolean);
  const title = titles.map((t) => [t, titles.filter((u) => similar(t, u)).length]).sort((a, b) => b[1] - a[1] || b[0].length - a[0].length)[0]?.[0] || null;
  console.log(`[epg] Maratón ${ch.name}: [${p}/${ch.total}] ${se || '?'} ${title || '?'} (lecturas que calzan: ${same.length} de ${reads.length})`);
  return { p, start, dur, se, title, at: Date.now() };
}

// ---------- Fichas de la API (nombre, descripción e imagen de cada capítulo) ----------
async function apiConfig() {
  let base = process.env.WEB_API_BASE; let key = process.env.WEB_API_KEY;
  if (!base || !key) {
    try {
      const cfg = await (await fetch(`${WEB_URL}/config.js`)).text();
      base ||= /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
      key ||= /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1];
    } catch { /* sin configuración */ }
  }
  return base ? { base: base.replace(/\/$/, ''), key: key || '' } : null;
}

async function episodes(cfg, imdb) {
  if (!cfg) return [];
  try {
    const r = await fetch(`${cfg.base}/v1/series/${imdb}${cfg.key ? `?key=${encodeURIComponent(cfg.key)}` : ''}`);
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const m = await r.json();
    return (m.seasons || []).flatMap((s) => s.episodes || [])
      .filter((e) => Number(e.season) > 0)
      .sort((a, b) => Number(a.season) - Number(b.season) || Number(a.episode) - Number(b.episode))
      .map((e) => ({ se: `${Number(e.season)}x${String(e.episode).padStart(2, '0')}`, t: e.title || null, d: e.overview || null, img: e.thumbnail || null }));
  } catch (e) { console.error(`[epg] Maratón: ficha ${imdb}: ${e.message}`); return []; }
}

// ---------- Capítulos en español latino desde la página pública de TMDB (09-11) ----------
// La API trae los nombres en latino solo de las primeras 10 temporadas y con la numeración de IMDb (en Futurama
// no calza con el canal). La página de cada temporada de themoviedb.org en es-MX trae, con la numeración de TMDB
// (la del canal), el nombre, una sinopsis corta y la imagen de cada capítulo, sin clave. Se guarda en el estado y se
// renueva 1 vez por semana (Los Simpson ~17 páginas, Futurama ~8; 0 en las demás vueltas).
const TMDB_WEEK = 7 * 86400000;
const unescape = (s) => String(s || '').replace(/<[^>]+>/g, ' ')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n))).replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&apos;|&#39;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();

async function tmdbSeason(tmdb, season) {
  const r = await fetch(`https://www.themoviedb.org/tv/${tmdb}/season/${season}?language=es-MX`, {
    headers: { 'User-Agent': UA, 'Accept-Language': 'es-MX,es;q=0.9' }, redirect: 'follow', signal: AbortSignal.timeout(30000),
  });
  if (!r.ok) return null;
  const html = await r.text();
  const out = [];
  for (const chunk of html.split('<div class="card" data-object-id=').slice(1)) {
    const m = /data-url="\/tv\/[^"]*\/season\/(\d+)\/episode\/(\d+)/.exec(chunk);
    if (!m || Number(m[1]) !== season) continue;
    const t = unescape(/<div class="episode_title">\s*<h3>\s*<a[^>]*>([\s\S]*?)<\/a>/.exec(chunk)?.[1]);
    let d = unescape(/<div class="overview">\s*<p>([\s\S]*?)<\/p>/.exec(chunk)?.[1]);
    if (/^no tenemos/i.test(d)) d = '';
    const file = /media\.themoviedb\.org\/t\/p\/[^/"]+\/([A-Za-z0-9_-]+\.(?:jpg|png|webp))/.exec(chunk)?.[1];
    out.push({ se: `${season}x${String(Number(m[2])).padStart(2, '0')}`, t: t || null, d: d || null,
      img: file ? `https://media.themoviedb.org/t/p/w780/${file}` : null });
  }
  return out;
}

// Todos los capítulos en orden (sin especiales), hasta cubrir la lista del canal (+40 de margen)
// Lista guardada en el repositorio (epg/listas/maraton-tmdb.json): la página de TMDB no responde desde GitHub (09-11),
// y la lista de capítulos de estas series no cambia. Se arma desde un equipo donde TMDB responde con
// `node epg/sources/maraton.js --tmdb` (ver abajo). Orden: estado reciente → TMDB → lista guardada.
const BUNDLED = join(here, '../listas/maraton-tmdb.json');
function bundled(ch) {
  try { return JSON.parse(readFileSync(BUNDLED, 'utf8'))[ch.id] || null; } catch { return null; }
}

async function tmdbEpisodes(ch, cache) {
  // La lista guardada en el repositorio manda (29-11): TMDB no responde desde GitHub y la copia de la semana en el
  // estado publicado podía quedar con datos viejos (descripciones cortadas a 200 letras)
  const saved = bundled(ch);
  if (saved?.length && !process.argv.includes('--tmdb')) return saved;
  if (cache?.list?.length && Date.now() - cache.at < TMDB_WEEK) return cache.list;
  const list = [];
  try {
    for (let s = 1; s <= 40 && list.length < ch.total + 40; s++) {
      // TMDB corta a ratos con 403 si se le pide seguido: pausa entre temporadas y hasta 6 intentos con espera creciente
      let eps = null;
      for (let k = 0; k < 6 && !eps; k++) {
        if (k || s > 1) await new Promise((res) => setTimeout(res, k ? 8000 * k : 2500));
        eps = await tmdbSeason(ch.tmdb, s).catch(() => null);
      }
      if (!eps || !eps.length) break;
      list.push(...eps);
    }
  } catch (e) { console.error(`[epg] Maratón ${ch.name}: TMDB: ${e.message}`); }
  if (list.length < ch.total * 0.8) { console.error(`[epg] Maratón ${ch.name}: TMDB no respondió bien (${list.length} capítulos)`); return cache?.list || saved || null; }
  console.log(`[epg] Maratón ${ch.name}: ${list.length} capítulos en latino desde TMDB`);
  return list;
}

// ---------- Capítulos desde TVMaze (API pública sin clave; 1 pedido por semana, lista guardada de respaldo) ----------
const TVMAZE_SAVED = join(here, '../listas/chavo-tvmaze.json');
// La lista guardada trae además la descripción y la imagen de cada capítulo, sacadas de TMDB (página pública en es-MX,
// emparejadas por fecha de emisión: 295 de 300). Se arma desde la sesión (TMDB no responde desde GitHub); TVMaze en
// vivo es solo el respaldo si el archivo faltara.
async function tvmazeEpisodes(ch, cache) {
  try { const saved = JSON.parse(readFileSync(TVMAZE_SAVED, 'utf8'))[ch.id]; if (saved?.length) return saved; } catch { /* sigue */ }
  if (cache?.list?.length && Date.now() - cache.at < TMDB_WEEK) return cache.list;
  try {
    const r = await fetch(`https://api.tvmaze.com/shows/${ch.tvmaze}/episodes`, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(20000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    const list = (await r.json()).map((x) => ({ se: `${x.season}x${String(x.number).padStart(2, '0')}`, t: x.name || null, d: null, img: x.image?.original || null }));
    if (list.length) return list;
  } catch (e) { console.error(`[epg] Maratón ${ch.name}: TVMaze: ${e.message}`); }
  try { return JSON.parse(readFileSync(TVMAZE_SAVED, 'utf8'))[ch.id] || cache?.list || null; } catch { return cache?.list || null; }
}

const seKey = (se) => { const m = /(\d+)\s*x\s*(\d+)/.exec(se || ''); return m ? `${Number(m[1])}x${Number(m[2])}` : null; };

// posición → { se, t, d, img }
function metaFor(ch, st, eps) {
  const meta = {};
  // Alineación con lo leído en el video: la posición de la última lectura con «temporada x capítulo» dice dónde cae
  // ese capítulo en la lista (si el canal salta o cambia la lista, la guía se corrige sola)
  let off = 0;
  const ref = st.anchor && st.se?.[st.anchor.p] ? st.anchor.p : Object.keys(st.se || {}).map(Number).pop();
  if (ref) { const i = eps.findIndex((e) => seKey(e.se) === seKey(st.se[ref])); if (i >= 0) off = i - (ref - 1); }
  else if (ch.plain && st.anchor && st.titles?.[st.anchor.p]) {
    // Sin «temporada x capítulo» (Chavo): se alinea por el nombre leído del capítulo de AHORA
    const i = eps.findIndex((e) => similar(e.t, st.titles[st.anchor.p]));
    if (i >= 0) off = i - (st.anchor.p - 1);
  }
  // Chavo: la diferencia con TVMaze vale cerca de lo leído; tras dar la vuelta (273 → 1) es otra, así que ahí solo
  // sale el nombre si ya se leyó alguna vez (lo leído manda, abajo)
  const from = ch.plain ? st.anchor?.p || 1 : 1;
  if (ch.byPosition) for (let p = from; p <= ch.total; p++) { const e = eps[p - 1 + off]; if (e) meta[p] = e; }
  // Lo leído en el video manda: si el nombre leído no calza con el de esa posición, se busca por nombre
  for (const [p, title] of Object.entries(st.titles || {})) {
    // Si el «temporada x capítulo» leído calza con la lista, manda la lista (el nombre leído puede venir con errores)
    if (meta[p] && (similar(meta[p].t, title) || (st.se?.[p] && seKey(st.se[p]) === seKey(meta[p].se)))) continue;
    const e = eps.find((x) => similar(x.t, title));
    if (e) meta[p] = { ...e, se: null }; else delete meta[p];
  }
  return meta;
}

// ---------- La guía (horarios en hora de Chile) ----------
const fmt = new Intl.DateTimeFormat('en-CA', { timeZone: TZ, weekday: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const WD = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
function local(ms) {
  const p = Object.fromEntries(fmt.formatToParts(new Date(ms)).map((x) => [x.type, x.value]));
  return { day: WD[p.weekday], hm: `${p.hour}:${p.minute}` };
}

export function buildGrid(ch, st, meta, now = Date.now()) {
  if (!st?.anchor) return null;
  if (now - st.anchor.start > 3 * 86400000) return null; // lectura muy vieja: mejor sin guía que una equivocada
  const known = Object.values(st.durs || {}).sort((a, b) => a - b);
  const typical = known.length ? known[Math.floor(known.length / 2)] : 22 * 60;
  const dur = (p) => (st.durs?.[p] || typical) * 1000;
  const next = (p) => (p >= ch.total ? 1 : p + 1);
  let p = st.anchor.p; let t = st.anchor.start;
  while (t + dur(p) <= now) { t += dur(p); p = next(p); }
  const grid = {};
  const end = now + HOURS * 3600000;
  for (let n = 0; t < end && n < 200; n++) {
    const s = local(t); const e = local(t + dur(p));
    const m = meta[p] || {};
    const se = ch.plain ? null : st.se?.[p] || m.se;
    const name = m.t || st.titles?.[p];
    const title = se && name ? `${se} · ${name}` : name || (se ? `${ch.name} ${se}` : ch.plain ? ch.name : `${ch.name} · capítulo ${p}`);
    (grid[s.day] ||= []).push({ start: s.hm, stop: e.hm, title, desc: m.d || null, image: m.img || null });
    t += dur(p); p = next(p);
  }
  return grid;
}

// ---------- Estado aprendido (se publica con la web y se relee en la vuelta siguiente) ----------
async function loadState() {
  const local = join(outDir, STATE_FILE);
  try { if (existsSync(local)) return JSON.parse(readFileSync(local, 'utf8')); } catch { /* sigue */ }
  try { const r = await fetch(`${WEB_URL}/epg/${STATE_FILE}`); if (r.ok) return await r.json(); } catch { /* primera vez */ }
  return {};
}

export async function fetchSource() {
  const state = await loadState();
  const tools = (await hasCmd('ffmpeg')) && (await hasCmd('tesseract'));
  if (!tools) console.error('[epg] Maratón: sin ffmpeg/Tesseract en este equipo: se usa la última lectura guardada');
  const cfg = await apiConfig();
  const out = [];
  for (const ch of CHANNELS) {
    const st = (state[ch.id] ||= { durs: {}, titles: {}, se: {} });
    st.durs ||= {}; st.titles ||= {}; st.se ||= {};
    if (tools) {
      try {
        const r = await readChannel(ch);
        if (r) {
          st.anchor = { p: r.p, start: r.start, at: r.at };
          st.durs[r.p] = r.dur;
          if (r.se) st.se[r.p] = r.se;
          if (r.title) st.titles[r.p] = r.title;
        } else console.error(`[epg] Maratón ${ch.name}: no se pudo leer el texto del video (se usa la lectura anterior)`);
      } catch (e) { console.error(`[epg] Maratón ${ch.name}: ${e.message}`); }
    }
    // Capítulos: los de TMDB en latino (guardados 1 semana); si no se pudo, la ficha de la API
    const cache = state._tmdb?.[ch.id];
    const tm = ch.tmdb ? await tmdbEpisodes(ch, cache) : ch.tvmaze ? await tvmazeEpisodes(ch, cache) : null;
    if (tm && tm !== cache?.list) ((state._tmdb ||= {})[ch.id] = { at: Date.now(), list: tm });
    const meta = ch.imdb || tm ? metaFor(ch, st, tm || await episodes(cfg, ch.imdb)) : {};
    const grid = buildGrid(ch, st, meta);
    if (!grid) { console.error(`[epg] Maratón ${ch.name}: sin lectura reciente, sin guía`); continue; }
    out.push({ id: ch.id, name: ch.name, tz: TZ, source: id, grid, tvgId: [ch.id] });
  }
  try { mkdirSync(outDir, { recursive: true }); writeFileSync(join(outDir, STATE_FILE), JSON.stringify(state)); } catch { /* sin estado */ }
  if (!out.length) throw new Error('ningún canal con lectura');
  return out;
}

// node epg/sources/maraton.js --tmdb → vuelve a armar epg/listas/maraton-tmdb.json (desde un equipo donde TMDB responde)
if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1] && process.argv.includes('--tmdb')) {
  const out = {};
  for (const ch of CHANNELS) if (ch.tmdb) out[ch.id] = await tmdbEpisodes(ch, null);
  writeFileSync(BUNDLED, JSON.stringify(out));
  console.log(`escrito ${BUNDLED}: ${Object.entries(out).map(([k, v]) => `${k} ${v?.length || 0}`).join(', ')}`);
}
