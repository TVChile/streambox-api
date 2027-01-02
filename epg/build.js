// Construye la EPG (guía de TV) juntando todas las fuentes de epg/sources/ y la deja como
// archivos estáticos en public/app/epg/, que Cloudflare Pages sirve gratis (sin gastar nada del
// Worker ni de D1: ver REGLA 1). Corre en GitHub Actions (workflow "Publicar"), no en el Worker.
//
// Salida:
//   public/app/epg/index.json   -> lista de canales con guía + emparejamiento con /tv + fecha
//   public/app/epg/<id>.json    -> parrilla SEMANAL de ese canal (7 días), con inicio/fin por programa
//
// El cliente (app/web) toma el día de la semana y la hora de AHORA (zona del canal, Chile) y busca
// el programa en curso y el siguiente; por eso no hace falta regenerar esto cada hora (la parrilla
// semanal cambia poco). Cada programa trae 'start' y 'stop' en HH:MM (24 h, hora de Chile); 'stop'
// menor que 'start' significa que termina de madrugada del día siguiente.
//
// Uso: node epg/build.js   (desde la raíz del repo). No recibe argumentos.

import { readFileSync, writeFileSync, mkdirSync, existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { dropPlaceholders } from './placeholders.js';
import { preferWide } from './portrait.js';
import { mirrorImages } from './mirror.js';
import { fillMovieArt } from './movieart.js';
import { createHash } from 'node:crypto';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..');
const outDir = join(root, 'public/app/epg');
const cfg = JSON.parse(readFileSync(join(here, 'channels.json'), 'utf8'));

// minutos desde medianoche para ordenar y calcular el fin
const mins = (hhmm) => {
  const [h, m] = hhmm.split(':').map(Number);
  return h * 60 + m;
};

// Calcula 'stop' de cada programa = inicio del siguiente del mismo día. El último del día termina
// en el inicio del primer programa del día (normalmente de madrugada): stop < start = día siguiente.
function withStops(items) {
  const sorted = [...items].sort((a, b) => mins(a.start) - mins(b.start));
  return sorted.map((p, i) => ({
    start: p.start,
    // Fin real si la fuente lo trae (pantallazo); si no, el inicio del siguiente
    stop: p.stop || sorted[(i + 1) % sorted.length].start,
    title: p.title,
    image: p.image || null,
    desc: p.desc || null,
  }));
}

// Título normalizado para emparejar el mismo programa entre fuentes ("Meganoticias Ahora (RR)" ≈
// "meganoticias ahora"): minúsculas, sin tildes, sin "(RR)"/"repetición", solo letras y números.
const norm = (s) => (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '')
  .replace(/\(rr\)|\brepeticion\b/g, ' ').replace(/[^a-z0-9]+/g, ' ').trim();

// Siglas que una fuente usa en vez del nombre (channels.json 'titles'; 02-01-2027, TV+: «DTE» → «Después te explico»,
// «Lo mejor - DTE» → «Después te explico - lo mejor»). Va antes de juntar las fuentes, así el mismo programa se reconoce.
export const fixTitle = (t, r) => {
  const k = norm(t);
  const from = norm(r.from);
  if (k === from) return r.to;
  return k === `lo mejor ${from}` || k === `${from} lo mejor` ? `${r.to} - lo mejor` : t;
};

// Palabras importantes de un título (sin conectores): "Carmen Gloria Fuerte & Claro" y "Carmen Gloria:
// Fuerte y claro" dan las mismas → {carmen, gloria, fuerte, claro}
const STOP = new Set(['y', 'e', 'de', 'del', 'la', 'el', 'los', 'las', 'en', 'a', 'al', 'con', 'por', 'para', 'un', 'una']);
const words = (s) => new Set(norm(s).split(' ').filter((w) => w && !STOP.has(w)));

// ¿Son el mismo programa? Mismas palabras importantes, o las de uno están todas en el otro (así
// "Meganoticias Ahora" ≈ "Meganoticias Ahora PM"); al menos 1 palabra de 3+ letras en común.
function sameTitle(a, b) {
  const A = words(a); const B = words(b);
  if (!A.size || !B.size) return false;
  const [small, big] = A.size <= B.size ? [A, B] : [B, A];
  for (const w of small) if (!big.has(w)) return false;
  return [...small].some((w) => w.length >= 3);
}

// Busca en 'list' (mismo día, otra fuente) el mismo programa que 'p': mismo título (ver sameTitle)
// y a menos de 2 h de diferencia; el más cercano en hora. Sin título parecido no se empareja (si no,
// se le pondría la descripción de otro programa).
function findMatch(p, list) {
  const m = mins(p.start);
  let best = null; let bestD = Infinity;
  for (const q of list) {
    if (!sameTitle(p.title, q.title)) continue;
    const d = Math.abs(mins(q.start) - m); const dd = Math.min(d, 1440 - d);
    if (dd <= 120 && dd < bestD) { best = q; bestD = dd; }
  }
  return best;
}

// ¿El minuto 'm' cae dentro del programa p (con salto de medianoche si stop < start)?
const hhmmOf = (m) => { const x = ((m % 1440) + 1440) % 1440; return `${String(Math.floor(x / 60)).padStart(2, '0')}:${String(x % 60).padStart(2, '0')}`; };
const covers = (p, m) => { const a = mins(p.start); const b = mins(p.stop); return b > a ? (m >= a && m < b) : (m >= a || m < b); };
// Minuto del medio de un programa (para decidir si un hueco está cubierto).
const midMin = (q) => { const a = mins(q.start); let b = mins(q.stop); if (b <= a) b += 1440; return Math.floor((a + b) / 2) % 1440; };

// Une un canal que viene de varias fuentes (en el orden de 'sources' de channels.json: la primera
// manda). La principal pone los horarios; las de respaldo COMPLETAN lo que le falte a cada programa
// (imagen, descripción) y los días que la principal no trae. Si la principal falló, la siguiente que
// respondió pasa a ser la principal (entra completa).
// gapFill (solo para canales con prioridad forzada en channels.json 'primary', p. ej. Meganoticias con
// Zapping): como la principal forzada puede traer una ventana corta (Zapping = ahora + próximos), el
// respaldo además RELLENA los huecos del día que la principal no cubre, para no perder cobertura.
// Minutos del día que cubren los programas (sin hora de fin: hasta el siguiente o 1 h)
const dayCover = (list) => {
  const sorted = [...list].sort((a, b) => mins(a.start) - mins(b.start));
  let total = 0;
  sorted.forEach((p, i) => {
    const a = mins(p.start);
    const stop = p.stop ?? sorted[i + 1]?.start;
    const len = stop != null ? (mins(stop) - a + 1440) % 1440 : 60;
    total += Math.min(len || 0, 1440 - a);
  });
  return Math.min(total, 1440);
};

export function mergeChannel(entries, gapFill = false) {
  const [first, ...rest] = entries;
  const grid = {};
  for (const d of Object.keys(first.ch.grid)) grid[d] = first.ch.grid[d].map((p) => ({ ...p }));
  let filled = 0;
  // Imagen: una del programa (de cualquier fuente) le gana a una genérica (weak) de la principal; la genérica
  // solo queda si ninguna fuente trae una del programa (pedido del usuario, 08-11)
  const needImg = (p) => !p.image || p.weak;
  const takeImg = (p, q) => {
    if (!q?.image) return false;
    if (!p.image || (p.weak && !q.weak)) { p.image = q.image; p.weak = !!q.weak; filled++; return true; }
    return false;
  };
  for (const { ch } of rest) {
    for (const d of Object.keys(ch.grid)) {
      if (!grid[d]) { grid[d] = ch.grid[d].map((p) => ({ ...p })); continue; }
      for (const p of grid[d]) {
        if (!needImg(p) && p.desc) continue;
        const q = findMatch(p, ch.grid[d]);
        if (!q) continue;
        takeImg(p, q);
        if (!p.desc && q.desc) { p.desc = q.desc; filled++; }
      }
      // Rellena los huecos del día con los programas del respaldo que la principal no cubre. También sin prioridad
      // forzada si la principal trae ese día casi vacío (menos de 12 h cubiertas; 14-11: Movistar traía 1 solo
      // programa el viernes y ese día no se completaba con EPGCL)
      if (gapFill || dayCover(grid[d]) < 720) {
        // Algún programa puede venir SIN hora de término (Zapping: el último de su ventana; 09-11, La Red rompía la
        // guía con «reading 'split'»). Para decidir huecos se usa el fin conocido o, si falta, el inicio del
        // siguiente de la misma fuente (si es el último, 1 h después).
        const fill = (list) => {
          const sorted = [...list].sort((a, b) => mins(a.start) - mins(b.start));
          return sorted.map((x, i) => (x.stop ? x : { ...x, stop: sorted[i + 1]?.start || hhmmOf(mins(x.start) + 60) }));
        };
        const prim = fill(grid[d]);
        // El último programa de la principal del día ANTERIOR sigue después de medianoche hasta su primer programa de
        // este día (09-11, Mega 2: «Detrás del Muro» 22:00 del domingo seguía a las 0:30 del lunes y el relleno ponía
        // «Dale Color» de otra guía). Ese tramo cuenta como cubierto (no se rellena).
        const prevD = String(((Number(d) + 5) % 7) + 1);
        // 11-12 (el usuario: La Red de madrugada está «fuera del aire / cierre de transmisión», la guía estiraba
        // «Pare de sufrir» de 23:50 a 07:00): el tramo solo cuenta como cubierto hasta donde de verdad termina el
        // último programa del día anterior. Sin hora de fin, se busca en el respaldo (mismo programa a las 00:00
        // de este día o cruzando la medianoche, en cualquier respaldo); si no se sabe y quedaría de más de 4 h, el respaldo rellena.
        const lenM = (a, b) => (mins(b) - mins(a) + 1440) % 1440;
        const pl = [...(grid[prevD] || [])].sort((a, b) => mins(a.start) - mins(b.start)).pop();
        let edge = prim[0]?.start;
        // Sospechoso: sin hora de fin, o con un fin que pasa la medianoche y dura más de 4 h (Zapping dice que
        // «Pare de sufrir» de La Red va de 23:50 a 07:00; EPGCL y TuVes, que termina a las 00:30)
        const loose = pl && (!pl.stop || (mins(pl.stop) < mins(pl.start) && lenM(pl.start, pl.stop) > 240));
        if (loose) pl.stop = null;
        if (!edge) edge = null;
        else if (loose) {
          const all = rest.map((e) => e.ch.grid);
          const at0 = all.flatMap((g) => fill(g[d] || [])).find((x) => x.start === '00:00' && sameTitle(x.title, pl.title));
          const cross = all.flatMap((g) => g[prevD] || []).find((x) => x.stop && mins(x.stop) < mins(x.start) && sameTitle(x.title, pl.title));
          const end = at0?.stop || cross?.stop;
          if (end && mins(end) < mins(edge)) { edge = end; pl.stop = end; } else if (lenM(pl.start, edge) > 240) edge = null;
        }
        if (prim.length && first.ch.grid[prevD]?.length && edge && edge !== '00:00') prim.unshift({ start: '00:00', stop: edge, title: '' });
        for (const q0 of fill(ch.grid[d])) {
          if (prim.some((p) => (p.title !== '' && p.start === q0.start) || covers(p, midMin(q0)))) continue;
          // Solo el trozo que la principal no cubre (09-11: «Hispania» 23:00–02:00 del respaldo se encimaba con
          // la «Filarmónica» 22:00–00:00 de Zapping y la app mostraba Hispania a las 23:30): si un programa de la
          // principal cubre su inicio, empieza cuando ese termina; si uno de la principal empieza a mitad, termina ahí
          const q = { ...q0 };
          for (const p of prim) if (covers(p, mins(q.start)) && p.stop) q.start = p.stop;
          // Si el recorte pasa la medianoche, ese trozo es del día siguiente (lo cubre la guía de ese día): fuera
          if (mins(q.start) < mins(q0.start)) continue;
          const len = (a, b) => (mins(b) - mins(a) + 1440) % 1440;
          for (const p of prim) { const off = len(q.start, p.start); if (off > 0 && off < len(q.start, q.stop)) q.stop = p.start; }
          if (q.start === q.stop || len(q.start, q.stop) === 0 || prim.some((p) => p.start === q.start)) continue;
          grid[d].push(q);
          filled++;
        }
        // Si el respaldo puso algo de madrugada y el último del día anterior no tenía fin, termina ahí (si no,
        // seguiría hasta el primer programa de su día y se encimaría)
        if (loose && !pl.stop && grid[d].length) {
          const e = [...grid[d]].sort((a, b) => mins(a.start) - mins(b.start))[0].start;
          if (prim[0] && mins(e) < mins(prim[prim[0].title === '' ? 1 : 0]?.start ?? e)) pl.stop = e;
        }
      }
    }
    // La imagen y la descripción son del PROGRAMA, no del día: lo que siga faltando se toma del mismo
    // programa (mismo título) en cualquier otro día del respaldo (primero una imagen del programa)
    const all = Object.values(ch.grid).flat();
    for (const p of Object.values(grid).flat()) {
      if (!needImg(p) && p.desc) continue;
      if (needImg(p)) takeImg(p, all.find((x) => x.image && !x.weak && sameTitle(p.title, x.title)) || all.find((x) => x.image && sameTitle(p.title, x.title)));
      if (!p.desc) { const q = all.find((x) => x.desc && sameTitle(p.title, x.title)); if (q) { p.desc = q.desc; filled++; } }
    }
  }
  return { ch: { ...first.ch, grid }, sources: entries.map((e) => e.src), filled };
}

// Descripciones fijas (channels.json 'descriptions', pedido del usuario 09-11): a todo programa cuyo título CONTENGA
// el texto indicado (sin mayúsculas ni tildes; p. ej. «Lugares que hablan • Celebración») se le pone siempre esa
// descripción, aunque la fuente traiga otra.
// 29-11 (pedido del usuario: MasterChef de TVN con una foto mejor que el logo de Movistar): una regla también puede
// traer 'image' (imagen fija) y 'channel' (solo en ese canal de la guía, por su id).
export function applyDescriptions(rules, grid, channelId = null) {
  const list = (rules || []).filter((r) => r?.title && (r?.desc || r?.image) && (!r.channel || r.channel === channelId))
    .map((r) => ({ key: norm(r.title), desc: r.desc || null, image: r.image || null }));
  if (!list.length) return 0;
  let n = 0;
  for (const p of Object.values(grid).flat()) {
    const t = norm(p.title);
    const r = list.find((x) => t.includes(x.key));
    if (!r) continue;
    if (r.desc && p.desc !== r.desc) { p.desc = r.desc; n++; }
    if (r.image && p.image !== r.image) { p.image = r.image; n++; }
  }
  return n;
}

// Prioridad por canal (channels.json 'primary', id → fuente o lista de fuentes): reordena las fuentes
// de ESE canal para que la indicada mande los horarios, sin tocar el orden global de las demás. Pedido
// del usuario (08-11): Meganoticias con Zapping como principal.
export function applyPrimary(cfgPrimary, id, entries) {
  const pref = cfgPrimary?.[id];
  if (!pref || entries.length < 2) return entries;
  const prefs = Array.isArray(pref) ? pref : [pref];
  const firsts = [];
  for (const name of prefs) { const e = entries.find((x) => x.src === name); if (e && !firsts.includes(e)) firsts.push(e); }
  if (!firsts.length) return entries;
  return [...firsts, ...entries.filter((e) => !firsts.includes(e))];
}

// Imágenes GENÉRICAS (pedido del usuario, 08-11): la misma imagen puesta a programas distintos (p. ej. pantallazo
// pone a toda película de Canal 13 un rollo de cine, ?epg_img=imgcine). No se quitan (sin otra, es mejor que nada),
// se marcan 'weak' para que la imagen real de otra fuente (p. ej. el póster de EPGCL) les gane. Se agrupan por
// dirección; en pantallazo, por el nombre de epg_img (cada canal tiene su propia dirección para la misma imagen).
// Títulos de la misma familia (comparten una palabra importante de 3+ letras, o son iguales): «Teletrece Tarde» y
// «Teletrece a la hora» pueden compartir imagen sin que sea genérica; «El hombre araña 3» y «Beekeeper», no.
// Series de nombre corto («FBI», «9-1-1», «40 y 20» con el capítulo detrás): mismo comienzo, sin el artículo.
const head = (t) => norm(t).replace(/^(el|la|los|las|the|un|una) /, '').replace(/ /g, '');
const related = (a, b) => {
  if (norm(a) === norm(b)) return true;
  const B = words(b);
  if ([...words(a)].some((w) => w.length >= 3 && B.has(w))) return true;
  const x = head(a); const y = head(b); const n = Math.min(3, x.length, y.length);
  return n >= 2 && x.slice(0, n) === y.slice(0, n);
};
const imgKey = (u) => { const m = /[?&]epg_img=([^&]+)/.exec(u); return m ? `epg_img:${m[1]}` : u; };
function markGeneric(channels) {
  const byImg = new Map();
  for (const ch of channels) for (const p of Object.values(ch.grid).flat()) {
    if (!p.image) continue;
    const k = imgKey(p.image);
    if (!byImg.has(k)) byImg.set(k, []);
    byImg.get(k).push(p);
  }
  let n = 0;
  for (const list of byImg.values()) {
    if (!list.some((p) => !related(p.title, list[0].title))) continue;
    for (const p of list) { p.weak = true; n++; }
  }
  return n;
}

// Relleno de una fuente que no tiene la programación (14-11: pantallazo mandó «Mega» de 06:00 a 10:00, «Chilevisión»…
// y como era la principal tapaba a Movistar/EPGCL, que sí la traían): un bloque de 3 h o más, sin descripción, cuyo
// título es solo el nombre del canal. Si el canal tiene otras fuentes, ese relleno se quita (de cualquier fuente) y
// una fuente que queda sin nada se descarta: así manda el respaldo. Si todas son relleno, queda como estaba.
const isFiller = (p, ch) => {
  if (p.desc) return false;
  const t = norm(p.title);
  if (!t || (t !== norm(ch.name) && t !== norm(ch.id))) return false;
  const len = p.stop ? (mins(p.stop) - mins(p.start) + 1440) % 1440 : 0;
  return len >= 180;
};
export function dropFiller(entries) {
  if (entries.length < 2) return entries;
  const out = [];
  for (const e of entries) {
    const grid = {};
    let n = 0; let cut = 0;
    for (const [d, list] of Object.entries(e.ch.grid)) {
      const keep = list.filter((p) => !isFiller(p, e.ch));
      cut += list.length - keep.length;
      if (keep.length) { grid[d] = keep; n += keep.length; }
    }
    if (cut) console.log(`[epg] ${e.src} ${e.ch.id}: ${cut} bloque(s) de relleno quitados${n ? '' : ' (sin programas: manda el respaldo)'}`);
    if (n) out.push(cut ? { ...e, ch: { ...e.ch, grid } } : e);
  }
  return out.length ? out : entries;
}

export async function buildEpg() {
  mkdirSync(outDir, { recursive: true });
  const updated = new Date().toISOString();
  const channelsOut = [];
  const okSources = [];

  // 1) Bajar todas las fuentes (en orden de prioridad) y juntar sus canales por id
  const byId = new Map(); // id -> [{ src, ch }] en orden de prioridad
  for (const srcName of cfg.sources) {
    let mod;
    try {
      mod = await import(`./sources/${srcName}.js`);
    } catch (e) {
      console.error(`[epg] no se pudo cargar la fuente ${srcName}: ${e.message}`);
      continue;
    }
    try {
      const channels = await mod.fetchSource();
      const weak = markGeneric(channels);
      if (weak) console.log(`[epg] ${srcName}: ${weak} programa(s) con imagen genérica (otra fuente puede reemplazarla)`);
      for (const raw of channels) {
        // Ids distintos del mismo canal en distintas fuentes (`unify` en channels.json, p. ej. rec / 13-rec → rec-tv):
        // se juntan en uno solo, así las fuentes se complementan; el id viejo queda como tvg-id (sigue emparejando)
        const to = cfg.unify?.[raw.id];
        const ch = to && to !== raw.id ? { ...raw, id: to, tvgId: [...(raw.tvgId || []), raw.id] } : raw;
        for (const r of cfg.titles || []) if (r.channel === ch.id) for (const q of Object.values(ch.grid || {}).flat()) {
          if (norm(q.title) === norm(r.from)) q.image = null; // su imagen es una genérica con la sigla escrita: la pone otra fuente
          q.title = fixTitle(q.title, r);
        }
        if (!byId.has(ch.id)) byId.set(ch.id, []);
        byId.get(ch.id).push({ src: srcName, ch });
      }
      okSources.push(srcName);
      console.log(`[epg] ${srcName}: ${channels.length} canal(es)`);
    } catch (e) {
      console.error(`[epg] fuente ${srcName} falló: ${e.message} (se omite en esta vuelta; si tenía respaldo, lo cubre otra fuente)`);
    }
  }

  // 2) Un archivo por canal: la fuente principal + lo que completan las de respaldo
  const files = new Map(); // id → contenido de <id>.json
  for (const [id, entries] of byId) {
    // Fuentes quitadas de un canal (channels.json 'exclude', id → lista; 08-12, pedido del usuario: el
    // «Las Estrellas (Chile)» de epgshare va 2 h atrasado y, donde mi.tv no llega, sus horarios se colaban)
    const skip = cfg.exclude?.[id] || [];
    const kept = skip.length ? entries.filter((e) => !skip.includes(e.src)) : entries;
    if (!kept.length) continue;
    const ordered = applyPrimary(cfg.primary, id, dropFiller(kept));
    const { ch, sources, filled } = mergeChannel(ordered, !!cfg.primary?.[id]);
    const grid = {};
    let programs = 0;
    for (const day of Object.keys(ch.grid)) {
      grid[day] = withStops(ch.grid[day]);
      programs += grid[day].length;
    }
    applyDescriptions(cfg.descriptions, grid, id);
    // Sin el círculo rojo 🔴 que algunas fuentes ponen en los títulos («🔴 SportsCenter»; pedido del usuario 29-11:
    // «que la guía no muestre ese emoji, solo ese emoji»)
    for (const p of Object.values(grid).flat()) {
      if (p.title?.includes('\u{1F534}')) p.title = p.title.replace(/\s*\u{1F534}\uFE0F?\s*/gu, ' ').trim();
      if (p.desc?.includes('\u{1F534}')) p.desc = p.desc.replace(/\s*\u{1F534}\uFE0F?\s*/gu, ' ').trim();
      // y sin «En vivo ‖» delante de la descripción («En vivo ‖ SportsCenter es todo el deporte…», mismo pedido)
      if (p.desc && /en vivo\s*(?:\u2016|\|\|)/i.test(p.desc)) p.desc = p.desc.replace(/\s*en vivo\s*(?:\u2016|\|\|)\s*/giu, ' ').trim() || null;
    }
    const match = cfg.match[id] || {};
    // tvg-ids: los de channels.json o, si no hay, los de todas las fuentes del canal juntos (sin repetir)
    const tvgId = match.tvgId || [...new Set(entries.flatMap((e) => e.ch.tvgId || []))];
    files.set(id, { id, name: ch.name, source: sources[0], sources, tz: ch.tz, updated, grid }); // se escribe después
    channelsOut.push({
      id,
      name: ch.name,
      source: sources[0],
      sources,
      tz: ch.tz,
      url: `${id}.json`,
      tvgId,
      urlHas: match.urlHas || [],
      ...(entries.find((e) => e.ch.logo) ? { logo: entries.find((e) => e.ch.logo).ch.logo } : {}),
    });
    console.log(`[epg]   ${id}: ${programs} programas de ${sources.join(' + ')}${filled ? ` (${filled} datos completados por el respaldo)` : ''}`);
  }

  // Si NINGUNA fuente respondió y ya hay un index publicado localmente, no lo pisamos con uno vacío
  // (así una caída puntual de la fuente no borra la guía que ya estaba). Si no hay nada previo, se
  // escribe un index vacío válido.
  const indexPath = join(outDir, 'index.json');
  if (!channelsOut.length && existsSync(indexPath)) {
    console.error('[epg] ninguna fuente respondió; se mantiene el index.json anterior');
    return;
  }
  // all.json: TODOS los canales de la guía (para la página /epg). index.json: solo los que la app debe
  // bajar (la app baja un archivo por cada canal del índice al abrir En vivo): los configurados en
  // channels.json y los que empareja algún canal de /tv. Así una fuente con cientos de canales (mi.tv)
  // no le agrega descargas a la app. Un canal recién conectado entra en el próximo refresco (2 al día).
  const { used, logos } = await usedIds(channelsOut, indexPath);
  const inApp = channelsOut.filter((c) => cfg.match[c.id] || used.has(c.id));
  // Fotos prestadas por título de otras guías del mismo canal (channels.json 'imagesFrom', 09-12: AMC y Studio
  // Universal; sus otros «Feed» traen la foto de la misma película con otro horario). Solo la imagen, nunca horarios.
  for (const c of inApp) {
    const from = cfg.match[c.id]?.imagesFrom;
    if (!from?.length) continue;
    // Mismo nombre (sin lo que va tras « • »): «Navidad» no le presta su foto a «Navidad en Aspen»
    const key = (t) => [...words(String(t).split(' \u2022 ')[0])].sort().join(' ');
    const pool = new Map();
    for (const o of from.flatMap((fid) => Object.values(files.get(fid)?.grid || {}).flat())) {
      if (o.image && o.title && key(o.title) && !pool.has(key(o.title))) pool.set(key(o.title), o.image);
    }
    let n = 0;
    for (const p of Object.values(files.get(c.id).grid).flat()) {
      if (p.image || !p.title) continue;
      const img = pool.get(key(p.title));
      if (img) { p.image = img; n++; }
    }
    if (n) console.log(`[epg]   ${c.id}: ${n} foto(s) de ${from.join(', ')}`);
  }
  // Sin imágenes de relleno (fondo oscuro con un logo, 11-11) en los canales que usa la app
  await dropPlaceholders(inApp.map((c) => files.get(c.id).grid), outDir);
  // Imágenes verticales (póster con franjas a los lados, 15-11): se cambian por una ancha del mismo programa de otra
  // fuente del canal, si alguna la trae (sin usar las de relleno que se acaban de quitar)
  let relleno = {};
  try { relleno = JSON.parse(readFileSync(join(outDir, 'placeholders-state.json'), 'utf8')); } catch { /* sin estado */ }
  await preferWide(inApp.map((c) => ({ grid: files.get(c.id).grid, entries: byId.get(c.id) || [] })), outDir,
    { findMatch, sameTitle, skip: (u) => relleno[u] === 1 });
  // Canales de películas: foto de TMDB a lo que no trae imagen (09-12)
  await fillMovieArt(inApp.filter((c) => cfg.match[c.id]?.movieArt).map((c) => ({ name: c.name, grid: files.get(c.id).grid })), outDir);
  // Copias de las imágenes y de los logos en Pages (17-11): la guía apunta a las copias, no al servidor de origen
  await mirrorImages(inApp.map((c) => files.get(c.id).grid), logos, outDir);
  for (const [id, f] of files) writeFileSync(join(outDir, `${id}.json`), JSON.stringify(f));
  writeFileSync(join(outDir, 'all.json'), JSON.stringify({ updated, sources: okSources, channels: channelsOut.map((c) => ({ ...c, inApp: inApp.includes(c) })) }));
  writeFileSync(indexPath, JSON.stringify({ updated, sources: okSources, channels: inApp }));
  console.log(`[epg] escrito index.json con ${inApp.length} canal(es) para la app y all.json con ${channelsOut.length} en ${outDir}`);
  const fp = fingerprint(inApp, files, logos);
  writeFileSync(join(outDir, 'fingerprint.json'), JSON.stringify({ fp, at: updated }));
  return fp;
}

// Huella de lo que la app va a mostrar pronto (17-11, «publicar solo si cambió»): los canales de la app y sus programas
// de HOY y MAÑANA (día de la semana en Chile) con horario, nombre, descripción e imagen, más los logos copiados. Si la
// huella es la misma que la publicada, la vuelta del cron no publica (deploy-web.mjs). Los canales maratón (guía
// adivinada, cambia en cada lectura) no cuentan: se publican igual al menos cada 6 h.
const CL_DOW = new Intl.DateTimeFormat('en-US', { timeZone: 'America/Santiago', weekday: 'short' });
const DOWS = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 };
export function fingerprint(inApp, files, logos, now = new Date()) {
  const today = DOWS[CL_DOW.format(now)];
  const days = [String(today), String((today % 7) + 1)];
  const h = createHash('sha1');
  for (const c of inApp) {
    h.update(`|${c.id}|${c.name}|${c.url}|${(c.tvgId || []).join(',')}|${(c.urlHas || []).join(',')}`);
    if (c.source === 'maraton') continue;
    const g = files.get(c.id)?.grid || {};
    for (const d of days) for (const p of g[d] || []) h.update(`${d}${p.start}-${p.stop}${p.title}\u0001${p.desc || ''}\u0001${p.image || ''}`);
  }
  for (const u of [...logos].sort()) h.update(`L${u}`);
  return h.digest('hex').slice(0, 20);
}

// Ids de la guía que usa algún canal de /tv (mismo emparejamiento que la app, tv/Epg.kt: tvg-id igual sin
// mayúsculas, o un trozo de la dirección). Lee GET /v1/live: 1 petición a la API por refresco (2 al día;
// la lista vive en memoria del Worker 60 s). Si no se puede leer, se mantienen los del index.json anterior.
async function usedIds(chans, indexPath) {
  const vars = existsSync(join(root, '.web.vars'))
    ? Object.fromEntries(readFileSync(join(root, '.web.vars'), 'utf8').split('\n').map((l) => /^([A-Z_]+)=(.*)$/.exec(l.trim())).filter(Boolean).map((m) => [m[1], m[2]]))
    : {};
  const base = vars.API_BASE || process.env.WEB_API_BASE;
  const key = vars.API_KEY || process.env.WEB_API_KEY;
  try {
    if (!base) throw new Error('sin WEB_API_BASE');
    const res = await fetch(`${base.replace(/\/$/, '')}/v1/live${key ? `?key=${encodeURIComponent(key)}` : ''}`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const live = (await res.json()).channels || [];
    const used = new Set();
    // Logos por dirección de los canales (para copiarlos a Pages); no los subidos en /tv (ya están en Cloudflare)
    const apiHost = new URL(base).host;
    const logos = [...new Set(live.map((l) => l.logo).filter((u) => /^https?:\/\//.test(u || '') && !u.includes(apiHost) && !u.includes('tvchile.pages.dev')))];
    // El canal y sus enlaces de respaldo (cada respaldo puede tener su propia guía: tvgId del respaldo, 09-11)
    for (const l of live.flatMap((x) => [x, ...(x.backups || []).map((b) => ({ tvgId: b.tvgId || x.tvgId, url: b.url }))])) {
      const tvg = (l.tvgId || '').toLowerCase();
      const g = chans.find((c) => (tvg && c.tvgId.some((t) => t.toLowerCase() === tvg)) || c.urlHas.some((u) => (l.url || '').includes(u)));
      if (g) used.add(g.id);
    }
    console.log(`[epg] canales de /tv con guía: ${used.size} de ${live.length}`);
    return { used, logos };
  } catch (e) {
    let prev = [];
    try { prev = JSON.parse(readFileSync(indexPath, 'utf8')).channels.map((c) => c.id); } catch {}
    console.error(`[epg] no se pudo leer /v1/live (${e.message}); se mantienen los ${prev.length} canales del index anterior`);
    return { used: new Set(prev), logos: [] };
  }
}

// Si se ejecuta directo (node epg/build.js) corre el build. Si se importa (desde deploy-web.mjs),
// solo exporta buildEpg(). Nunca tiramos el proceso: un fallo de la EPG no debe tumbar el deploy.
if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  buildEpg().catch((e) => {
    console.error(`[epg] error general (se continúa sin actualizar la guía): ${e.message}`);
  });
}
