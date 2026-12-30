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
// 3) CANDIDATOS: (a) las sugerencias de cada título que le gustó (TMDB: lo que ve la gente que vio ese título; el
//    filtrado colaborativo de millones de personas que nosotros no tenemos), sumando cuando varios títulos sugieren lo
//    mismo; (b) lo más popular de sus géneros y país, y de sus 2 géneros juntos; (c) lo de su persona favorita;
//    (d) estrenos de sus géneros; (e) lo popular del día, para descubrir.
// 4) PUNTAJE: sugerencias + parecido con sus gustos (etiquetas) + popularidad + estreno, por su preferencia de
//    película o serie, menos lo ya mostrado y no tocado (impresiones), menos los temas que no le gustan.
// 5) RESULTADO: portada (Destacados), «Elegidos para ti», «Porque viste…», filas por gusto, «Sigue la saga», «Nuevos
//    para ti», «Más de <persona>», «Volver a ver», «Porque agregaste … a Mi lista»; las filas de siempre en su orden
//    (sus temas arriba) y dentro de cada fila lo suyo primero, lo ya mostrado más atrás y lo ya visto al final.
//
// Consumo (REGLA 1): el inicio de cada perfil o equipo se arma de nuevo solo si cambió su estado (vio algo, tocó Mi
// lista, buscó) o el día: 1 lectura del estado + 1 de lo armado antes + 1 consulta de sugerencias guardadas (varias
// claves en un SELECT) + hasta 7 consultas al índice (≤ 60 filas; iguales entre perfiles con los mismos gustos, en
// memoria de la instancia por día) + el estado de los candidatos (con memoria) + 1 escritura. Si nada cambió: 1–2
// lecturas y 304. 0 subpeticiones.
import { onlyLand } from './paises.js';
import { COMEDY, JOIN_OK, ANIM, toItems, dailyMix, chileDay, THEMES, nameOf, themeById, themeQuery } from './daily.js';
import { playable } from './verify.js';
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
const ALGO_V = 7; // (7, 30-12: «Sigue la saga» llena o no sale) (6, 27-12: filas por país sin coproducciones ajenas) (5, 15-12: sin títulos repetidos al comienzo de las filas) subir para que todos los inicios se rearmen con el algoritmo nuevo (4, 14-12: nombres con gancho, micro-géneros, «Elegidos para <nombre>»)
const MIN_TASTE = 0.15; // con esto ya hay «Elegidos para ti» (un solo título visto o un tema buscado alcanza)
const IMP_MAX = 320; // impresiones recordadas por perfil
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

// Consulta al índice (search_fts, columna tags) de cada gusto; los de país piden también el idioma (como daily.js)
const Q = {
  accion: 'accion OR action', aventura: 'aventura OR aventuras OR adventure', animadas: 'animacion OR animated OR animation',
  comedia: COMEDY, crimen: 'crimen OR crime OR policiaco OR policial', documentales: 'documental OR documentary', drama: 'drama',
  infantiles: 'infantil OR children OR family OR familiar', fantasia: 'fantasia OR fantasy', historia: 'historia OR history OR historico',
  terror: 'terror OR horror', musicales: 'musical', misterio: 'misterio OR mystery', romance: 'romance OR romantica OR romantico OR romantic',
  scifi: '"ciencia ficcion" OR "science fiction"', suspenso: 'suspenso OR suspense OR thriller', belicas: 'guerra OR war OR belico OR belica',
  western: 'western', anime: 'anime', telenovela: 'telenovela OR "soap opera"', reality: 'reality',
  mexico: '(mexico OR mexicana OR mexicano) AND (espanol OR spanish)', corea: '(corea OR korea) AND (coreano OR korean)',
  japon: '(japon OR japan) AND (japones OR japanese)', turquia: '(turquia OR turkey) AND (turco OR turkish)',
  espana: '(espana OR spain) AND (espanol OR spanish)', colombia: 'colombia AND (espanol OR spanish)',
  argentina: 'argentina AND (espanol OR spanish)', chile: 'chile AND (espanol OR spanish)', india: 'india AND (hindi OR india)',
};
// Cómo se llaman las filas por gusto («<nombre> para ti»)
const LABEL = {
  accion: 'Acción', aventura: 'Aventuras', animadas: 'Animación', comedia: 'Comedias', crimen: 'Crimen',
  documentales: 'Documentales', drama: 'Dramas', infantiles: 'Infantiles', fantasia: 'Fantasía', historia: 'Historia',
  terror: 'Terror', musicales: 'Musicales', misterio: 'Misterio', romance: 'Romance', scifi: 'Ciencia ficción',
  suspenso: 'Suspenso', belicas: 'Bélicas', western: 'Western', reality: 'Realities', telenovela: 'Telenovelas',
  anime: 'Anime', mexico: 'Cine mexicano', corea: 'Doramas y cine coreano', japon: 'Cine japonés', turquia: 'Series turcas',
  espana: 'Cine español', colombia: 'Cine colombiano', argentina: 'Cine argentino', chile: 'Cine chileno', india: 'Cine de la India',
};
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
// 14-12 (el usuario: «que no tenga nombres como "Películas nuevas" o "Destacados", se ve muy amateur, Netflix no lo hace
// así»): las filas por gusto ya no se llaman «<Tema> para ti» sino con el nombre con gancho del tema (el mismo de
// daily.js, que ese día no está en el inicio de todos) o, si no hay tema, uno de estos
const GUSTO_NAMES = {
  historia: 'Historias que marcaron época', reality: 'Realities que enganchan', telenovela: 'Telenovelas que enganchan',
  anime: 'Lo mejor del anime', india: 'Lo mejor de Bollywood', chile: 'Hecho en Chile', argentina: 'Lo mejor del cine argentino',
  colombia: 'Lo mejor de Colombia', espana: 'Lo mejor del cine español',
};
// Dos gustos juntos (ordenados por nombre): como los micro-géneros de Netflix
const COMBO_NAMES = {
  'accion|aventura': 'Acción y aventuras épicas', 'accion|scifi': 'Acción futurista', 'crimen|suspenso': 'Thrillers de crimen',
  'crimen|drama': 'Dramas criminales', 'comedia|romance': 'Comedias románticas', 'comedia|infantiles': 'Comedias para toda la familia',
  'drama|romance': 'Dramas románticos', 'misterio|suspenso': 'Misterio y suspenso', 'aventura|fantasia': 'Aventuras fantásticas',
  'suspenso|terror': 'Terror y suspenso', 'animadas|aventura': 'Aventuras animadas', 'animadas|comedia': 'Comedias animadas',
  'drama|historia': 'Dramas históricos', 'accion|crimen': 'Acción y crimen', 'aventura|scifi': 'Aventuras de ciencia ficción',
  'belicas|drama': 'Dramas de guerra', 'accion|suspenso': 'Acción y suspenso', 'comedia|drama': 'Comedias dramáticas',
  'crimen|misterio': 'Crimen y misterio', 'drama|misterio': 'Dramas de misterio', 'fantasia|scifi': 'Fantasía y ciencia ficción',
  'animadas|infantiles': 'Animadas para toda la familia', 'aventura|infantiles': 'Aventuras para toda la familia',
};
// Micro-géneros (daily.js, `micro`) que calzan con cada gusto: el algoritmo elige para cada perfil los de sus gustos
// (como Netflix, que elige qué filas mostrar a cada persona)
const MICRO = {
  suspenso: ['psico', 'noir', 'espias'], crimen: ['atracos', 'noir', 's-truecrime'], comedia: ['romcom', 'accioncomedia', 's-sitcom', 'comedia90'],
  romance: ['romcom'], accion: ['marciales', 'espias', 'accioncomedia', 'accion80'], terror: ['slasher', 'monstruos', 'terror2000'],
  drama: ['deportes', 's-medicos', 's-abogados', 's-epoca'], scifi: ['monstruos', 's-heroes'], aventura: ['supervivencia'],
  documentales: ['s-truecrime'], historia: ['s-epoca'], animadas: ['animadas-clasicas'], infantiles: ['animadas-clasicas'],
  misterio: ['psico', 's-truecrime'], fantasia: ['s-heroes'], belicas: ['supervivencia'],
};
// El tema de daily.js que representa un gusto (el de su tipo preferido si hay dos)
function themeForKey(k, movieShare) {
  const all = THEMES.filter((t) => !t.micro && THEME_KEY[t.id] === k);
  if (!all.length) return null;
  return all.find((t) => (movieShare >= 0.5 ? t.type === 'movie' : t.type === 'series')) || all[0];
}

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
  let mv = 0, sr = 0, strength = 0, kidW = 0, posW = 0;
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
      if (gs.some((x) => KIDS.has(x))) kidW += w;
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
  return {
    genres: [...g].sort((a, b) => b[1] - a[1]),
    countries: [...co].sort((a, b) => b[1] - a[1]),
    people: [...pp.values()].filter((e) => e.n >= 2).sort((a, b) => b.w - a.w),
    peopleAll: [...pp.entries()].sort((a, b) => b[1].w - a[1].w).slice(0, 12),
    movieShare: mv + sr ? mv / (mv + sr) : 0.5,
    kids: posW > 0.5 && kidW / posW >= 0.6, // casi todo lo que le gusta es infantil o animado
    scored,
    strength,
    // De −1 a 1: cuánto le gusta un tema (género o país) comparado con su favorito
    aff: (key) => Math.max(-1, Math.min(1, (all.get(key) || 0) / top)),
  };
}

// Cuánto se parece un título a sus gustos, por sus rasgos (−1,5 a 1,6 aprox.). null = no se conocen sus rasgos
function contentScore(t, f) {
  if (!f || (!f.g.length && !f.co.length && !f.people)) return null;
  let v = 0;
  if (f.g.length) v += f.g.reduce((s, k) => s + t.aff(k), 0) / Math.sqrt(f.g.length);
  if (f.co.length) v += 0.6 * Math.max(...f.co.map((k) => t.aff(k)));
  if (f.people) {
    let hits = 0;
    for (const [key] of t.peopleAll) if (key.length > 4 && f.people.includes(key) && ++hits >= 2) break;
    v += 0.25 * hits;
  }
  return v;
}

// Para la búsqueda (searchplus.js): cuánto calza un resultado del índice con los gustos (null = no se sabe)
export const tagsScore = (t, tags, people) => contentScore(t, featuresOfTags(tags, people));

// ---------- 3) Candidatos ----------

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

// El inicio armado para un perfil o equipo: las filas de siempre (`base`, ya armadas para todos) + las suyas, en su
// orden. Devuelve { rows, imp } (imp: las impresiones para la próxima vez) o null si no hay inicio de todos
export async function personalRows(c, pid, s, base, disabled, day = chileDay(), now = Date.now(), prevImp = {}, opts = {}) {
  if (!base?.length) return null;
  const t = tasteOf(s, now);
  const today = dayNum(day);
  const imp = impressionsOf(prevImp, today);
  const impF = (k) => Math.pow(0.7, imp.get(k) || 0); // 1 = nunca mostrado; 0,7 = un día arriba sin tocarlo…
  const rnd = rng(`${pid}|${day}`);
  const personal = t.strength >= MIN_TASTE;

  // Lo ya visto o descartado, y lo de Continuar viendo
  const out = new Set(s.cw.map((x) => x.k));
  const inCw = new Set(s.cw.map((x) => x.k));
  for (const [k, h] of Object.entries(s.hist)) if (consumed(k, h) || affinity(k, h, now, inCw.has(k)) < 0) out.add(k);
  const listKeys = new Set(s.list.map((x) => x.k));
  const typeFactor = (type) => 0.6 + 0.8 * (type === 'series' ? 1 - t.movieShare : t.movieShare);

  const cand = new Map(); // "tipo:id" → { item, collab, theme, pop, fresh, f, via: Map(fuente → aporte), keys:Set, saga }
  const add = (it, mark = {}) => {
    if (!it?.id || !it.poster) return null;
    const k = keyOf(it);
    let e = cand.get(k);
    if (!e) cand.set(k, (e = { item: pick(it), collab: 0, pop: 0, fresh: false, f: null, via: new Map(), keys: new Set(), saga: false }));
    if (it._f && !e.f) e.f = it._f;
    if (mark.collab) { e.collab += mark.collab; if (mark.src) e.via.set(mark.src, (e.via.get(mark.src) || 0) + mark.collab); }
    if (mark.pop) e.pop = Math.max(e.pop, mark.pop);
    if (mark.key) e.keys.add(mark.key);
    if (mark.saga) e.saga = true;
    if (mark.fresh) e.fresh = true;
    return e;
  };

  // (a) Sugerencias de lo que le gustó: las 12 fuentes más recientes y fuertes (+ las 2 últimas de Mi lista)
  const sources = t.scored.filter((x) => x.a > 0 && x.h.n).sort((a, b) => b.recent - a.recent).slice(0, 12);
  const listSrc = s.list.filter((x) => !out.has(x.k) && s.hist[x.k]?.n).slice(0, 2);
  const relKeys = [...new Set([...sources.map((x) => x.k), ...listSrc.map((x) => x.k)])].map((k) => `related3:${k}`);
  const rel = relKeys.length ? await c.cache.getMany(relKeys).catch(() => new Map()) : new Map();
  const relOf = (k) => { const v = rel.get(`related3:${k}`)?.value; return (Array.isArray(v) ? v : v?.list) || []; };
  const maxRecent = sources[0]?.recent || 1;
  for (const src of sources) {
    const ws = src.recent / maxRecent;
    relOf(src.k).forEach((it, j) => add(it, { collab: (ws * (it.saga ? 1.35 : 1)) / (1 + 0.12 * j), src: src.k, saga: it.saga }));
  }
  for (const l of listSrc) relOf(l.k).forEach((it, j) => add(it, { collab: 0.45 / (1 + 0.12 * j), src: `lista|${l.k}` }));

  // (b) Lo más popular de sus temas favoritos: hasta 4 géneros, 1 país y sus 2 géneros favoritos juntos
  const likedG = t.genres.filter(([k, w]) => w > 0 && Q[k] && t.aff(k) >= 0.25);
  const topKeys = personal ? [
    ...likedG.slice(0, 4),
    ...t.countries.filter(([k, w]) => w > 0 && Q[k] && t.aff(k) >= 0.35).slice(0, 1),
  ] : [];
  const combo = personal && likedG.length >= 2 && t.aff(likedG[1][0]) >= 0.45 ? [likedG[0][0], likedG[1][0]] : null;
  // (c) Su persona favorita (aparece en 2+ títulos que le gustaron)
  const person = personal && t.people[0] && t.people[0].w > 0.8 ? t.people[0] : null;
  // (d) Estrenos (este año y el anterior) de sus géneros
  const year = Number(day.slice(0, 4)) - 1;
  const freshQ = topKeys.slice(0, 3).map(([k]) => `(${Q[k]})`).join(' OR ');
  const noAnim = (k) => (k === 'animadas' || k === 'anime' || k === 'infantiles' ? '' : ` NOT tags : (${ANIM})`);
  // Micro-géneros de sus gustos (como Netflix, que elige qué filas mostrar a cada persona): hasta 2, de sus 3 gustos más
  // fuertes, que no estén hoy en el inicio de todos
  const baseIds = new Set(base.map((r) => r.id));
  const micros = [];
  if (personal) {
    for (const [k] of topKeys.slice(0, 3)) for (const id of MICRO[k] || []) {
      const th = themeById(id);
      if (th && !baseIds.has(`tema~${id}`) && !micros.includes(th) && micros.length < 2) micros.push(th);
    }
  }
  const [byKey, byCombo, byPerson, fresh, byMicro] = await Promise.all([
    Promise.all(topKeys.map(([k]) => ftsItems(c, day, `tags : (${Q[k]})` + noAnim(k) + onlyLand(k)))),
    combo ? ftsItems(c, day, `tags : ((${Q[combo[0]]}) AND (${Q[combo[1]]}))` + (combo.some((k) => !noAnim(k)) ? '' : ` NOT tags : (${ANIM})`)) : Promise.resolve([]),
    person ? ftsItems(c, day, `people : "${person.name.replace(/"/g, '')}"`) : Promise.resolve([]),
    freshQ ? ftsItems(c, day, `tags : (${freshQ})`, ' AND CAST(f.year AS INTEGER) >= ?', [year]) : Promise.resolve([]),
    Promise.all(micros.map((th) => { const q = themeQuery(th); return ftsItems(c, day, q.match, q.extra, q.bind); })),
  ]);
  micros.forEach((th, i) => byMicro[i].forEach((it, j) => add(it, { key: `micro-${th.id}`, pop: 0.9 / (1 + 0.03 * j) })));
  topKeys.forEach(([k], i) => byKey[i].forEach((it, j) => add(it, { key: k, pop: 1 / (1 + 0.03 * j) })));
  byCombo.forEach((it, j) => add(it, { key: 'combo', pop: 1 / (1 + 0.03 * j) }));
  byPerson.forEach((it, j) => add(it, { collab: 0.45 / (1 + 0.05 * j), src: `persona|${person.name}`, pop: 0.5 }));
  fresh.forEach((it, j) => add(it, { fresh: true, pop: 0.8 / (1 + 0.04 * j) }));

  // (e) Lo popular de hoy (para descubrir y desempatar)
  const popular = [];
  for (const r of base) if (r.id === 'top10~hoy' || /^cinemeta~(movie|series)\.top$/.test(r.id)) popular.push(...r.items);
  popular.forEach((it, j) => add(it, { pop: 0.7 / (1 + 0.05 * j) }));

  // ---------- 4) Puntaje ----------
  const dislike = new Set([...t.genres, ...t.countries].filter(([, w]) => w < -0.3).map(([k]) => k));
  const scoreE = (e) => {
    const k = keyOf(e.item);
    const cs = contentScore(t, e.f);
    let v = e.collab + 0.15 * e.pop + (e.fresh ? 0.12 : 0);
    if (cs != null) v += 0.55 * cs;
    else if (e.keys.size) v += 0.35; // vino de la consulta de un tema que le gusta
    v *= typeFactor(e.item.type);
    const gs = e.f ? [...e.f.g, ...e.f.co] : [...e.keys];
    if (gs.some((x) => dislike.has(x))) v *= 0.5;
    if (t.kids && e.f) {
      if (e.f.g.some((x) => KIDS.has(x))) v *= 1.3;
      else if (e.f.g.some((x) => ADULT.has(x))) v *= 0.25;
    }
    if (listKeys.has(k)) v *= 0.6; // ya lo guardó: no hace falta insistir
    return v * impF(k);
  };

  // Solo lo que se puede ver (REGLA 2) y no visto
  const pool = [...cand.values()].filter((e) => !out.has(keyOf(e.item)));
  const okItems = await playable(c, pool.map((e) => e.item), disabled);
  const okMap = new Map(okItems.map((i) => [keyOf(i), i]));
  const ranked = pool.filter((e) => okMap.has(keyOf(e.item))).map((e) => ({ ...e, item: okMap.get(keyOf(e.item)), score: scoreE(e) })).sort((a, b) => b.score - a.score);
  const maxScore = Math.max(0.001, ranked[0]?.score || 0);
  const scoreOf = new Map(ranked.map((e) => [keyOf(e.item), Math.max(0, e.score) / maxScore]));
  const notOut = (it) => okMap.has(keyOf(it)) && !out.has(keyOf(it));
  // Un título ya en la lista de candidatos: su puntaje (0 a 1); los demás, 0
  const uniq = (list) => { const seen = new Set(); return list.filter((it) => it && !seen.has(keyOf(it)) && seen.add(keyOf(it))); };
  const byScore = (list) => uniq(list.map((it, i) => ({ it, v: i * 0.12 - 6 * (scoreOf.get(keyOf(it)) || 0) + 1.6 * (imp.get(keyOf(it)) || 0) }))
    .sort((a, b) => a.v - b.v).map((x) => okMap.get(keyOf(x.it)) || x.it));

  // ---------- Elegidos para ti: el mejor puntaje con variedad; cada 5.º lugar, algo distinto para descubrir ----------
  const shownNow = []; // lo que queda arriba hoy (impresiones de mañana)
  const chosen = [];
  if (personal && ranked.length >= MIN_PERSONAL) {
    // Para descubrir: algo popular que no choca con sus gustos (en un perfil infantil, solo lo infantil) y que no se
    // le mostró hace poco; cada día otro
    const fits = (e) => {
      const cs = contentScore(t, e.f);
      if (t.kids) return !!e.f?.g.some((x) => KIDS.has(x));
      return cs == null || cs >= 0;
    };
    const explore = dailyMix(ranked.filter((e) => e.pop > 0.2 && e.collab < 0.3 && fits(e) && !(imp.get(keyOf(e.item)) > 0.5)).map((e) => e.item), `${pid}|${day}|explora`);
    const used = new Set();
    const srcCount = new Map(), keyCount = new Map(), gCount = new Map();
    const mainSrc = (e) => [...e.via].sort((a, b) => b[1] - a[1])[0]?.[0] || '';
    const left = ranked.slice(0, 150);
    while (chosen.length < ROW && (left.length || explore.length)) {
      if (chosen.length % 5 === 4 && explore.length) {
        const it = explore.shift();
        if (!used.has(keyOf(it))) { used.add(keyOf(it)); chosen.push(okMap.get(keyOf(it)) || it); }
        continue;
      }
      if (!left.length) break;
      let best = 0, bestV = -Infinity;
      for (let i = 0; i < Math.min(left.length, 40); i++) {
        const e = left[i];
        const gs = e.f?.g || [...e.keys];
        // Variedad, sin tapar los gustos: repetir la misma fuente de sugerencias o el mismo tema resta un poco
        const ms = mainSrc(e);
        const pen = (ms ? 0.07 * (srcCount.get(ms) || 0) : 0) + 0.03 * Math.max(0, ...[...e.keys].map((k) => keyCount.get(k) || 0))
          + 0.03 * Math.max(0, ...gs.map((k) => gCount.get(k) || 0));
        const v = e.score / maxScore - pen + rnd() * 0.06;
        if (v > bestV) { bestV = v; best = i; }
      }
      const e = left.splice(best, 1)[0];
      if (used.has(keyOf(e.item))) continue;
      used.add(keyOf(e.item));
      chosen.push(e.item);
      srcCount.set(mainSrc(e), (srcCount.get(mainSrc(e)) || 0) + 1);
      for (const k of e.keys) keyCount.set(k, (keyCount.get(k) || 0) + 1);
      for (const k of e.f?.g || []) gCount.set(k, (gCount.get(k) || 0) + 1);
    }
    shownNow.push(...chosen.slice(0, 8));
  }

  // ---------- 5) Filas ----------
  const rows = [];
  // «Porque viste X»: las 3 fuentes más recientes con suficientes sugerencias
  const porque = [];
  for (const src of sources) {
    if (porque.length >= 3) break;
    if (c.cfg.hiddenTitles.some((id) => src.k.endsWith(`:${id}`))) continue; // 14-12: sacado de la API por un rato
    const items = byScore(relOf(src.k).filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL) porque.push({ id: `porque~${src.k}`, type: '', title: `Porque viste ${src.h.n}`, items });
  }

  // «Sigue la saga» (30-12, el usuario con foto: salía con UN solo título): las partes que le faltan de las sagas que ha
  // visto (primero las que siguen a la que vio, después las anteriores) y, si no alcanzan a llenar la fila, sagas enteras
  // de lo que le gusta, en orden de estreno. Con menos de 8 títulos la fila no sale
  const saga = [];
  const seenSaga = new Set();
  const putSaga = (it) => { if (it && !seenSaga.has(keyOf(it))) { seenSaga.add(keyOf(it)); saga.push(it); } };
  const isMovie = (k) => k.startsWith('movie:');
  const follow = (k, h, list, get) => {
    const n0 = norm(h.n || '');
    const words = n0.split(' ');
    const head = words.slice(0, /^(el|la|los|las|un|una|the)$/.test(words[0]) ? 3 : 2).join(' ');
    const parts = list
      .filter((it) => it.type === 'movie' && (it.saga || (n0.length >= 3 && (h.mc || 0) >= 0.85 && norm(it.title).startsWith(head))))
      .map(get).filter(Boolean)
      .sort((x, y) => (x.year || 9999) - (y.year || 9999));
    const after = parts.filter((it) => !h.y || !it.year || it.year >= h.y);
    for (const it of [...after, ...parts.filter((x) => !after.includes(x))].slice(0, SAGA_MAX)) putSaga(it);
  };
  const known = (it) => (notOut(it) ? okMap.get(keyOf(it)) : null);
  for (const src of sources) if (isMovie(src.k)) follow(src.k, src.h, relOf(src.k), known);
  let sagaTitle = 'Sigue la saga';
  if (personal && saga.length < ROW) {
    // 1 lectura: las sugerencias guardadas de otras películas que vio (hasta 30) y de las que mejor le calzan (hasta 60)
    const older = t.scored.filter((x) => x.a > 0 && isMovie(x.k) && !sources.includes(x)).sort((x, y) => y.recent - x.recent).slice(0, 30);
    const liked = ranked.filter((e) => e.item.type === 'movie').slice(0, 60);
    // D1 entrega solo las partes de la saga de cada una (la lista entera serían ~600 KB de JSON que leer aquí)
    const keys = [...new Set([...older.map((x) => x.k), ...liked.map((e) => keyOf(e.item))])];
    const { results = [] } = keys.length ? await c.db
      .prepare(`SELECT key, (SELECT json_group_array(json(j.value)) FROM json_each(kv.value, '$.cands') j WHERE json_extract(j.value, '$.saga') = 1) AS parts FROM kv WHERE key IN (${keys.map(() => '?').join(',')})`)
      .bind(...keys.map((k) => `related3:${k}`)).all()
      .catch((e) => { console.error('[recomienda] saga', e.message); return { results: [] }; }) : {};
    const lists = new Map(results.map((r) => [r.key.slice(9), JSON.parse(r.parts || '[]').filter((it) => it.type === 'movie' && it.poster && !out.has(keyOf(it)))]));
    const okMore = new Map((await playable(c, uniq([...lists.values()].flat()).map(pick), disabled)).map((i) => [keyOf(i), i]));
    const get = (it) => okMore.get(keyOf(it)) || null;
    for (const x of older) follow(x.k, x.h, lists.get(x.k) || [], get);
    if (saga.length < MIN_PERSONAL) {
      for (const e of liked) {
        if (saga.length >= ROW) break;
        const parts = (lists.get(keyOf(e.item)) || []).map(get).filter(Boolean);
        if (!parts.length || seenSaga.has(keyOf(e.item))) continue;
        for (const it of [e.item, ...parts].sort((x, y) => (x.year || 9999) - (y.year || 9999)).slice(0, SAGA_MAX)) putSaga(it);
        sagaTitle = 'Sagas para maratonear';
      }
    }
  }

  // Filas por gusto: sus 2 temas favoritos (si el inicio de hoy no trae ya una fila de ese tema) y sus 2 géneros juntos
  // (un micro-género del día no cuenta: un fan del suspenso igual recibe su fila de suspenso aunque hoy esté «Thrillers psicológicos»)
  const baseThemes = new Set(base.filter((r) => r.id.startsWith('tema~') && !themeById(r.id.slice(5))?.micro).map((r) => THEME_KEY[r.id.slice(5)]).filter(Boolean));
  const gustos = [];
  const usedNames = new Set(base.map((r) => r.title));
  const gustoName = (k) => { const th = themeForKey(k, t.movieShare); return th ? nameOf(th, day) : GUSTO_NAMES[k] || LABEL[k]; };
  topKeys.forEach(([k], i) => {
    if (gustos.length >= 2 || baseThemes.has(k) || t.aff(k) < 0.4 || !LABEL[k]) return;
    const title = gustoName(k);
    if (usedNames.has(title)) return;
    const items = byScore(byKey[i].filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL) { usedNames.add(title); gustos.push({ id: `parati~gusto-${k}`, type: '', title, items }); }
  });
  if (combo) {
    const pair = [...combo].sort().join('|');
    const title = COMBO_NAMES[pair] || `${LABEL[combo[0]]} y ${LABEL[combo[1]].toLowerCase()}`;
    const items = byScore(byCombo.filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL && !usedNames.has(title)) { usedNames.add(title); gustos.push({ id: `parati~combo-${combo[0]}-${combo[1]}`, type: '', title, items }); }
  }
  // Los micro-géneros elegidos para este perfil, con su nombre del día
  micros.forEach((th, i) => {
    const title = nameOf(th, day);
    const items = byScore(byMicro[i].filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL && !usedNames.has(title)) { usedNames.add(title); gustos.push({ id: `parati~micro-${th.id}`, type: th.type || '', title, items }); }
  });

  const nuevos = uniq(ranked.filter((e) => e.fresh).map((e) => e.item)).slice(0, ROW);
  const masDe = person ? byScore(byPerson.filter(notOut)).slice(0, ROW) : [];

  // «Volver a ver»: lo que le gustó mucho hace más de un mes
  const volverRaw = t.scored
    .filter((x) => x.h.n && x.h.p && (now - (x.h.l || 0)) > 30 * DAY && (x.k.startsWith('series:') ? (x.h.ef?.length || 0) >= 3 : (x.h.mc || 0) >= 0.85) && x.a >= 1.8)
    .sort((a, b) => b.a - a.a)
    .slice(0, 40)
    .map((x) => { const [type, id] = [x.k.slice(0, x.k.indexOf(':')), x.k.slice(x.k.indexOf(':') + 1)]; return { id, type, title: x.h.n, year: x.h.y || null, poster: x.h.p }; });
  const volver = volverRaw.length ? (await playable(c, volverRaw, disabled)).slice(0, ROW) : [];

  const porLista = [];
  for (const l of listSrc) {
    const items = byScore(relOf(l.k).filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL) { porLista.push({ id: `porquelista~${l.k}`, type: '', title: `Porque agregaste ${s.hist[l.k].n} a Mi lista`, items }); break; }
  }

  // Destacados (la portada): lo suyo intercalado con lo destacado del día (2 de lo suyo por 1 del día); sin gustos,
  // lo del día con lo ya mostrado más atrás y un orden propio de este equipo para hoy
  const head = [];
  const general = [];
  for (const r of base) (r.id === 'destacados~hoy' ? head : general).push(r);
  if (head[0]) {
    const day0 = head[0].items
      .filter((i) => !out.has(keyOf(i)))
      .map((it, i) => ({ it, v: i * 0.25 - 2 * (scoreOf.get(keyOf(it)) || 0) + 2.5 * (imp.get(keyOf(it)) || 0) + rnd() * 2.5 }))
      .sort((a, b) => a.v - b.v).map((x) => x.it);
    // De lo suyo, lo que luce en la portada: estrenos o populares que le calzan, distintos de los primeros de
    // «Elegidos para ti» (así la portada y esa fila no empiezan igual); si faltan, el resto de «Elegidos»
    const top = new Set(chosen.slice(0, 10).map(keyOf));
    const mine = !personal ? [] : uniq([
      ...ranked.filter((e) => (e.fresh || e.pop > 0.5) && e.score > 0 && !top.has(keyOf(e.item)) && (!t.kids || e.f?.g.some((x) => KIDS.has(x)))).map((e) => e.item),
      ...chosen.slice(10),
    ].filter((i) => i.poster)).slice(0, 14);
    const mix = [], seen = new Set();
    const put = (i) => { if (i && !seen.has(keyOf(i))) { seen.add(keyOf(i)); mix.push(i); } };
    while ((mine.length || day0.length) && mix.length < ROW) { put(mine.shift()); put(mine.shift()); put(day0.shift()); }
    rows.push({ ...head[0], items: mix });
    shownNow.push(...mix.slice(0, 8));
  }

  // Las filas de siempre: sus temas suben, los que no le gustan bajan; dentro de cada fila lo suyo primero, lo ya
  // mostrado más atrás (cada día otra cosa al comienzo) y lo visto al final
  const rowKey = (r) => {
    if (r.id.startsWith('tema~')) return THEME_KEY[r.id.slice(5)] || null;
    if (ROW_KEY[r.id]) return ROW_KEY[r.id];
    const n = norm(`${r.id} ${r.title || ''}`);
    for (const [re, k] of ROW_KEY_RE) if (re.test(n)) return k;
    return null;
  };
  // Cuánto de la fila calza con lo suyo: el promedio del puntaje personal de sus primeros títulos (0 a 1)
  const itemsAff = (r) => {
    const its = (r.items || []).slice(0, 15);
    return its.length ? its.reduce((sm, it) => sm + (scoreOf.get(keyOf(it)) || 0), 0) / its.length : 0;
  };
  const rowAff = (r) => {
    if (r.id === 'top10~hoy') return 0.5;
    if (r.id === 'nuevos~hoy') return 0.35;
    const k = rowKey(r);
    let a = k ? t.aff(k) : 0;
    if (t.kids && k) a += KIDS.has(k) ? 0.6 : ADULT.has(k) || k === 'lucha' ? -1 : 0; // perfil infantil: lo de adultos, abajo
    if (r.type === 'movie' || r.type === 'series') a += 0.25 * (typeFactor(r.type) - 1);
    if (personal) a += 1.5 * itemsAff(r);
    return a;
  };
  // Fila de un tema de nicho que no le gusta (o de adultos en un perfil infantil): al final
  const offTaste = (r) => {
    if (!personal) return false;
    const k = rowKey(r);
    if (!k) return false;
    if (t.kids && (ADULT.has(k) || k === 'lucha')) return true;
    return NICHE.has(k) && t.aff(k) <= 0.05;
  };
  const reorderItems = (r) => {
    if (r.id === 'top10~hoy' || /^mifuente~/.test(r.id)) return r; // el Top 10 va en su orden; Mi fuente, igual
    const items = r.items
      .map((it, i) => ({ it, v: out.has(keyOf(it)) ? 1000 + i : i * 0.3 - 8 * (scoreOf.get(keyOf(it)) || 0) + 3 * (imp.get(keyOf(it)) || 0) + rnd() * 3 }))
      .sort((a, b) => a.v - b.v).map((x) => x.it);
    return { ...r, items };
  };
  // Mi fuente (solo para que la app sepa qué títulos son suyos) queda al final, como llegó
  const tail = general.filter((r) => /^mifuente~/.test(r.id));
  const sorted = general.filter((r) => !/^mifuente~/.test(r.id))
    .map((r, i) => ({ r: reorderItems(r), v: i - 9 * rowAff(r) + rnd() * 1.6 }))
    .sort((a, b) => a.v - b.v).map((x) => x.r);
  const rest = sorted.filter((r) => !offTaste(r));
  const bottom = sorted.filter(offTaste); // van después de todo (sin quitarlas: para descubrir, como Netflix)
  for (const r of rest.slice(0, 4)) shownNow.push(...r.items.slice(0, r.id === 'top10~hoy' ? 0 : 5));

  // Orden final: Destacados, Elegidos, Porque viste #1, y luego las de siempre con las personales intercaladas
  // «Elegidos para ti» (15-12: ya no con el nombre del perfil, el usuario lo encontró raro)
  if (chosen.length >= MIN_PERSONAL) rows.push({ id: 'parati~elegidos', type: '', title: 'Elegidos para ti', items: chosen }); // 15-12 (el usuario: «Elegidos para David Monrroy suena raro»): siempre «para ti»
  if (porque[0]) rows.push(porque[0]);
  const inserts = [];
  if (gustos[0]) inserts.push(gustos[0]);
  if (saga.length >= MIN_PERSONAL) inserts.push({ id: 'saga~parati', type: '', title: sagaTitle, items: saga.slice(0, ROW) });
  if (porque[1]) inserts.push(porque[1]);
  if (nuevos.length >= MIN_PERSONAL) inserts.push({ id: 'nuevos~parati', type: '', title: 'Estrenos que te van a gustar', items: nuevos });
  if (gustos[1]) inserts.push(gustos[1]);
  if (masDe.length >= 5) inserts.push({ id: `masde~${norm(person.name).replace(/ /g, '-')}`, type: '', title: `Más de ${person.name}`, items: masDe });
  if (gustos[2]) inserts.push(gustos[2]);
  if (gustos[3]) inserts.push(gustos[3]);
  if (gustos[4]) inserts.push(gustos[4]);
  if (porque[2]) inserts.push(porque[2]);
  if (volver.length >= 4) inserts.push({ id: 'volver~parati', type: '', title: 'Para volver a ver', items: volver });
  if (porLista[0]) inserts.push(porLista[0]);
  let k = 0;
  for (const r of rest) {
    rows.push(r);
    // Una personal cada 2 de las de siempre (la 1.ª justo después de la primera)
    if (inserts.length && (++k % 2 === 1)) rows.push(inserts.shift());
  }
  rows.push(...inserts, ...bottom, ...tail);

  // 15-12 (el usuario con foto: Gotham y Sobrenatural al comienzo de «Elegidos para…» y de «Porque viste…»: «que no
  // se repitan tanto los títulos»). Como Netflix: lo que ya se vio al comienzo de una fila de arriba no vuelve a salir
  // al comienzo de otra. En las filas personales se quita (si la fila sigue con lo suficiente); en las de siempre se
  // pasa al final. El Top 10 y Mi fuente quedan como están. 0 lecturas: solo reordena lo ya armado
  const seenTop = new Set();
  const own = /^(parati|porque|porquelista|nuevos~parati|masde|volver)/;
  for (let i = 0; i < rows.length; i++) {
    const r = rows[i];
    if (!r?.items?.length || /^mifuente~/.test(r.id)) continue;
    // Las sagas tampoco se tocan: quitarles una parte ya vista arriba las dejaba cojas (30-12: quedaba UN título)
    if (r.id !== 'top10~hoy' && r.id !== 'destacados~hoy' && r.id !== 'saga~parati' && seenTop.size) {
      const fresh = r.items.filter((it) => !seenTop.has(keyOf(it)));
      const dup = r.items.filter((it) => seenTop.has(keyOf(it)));
      const min = /^volver/.test(r.id) ? 1 : MIN_PERSONAL;
      if (own.test(r.id) && fresh.length >= min) rows[i] = { ...r, items: fresh };
      else if (dup.length) rows[i] = { ...r, items: [...fresh, ...dup] };
    }
    // Lo que se ve sin deslizar: la portada (carrusel del celular, 5) y las primeras tarjetas de cada fila
    for (const it of rows[i].items.slice(0, r.id === 'destacados~hoy' ? 5 : 8)) seenTop.add(keyOf(it));
  }

  // Impresiones para la próxima vez: lo que hoy quedó arriba suma un día (una vez por día)
  const next = {};
  for (const [kk, v] of Object.entries(prevImp || {})) if (Array.isArray(v) && today - v[1] <= 20) next[kk] = v;
  for (const it of shownNow) {
    if (!it?.id) continue;
    const kk = keyOf(it);
    const v = next[kk];
    if (!v) next[kk] = [1, today];
    else if (v[1] < today) next[kk] = [v[0] + 1, today];
  }
  const ks = Object.keys(next);
  if (ks.length > IMP_MAX) for (const kk of ks.sort((a, b) => next[a][1] - next[b][1]).slice(0, ks.length - IMP_MAX)) delete next[kk];

  return { rows: rows.filter((r) => r.items?.length), imp: next, personal };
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
  let v = null;
  if (built?.rows?.length) {
    const own = /^(parati|porque|porquelista|saga|nuevos~parati|masde|volver)/;
    const withNames = await Promise.all(built.rows.map(async (r) => (own.test(r.id) ? { ...r, items: await withEdits(c, r.items) } : r)));
    const text = JSON.stringify({ rows: withNames, personal: built.personal });
    v = { text, etag: etagOf(text) };
  }
  const entry = { k, v, imp: built?.imp || saved?.value?.imp || {} };
  if (memo.size > 50) memo.clear();
  memo.set(mk, entry);
  await c.cache.set(sk, entry, DAY, 30 * DAY).catch(() => {});
  return v;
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
