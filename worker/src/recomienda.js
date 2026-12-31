// El algoritmo del inicio, como Netflix (14-12, pedido del usuario: «que sea como el de Netflix, muy potente»; sin
// preguntas al crear el perfil y sin botones de me gusta / no me gusta). Explicado paso a paso en PERFILES.md.
// 2.ª versión (14-12, el usuario: «el feed del Catálogo casi siempre es el mismo, no se ve influenciado por los gustos»
// y «incluso un usuario sin familia se le debe adaptar el feed, y sin haber visto nada, un día un feed y otro día otro»):
//  - vale para cada perfil de una familia y también para cada EQUIPO sin familia (perfil «dev:<equipo>», familias.js);
//  - aprende bien de las series: ir en el capítulo 3×5 dice que vio ~20 capítulos (antes contaba lo mismo que haber
//    empezado el 1×1), y personaliza desde el PRIMER título visto o buscado (antes pedía varios);
//  - cada título candidato se compara con los gustos por sus etiquetas (géneros, país, personas) y no solo por venir
//    de las sugerencias de otro;
//  - IMPRESIONES (lo central de Netflix para que no sea siempre lo mismo): lo que se mostró arriba en días anteriores
//    y no se tocó, baja; así cada día la portada, «Elegidos para ti» y el comienzo de cada fila traen otra cosa;
//  - filas por gusto («Suspenso para ti», «Crimen y suspenso para ti»…), hasta 3 «Porque viste…», y el orden de las
//    filas según sus gustos, con un poco de azar propio de cada equipo y día;
//  - sin nada visto: igual cambia cada día (impresiones + orden propio del equipo para ese día).
//
// 1) QUÉ APRENDE (solo mirando lo que hace cada perfil, guardado en familias.js → hist):
//    - Películas: terminada (≥ 85 %) = le gustó mucho; más de la mitad = le gustó; dejada al poco rato = no le gustó.
//    - Series: cuántos capítulos lleva (los terminados y lo que dice el capítulo en que va); un capítulo empezado y
//      abandonado (y fuera de Continuar viendo) = no le gustó; varios capítulos por sesión = maratón (le gusta más).
//    - Quitar algo de «Continuar viendo» habiendo visto poco = no le interesa. Mi lista = le interesa.
//    - Lo que busca («terror», «dorama»…) suma a ese tema.
//    - Todo pesa menos con el tiempo (lo de hace 2 meses vale la mitad): los gustos cambian.
// 2) GUSTOS: cuánto le gusta cada género, país (cine coreano, series turcas…), persona (director o actor que aparece en
//    2+ títulos que le gustaron), si prefiere películas o series, y si es un perfil infantil.
// 5.ª versión (30-12, el usuario: «dedícate a full… que sea como Netflix o hasta mejor»; PERFILES.md):
// 3) PUNTAJE DE TODO EL CATÁLOGO (gustos.js, sin D1): qué les gusta a las personas que ven lo mismo (32 millones de notas
//    de 200.000 personas), votos de los títulos más parecidos a lo que vio, sus temas y países, calidad y estrenos; lo que
//    dejó a medias resta. Antes solo se miraban ~300 candidatos y dos tercios del catálogo no tenía sugerencias.
// 4) FILAS POR TEMA ELEGIDAS: de ~160 temas (daily.js y mas.js) salen las que más le convienen a ese perfil hoy, cada una en
//    su orden, sin repetir títulos ni temas, y las que se mostraron días seguidos dejan paso a otras.
// 5) RESULTADO: portada, «Elegidos para ti» (con las proporciones de sus gustos y una joya cada 5), «Porque viste…»,
//    estrenos, sagas, joyas, lo que ven quienes comparten sus gustos, cortas, clásicos, «Más de <persona>»…
//
// Consumo (REGLA 1): el inicio de cada perfil o equipo se arma de nuevo solo si cambió su estado (vio algo, tocó Mi
// lista, buscó) o el día: 1 lectura del estado + 1 de lo armado antes + 1 consulta por clave primaria con los títulos
// elegidos (≤ ~1.000 filas) + 0–1 al buscador (su persona favorita) + 1 escritura; el índice de gustos, 1 subpetición a
// Pages cada 12 h por instancia. Antes: hasta 9 consultas al buscador. Si nada cambió: 1–2 lecturas y 304.
import { JOIN_OK, toItems, chileDay, THEMES, nameOf } from './daily.js';
import { MORE } from './mas.js';
import { audience, genresOf, homesTaste, hydrate, likeness, neighbours, numOfKey, ranking, recIndex, scoreAll, similarTo, withFeatures } from './gustos.js';
import { onlyTrusted, unreleased } from './verify.js';
import { normalize } from './text.js';
import { etagOf } from './cache.js';
import { withEdits } from './edits.js';

const DAY = 24 * 3600 * 1000;
const decay = (ageDays, half) => Math.pow(0.5, Math.max(0, ageDays) / half);
const ROW = 30; // títulos por fila personal
const MIN_PERSONAL = 8; // una fila personal con menos no se muestra (salvo «Volver a ver»)
const SAGA_MAX = 8; // partes de una misma saga en «Sigue la saga»
const POOL = 60; // candidatos por consulta al índice
const REC_KEY = 'famhome2:'; // inicio ya armado de cada perfil/equipo + sus impresiones (subir si cambia el formato)
const ALGO_V = 11; // (11, 31-12: filas de cada fecha) (10, 31-12: series con el gusto de 12.000 personas de hoy, lo conocido en Chile y «De lo que se habla en Chile») (9, 30-12: lo que les gustó a otros hogares y la casa entera ya no es un perfil de niños; 8: gusto de 200.000 personas, puntaje a todo el catálogo y filas por tema elegidas) (7, 30-12: «Sigue la saga» llena o no sale) (6, 27-12: filas por país sin coproducciones ajenas) (5, 15-12: sin títulos repetidos al comienzo de las filas) subir para que todos los inicios se rearmen con el algoritmo nuevo (4, 14-12: nombres con gancho, micro-géneros, «Elegidos para <nombre>»)
const MIN_TASTE = 0.15; // con esto ya hay «Elegidos para ti» (un solo título visto o un tema buscado alcanza)
const MIN_THEME = 10; // una fila por tema con menos no sale
export const THEMES_HOME = 14; // filas por tema en el inicio (las demás, en «30 filas más»)
const IMP_MAX = 420; // impresiones recordadas por perfil
const IMP_HALF = 5; // días: una impresión de hace 5 días pesa la mitad

// ---------- Rasgos de un título (de su ficha o de las etiquetas del índice) ----------

const GENRES = [
  [/accion|action/, 'accion'], [/aventura|adventure/, 'aventura'], [/animacion|animation|animated/, 'animadas'],
  [/comedia|comedy|sitcom/, 'comedia'], [/crimen|crime|policia/, 'crimen'], [/documental|documentary/, 'documentales'],
  [/drama/, 'drama'], [/familia|family|infantil|kids|ninos|children/, 'infantiles'], [/fantasia|fantasy/, 'fantasia'],
  [/historia|history|historic/, 'historia'], [/terror|horror/, 'terror'], [/musica|music/, 'musicales'],
  [/misterio|mystery/, 'misterio'], [/romance|romantic/, 'romance'], [/ciencia ficcion|science fiction|sci fi/, 'scifi'],
  [/suspense|suspenso|thriller/, 'suspenso'], [/belica|guerra|war\b/, 'belicas'], [/western/, 'western'],
  [/reality/, 'reality'], [/telenovela|soap/, 'telenovela'], [/\banime\b/, 'anime'],
];
const COUNTRIES = { mexico: 'mexico', 'corea del sur': 'corea', corea: 'corea', japon: 'japon', turquia: 'turquia', espana: 'espana', colombia: 'colombia', argentina: 'argentina', chile: 'chile', india: 'india' };
// País en las etiquetas del índice: el país Y el idioma (como daily.js: «Resident Evil» filmada en México no es mexicana)
const TAG_CO = [
  [/\b(corea|korea)\b/, /\b(coreano|korean)\b/, 'corea'], [/\b(japon|japan)\b/, /\b(japones|japanese)\b/, 'japon'],
  [/\b(turquia|turkey)\b/, /\b(turco|turkish)\b/, 'turquia'], [/\bmexico\b/, /\b(espanol|spanish)\b/, 'mexico'],
  [/\b(espana|spain)\b/, /\b(espanol|spanish)\b/, 'espana'], [/\bcolombia\b/, /\b(espanol|spanish)\b/, 'colombia'],
  [/\bargentina\b/, /\b(espanol|spanish)\b/, 'argentina'], [/\bchile\b/, /\b(espanol|spanish)\b/, 'chile'],
  [/\bindia\b/, /\bhindi\b/, 'india'],
];
export const ADULT = new Set(['terror', 'suspenso', 'crimen', 'belicas']);
const KIDS = new Set(['infantiles', 'animadas']);

// Las filas por tema del inicio (daily.js) y el gusto que representan
export const THEME_KEY = {
  accion: 'accion', comedia: 'comedia', terror: 'terror', animadas: 'animadas', romance: 'romance', suspenso: 'suspenso',
  scifi: 'scifi', aventura: 'aventura', drama: 'drama', crimen: 'crimen', fantasia: 'fantasia', belicas: 'belicas',
  documentales: 'documentales', mexicanas: 'mexico', coreanas: 'corea', zombis: 'terror', western: 'western',
  musicales: 'musicales', infantiles: 'infantiles', misterio: 'misterio', japonesas: 'japon',
  's-comedia': 'comedia', 's-crimen': 'crimen', 's-drama': 'drama', 's-doramas': 'corea', 's-turcas': 'turquia',
  's-misterio': 'misterio', 's-animadas': 'animadas', 's-scifi': 'scifi', 's-documentales': 'documentales',
  's-accion': 'accion', 's-infantiles': 'infantiles', 's-mexicanas': 'mexico', 's-espanolas': 'espana',
  // Micro-géneros (14-12): para subir o bajar su fila según los gustos
  romcom: 'romance', psico: 'suspenso', atracos: 'crimen', slasher: 'terror', deportes: 'drama', marciales: 'accion',
  noir: 'crimen', supervivencia: 'aventura', espias: 'accion', accioncomedia: 'accion', monstruos: 'terror',
  accion80: 'accion', comedia90: 'comedia', terror2000: 'terror', 'animadas-clasicas': 'animadas', 's-sitcom': 'comedia',
  's-medicos': 'drama', 's-abogados': 'drama', 's-truecrime': 'crimen', 's-epoca': 'historia', 's-juveniles': 'drama', 's-heroes': 'accion',
};
// Lo que se busca y el tema que delata
const QUERY_KEY = [
  [/\b(accion)\b/, 'accion'], [/\b(terror|miedo|horror|zombi\w*)\b/, 'terror'], [/\b(comedia|risa)\b/, 'comedia'],
  [/\b(romance|romantic\w*|amor)\b/, 'romance'], [/\b(anime)\b/, 'anime'], [/\b(animad\w*|dibujos?|caricaturas?)\b/, 'animadas'],
  [/\b(dorama\w*|k ?drama|corean\w*)\b/, 'corea'], [/\b(turc[ao]s?)\b/, 'turquia'], [/\b(documental\w*)\b/, 'documentales'],
  [/\b(suspenso|thriller)\b/, 'suspenso'], [/\b(ciencia ficcion)\b/, 'scifi'], [/\b(infantil\w*|ninos)\b/, 'infantiles'],
  [/\b(guerra|belic\w*)\b/, 'belicas'], [/\b(western|vaqueros?)\b/, 'western'], [/\b(misterio)\b/, 'misterio'],
  [/\b(policial\w*|crimen)\b/, 'crimen'], [/\b(fantasia)\b/, 'fantasia'], [/\b(telenovelas?|novelas?)\b/, 'telenovela'],
  [/\b(mexican\w*)\b/, 'mexico'], [/\b(japones\w*)\b/, 'japon'], [/\b(lucha|wwe|wrestl\w*|smackdown)\b/, 'lucha'],
];
// 14-12 (el usuario: «qué tiene que ver Lucha libre con 31 Minutos y Mi pobre angelito»): las filas que no son tema del
// día también tienen tema, para subir o bajar según los gustos (antes valían 0 y quedaban siempre en su lugar)
const ROW_KEY = { 'videoapi~wwe': 'lucha', 'videoapi~anime': 'anime', 'videoapi~novel': 'telenovela' };
const ROW_KEY_RE = [[/lucha|wwe/, 'lucha'], [/\banime\b/, 'anime'], [/telenovela|novelas/, 'telenovela'], [/zombi|terror/, 'terror'], [/reality/, 'reality'], [/western/, 'western']];
// Temas de nicho: si no le gustan, la fila va al final del inicio (como Netflix: lo que no calza queda muy abajo)
export const NICHE = new Set(['lucha', 'anime', 'telenovela', 'reality', 'western', 'terror', 'belicas', 'turquia', 'india', 'corea', 'japon']);
// Géneros que casi todo tiene (drama, aventura…) pesan menos: si no, todo perfil sería «de drama»
const DAMP = { drama: 0.55, aventura: 0.8, accion: 0.9, comedia: 0.9, suspenso: 0.9 };

const norm = (s) => normalize(s);
export function featuresOf(d) {
  const g = new Set();
  for (const raw of d?.genres || []) {
    const n = norm(raw);
    for (const [re, k] of GENRES) if (re.test(n)) g.add(k);
  }
  const co = [];
  for (const raw of d?.countries || []) { const k = COUNTRIES[norm(raw)]; if (k && !co.includes(k)) co.push(k); }
  if (g.has('animadas') && co.includes('japon')) g.add('anime');
  // Personas: dirección/creación y los 3 primeros del reparto (por su nombre visible)
  const pp = [...(d?.directors || []), ...(d?.creators || []).slice(0, 2), ...(d?.cast || []).slice(0, 3)]
    .map((x) => String(x || '').trim()).filter((x) => x && x.length < 60);
  return { g: [...g], co, pp: [...new Set(pp)].slice(0, 6) };
}

// Rasgos de un título del índice (columnas tags y people de search_fts; ya vienen normalizadas)
export function featuresOfTags(tags, people) {
  const t = String(tags || '');
  const g = [];
  for (const [re, k] of GENRES) if (re.test(t) && !g.includes(k)) g.push(k);
  const co = [];
  for (const [a, b, k] of TAG_CO) if (a.test(t) && b.test(t)) co.push(k);
  if (g.includes('animadas') && co.includes('japon') && !g.includes('anime')) g.push('anime');
  return { g, co, people: String(people || '') };
}

// Al guardar el estado: los títulos del historial sin rasgos los reciben de su ficha YA GUARDADA (1 consulta para
// todas; primero los que cambiaron ahora y después los que quedaron pendientes, hasta 8 por vez; si la ficha no está,
// se intenta las veces siguientes, como mucho 3)
export function famFeatures(c) {
  return async (s, touched) => {
    const lacks = (k) => s.hist[k] && !s.hist[k].g && (s.hist[k].fx || 0) < 3;
    const need = [...new Set([...touched].filter(lacks).concat(Object.keys(s.hist).filter(lacks)))].slice(0, 8);
    if (!need.length) return;
    const got = await c.cache.getMany(need.map((k) => `meta:es5:${k}`));
    for (const k of need) {
      const h = s.hist[k];
      const d = got.get(`meta:es5:${k}`)?.value;
      if (!d) { h.fx = (h.fx || 0) + 1; continue; }
      Object.assign(h, featuresOf(d));
      delete h.fx;
      if (!h.n && d.title) h.n = String(d.title).slice(0, 80);
      if (!h.p && d.poster) h.p = d.poster;
      if (!h.y && d.year) h.y = d.year;
    }
  };
}

// ---------- 1) Qué tanto le gustó cada título ----------

// «2:5» → cuántos capítulos hay hasta ahí (temporadas de ~8 capítulos: se queda corto a propósito)
const epOrdinal = (ep) => {
  const m = /^(\d+):(\d+)$/.exec(ep || '');
  if (!m) return 0;
  const s = Number(m[1]), e = Number(m[2]);
  return s >= 1 ? (s - 1) * 8 + e : 0;
};

export function affinity(k, h, now = Date.now(), inCw = false) {
  const series = k.startsWith('series:');
  const age = (now - (h.l || h.li || h.f || now)) / DAY;
  let a = 0;
  if (series) {
    const nf = h.ef?.length || 0, ns = h.es?.length || 0;
    // Lo que vio: los capítulos terminados, la mitad de los empezados, y lo que dice el capítulo en que va (si va en el
    // 3×5 vio los anteriores, aunque sea en otro equipo o antes de tener perfil)
    const depth = Math.max(0, ...(h.es || []).map(epOrdinal));
    const watched = Math.max(nf + 0.5 * Math.max(0, ns - nf), depth - 1);
    if (watched >= 1) {
      a = Math.min(3.5, 0.9 + 0.65 * Math.log2(1 + watched));
      if (ns >= 3 && ns / Math.max(1, h.s || 1) >= 3) a = Math.min(3.5, a + 0.3); // maratón: 3+ capítulos por sesión
    } else if (ns >= 1) {
      // Un solo capítulo: vio la mitad = le interesó; empezado y abandonado (y ya no en Continuar viendo) = no
      a = (h.lc || 0) >= 0.5 ? 0.6 : age > 5 && !inCw ? -0.5 : 0.35;
    }
  } else {
    const mc = h.mc || 0;
    if (mc >= 0.85) a = 2;
    else if (mc >= 0.6) a = 1.4;
    else if (mc >= 0.3) a = 0.8;
    else if (mc > 0) a = age > 5 && !inCw ? (mc < 0.1 ? -0.6 : -0.4) : mc < 0.1 ? 0.2 : 0.4; // la dejó al poco rato
  }
  // Quitada de Continuar viendo con poco visto, y no la volvió a ver con ganas después
  if (h.neg && !(h.l > h.neg + DAY && a >= 1)) a = Math.min(a, -1.5);
  if (h.li) a = a < 0 ? 0.5 : a === 0 ? 1 : a + 0.3; // en Mi lista
  return a;
}

// Ya visto, empezado o descartado: no se recomienda (lo empezado está en Continuar viendo)
function consumed(k, h) {
  if (h.neg) return true;
  if (k.startsWith('series:')) return (h.es?.length || 0) > 0;
  return (h.mc || 0) > 0;
}

// ---------- 2) Gustos del perfil ----------

export function tasteOf(s, now = Date.now()) {
  const g = new Map(), co = new Map(), pp = new Map();
  const add = (m, k, w) => m.set(k, (m.get(k) || 0) + w);
  const inCw = new Set((s.cw || []).map((x) => x.k));
  const scored = [];
  let mv = 0, sr = 0, strength = 0, kidW = 0, posW = 0, kidN = 0, adultN = 0;
  for (const [k, h] of Object.entries(s.hist || {})) {
    const a = affinity(k, h, now, inCw.has(k));
    if (!a) continue;
    const age = (now - (h.l || h.li || h.f || now)) / DAY;
    const w = a * decay(age, 60);
    scored.push({ k, h, a, w, recent: a * decay(age, 21) });
    const gs = /:va-wwe-/.test(k) ? [...(h.g || []), 'lucha'] : h.g || []; // eventos de lucha libre (videoapi.la)
    for (const x of gs) add(g, x, w / Math.sqrt(gs.length));
    const cs = h.co || [];
    for (const x of cs) add(co, x, (0.8 * w) / Math.sqrt(cs.length));
    if (a > 0) {
      strength += w;
      posW += w;
      // De niños: lo dice el índice (edad y géneros, gustos.js); sin él, por los géneros (el anime no cuenta)
      if (h.kid ?? (gs.some((x) => KIDS.has(x)) && !gs.includes('anime'))) { kidW += w; kidN++; }
      if (h.adult && a >= 0.8) adultN++;
      for (const name of h.pp || []) {
        const key = norm(name);
        const e = pp.get(key) || { w: 0, n: 0, name };
        e.w += w; e.n++;
        pp.set(key, e);
      }
      if (k.startsWith('series:')) sr += w; else mv += w;
    }
  }
  for (const { q, at } of s.q || []) {
    const n = norm(q);
    for (const [re, key] of QUERY_KEY) {
      if (!re.test(n)) continue;
      const w = 0.35 * decay((now - at) / DAY, 30);
      add(g, key, w);
      strength += w; // buscar un tema ya basta para empezar a personalizar
    }
  }
  for (const [k, f] of Object.entries(DAMP)) if ((g.get(k) || 0) > 0) g.set(k, g.get(k) * f);
  const all = new Map([...g, ...co]);
  const top = Math.max(0.001, ...[...all.values()].filter((v) => v > 0));
  const kidness = posW > 0.5 && kidW / posW >= 0.6 && adultN < 2 ? Math.min(1, kidN / 4) * (adultN ? 0.5 : 1) : 0;
  return {
    genres: [...g].sort((a, b) => b[1] - a[1]),
    countries: [...co].sort((a, b) => b[1] - a[1]),
    people: [...pp.values()].filter((e) => e.n >= 2).sort((a, b) => b.w - a.w),
    peopleAll: [...pp.entries()].sort((a, b) => b[1].w - a[1].w).slice(0, 12),
    movieShare: mv + sr ? mv / (mv + sr) : 0.5,
    // De 0 a 1: qué tan seguro es que sea un perfil de niños. Casi todo lo que le gusta es infantil o animado, y ya van 4
    // títulos (con 1 o 2 no se sabe: Shrek lo ve cualquiera). Con 2 o más de adultos vistos con ganas no es un niño, es la
    // casa entera (30-12: a esos perfiles se les hundían las series de adultos que sí veían)
    kidness,
    kids: kidness >= 0.7,
    kidsOnly: posW > 1.5 && kidN >= 4 && kidW / posW >= 0.88 && !adultN, // un perfil de niños de verdad: nada de adultos
    scored,
    strength,
    // De −1 a 1: cuánto le gusta un tema (género o país) comparado con su favorito
    aff: (key) => Math.max(-1, Math.min(1, (all.get(key) || 0) / top)),
  };
}

// ---------- Lo de su persona favorita (1 consulta al buscador) ----------

// Una consulta al índice, con las etiquetas y personas de cada título. La misma consulta (perfiles con los mismos
// gustos) se reusa en la instancia durante el día
const ftsMemo = new Map();
async function ftsItems(c, day, match, extra = '', bind = []) {
  const mk = `${day}|${match}|${extra}|${bind.join(',')}`;
  const hit = ftsMemo.get(mk);
  if (hit) return hit;
  const { results = [] } = await c.db
    .prepare(`SELECT f.type AS type, f.id AS id, f.title AS title, f.year AS year, f.poster AS poster, f.tags AS tags, f.people AS people FROM search_fts f ${JOIN_OK} WHERE search_fts MATCH ?${extra} ORDER BY f.rowid DESC LIMIT ${POOL}`)
    .bind(match, ...bind)
    .all()
    .catch((e) => { console.error('[recomienda]', e.message); return { results: [] }; });
  const feat = new Map(results.map((r) => [`${r.type}:${r.id}`, featuresOfTags(r.tags, r.people)]));
  const out = toItems(results).map((i) => ({ ...i, _f: feat.get(`${i.type}:${i.id}`) }));
  if (ftsMemo.size > 80) ftsMemo.clear();
  ftsMemo.set(mk, out);
  return out;
}

const keyOf = (i) => `${i.type}:${i.id}`;
const pick = (i) => ({ id: i.id, type: i.type, title: i.title, year: i.year || null, poster: i.poster || null });
const dayNum = (day) => Math.floor(Date.parse(`${day}T12:00:00Z`) / DAY);

// Números al azar con semilla (mismo perfil + mismo día = mismo orden)
function rng(seed) {
  let a = 2166136261;
  for (let i = 0; i < seed.length; i++) a = Math.imul(a ^ seed.charCodeAt(i), 16777619);
  a >>>= 0;
  return () => { a = (a + 0x6d2b79f5) >>> 0; let t = a; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}

// Impresiones: «k» → [cuántos días se mostró arriba, último día]. Lo de HOY no cuenta (así el inicio no se revuelve
// cada vez que se rearma en el mismo día); lo viejo pesa menos
function impressionsOf(prev, today) {
  const n = new Map();
  for (const [k, v] of Object.entries(prev || {})) {
    if (!Array.isArray(v)) continue;
    const [cnt, last] = v;
    const past = last >= today ? cnt - 1 : cnt;
    if (past > 0) n.set(k, past * decay(today - last, IMP_HALF));
  }
  return n;
}

// ---------- 3) El plan del día de un perfil: puntaje de todo el catálogo y filas por tema en su orden ----------

// Todos los temas (daily.js + mas.js) con el gusto que representan
let themePool = null;
const GAIN = Array.from({ length: 12 }, (_, k) => 1 / Math.log2(k + 2)); // cuánto pesa cada lugar de una fila (el 1.º más)
const allThemes = () => (themePool ||= [...THEMES.map((t) => ({ t, key: THEME_KEY[t.id] || null })), ...MORE.map((t) => ({ t, key: t.key }))]);

// Lo usan el inicio y «30 filas más» (mas.js): con el mismo estado, día e impresiones sale lo mismo
//   S: el puntaje de hoy de cada título = cuánto le gustaría (gustos.js) − lo ya mostrado sin tocarlo + un poco de azar
//      propio de este perfil y día (así cada día sube otra cosa entre lo que le gusta por igual)
//   themes: las filas por tema, de la que más le conviene a la que menos (no un orden al azar): el valor de una fila es
//      cuánto le gustarían sus primeros 12 títulos, y baja si ya se le mostró días seguidos o si se repite el tema
//   need: cuántas filas por tema hay que ordenar de verdad (las demás van detrás, por afinidad)
export function planFor(ix, pid, s, day, now, prevImp, need = THEMES_HOME + 6, H = null) {
  const t = tasteOf(withFeatures(ix, s), now);
  const today = dayNum(day);
  const imp = impressionsOf(prevImp, today);
  const rnd = rng(`${pid}|${day}|v8`);
  const inCw = new Set(s.cw.map((x) => x.k));
  const out = new Set(inCw);
  for (const [k, h] of Object.entries(s.hist)) if (consumed(k, h) || affinity(k, h, now, inCw.has(k)) < 0) out.add(k);
  const seen = new Set();
  for (const k of out) { const i = ix.pos.get(numOfKey(k)); if (i != null) seen.add(i); }
  const { p: P } = scoreAll(ix, t, seen, { now, year: Number(day.slice(0, 4)), crowd: neighbours(ix, H, pid, t) });
  const S = ix.core.noise(P, Math.floor(rnd() * 4294967296), 0.1);
  for (const [k, n] of imp) { const i = ix.pos.get(numOfKey(k)); if (i != null && S[i] > -1) S[i] = Math.max(-0.9, S[i] - 0.13 * Math.min(4, n)); }
  for (const x of s.list) { const i = ix.pos.get(numOfKey(x.k)); if (i != null && S[i] > -1) S[i] -= 0.25; } // ya lo guardó: no insistir
  const personal = t.strength >= MIN_TASTE;
  const R = ranking(ix, S); // el catálogo entero en el orden de hoy
  const tops = ix.core.themeTops();
  const max = Math.max(0.01, S[R.order[0]] || 0);

  // Filas por tema
  const cands = [];
  for (const { t: th, key } of allThemes()) {
    const at = ix.themeAt.get(th.id);
    if (at == null || (t.kids && ADULT.has(key))) continue;
    const top = tops(at);
    if (top.length < MIN_THEME) continue;
    const aff = key ? t.aff(key) : 0;
    // De nicho y no le gusta; o, en un perfil infantil, un tema con poco para niños: no va en el inicio
    const offTaste = (NICHE.has(key) && aff <= 0.05) || (t.kids && top.reduce((n, i) => n + (audience(ix, i) < 0 ? 1 : 0), 0) < Math.min(9, top.length * 0.55));
    cands.push({ id: th.id, th, key, top, aff, offTaste, days: imp.get(`fila:${th.id}`) || 0, r: rnd() });
  }
  const themes = [];
  const usedKeys = new Map(), used = new Set();
  let types = 0;
  // Lo que valen sus primeros 12 títulos (los que no salen ya arriba): solo se vuelve a sacar si se usó alguno de ellos
  const worth = (x) => {
    if (x.first && !x.first.some((i) => used.has(i))) return x.worth;
    let v = 0, w = 0;
    x.first = [];
    for (const i of x.top) { if (used.has(i)) continue; const q = GAIN[x.first.push(i) - 1]; v += q * Math.max(0, S[i]); w += q; if (x.first.length === 12) break; }
    return (x.worth = x.first.length < 8 ? -9 : v / w);
  };
  const value = (x) => {
    const v = worth(x);
    if (v < 0) return -9;
    const kind = x.th.type === 'movie' ? 1 : x.th.type === 'series' ? -1 : 0;
    return v / max + 0.24 * x.aff + 0.12 * x.r - 0.1 * Math.min(4, x.days) - 0.2 * (usedKeys.get(x.key) || 0) - (x.offTaste ? 1.5 : 0)
      + 0.1 * kind * (2 * t.movieShare - 1) - 0.05 * kind * types;
  };
  // Una a una: la mejor que queda, contando lo que ya se mostró en las anteriores
  while (personal && cands.length) {
    let bi = 0, bv = -Infinity;
    const last = themes[themes.length - 1];
    for (let n = 0; n < cands.length; n++) { let v = value(cands[n]); if (last && cands[n].key === last.key) v -= 0.3; if (v > bv) { bv = v; bi = n; } }
    const x = cands.splice(bi, 1)[0];
    themes.push(x);
    if (themes.length >= need) { themes.push(...cands.sort((a, b2) => (a.offTaste ? 1 : 0) - (b2.offTaste ? 1 : 0) || b2.aff - a.aff)); break; }
    usedKeys.set(x.key, (usedKeys.get(x.key) || 0) + 1);
    types += x.th.type === 'movie' ? 1 : x.th.type === 'series' ? -1 : 0;
    let k = 0;
    for (const i of x.top) if (!used.has(i)) { used.add(i); if (++k === 6) break; }
  }
  return { t, S, R, imp, out, seen, today, personal, rnd, themes };
}

// Lista de una fila: en el orden del puntaje de hoy, sin lo que ya se vio al comienzo de otra fila (`shown`) y sin dos
// partes de la misma saga pegadas al comienzo (como mucho 2 entre las primeras 12)
function lineUp(ix, list, shown, n = 44) {
  const o = [], late = [], sagas = new Map();
  for (const i of list) {
    if (shown?.has(i)) continue;
    const g = ix.saga?.[i];
    if (g && o.length < 12 && (sagas.get(g) || 0) >= 2) { late.push(i); continue; }
    if (g) sagas.set(g, (sagas.get(g) || 0) + 1);
    o.push(i);
    if (o.length === 12 && late.length) o.push(...late.splice(0));
    if (o.length >= n) break;
  }
  return [...o, ...late].slice(0, n);
}

// «Elegidos para ti»: los de mejor puntaje, con las proporciones de sus gustos (si ve 60 % comedia y 40 % crimen, la fila
// también: «recomendaciones calibradas», lo que usa Netflix) y sin dos muy parecidos seguidos. Cada 5.º lugar, una joya:
// algo muy bien evaluado que casi nadie conoce y que calza con lo suyo
function chosenFor(ix, S, R, t, shown) {
  const pool = Array.from(R.order.subarray(0, 260)).filter((i) => !shown.has(i));
  const gems = Array.from(R.order.subarray(0, 1600)).filter((i) => ix.qual[i] >= 138 && ix.votes[i] > 105 && ix.votes[i] < 186 && !shown.has(i));
  const want = new Map();
  let sum = 0;
  for (const x of t.scored) if (x.a > 0) for (const k of x.h.g || []) { const w = Math.max(0, x.w) / Math.sqrt(x.h.g.length); want.set(k, (want.get(k) || 0) + w); sum += w; }
  const got = new Map();
  let tot = 0;
  const o = [], taken = new Set();
  const take = (i) => { taken.add(i); o.push(i); for (const k of genresOf(ix, i)) { got.set(k, (got.get(k) || 0) + 1); tot++; } };
  while (o.length < 40 && pool.length) {
    if (o.length % 5 === 4) { const g = gems.find((i) => !taken.has(i)); if (g != null) { take(g); continue; } }
    let bi = -1, bv = -Infinity;
    for (let n = 0; n < Math.min(pool.length, 70); n++) {
      const i = pool[n];
      if (taken.has(i)) continue;
      let v = S[i];
      if (v <= bv) break; // van de mayor a menor y de aquí solo se resta: ninguno de los que siguen gana
      if (sum > 0 && tot > 4) for (const k of genresOf(ix, i)) v -= 0.5 * Math.max(0, (got.get(k) || 0) / tot - 1.15 * ((want.get(k) || 0) / sum) - 0.05);
      for (const j of o.slice(-3)) if (likeness(ix, i, j) > 0.72 || (ix.saga?.[i] && ix.saga[i] === ix.saga[j])) v -= 0.16;
      if (v > bv) { bv = v; bi = n; }
    }
    if (bi < 0) break;
    take(pool.splice(bi, 1)[0]);
  }
  return o;
}

// El inicio armado para un perfil o equipo: las filas de siempre (`base`, ya armadas para todos) + las suyas, en su
// orden. Devuelve { rows, imp } (imp: las impresiones para la próxima vez) o null si no hay inicio de todos o el índice
// de gustos no se pudo leer
export async function personalRows(c, pid, s, base, disabled, day = chileDay(), now = Date.now(), prevImp = {}, opts = {}) {
  if (!base?.length) return null;
  const ix = await recIndex(c);
  if (!ix) return null;
  const { t, S, R, imp, out, today, personal, rnd, themes } = planFor(ix, pid, s, day, now, prevImp, undefined, await homesTaste(c));
  const at = (it) => ix.pos.get(numOfKey(`${it.type}:${it.id}`));
  const shown = new Set(); // lo que ya se ve al comienzo de una fila de arriba
  const rows = []; // { id, type, title, list: posiciones } o { …, items } (las de siempre)
  const add = (r, top = 8) => { if (!r) return false; (r.list || (r.items || []).map(at)).slice(0, top).forEach((i) => i != null && shown.add(i)); rows.push(r); return true; };
  const mk = (id, title, list, min = MIN_PERSONAL, type = '') => (list.length >= min ? { id, type, title, list, min } : null);

  // La portada: 2 de lo suyo (estrenos y conocidos bien evaluados que le calzan) por 1 de lo destacado del día
  const head = base.find((r) => r.id === 'destacados~hoy');
  const year = Number(day.slice(0, 4)) - 1880;
  if (head) {
    const day0 = head.items.filter((i) => !out.has(keyOf(i))).map((it, i) => ({ it, v: i * 0.25 - 3 * Math.max(0, S[at(it)] || 0) + 2.5 * (imp.get(keyOf(it)) || 0) + rnd() * 2.5 })).sort((a, b) => a.v - b.v).map((x) => x.it);
    const mine = !personal ? [] : Array.from(R.order.subarray(0, 500)).filter((i) => ix.qual[i] >= 118 && (year - ix.yr[i] <= 2 || ix.votes[i] >= 190)).slice(0, 40);
    // Que la portada no sea toda del mismo tipo: reparte entre los 40 mejores con un poco de azar del día
    const pickd = mine.map((i, n) => ({ i, v: n * 0.12 + rnd() * 2.2 })).sort((a, b) => a.v - b.v).map((x) => x.i).slice(0, 16);
    rows.push({ ...head, mix: pickd, day0 });
    pickd.slice(0, 4).forEach((i) => shown.add(i));
  }
  const xmas = base.find((r) => r.id === 'tema~navidad');
  const dates = base.filter((r) => /^fecha~/.test(r.id)); // las de la fecha (fechas.js: fin de año, Fiestas Patrias…)
  const rest = base.filter((r) => r !== head && r !== xmas && !dates.includes(r) && !/^mifuente~/.test(r.id) && !(personal && /^(tema~|nuevos~hoy)/.test(r.id)));

  // Filas propias
  const own = [];
  // En un perfil infantil, solo si le quedan títulos para niños
  const date = (r) => { const x = reorder(r); return t.kids && x.items.filter((it) => { const p = at(it); return p != null && audience(ix, p) <= 0; }).length < MIN_THEME ? null : x; };
  if (dates[0]) add(date(dates[0])); // la de la fecha, lo primero
  let chile = null;
  if (personal) {
    const elegidos = mk('parati~elegidos', 'Elegidos para ti', chosenFor(ix, S, R, t, shown));
    if (elegidos) add(elegidos);
    // «Porque viste X»: hasta 3, de lo último que le gustó, que no se parezcan entre sí (no 3 filas de lo mismo)
    const srcs = [];
    for (const x of t.scored.filter((q) => q.a > 0.3 && q.h.n && !c.cfg.hiddenTitles.some((id) => q.k.endsWith(`:${id}`))).sort((a, b) => b.recent - a.recent).slice(0, 14)) {
      const i = ix.pos.get(numOfKey(x.k));
      if (i == null || srcs.some((y) => likeness(ix, i, y.i) > 0.8 || (ix.saga?.[i] && ix.saga[i] === ix.saga[y.i]))) continue;
      const list = similarTo(ix, i).filter(([j]) => S[j] > -1).map(([j, w], n) => ({ j, v: 1.1 * w + 0.35 * S[j] - 0.012 * n })).sort((a, b) => b.v - a.v).map((q) => q.j);
      if (list.length >= MIN_PERSONAL) srcs.push({ i, x, list });
      if (srcs.length >= 6) break;
    }
    // La más reciente siempre; las otras dos, otras cada día
    const order = srcs.length > 3 ? [srcs[0], ...srcs.slice(1).map((q) => ({ q, r: rnd() })).sort((a, b) => a.r - b.r).map((x) => x.q)] : srcs;
    const porque = () => { while (order.length) { const q = order.shift(); const r = mk(`porque~${q.x.k}`, `Porque viste ${q.x.h.n}`, lineUp(ix, q.list, shown)); if (r) return r; } return null; };
    add(porque());

    const T = (f, n = 120) => { const o = []; for (let j = 0; j < R.order.length && j < 9000 && o.length < n; j++) if (f(R.order[j])) o.push(R.order[j]); return o; };
    const series = () => mk('parati~series', 'Series que te van a atrapar', lineUp(ix, T((i) => ix.ids[i] & 1), shown), 12, 'series');
    if (t.movieShare <= 0.5) own.push(series);
    own.push(() => mk('nuevos~parati', 'Estrenos que te van a gustar', lineUp(ix, T((i) => year - ix.yr[i] <= 1 && ix.yr[i]), shown)));
    own.push(() => sagaRow(ix, t, S, R));
    if (t.movieShare > 0.5) own.push(series);
    own.push(porque);
    own.push(() => mk('parati~joyas', 'Joyas que quizás no conoces', lineUp(ix, T((i) => ix.qual[i] >= 140 && ix.votes[i] > 112 && ix.votes[i] < 184), shown), 12));
    if (t.scored.filter((x) => x.a > 0).length >= 3) own.push(() => mk('parati~gente', 'Quienes ven lo mismo que tú también vieron', lineUp(ix, T((i) => ix.flags[i] & 8 && ix.votes[i] >= 180), shown), 12));
    const person = t.people[0] && t.people[0].w > 0.8 ? t.people[0] : null;
    if (person) {
      const byP = await ftsItems(c, day, `people : "${person.name.replace(/"/g, '')}"`);
      own.push(() => mk(`masde~${norm(person.name).replace(/ /g, '-')}`, `Más de ${person.name}`, lineUp(ix, byP.map(at).filter((i) => i != null && S[i] > -1).sort((a, b) => S[b] - S[a]), shown), 6));
    }
    own.push(porque);
    if (t.movieShare > 0.25) own.push(() => mk('parati~cortas', 'Películas de menos de hora y media', lineUp(ix, T((i) => !(ix.ids[i] & 1) && ix.mins[i] >= 32 && ix.mins[i] <= 45), shown), 12, 'movie'));
    if (t.scored.some((x) => x.a > 0 && x.h.y && x.h.y < 1995)) own.push(() => mk('parati~clasicos', 'Clásicos que te faltan por ver', lineUp(ix, T((i) => ix.yr[i] && ix.yr[i] < 115 && ix.qual[i] >= 150), shown), 12));
    // «Volver a ver»: lo que le gustó mucho hace más de un mes
    const volver = t.scored.filter((x) => (now - (x.h.l || 0)) > 30 * DAY && (x.k.startsWith('series:') ? (x.h.ef?.length || 0) >= 3 : (x.h.mc || 0) >= 0.85) && x.a >= 1.8)
      .sort((a, b) => b.a - a.a).map((x) => ix.pos.get(numOfKey(x.k))).filter((i) => i != null);
    if (volver.length >= 6) own.push(() => mk('volver~parati', 'Para volver a ver', volver.slice(0, 40), 6));
    for (const l of s.list.filter((x) => !out.has(x.k) && s.hist[x.k]?.n).slice(0, 3)) {
      const i = ix.pos.get(numOfKey(l.k));
      if (i == null) continue;
      own.push(() => mk(`porquelista~${l.k}`, `Porque agregaste ${s.hist[l.k].n} a Mi lista`, lineUp(ix, similarTo(ix, i).filter(([j]) => S[j] > -1).map(([j]) => j), shown)));
      break;
    }
  }
  // La segunda fila de la fecha y Navidad (después del 25, más abajo)
  if (dates[1]) add(date(dates[1]));
  const lateXmas = xmas && day.slice(5) > '12-25';
  if (xmas && !lateXmas) add(reorder(xmas));
  const more = [...dates.slice(2).map((r) => () => date(r)), ...(lateXmas ? [() => reorder(xmas)] : [])];
  if (personal) own.splice(1, 0, ...more); else for (const f of more) add(f());
  // De qué se habla en Chile estas semanas (Wikipedia desde Chile y Netflix Chile, scripts/chile.mjs), con lo suyo un poco antes
  if (ix.ahora) {
    const l = []; for (let i = 0; i < ix.n; i++) if (ix.ahora[i] >= 60 && S[i] > -1 && !(t.kids && audience(ix, i) > 0)) l.push(i);
    chile = mk('chile~ahora', 'De lo que se habla en Chile', l.sort((a, b) => ix.ahora[b] / 255 + 0.25 * S[b] - ix.ahora[a] / 255 - 0.25 * S[a]).slice(0, 40), 12);
  }

  // Las filas de siempre: sus temas suben, los que no le gustan bajan; dentro de cada una lo suyo primero, lo ya mostrado
  // más atrás y lo ya visto al final. El Top 10 va en su orden
  function reorder(r) {
    if (r.id === 'top10~hoy') return r;
    // En un perfil infantil, sin lo de adultos (salvo que la fila quede muy corta: entonces va al final del inicio)
    if (t.kids) { const kid = r.items.filter((it) => { const p = at(it); return p == null || audience(ix, p) <= 0; }); if (kid.length >= MIN_THEME) r = { ...r, items: kid }; }
    const v = (it, i) => { const p = at(it); return out.has(keyOf(it)) ? 1000 + i : i * 0.25 - 7 * Math.max(0, S[p] || 0) + (p != null && shown.has(p) ? 12 : 0) + rnd() * 1.5; };
    return { ...r, items: r.items.map((it, i) => ({ it, v: v(it, i) })).sort((a, b) => a.v - b.v).map((x) => x.it) };
  }
  const rowAff = (r) => {
    const k = rowKey(r);
    let a = k ? t.aff(k) : 0;
    if (r.id === 'top10~hoy') return 9; // siempre entre las primeras
    if (t.kids && k) a += KIDS.has(k) ? 0.6 : ADULT.has(k) || k === 'lucha' ? -1 : 0;
    if (r.type === 'movie') a += 0.3 * (t.movieShare - 0.5); else if (r.type === 'series') a += 0.3 * (0.5 - t.movieShare);
    const its = r.items.slice(0, 15).map((it) => Math.max(0, S[at(it)] || 0));
    if (personal && its.length) a += its.reduce((x, y) => x + y, 0) / its.length;
    return a;
  };
  // Fila de un tema de nicho que no le gusta (o de adultos en un perfil infantil): al final
  const offTaste = (r) => {
    if (!personal) return false;
    const k = rowKey(r);
    if (t.kids && r.id !== 'top10~hoy' && r.items.filter((it) => { const p = at(it); return p != null && audience(ix, p) <= 0; }).length < MIN_THEME) return true;
    return !!k && ((t.kids && (ADULT.has(k) || k === 'lucha')) || (NICHE.has(k) && t.aff(k) <= 0.05));
  };
  const always = rest.map((r, i) => ({ r, v: (personal ? 0 : i * 0.12) - rowAff(r) + rnd() * (personal ? 0.25 : 0.4) })).sort((a, b) => a.v - b.v).map((x) => x.r);
  const good = always.filter((r) => !offTaste(r)), bottom = always.filter(offTaste);
  const nextTheme = () => {
    while (personal && themes.length) {
      const x = themes.shift();
      if (x.offTaste) return null;
      const r = mk(`tema~${x.id}`, nameOf(x.th, day), lineUp(ix, x.top, shown), MIN_THEME, x.th.type || '');
      if (r) { r.theme = x.id; return r; }
    }
    return null;
  };
  const nextOwn = () => { while (own.length) { const r = own.shift()(); if (r) return r; } return null; };
  const nextBase = () => (good.length ? reorder(good.shift()) : null);
  // Como se intercalan (O = suya, B = de siempre, T = por tema): nunca dos seguidas del mismo tipo mientras quede de otro
  let nThemes = 0;
  const turn = personal ? 'BTOTBOTOTBT' : 'B';
  for (let k = 0; rows.length < 44 && (good.length || own.length || (personal && nThemes < THEMES_HOME && themes.length)); k++) {
    const w = turn[k % turn.length];
    if (w === 'O') add(nextOwn());
    else if (w === 'T') { if (nThemes < THEMES_HOME) { const r = nextTheme(); if (r) { nThemes++; add(r); } else nThemes = THEMES_HOME; } } else add(nextBase());
    if (k === 0 && chile) add(chile); // justo después del Top 10
    if (k > 200) break;
  }
  for (const r of bottom) rows.push(reorder(r));

  // Nombre y póster de todo lo elegido, solo lo que se puede ver ahora (REGLA 2): 1 consulta
  const data = await hydrate(c, ix, rows.flatMap((r) => [...(r.list || []), ...(r.mix || [])]), { disabled, onlyTrusted, unreleased });
  for (const [i, it] of data) data.set(i, toItems([it])[0]);
  const full = [];
  for (const r of rows) {
    if (r.mix) {
      const mine = r.mix.map((i) => data.get(i)).filter(Boolean), items = [], seen = new Set();
      const put = (i) => { if (i && !seen.has(keyOf(i))) { seen.add(keyOf(i)); items.push(i); } };
      while ((mine.length || r.day0.length) && items.length < ROW) { put(mine.shift()); put(mine.shift()); put(r.day0.shift()); }
      full.push({ id: r.id, type: r.type, title: r.title, items });
    } else if (r.list) {
      const items = r.list.map((i) => data.get(i)).filter(Boolean).slice(0, ROW);
      if (items.length >= r.min) full.push({ id: r.id, type: r.type, title: r.title, items, theme: r.theme });
    } else full.push(r);
  }

  // Impresiones para la próxima vez: lo que hoy queda arriba (títulos y filas por tema) suma un día (una vez por día)
  const next = {};
  for (const [kk, v] of Object.entries(prevImp || {})) if (Array.isArray(v) && today - v[1] <= 20) next[kk] = v;
  const mark = (kk) => { const v = next[kk]; if (!v) next[kk] = [1, today]; else if (v[1] < today) next[kk] = [v[0] + 1, today]; };
  full.slice(0, 12).forEach((r, n) => {
    if (r.theme) mark(`fila:${r.theme}`);
    if (r.id !== 'top10~hoy' && !/^(volver|saga|porque|chile|fecha)/.test(r.id)) r.items.slice(0, n < 3 ? 8 : 5).forEach((it) => it?.id && mark(keyOf(it)));
  });
  full.slice(12).forEach((r) => r.theme && mark(`fila:${r.theme}`));
  const ks = Object.keys(next);
  if (ks.length > IMP_MAX) for (const kk of ks.sort((a, b) => next[a][1] - next[b][1]).slice(0, ks.length - IMP_MAX)) delete next[kk];

  const tail = base.filter((r) => /^mifuente~/.test(r.id)); // Mi fuente (la app solo lee qué títulos son suyos)
  return { rows: [...full.map(({ theme, ...r }) => r), ...tail].filter((r) => r.items?.length), imp: next, personal };
}

// El tema de una fila de siempre
function rowKey(r) {
  if (r.id.startsWith('tema~')) return THEME_KEY[r.id.slice(5)] || null;
  if (ROW_KEY[r.id]) return ROW_KEY[r.id];
  const n = norm(`${r.id} ${r.title || ''}`);
  for (const [re, k] of ROW_KEY_RE) if (re.test(n)) return k;
  return null;
}

// «Sigue la saga» (30-12, el usuario con foto: salía con UN solo título): las partes que le faltan de las sagas que ha
// visto (primero las que siguen a la que vio, después las anteriores) y, si no llenan la fila, sagas enteras de su gusto,
// en orden de estreno. Con menos de 8 títulos la fila no sale. El filtro de repetidos no la toca (la dejaba coja)
function sagaRow(ix, t, S, R) {
  if (!ix.saga) return null;
  const parts = new Map(); // saga → posiciones que se pueden ver, por año
  for (let i = 0; i < ix.n; i++) if (ix.saga[i] && ix.flags[i] & 1) { const l = parts.get(ix.saga[i]); if (l) l.push(i); else parts.set(ix.saga[i], [i]); }
  for (const l of parts.values()) l.sort((a, b) => (ix.yr[a] || 255) - (ix.yr[b] || 255));
  const list = [], done = new Set();
  for (const x of t.scored.filter((q) => q.a > 0.5).sort((a, b) => b.recent - a.recent)) {
    const i = ix.pos.get(numOfKey(x.k));
    const g = i != null && ix.saga[i];
    if (!g || done.has(g)) continue;
    done.add(g);
    const left = (parts.get(g) || []).filter((j) => j !== i && S[j] > -1);
    list.push(...[...left.filter((j) => ix.yr[j] >= ix.yr[i]), ...left.filter((j) => ix.yr[j] < ix.yr[i])].slice(0, SAGA_MAX));
    if (list.length >= ROW) break;
  }
  let title = 'Sigue la saga';
  if (list.length < MIN_PERSONAL) {
    for (const i of R.order.subarray(0, 500)) {
      const g = ix.saga[i];
      if (!g || done.has(g) || list.length >= ROW) continue;
      done.add(g);
      const all = (parts.get(g) || []).filter((j) => S[j] > -1);
      if (all.length < 3) continue;
      list.push(...all.slice(0, SAGA_MAX));
      title = 'Sagas para maratonear';
    }
  }
  return list.length >= MIN_PERSONAL ? { id: 'saga~parati', type: '', title, list: [...new Set(list)], min: MIN_PERSONAL } : null;
}

// Lo que el algoritmo sabe del perfil, en palabras (panel del administrador y pruebas)
export function explain(s, now = Date.now()) {
  const t = tasteOf(s, now);
  const fmt = (list) => list.slice(0, 6).map(([k, w]) => `${k} ${w.toFixed(2)}`);
  return {
    titulos: t.scored.length,
    fuerza: Number(t.strength.toFixed(2)),
    personalizado: t.strength >= MIN_TASTE,
    infantil: t.kids,
    generos: fmt(t.genres),
    paises: fmt(t.countries),
    personas: t.people.slice(0, 4).map((p) => `${p.name} (${p.n})`),
    prefiere: t.movieShare > 0.6 ? 'películas' : t.movieShare < 0.4 ? 'series' : 'de todo',
    gusta: t.scored.filter((x) => x.a > 0).sort((a, b) => b.recent - a.recent).slice(0, 10).map((x) => `${x.h.n || x.k} (${x.a.toFixed(1)})`),
    noGusta: t.scored.filter((x) => x.a < 0).slice(0, 8).map((x) => x.h.n || x.k),
    busquedas: (s.q || []).slice(0, 6).map((x) => x.q),
  };
}

// El inicio del perfil o equipo: guardado mientras no cambie su estado, el día ni el inicio de todos (1 lectura); si
// cambió, se arma de nuevo (ver arriba) y se guarda con sus impresiones (1 escritura). Devuelve { text, etag } o null
// (usar el de siempre)
const memo = new Map();
export async function personalHome(c, pid, state, ver, base, baseEtag, disabled, opts = {}) {
  const day = chileDay();
  const k = `${ALGO_V}|${ver}|${day}|${baseEtag}|${opts.name || ''}`;
  // v3 (app 1.9.449+) guardado aparte: dos equipos del mismo perfil con versiones distintas no se pisan
  const sk = `${REC_KEY}${pid}${opts.v3 ? ':3' : ''}`;
  const mk = `${pid}${opts.v3 ? ':3' : ''}`;
  const hit = memo.get(mk);
  if (hit?.k === k) return hit.v;
  const saved = await c.cache.get(sk).catch(() => null);
  if (saved?.value?.k === k) { memo.set(mk, saved.value); return saved.value.v; }
  const built = await personalRows(c, pid, state, base, disabled, day, Date.now(), saved?.value?.imp || {}, opts);
  if (!built) return null; // sin inicio de todos o sin el índice de gustos en este momento: no se guarda, se reintenta
  let v = null;
  if (built.rows?.length) {
    const own = /^(parati|porque|porquelista|saga|nuevos~parati|masde|volver|tema~|destacados~)/;
    const withNames = await Promise.all(built.rows.map(async (r) => (own.test(r.id) ? { ...r, items: await withEdits(c, r.items) } : r)));
    const text = JSON.stringify({ rows: withNames, personal: built.personal });
    v = { text, etag: etagOf(text) };
  }
  const entry = { k, v, imp: built.imp || {} };
  if (memo.size > 50) memo.clear();
  memo.set(mk, entry);
  await c.cache.set(sk, entry, DAY, 30 * DAY).catch(() => {});
  return v;
}

// Las impresiones guardadas de un perfil, sin leer el inicio entero (1 lectura)
export async function savedImp(c, pid) {
  const m = memo.get(`${pid}:3`);
  if (m) return m.imp || {};
  const v = await c.db.prepare("SELECT json_extract(value, '$.imp') AS imp FROM kv WHERE key = ?").bind(`${REC_KEY}${pid}:3`).first('imp').catch(() => null);
  try { return JSON.parse(v || '{}') || {}; } catch { return {}; }
}

// Para el panel: los nombres de las filas del último inicio armado y sus primeros títulos (1 lectura)
export async function lastHome(c, pid) {
  const got = await c.cache.getMany([`${REC_KEY}${pid}:3`, `${REC_KEY}${pid}`]).catch(() => new Map());
  const e = got.get(`${REC_KEY}${pid}:3`)?.value || got.get(`${REC_KEY}${pid}`)?.value;
  if (!e?.v?.text) return null;
  try {
    return JSON.parse(e.v.text).rows.slice(0, 14).map((r) => `${r.title}: ${r.items.slice(0, 6).map((i) => i.title).join(', ')}`);
  } catch { return null; }
}
