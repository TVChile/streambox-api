// «30 filas más» (27-12, pedidos del usuario: «quiero que las filas del catálogo después de casi llegar al final cargue
// unas 30 más» y «que sea tipo Netflix»). GET /v1/home/more?page=1..N[&p=<perfil>&t=<pase>]: filas que hoy NO están en el
// inicio, de a ~30 por página. Salen de los temas de daily.js que no tocan hoy y de los de aquí (géneros por década,
// actores y directores, países, combinaciones). Con perfil o equipo (p + X-Dev), primero lo de sus gustos, lo que no le
// gusta al final y lo ya visto al final de cada fila; en un perfil infantil, sin lo de adultos.
//
// Consumo: los títulos de cada fila (60) quedan 3 días en kv para todos (`mas1:<id>`): una página son 1 lectura de sus
// claves + 1 consulta que comprueba qué se puede ver (REGLA 2); cada fila se arma cada 3 días (1 consulta al índice) y
// todas las de una página se escriben con UNA sola consulta (≤ 32 filas; ~45 escrituras al día en total). 0 subpeticiones.
// La piden la app 1.9.517+ (HomeMore.kt) y la LG/Samsung 1.11.70+ (catalog.js).
// La página armada queda 10 min en la memoria de la instancia. La app pide la siguiente solo al ir llegando al final.
import { COMEDY, FTS_COLS, JOIN_OK, MIN_ROW, THEMES, chileDay, dailyMix, nameOf, themeQuery, themesOf, toItems, withPlus } from './daily.js';
import { LAND } from './paises.js';
import { planFor, savedImp, THEME_KEY, THEMES_HOME } from './recomienda.js';
import { homesTaste, hydrate, recIndex } from './gustos.js';
import { onlyTrusted, statuses, unreleased } from './verify.js';
import { dbDown } from './dbguard.js';
import { withEdits } from './edits.js';

const KEY = 'mas1:'; // subir si cambia el formato
// Las filas por país cambiaron de regla el 27-12 (paises.js): su lista va con otra clave
const keyOf = (t) => `${KEY}${t.id}${LAND[t.id] ? '~p' : ''}`;
const FRESH = 3 * 24 * 3600 * 1000;
const KEEP = 365 * 24 * 3600 * 1000; // vencido se sirve igual y se rearma de fondo
const PER_PAGE = 32; // temas por página (alguno puede quedar corto y no salir: ~30 filas)
const POOL = 60;
const SHOW = 30;
const MEMO_MS = 10 * 60 * 1000;

const ACT = 'accion OR action', TER = 'terror OR horror', ROM = 'romance OR romantica OR romantico OR romantic';
const SCI = '"ciencia ficcion" OR "science fiction"', SUS = 'suspenso OR suspense OR thriller', AVE = 'aventura OR aventuras OR adventure';
const CRI = 'crimen OR crime OR policiaco OR policial', FAN = 'fantasia OR fantasy', ANI = 'animacion OR animated OR animation';
const FAM = 'infantil OR children OR family OR familiar', GUE = 'guerra OR war OR belico OR belica', MIS = 'misterio OR mystery';
const m = (id, key, q, names, o = {}) => ({ id, key, type: 'movie', q, live: true, names, ...o });
const s = (id, key, q, names, o = {}) => ({ id, key, type: 'series', q, live: true, names, ...o });
// Una persona: por reparto o dirección (columna people)
const p = (name, key, title) => ({ id: `p-${name.toLowerCase().normalize('NFD').replace(/[^a-z]+/g, '-')}`, key, type: '', cols: 'people', q: `"${name}"`, names: [title || `Lo mejor de ${name}`] });

export const MORE = [
  m('accion90', 'accion', ACT, ['Acción de los 90'], { years: [1990, 1999] }),
  m('accion2000', 'accion', ACT, ['Acción de los 2000'], { years: [2000, 2009] }),
  m('accion2010', 'accion', ACT, ['Acción de los 2010'], { years: [2010, 2019] }),
  m('accionhoy', 'accion', ACT, ['La nueva acción'], { years: [2020, 2099] }),
  m('comedia80', 'comedia', COMEDY, ['Comedias de los 80'], { years: [1980, 1989] }),
  m('comedia2000', 'comedia', COMEDY, ['Comedias de los 2000'], { years: [2000, 2009] }),
  m('comedia2010', 'comedia', COMEDY, ['Comedias de los 2010'], { years: [2010, 2019] }),
  m('comediahoy', 'comedia', COMEDY, ['Comedias recientes'], { years: [2020, 2099] }),
  m('terror80', 'terror', TER, ['Terror de los 80'], { years: [1980, 1989] }),
  m('terror90', 'terror', TER, ['Terror de los 90'], { years: [1990, 1999] }),
  m('terrorhoy', 'terror', TER, ['Terror de ahora'], { years: [2018, 2099] }),
  m('scifi80', 'scifi', SCI, ['Ciencia ficción de los 80 y 90'], { years: [1980, 1999] }),
  m('scifihoy', 'scifi', SCI, ['El futuro según el cine de hoy'], { years: [2015, 2099] }),
  m('drama90', 'drama', 'drama', ['Dramas de los 90'], { years: [1990, 1999] }),
  m('drama2000', 'drama', 'drama', ['Dramas de los 2000'], { years: [2000, 2009] }),
  m('dramahoy', 'drama', 'drama', ['Dramas recientes'], { years: [2020, 2099] }),
  m('romance90', 'romance', ROM, ['Romances de los 90'], { years: [1990, 1999] }),
  m('romance2000', 'romance', ROM, ['Amores de los 2000'], { years: [2000, 2012] }),
  m('romancehoy', 'romance', ROM, ['Amores de ahora'], { years: [2018, 2099] }),
  m('suspenso90', 'suspenso', SUS, ['Suspenso de los 90'], { years: [1990, 1999] }),
  m('suspenso2000', 'suspenso', SUS, ['Suspenso de los 2000'], { years: [2000, 2009] }),
  m('suspensohoy', 'suspenso', SUS, ['Suspenso reciente'], { years: [2020, 2099] }),
  m('aventura80', 'aventura', AVE, ['Aventuras de los 80 y 90'], { years: [1980, 1999] }),
  m('aventura2000', 'aventura', AVE, ['Aventuras de los 2000'], { years: [2000, 2012] }),
  m('animadas2000', 'animadas', ANI, ['Animadas de los 2000'], { live: false, years: [2000, 2009] }),
  m('animadas2010', 'animadas', ANI, ['Animadas de los 2010'], { live: false, years: [2010, 2019] }),
  m('animadashoy', 'animadas', ANI, ['Animadas recientes'], { live: false, years: [2020, 2099] }),
  m('familia90', 'infantiles', FAM, ['Clásicos familiares de los 80 y 90'], { years: [1980, 1999] }),
  m('familiareal', 'infantiles', FAM, ['Tardes de cine en familia'], { years: [2000, 2099] }),
  m('clasicos', 'historia', 'drama OR comedia OR comedy OR western OR romance', ['Clásicos del cine de oro'], { years: [1920, 1965] }),
  m('setenta', 'drama', 'drama OR thriller OR crime OR crimen OR accion OR action', ['Joyas de los 70'], { years: [1966, 1979] }),
  m('crimen90', 'crimen', CRI, ['Crimen de los 90'], { years: [1990, 1999] }),
  m('oscar', null, 'zzoscar', ['Ganadoras del Óscar', 'Premiadas con el Óscar'], { live: false }), // su lista va por id (paises.js)
  m('mafia', 'crimen', 'mafia OR gangster OR gangsters OR gánsteres', ['Mafiosos y gánsteres']),
  m('biograficas', 'historia', 'biografica OR biografico OR biographical OR biography OR biografia', ['Vidas de película', 'Basadas en personas reales']),
  m('historicas', 'historia', 'historica OR historico OR historical OR history OR historia', ['Películas que hacen historia']),
  m('vampiros', 'terror', 'vampiros OR vampiro OR vampire OR vampires', ['Noches de vampiros'], { live: false }),
  m('sobrenatural', 'terror', 'sobrenatural OR supernatural OR fantasmas OR ghost', ['Fantasmas y casas embrujadas']),
  m('espacio', 'scifi', 'espacial OR "space opera" OR espacio OR astronautas', ['Perdidos en el espacio'], { live: false }),
  m('distopia', 'scifi', 'distopia OR distopica OR distopico OR dystopian OR postapocaliptica OR apocalipsis', ['El fin del mundo'], { live: false }),
  m('catastrofes', 'aventura', 'catastrofe OR catastrofes OR desastre OR desastres OR disaster', ['Grandes catástrofes']),
  m('policias', 'accion', 'policiaca OR policiaco OR policial OR detective OR detectives', ['Policías y detectives']),
  m('comedianegra', 'comedia', '"comedia negra" OR "humor negro" OR "black comedy" OR "dark comedy"', ['Humor negro']),
  m('adolescentes', 'comedia', 'adolescente OR adolescentes OR teen OR juvenil', ['Películas de adolescentes']),
  m('dramaromance', 'romance', `(drama) AND (${ROM})`, ['Dramas románticos para llorar']),
  m('fantasiaventura', 'fantasia', `(${FAN}) AND (${AVE})`, ['Aventuras fantásticas']),
  m('accionscifi', 'scifi', `(${ACT}) AND (${SCI})`, ['Acción futurista']),
  m('terrorcomedia', 'terror', `(${TER}) AND (comedia OR comedy)`, ['Sustos y carcajadas']),
  m('thrillercrimen', 'crimen', `(${SUS}) AND (${CRI})`, ['Thrillers de crimen']),
  m('mundial', 'belicas', '"segunda guerra mundial" OR "world war"', ['Segunda Guerra Mundial']),
  m('argentinas', 'argentina', 'argentina AND (espanol OR spanish)', ['Lo mejor del cine argentino']),
  m('chilenas', 'chile', 'chile AND (espanol OR spanish)', ['Hecho en Chile']),
  m('colombianas', 'colombia', 'colombia AND (espanol OR spanish)', ['Cine colombiano']),
  m('espanolas', 'espana', '(espana OR spain) AND (espanol OR spanish)', ['Lo mejor del cine español']),
  m('francesas', 'drama', '(francia OR france) AND (frances OR french)', ['Cine francés']),
  m('italianas', 'drama', '(italia OR italy) AND (italiano OR italian)', ['Cine italiano']),
  m('indias', 'india', 'india AND (hindi OR india)', ['Lo mejor de Bollywood']),
  m('chinas', 'accion', '(china OR "hong kong") AND (chino OR chinese OR cantones OR cantonese OR mandarin)', ['Cine de China y Hong Kong']),
  m('animejapon', 'anime', 'anime', ['Películas de anime'], { live: false }),
  m('pixar', 'animadas', 'pixar', ['Las joyas de Pixar'], { live: false }),
  m('dreamworks', 'animadas', 'dreamworks', ['Lo mejor de DreamWorks'], { live: false }),
  m('marvel', 'accion', 'marvel', ['Universo de héroes'], { live: false }),
  m('boxeo', 'drama', 'boxeo OR boxing', ['Historias del ring']),
  m('piratas', 'aventura', 'piratas OR pirata OR pirate OR pirates', ['Piratas a la vista'], { live: false }),
  m('animales', 'infantiles', 'perro OR perros OR dog OR dogs OR animales OR animals', ['Amigos de cuatro patas'], { live: false }),
  s('s-hoy', 'drama', 'drama OR comedia OR comedy OR accion OR action OR thriller', ['Series recientes para maratonear'], { years: [2023, 2099] }),
  s('s-90', 'comedia', 'drama OR comedia OR comedy OR accion OR action OR sitcom', ['Series que marcaron los 90'], { years: [1990, 1999] }),
  s('s-2000', 'drama', 'drama OR comedia OR comedy OR accion OR action OR sitcom', ['Series de los 2000'], { years: [2000, 2009] }),
  s('s-clasicas', 'comedia', 'drama OR comedia OR comedy OR accion OR action OR sitcom OR western', ['Series clásicas'], { years: [1950, 1989] }),
  s('s-suspenso', 'suspenso', SUS, ['Series de suspenso que atrapan']),
  s('s-terror', 'terror', TER, ['Series para ver con la luz prendida']),
  s('s-romance', 'romance', ROM, ['Romances para maratonear']),
  s('s-fantasia', 'fantasia', FAN, ['Series de fantasía']),
  s('s-espacio', 'scifi', SCI, ['Ciencia ficción en serie']),
  s('s-guerra', 'belicas', GUE, ['Series de guerra']),
  s('s-western', 'western', 'western', ['El Oeste en serie']),
  s('s-anime', 'anime', 'anime', ['Anime para maratonear'], { live: false }),
  s('s-animeaccion', 'anime', `anime AND (${ACT} OR ${AVE})`, ['Anime de acción y aventura'], { live: false }),
  s('s-animeromance', 'anime', `anime AND (${ROM} OR comedia OR comedy)`, ['Anime de romance y comedia'], { live: false }),
  s('s-dibujos90', 'animadas', ANI, ['Dibujos de los 80 y 90'], { live: false, years: [1980, 1999] }),
  s('s-dibujos2000', 'animadas', ANI, ['Dibujos de los 2000'], { live: false, years: [2000, 2012] }),
  s('s-animadasadultos', 'comedia', `(${ANI}) AND (sitcom OR "comedia situacion" OR satira OR satire)`, ['Animación con humor ácido'], { live: false }),
  s('s-policias', 'crimen', 'detective OR detectives OR policiaca OR procedural', ['Detectives en serie']),
  s('s-espias', 'accion', 'espias OR espionaje OR spy OR espionage', ['Espías en serie']),
  s('s-telenovelas', 'telenovela', 'telenovela OR "soap opera"', ['Telenovelas para no perderse']),
  s('s-colombianas', 'colombia', 'colombia AND (espanol OR spanish)', ['Series colombianas']),
  s('s-argentinas', 'argentina', 'argentina AND (espanol OR spanish)', ['Series argentinas']),
  s('s-chilenas', 'chile', 'chile AND (espanol OR spanish)', ['Series chilenas']),
  s('s-britanicas', 'drama', '"reino unido" OR "united kingdom"', ['Series británicas']),
  s('s-japonesas', 'japon', '(japon OR japan) AND (japones OR japanese)', ['Series japonesas']),
  s('s-coreacomedia', 'corea', '(corea OR korea) AND (romance OR romantic OR romantica OR comedia OR comedy)', ['Doramas románticos']),
  s('s-coreasuspenso', 'corea', '(corea OR korea) AND (thriller OR suspense OR suspenso OR crime OR crimen)', ['Doramas de suspenso']),
  s('s-miniseries', 'drama', 'miniserie OR miniseries', ['Miniseries para un fin de semana']),
  s('s-reality', 'reality', 'reality OR "telerrealidad"', ['Realities que enganchan']),
  p('Tom Hanks', 'drama'), p('Adam Sandler', 'comedia', 'Risas con Adam Sandler'), p('Jim Carrey', 'comedia', 'Las locuras de Jim Carrey'),
  p('Tom Cruise', 'accion'), p('Brad Pitt', 'drama'), p('Leonardo DiCaprio', 'drama'), p('Will Smith', 'accion'), p('Denzel Washington', 'suspenso'),
  p('Keanu Reeves', 'accion'), p('Sylvester Stallone', 'accion', 'A golpes con Stallone'), p('Arnold Schwarzenegger', 'accion', 'Acción con Schwarzenegger'),
  p('Bruce Willis', 'accion'), p('Jackie Chan', 'accion', 'Las peleas de Jackie Chan'), p('Jason Statham', 'accion', 'Acción con Jason Statham'), p('Nicolas Cage', 'accion'),
  p('Dwayne Johnson', 'accion', 'Aventuras con La Roca'), p('Johnny Depp', 'fantasia'), p('Robin Williams', 'infantiles', 'Recordando a Robin Williams'),
  p('Sandra Bullock', 'comedia'), p('Julia Roberts', 'romance'), p('Meryl Streep', 'drama'), p('Scarlett Johansson', 'accion'), p('Ricardo Darín', 'argentina'),
  p('Steven Spielberg', 'aventura', 'El cine de Steven Spielberg'), p('Christopher Nolan', 'scifi', 'El cine de Christopher Nolan'), p('Quentin Tarantino', 'crimen', 'El cine de Quentin Tarantino'),
  p('Martin Scorsese', 'crimen', 'El cine de Martin Scorsese'), p('Tim Burton', 'fantasia', 'El mundo de Tim Burton'), p('Ridley Scott', 'scifi', 'El cine de Ridley Scott'),
  p('Clint Eastwood', 'western', 'Clint Eastwood, leyenda del cine'), p('Stephen King', 'terror', 'Pesadillas de Stephen King'),
];
const MIN_PERSON = 8; // las filas de una persona pueden ser más cortas

// Todos los temas de más, sin los que hoy ya están en el inicio
function pool(day) {
  const today = new Set(themesOf(day).map((t) => t.id));
  const base = THEMES.filter((t) => !today.has(t.id)).map((t) => ({ ...t, key: THEME_KEY[t.id] || null }));
  return dailyMix([...base, ...MORE], `${day}|mas`).map((t, i) => ({ t, i }));
}

async function build(c, themes) {
  const got = await Promise.all(themes.map(async (t) => {
    const { match, extra, bind } = themeQuery(t);
    const r = await c.db.prepare(`SELECT ${FTS_COLS} FROM search_fts f ${JOIN_OK} WHERE search_fts MATCH ?${extra} ORDER BY f.rowid DESC LIMIT ${POOL}`)
      .bind(match, ...bind).all().catch((e) => { console.error('[mas]', t.id, e.message); return null; });
    return r && [keyOf(t), toItems(await withPlus(c, t, r.results || []))];
  }));
  const ok = got.filter(Boolean); // una consulta que falló no se guarda como «vacía»
  if (ok.length) await c.cache.setMany(ok, FRESH, KEEP).catch((e) => console.error('[mas] guardar', e.message));
  return new Map(ok);
}

// Las listas de estos temas: lo guardado al instante (lo vencido se rearma de fondo, de a 20 como mucho) y lo que falte, ahora
async function lists(c, themes) {
  const saved = await c.cache.getMany(themes.map((t) => keyOf(t)));
  const miss = themes.filter((t) => !saved.has(keyOf(t)));
  const old = themes.filter((t) => saved.has(keyOf(t)) && Date.now() > saved.get(keyOf(t)).fresh);
  const fresh = miss.length ? await build(c, miss).catch((e) => { if (dbDown()) return new Map(); throw e; }) : new Map(); // sin base: solo las de la copia
  if (old.length && !miss.length) c.ctx.waitUntil(build(c, old.slice(0, 20)).catch(() => {}));
  return themes.map((t) => fresh.get(keyOf(t)) || saved.get(keyOf(t))?.value || []);
}

// Qué se puede ver ahora (REGLA 2), con UNA consulta por clave primaria para todos los títulos de la página
async function alive(c, items, disabled) {
  const uniq = [...new Map(items.map((i) => [`${i.type}:${i.id}`, [i.type, i.id]])).values()];
  if (!uniq.length) return new Map();
  let results;
  try {
    ({ results } = await c.db.prepare(`SELECT t.type AS type, t.id AS id, t.checked AS checked, t.poster AS poster FROM json_each(?) j
    CROSS JOIN titles t ON t.type = json_extract(j.value, '$[0]') AND t.id = json_extract(j.value, '$[1]') WHERE t.ok = 1`).bind(JSON.stringify(uniq)).all());
  } catch (e) {
    // 31-12: sin base, lo que se podía ver según el índice de recomendaciones (verify.js, statuses → fromIndex)
    if (!dbDown()) throw e;
    const st = await statuses(c, uniq.map(([type, id]) => ({ type, id })));
    results = uniq.filter(([type, id]) => st.get(`${type}:${id}`)?.ok === 1).map(([type, id]) => ({ type, id, checked: st.get(`${type}:${id}`).checked, poster: null }));
  }
  const noTrust = disabled?.size && c.cfg.quickCheckAddons.every((id) => disabled.has(id));
  return new Map(results.filter((r) => !(noTrust && onlyTrusted(r.checked))).map((r) => [`${r.type}:${r.id}`, r]));
}

const memo = new Map();
export async function morePage(c, page, { state = null, ver = '', pid = '', disabled, edits = '' } = {}) {
  const day = chileDay();
  const mk = [day, page, pid, ver, edits, [...(disabled || [])].sort().join()].join('|');
  const hit = memo.get(mk);
  if (hit && Date.now() - hit.at < MEMO_MS) return hit.v;
  let all = pool(day);
  const seen = new Set();
  // Con perfil (30-12): las filas que siguen en su plan del día (recomienda.js, planFor), cada una ya en el orden de sus
  // gustos y sin nada visto. Sin el índice de gustos o sin nada visto, las de todos
  const ix = state ? await recIndex(c) : null;
  const plan = ix ? planFor(ix, pid, state, day, Date.now(), await savedImp(c, pid), THEMES_HOME + page * PER_PAGE, await homesTaste(c)) : null;
  let got = null;
  if (plan?.personal) {
    all = plan.themes.slice(THEMES_HOME).map((x) => ({ t: x.th, top: x.top }));
    const slice = all.slice((page - 1) * PER_PAGE, page * PER_PAGE);
    const data = await hydrate(c, ix, slice.flatMap((x) => x.top), { disabled, onlyTrusted, unreleased });
    got = slice.map((x) => toItems(x.top.map((i) => data.get(i)).filter(Boolean)));
  }
  const themes = all.slice((page - 1) * PER_PAGE, page * PER_PAGE).map((x) => x.t);
  const mine = !!got;
  got ||= await lists(c, themes);
  const ok = mine ? null : await alive(c, got.flat(), disabled);
  const used = new Set(), rows = [];
  for (let n = 0; n < themes.length; n++) {
    const t = themes[n], key = (i) => `${i.type}:${i.id}`;
    const can = mine ? got[n] : dailyMix(got[n].filter((i) => ok.has(key(i)) && !unreleased(i)), `${day}|mas|${t.id}`);
    // Sin repetir títulos entre las filas de la página (salvo que la fila quede corta); lo ya visto, al final
    const fresh = can.filter((i) => !used.has(key(i)));
    const min = t.cols === 'people' ? MIN_PERSON : MIN_ROW;
    let items = fresh.length >= min ? fresh : [...fresh, ...can.filter((i) => used.has(key(i)))];
    if (items.length < min) continue;
    items = [...items.filter((i) => !seen.has(key(i))), ...items.filter((i) => seen.has(key(i)))].slice(0, SHOW)
      .map((i) => (ok?.get(key(i)).poster ? { ...i, poster: ok.get(key(i)).poster } : i));
    items.forEach((i) => used.add(key(i)));
    rows.push({ id: `mas~${t.id}`, type: t.type || '', title: nameOf(t, day), items: await withEdits(c, items) });
  }
  const v = JSON.stringify({ page, more: all.length > page * PER_PAGE, rows });
  if (memo.size > 24) memo.clear();
  memo.set(mk, { at: Date.now(), v });
  return v;
}
