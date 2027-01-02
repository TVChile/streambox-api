// Fuente EPG: mi.tv (guía de TV de Chile). Fuente "integral" (pedido del usuario, 07-11): se toman
// TODOS sus canales de Chile, así un canal que se agregue después en /tv ya tiene guía.
//
// De dónde:
//   - Lista de canales: su mapa del sitio https://mi.tv/cl/sitemap (enlaces /cl/canales/<slug>). 1 descarga.
//   - Programación: el mismo trozo de HTML que su página pide para la lista de un canal:
//     https://mi.tv/cl/async/channel/<slug>[/<AAAA-MM-DD>]/<desfase>
//     sin fecha = hoy; <desfase> = minutos respecto de UTC (Chile: -180 en verano, -240 en invierno), así
//     las horas ya vienen en hora de Chile. Cada día va de ~06:00 a la madrugada del siguiente. Trae
//     título, capítulo, sinopsis e imagen; no trae la hora de fin (build.js la calcula con el inicio del
//     siguiente). Sin cuenta ni clave.
//
// Los canales que ya trae otra fuente usan el mismo id (ALIAS) y mi.tv queda de respaldo (completa
// imagen, descripción y días). Los demás usan el slug de mi.tv como id (p. ej. "la-red", "cnn-chile").
// Los canales del mapa del sitio que ya no tienen programación se saltan solos.
//
// Consumo (REGLA 1): corre en GitHub Actions (no en el Worker ni D1). 1 descarga del mapa + 2 por canal
// (hoy y mañana, ~25 KB cada una), 4 a la vez; con el refresco 2 veces al día siempre hay ≥ 12 h por
// delante. La app NO baja todos estos canales: build.js solo pone en index.json los que usa algún canal
// de /tv (ver build.js); el resto queda en all.json para la página /epg.

import { pool } from '../images.js';

export const id = 'mitv';
export const name = 'mi.tv';

const TZ = 'America/Santiago';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36';
const BASE = 'https://mi.tv/cl';

// slug de mi.tv → id EPG de un canal que ya trae otra fuente (mismo canal: mi.tv queda de respaldo)
const ALIAS = {
  tvn: 'tvn', mega: 'mega', 'canal-13': 'canal13', chilevision: 'chv', 'tvn-24-h': '24horas',
  'senado-tv': 'tvsenado', 'tv-diputados': 'cddtv', 'deutsche-welle-espanol': 'dw', 'canal-13-c': '13c',
  'ucv-tv': 'tvmas', // 02-01-2027: mi.tv sigue llamando «UCV TV» (su nombre antiguo) a TV+; el UCV de hoy lo trae EPGCL
};

const DAYS = { lunes: 1, martes: 2, miercoles: 3, jueves: 4, viernes: 5, sabado: 6, domingo: 7 };
const norm = (s) => s.toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
const decode = (s) => String(s || '')
  .replace(/<[^>]+>/g, ' ')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
  .replace(/&quot;/g, '"').replace(/&#039;|&apos;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&')
  .replace(/\s+/g, ' ').trim();

// Desfase actual de Chile respecto de UTC, en minutos (-180 / -240)
function chileOffset() {
  const now = new Date();
  const p = Object.fromEntries(new Intl.DateTimeFormat('en-US', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).formatToParts(now).map((x) => [x.type, x.value]));
  const local = Date.UTC(+p.year, +p.month - 1, +p.day, +p.hour, +p.minute);
  return Math.round((local - now.getTime()) / 900000) * 15; // en cuartos de hora (sin los segundos)
}
// Fecha AAAA-MM-DD de la lista de mi.tv dentro de 'plus' días. Su "hoy" va de 06:00 a 06:00 (hora de
// Chile): a la 01:00 del sábado, "hoy" todavía es el viernes.
function listDate(plus) {
  return new Intl.DateTimeFormat('en-CA', { timeZone: TZ }).format(new Date(Date.now() - 6 * 3600000 + plus * 86400000));
}

async function fetchDay(ch, day, offset) {
  const url = `https://mi.tv/cl/async/channel/${ch.slug}${day ? `/${day}` : ''}/${offset}`;
  const res = await fetch(url, { headers: { 'User-Agent': UA, 'Accept-Language': 'es-CL,es;q=0.9' } });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const html = await res.text();
  // Día de la semana de la lista: "<h1>Programación 13C <span>Viernes 6 de noviembre</span></h1>"
  const head = /<h1>[^<]*<span>\s*([^\s<]+)/.exec(html);
  let wd = head ? DAYS[norm(head[1])] : 0; // 1 = lunes … 7 = domingo
  if (!wd) throw new Error('no se encontró el día de la lista (¿cambió la página?)');
  const items = [];
  for (const li of html.match(/<li(?: class="[^"]*")?\s*>\s*<a href="\/cl\/programas\/[\s\S]*?<\/li>/g) || []) {
    const time = /class="time">\s*(\d{1,2}):(\d{2})/.exec(li);
    const title = decode(/<h2>([\s\S]*?)<\/h2>/.exec(li)?.[1]);
    if (!time || !title) continue;
    const m = Number(time[1]) * 60 + Number(time[2]);
    const sub = decode(/class="sub-title">([\s\S]*?)<\/span>/.exec(li)?.[1]);
    const syn = decode(/class="synopsis">([\s\S]*?)<\/p>/.exec(li)?.[1]);
    const desc = [sub && norm(sub) !== norm(title) ? sub : '', syn].filter(Boolean).join(' · ') || null;
    // La imagen genérica de mi.tv (fallback_…: cabritas para películas, etc.) no es del programa: se marca 'weak'
    // (08-11, pedido del usuario: sin otra, sirve; si otra fuente trae una del programa, gana esa; ver build.js)
    const img = /background-image:\s*url\('([^']+)'\)/.exec(li)?.[1] || null;
    const image = img && img.startsWith('https://') ? img : null;
    const weak = !!image && /\/fallback_/.test(image);
    items.push({ m, start: `${time[1].padStart(2, '0')}:${time[2]}`, title, desc, image, ...(weak ? { weak } : {}) });
  }
  if (!items.length) throw new Error('sin programas (¿cambió la página?)');
  // Día de cada programa: la lista va en orden y, al pasar la medianoche, la hora vuelve a empezar.
  // Si el primero viene del día anterior (un programa largo que sigue en curso, p. ej. un especial que
  // empezó a las 22:00 de ayer), mi.tv lo pone primero con su hora original: va al día anterior.
  let first = 0;
  if (items.length > 1 && items[0].m >= 720 && items[1].m < items[0].m) first = 1;
  const out = [];
  let last = -1;
  items.forEach((p, i) => {
    if (i === 0 && first) { out.push({ day: ((wd + 5) % 7) + 1, ...p }); return; }
    if (last >= 0 && p.m < last) wd = (wd % 7) + 1; // pasó la medianoche: día siguiente
    last = p.m;
    out.push({ day: wd, ...p });
  });
  return out.map(({ m, ...p }) => p);
}

async function fetchChannel(ch, offset) {
  const grid = {};
  const seen = new Set();
  const seq = []; // en orden de emisión (las listas vienen en orden y se piden en orden)
  let ok = 0;
  for (const day of ['', listDate(1)]) {
    try {
      for (const p of await fetchDay(ch, day, offset)) {
        const k = `${p.day} ${p.start}`;
        if (seen.has(k)) continue; // la madrugada puede venir en dos listas
        seen.add(k);
        const prog = { start: p.start, title: p.title, desc: p.desc, image: p.image, ...(p.weak ? { weak: true } : {}) };
        // mi.tv no trae la hora de fin: es el inicio del siguiente, aunque sea del otro día (así un
        // programa que cruza la medianoche no queda cortado). El último lo calcula build.js.
        if (seq.length) seq[seq.length - 1].stop = prog.start;
        seq.push(prog);
        (grid[p.day] ||= []).push(prog);
      }
      ok++;
    } catch (e) {
      // Sin programación ese día (los canales viejos del mapa del sitio vienen vacíos: se saltan si
      // ningún día trae nada). Solo se avisa si es otro error.
      if (!/sin programas/.test(e.message)) console.error(`[epg] mi.tv ${ch.slug} ${day || 'hoy'}: ${e.message} (se omite ese día)`);
    }
  }
  if (!ok) throw new Error('ningún día respondió');
  return grid;
}

// Canales de Chile del mapa del sitio: [{ slug, name }]
async function listChannels() {
  const res = await fetch(`${BASE}/sitemap`, { headers: { 'User-Agent': UA, 'Accept-Language': 'es-CL,es;q=0.9' } });
  if (!res.ok) throw new Error(`mapa del sitio HTTP ${res.status}`);
  const html = await res.text();
  const out = new Map();
  for (const m of html.matchAll(/<a href="\/cl\/canales\/([a-z0-9-]+)"[^>]*>([^<]+)/g)) {
    const name = decode(m[2]);
    if (name && !out.has(m[1])) out.set(m[1], name);
  }
  if (out.size < 20) throw new Error(`mapa del sitio con ${out.size} canales (¿cambió la página?)`);
  return [...out].map(([slug, name]) => ({ slug, name }));
}

export async function fetchSource() {
  const list = await listChannels();
  const offset = chileOffset();
  const channels = [];
  let skipped = 0;
  await pool(list, 4, async (c) => {
    try {
      const id = ALIAS[c.slug] || c.slug;
      const grid = await fetchChannel(c, offset);
      channels.push({
        id, name: c.name, tz: TZ, source: 'mitv', grid,
        logo: `https://cdn.mitvstatic.com/channels/cl_${c.slug}_m.png`,
        // Para emparejar con /tv sin configurar nada: el slug con y sin guiones y el nombre
        tvgId: [...new Set([id, c.slug, c.slug.replace(/-/g, ''), c.name])],
      });
    } catch (e) {
      skipped++;
    }
  });
  if (!channels.length) throw new Error('mi.tv: ningún canal respondió');
  console.log(`[epg] mi.tv: ${channels.length} de ${list.length} canales con programación (${skipped} sin programación)`);
  return channels.sort((a, b) => a.name.localeCompare(b.name, 'es'));
}
