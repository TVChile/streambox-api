// Catálogo que cambia cada día, como Netflix (02-12, pedidos del usuario: «siempre tiene la misma estructura, mismos
// títulos; Netflix lo cambia cada día» y «hay filas muy cortas; Destacados tiene siempre los mismos; hazlo tal cual
// Netflix»).
//
// 1) Filas del día: «Nuevos lanzamientos» (lo más popular de este año y el anterior) y temas: de 35 (géneros, países)
//    cada día 8 de películas y 6 de series (dos días seguidos nunca repiten tema); en diciembre «Especial de Navidad».
//    Salen del índice por etiqueta y popularidad, ya solo con lo que se puede ver (REGLA 2), 90 candidatos.
// 2) «Destacados» del día (app 1.9.314+, v=2): lo de Mi fuente mezclado con lo mejor de hoy (populares, aclamadas,
//    temas): otros títulos cada día. «Top 10 películas hoy» y «Top 10 series hoy» (populares de Cinemeta, en orden).
// 3) Filas largas: 30 títulos (Cinemeta con 2 páginas); una fila con menos de 12 no se muestra. Las de siempre muestran
//    cada día otra mezcla (los más populares con más chance) y el orden de las filas cambia cada día.
//
// Consumo: las filas del día se arman UNA vez al día para todos (kv `daily4:<fecha>`: 16 consultas a search_fts unidas a
// titles, ≤ 90 filas cada una, salvo «Nuevos lanzamientos», que recorre por popularidad hasta juntar 90; 1 escritura);
// 0 subpeticiones (Cinemeta: 4 páginas más, guardadas como todas, al renovar las filas cada 30 min). Mezclar es cálculo
// en memoria. El inicio sigue con huella (ETag): cambia una vez al día, el resto del día la app recibe 304.
import { seasons } from './fechas.js';
import { LAND, onlyLand, plusOf } from './paises.js';
import { cleanTitle } from './text.js';

// Clave de lo guardado por día (subir el número si cambian los temas: si no, se ve lo de antes hasta mañana)
export const DAILY_KEY = 'daily8:'; // 8 (31-12): filas de cada fecha (fechas.js); 7 (27-12): filas por país sin coproducciones ajenas; 6 (14-12): nombres con gancho y micro-géneros
const POOL = 90; // candidatos por fila del día
export const MIN_ROW = 12; // una fila con menos no se muestra (Netflix no muestra filas de 3 títulos)

// Títulos sin «max», «star», «prime», «apple», «disney»…: la app junta en «Series para maratonear» las filas cuyo
// nombre parece de una plataforma (Api.arrange, PLATFORM)
// Comedias de verdad (02-12, el usuario con foto: «¿Breaking Bad de comedia?»): Wikidata le pone «humor negro» junto a
// drama, crimen y suspenso. Cuenta lo que es sitcom o comedia, pero no lo de crimen, suspenso o terror con algo de humor
export const COMEDY = 'sitcom OR "comedia situacion" OR ((comedia OR comedy) NOT (crime OR crimen OR policiaca OR policial OR thriller OR suspenso OR suspense OR terror OR horror))';

// 14-12 (el usuario: «que no tenga nombres como "Películas nuevas" o "Destacados", se ve muy amateur, Netflix no lo hace
// así»): cada tema tiene varios nombres con gancho, como los de Netflix, y cada día sale uno (`nameOf`); nunca un
// nombre seco como «Documentales» o «Zombis». Además, MICRO-GÉNEROS como los de Netflix (comedias románticas,
// thrillers psicológicos, atracos, películas de los 80…): salen de las etiquetas de Wikidata del índice y entran a la
// rotación del día y a las filas que el algoritmo elige para cada perfil (recomienda.js, MICRO).
//   live: sin animación; not: etiquetas que no van (documentales sin parodias); years: [desde, hasta]
export const THEMES = [
  { id: 'accion', type: 'movie', q: 'accion OR action', live: true, names: ['Acción a toda velocidad', 'Acción que no da respiro', 'Adrenalina pura'] },
  { id: 'comedia', type: 'movie', q: COMEDY, live: true, names: ['Comedias para reír a carcajadas', 'Comedias para pasarlo bien', 'Risas aseguradas'] },
  { id: 'terror', type: 'movie', q: 'terror OR horror', live: true, names: ['Terror para no dormir', 'Noche de terror', 'Películas que dan miedo de verdad'] },
  { id: 'animadas', type: 'movie', q: 'animacion OR animated OR animation', names: ['Animadas para toda la familia', 'Películas animadas para ver juntos'] },
  { id: 'romance', type: 'movie', q: 'romance OR romantica OR romantico OR romantic', live: true, names: ['Historias de amor que enamoran', 'Amor en pantalla grande'] },
  { id: 'suspenso', type: 'movie', q: 'suspenso OR suspense OR thriller', live: true, names: ['Suspenso que atrapa', 'Thrillers de infarto', 'Al borde del asiento'] },
  { id: 'scifi', type: 'movie', q: '"ciencia ficcion" OR "science fiction"', live: true, names: ['Ciencia ficción alucinante', 'Viajes a otros mundos'] },
  { id: 'aventura', type: 'movie', q: 'aventura OR aventuras OR adventure', live: true, names: ['Grandes aventuras', 'Aventuras épicas'] },
  { id: 'drama', type: 'movie', q: 'drama', live: true, names: ['Dramas que emocionan', 'Historias que tocan el corazón'] },
  { id: 'crimen', type: 'movie', q: 'crimen OR crime OR policiaco OR policial', live: true, names: ['Historias de crimen', 'Crimen y misterio'] },
  { id: 'fantasia', type: 'movie', q: 'fantasia OR fantasy', live: true, names: ['Mundos de fantasía', 'Fantasía épica'] },
  { id: 'belicas', type: 'movie', q: 'guerra OR war OR belico OR belica', live: true, names: ['Historias de guerra', 'En el frente de batalla'] },
  { id: 'documentales', type: 'movie', q: 'documental OR documentary', not: 'comedia OR comedy OR parodia OR parody OR falso OR mockumentary', names: ['Documentales que te harán pensar', 'Documentales fascinantes'] },
  { id: 'heroes', type: 'movie', q: 'superheroes OR superhero OR superheroe', names: ['Superhéroes en acción', 'Héroes y villanos'] },
  { id: 'mexicanas', type: 'movie', q: '(mexico OR mexicana OR mexicano) AND (espanol OR spanish)', names: ['Lo mejor del cine mexicano', 'Cine mexicano imperdible'] },
  { id: 'coreanas', type: 'movie', q: '(corea OR korea) AND (coreano OR korean)', names: ['Cine coreano que sorprende', 'Lo mejor del cine coreano'] },
  { id: 'zombis', type: 'movie', q: 'zombi OR zombie OR zombies OR zombis', names: ['Apocalipsis zombi', 'Sobrevivir a los zombis'] },
  { id: 'western', type: 'movie', q: 'western', names: ['Duelos en el Lejano Oeste', 'Vaqueros del Lejano Oeste'] },
  { id: 'musicales', type: 'movie', q: 'musical', names: ['Musicales para cantar', 'Películas con mucha música'] },
  { id: 'infantiles', type: 'movie', q: 'infantil OR children OR family OR familiar', names: ['Para los más chicos', 'Para ver con los niños'] },
  { id: 'misterio', type: 'movie', q: 'misterio OR mystery', live: true, names: ['Misterios por resolver', 'Enigmas que atrapan'] },
  { id: 'japonesas', type: 'movie', q: '(japon OR japan) AND (japones OR japanese)', names: ['Lo mejor del cine japonés', 'Cine japonés imperdible'] },
  // Micro-géneros (etiquetas de Wikidata: «comedia romántica», «thriller psicológico», «película de atracos»…)
  { id: 'romcom', type: 'movie', micro: true, q: '"comedia romantica" OR "romantic comedy"', live: true, names: ['Comedias románticas', 'Amor y risas'] },
  { id: 'psico', type: 'movie', micro: true, q: '"thriller psicologico" OR "psychological thriller" OR "suspenso psicologico" OR "suspense psicologico"', live: true, names: ['Thrillers psicológicos', 'Juegos mentales'] },
  { id: 'atracos', type: 'movie', micro: true, q: 'atracos OR atraco OR heist', live: true, names: ['Golpes maestros', 'Grandes atracos'] },
  { id: 'slasher', type: 'movie', micro: true, q: 'slasher', names: ['Slashers para gritar', 'Asesinos enmascarados'] },
  { id: 'deportes', type: 'movie', micro: true, q: 'deportiva OR deportivo OR "sports film" OR sports', live: true, names: ['Pasión por el deporte', 'Historias deportivas que inspiran'] },
  { id: 'marciales', type: 'movie', micro: true, q: '"artes marciales" OR "martial arts"', live: true, names: ['Puños y patadas: artes marciales', 'Leyendas de las artes marciales'] },
  { id: 'noir', type: 'movie', micro: true, q: '"neo noir" OR "cine negro" OR "film noir" OR noir', live: true, names: ['Cine negro', 'Crimen en las sombras'] },
  { id: 'supervivencia', type: 'movie', micro: true, q: 'supervivencia OR survival', live: true, names: ['Historias de supervivencia', 'Sobrevivir contra todo'] },
  { id: 'espias', type: 'movie', micro: true, q: 'espias OR espionaje OR spy OR espionage', live: true, names: ['Espías y agentes secretos', 'Misiones secretas'] },
  { id: 'accioncomedia', type: 'movie', micro: true, q: '"comedia de accion" OR "action comedy"', live: true, names: ['Acción con humor', 'Comedias de acción'] },
  { id: 'monstruos', type: 'movie', micro: true, q: 'monstruos OR kaiju OR "monster film"', names: ['Monstruos gigantes', 'Criaturas aterradoras'] },
  { id: 'accion80', type: 'movie', micro: true, q: 'accion OR action', live: true, years: [1980, 1989], names: ['Acción de los 80', 'Clásicos ochenteros de acción'] },
  { id: 'comedia90', type: 'movie', micro: true, q: COMEDY, live: true, years: [1990, 1999], names: ['Comedias de los 90', 'Risas noventeras'] },
  { id: 'terror2000', type: 'movie', micro: true, q: 'terror OR horror', live: true, years: [2000, 2012], names: ['Terror de los 2000', 'Sustos de culto de los 2000'] },
  { id: 'animadas-clasicas', type: 'movie', micro: true, q: 'animacion OR animated OR animation', years: [1937, 1999], names: ['Clásicos animados', 'Animación de toda la vida'] },
  { id: 's-comedia', type: 'series', q: COMEDY, names: ['Series de comedia para reír', 'Comedias para maratonear'] },
  { id: 's-crimen', type: 'series', q: 'crimen OR crime OR policiaco OR policial', live: true, names: ['Series policiales que enganchan', 'Crimen en serie'] },
  { id: 's-drama', type: 'series', q: 'drama', live: true, names: ['Series dramáticas que enganchan', 'Dramas para maratonear'] },
  { id: 's-doramas', type: 'series', q: '(corea OR korea) AND (coreano OR korean)', names: ['Doramas que enamoran', 'Doramas para maratonear'] },
  { id: 's-turcas', type: 'series', q: '(turquia OR turkey) AND (turco OR turkish)', names: ['Series turcas que enganchan', 'Pasiones turcas'] },
  { id: 's-misterio', type: 'series', q: 'misterio OR mystery', live: true, names: ['Misterios para maratonear', 'Series de misterio que atrapan'] },
  { id: 's-animadas', type: 'series', q: 'animacion OR animated OR animation', names: ['Series animadas para todas las edades', 'Animación para maratonear'] },
  { id: 's-scifi', type: 'series', q: '"ciencia ficcion" OR "science fiction" OR fantasia OR fantasy', names: ['Otros mundos en serie', 'Series de ciencia ficción y fantasía'] },
  { id: 's-documentales', type: 'series', q: 'documental OR documentary', not: 'comedia OR comedy OR parodia OR parody OR mockumentary', names: ['Docuseries fascinantes', 'Series documentales que atrapan'] },
  { id: 's-accion', type: 'series', q: 'accion OR action OR aventura OR adventure', live: true, names: ['Series de acción y aventura', 'Acción para maratonear'] },
  { id: 's-infantiles', type: 'series', q: 'infantil OR children OR family OR familiar', names: ['Series para los más chicos', 'Series para ver con los niños'] },
  { id: 's-mexicanas', type: 'series', q: '(mexico OR mexicana OR mexicano) AND (espanol OR spanish)', names: ['Series mexicanas que enganchan', 'Lo mejor de México en serie'] },
  { id: 's-espanolas', type: 'series', q: '(espana OR spain) AND (espanol OR spanish)', names: ['Series españolas que enganchan', 'Lo mejor de España en serie'] },
  { id: 's-sitcom', type: 'series', micro: true, q: 'sitcom OR "comedia situacion"', names: ['Sitcoms para maratonear', 'Risas de sitcom'] },
  { id: 's-medicos', type: 'series', micro: true, q: '"drama medico" OR "medical drama"', names: ['Series de médicos', 'Emergencias en el hospital'] },
  { id: 's-abogados', type: 'series', micro: true, q: '"drama legal" OR "legal drama" OR "drama judicial"', names: ['Abogados y juicios', 'Series de abogados'] },
  { id: 's-truecrime', type: 'series', micro: true, q: '"true crime" OR "crimen real"', names: ['Crímenes reales', 'Casos reales que estremecen'] },
  { id: 's-epoca', type: 'series', micro: true, q: '"drama historico" OR "historical drama" OR "period drama" OR "drama de epoca"', names: ['Series de época', 'Viajes al pasado en serie'] },
  { id: 's-juveniles', type: 'series', micro: true, q: '"teen drama" OR "drama adolescente" OR "teen sitcom"', names: ['Series juveniles', 'Dramas adolescentes'] },
  { id: 's-heroes', type: 'series', micro: true, q: 'superheroes OR superhero OR superheroe', names: ['Superhéroes en serie', 'Héroes para maratonear'] },
];
const XMAS = { id: 'navidad', type: '', q: 'navidad OR christmas OR navidena OR navideno OR grinch OR noel', cols: 'names', names: ['Magia de Navidad', 'Para vivir la Navidad'] };

// El nombre del tema para ese día (uno de sus nombres, otro cada tanto)
export function nameOf(t, day) {
  const list = t.names || [t.title || t.id];
  return list[hash(`${day}|nombre|${t.id}`) % list.length];
}
export const themeById = (id) => [...THEMES, XMAS].find((t) => t.id === id) || null;

// Fecha de Chile (el día cambia a medianoche de Chile, no de UTC)
export function chileDay(now = Date.now()) {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Santiago' }).format(new Date(now));
}

// Números al azar con semilla (mismo día + misma fila = mismo orden en todas las instancias y equipos)
function hash(s) {
  let h = 2166136261;
  for (let i = 0; i < s.length; i++) h = Math.imul(h ^ s.charCodeAt(i), 16777619);
  return h >>> 0;
}
function rng(seed) {
  let a = hash(seed);
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

// Mezcla del día con más chance para los primeros (los más populares): muestreo ponderado (Efraimidis–Spirakis)
export function dailyMix(items, seed, n = items.length) {
  if (!items?.length) return [];
  const r = rng(seed);
  return items
    .map((it, i) => ({ it, k: Math.pow(r() || 1e-9, 1 + i * 0.06) }))
    .sort((a, b) => b.k - a.k)
    .slice(0, n)
    .map((x) => x.it);
}

function pick(list, n, seed) {
  const r = rng(seed);
  const a = list.slice();
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(r() * (i + 1));
    [a[i], a[j]] = [a[j], a[i]];
  }
  return a.slice(0, n);
}

// Los temas de hoy: 6 de películas y 4 de series. Cada lista va en un orden fijo (mezclado una vez) y cada día se toma
// el tramo siguiente, así dos días seguidos nunca repiten un tema y todos van pasando
export function themesOf(day) {
  const n = Math.floor(Date.parse(`${day}T12:00:00Z`) / 86400000);
  const take = (list, k, seed) => {
    const order = pick(list, list.length, seed);
    return Array.from({ length: k }, (_, i) => order[(n * k + i) % order.length]);
  };
  const m = take(THEMES.filter((t) => t.type === 'movie'), 8, 'temas-peliculas');
  const s = take(THEMES.filter((t) => t.type === 'series'), 6, 'temas-series');
  const out = [];
  for (let i = 0; i < m.length; i++) {
    out.push(m[i]);
    if (s[i]) out.push(s[i]);
  }
  // Diciembre: Navidad siempre; hasta el 25 arriba y después entre las demás (arriba va el fin de año, fechas.js)
  if (day.slice(5, 7) === '12') out.splice(day.slice(8) <= '25' ? 0 : 3, 0, XMAS);
  return out;
}

// Lo más popular con esa etiqueta (géneros, país, estudio: tags del índice, no el nombre del título: «western» no trae
// «Sin novedad en el frente», el Western Front). `live`: sin animación (las de animación tienen su propia fila).
// Solo los que se pueden ver (titles.ok = 1, REGLA 2) ya en la consulta: así /v1/home no relee títulos ocultos.
// 1 consulta a search_fts por índice FTS + rowid (= popularidad), ≤ POOL filas
export const ANIM = 'animacion OR animated OR animation OR anime';
export const FTS_COLS = 'f.type AS type, f.id AS id, f.title AS title, f.year AS year, f.poster AS poster';
export const JOIN_OK = 'JOIN titles t ON t.type = f.type AND t.id = f.id AND t.ok = 1';
export function toItems(results) {
  return results
    .filter((r) => /^tt\d+$/.test(r.id) && r.poster)
    .map((r) => {
      const clean = cleanTitle(r.title);
      // Nombres sucios de algunas fuentes («Y tu mamá también (Es) ( ) (H264) (LatinoStreams)»): sin paréntesis que no
      // sean el año
      const title = clean.title.replace(/\s*[([][^)\]]*[)\]]/g, (m) => (/^\s*[([]\d{4}[)\]]$/.test(m) ? m : '')).replace(/\s+/g, ' ').trim() || clean.title;
      return { id: r.id, type: r.type, title, year: r.year || clean.year || null, poster: r.poster };
    });
}
// La consulta de un tema: { match, extra, bind } (la usan los temas del día y el algoritmo de cada perfil)
export function themeQuery(t) {
  const cols = t.cols || 'tags'; // Navidad: solo por el nombre (por etiqueta traía películas que solo pasan en Navidad)
  const nots = [t.live ? ANIM : '', t.not || ''].filter(Boolean).join(' OR ');
  const match = `${cols} : (${t.q})` + (nots ? ` NOT tags : (${nots})` : '') + onlyLand(LAND[t.id]); // por país: solo lo de ese país (paises.js)
  let extra = '';
  const bind = [];
  if (t.type) { extra += ' AND f.type = ?'; bind.push(t.type); }
  if (t.years) { extra += ' AND CAST(f.year AS INTEGER) BETWEEN ? AND ?'; bind.push(t.years[0], t.years[1]); }
  return { match, extra, bind };
}
// Las filas de películas de un país, con sus coproducciones conocidas adelante (sin repetir)
export async function withPlus(c, t, results) {
  if (t.type !== 'movie' || !LAND[t.id]) return results;
  const plus = await plusOf(c.db, LAND[t.id]);
  const ids = new Set(plus.map((r) => r.id));
  return [...plus, ...results.filter((r) => !ids.has(r.id))];
}
async function themeItems(c, t, day) {
  const { match, extra, bind } = themeQuery(t);
  const sql = `SELECT ${FTS_COLS} FROM search_fts f ${JOIN_OK} WHERE search_fts MATCH ?${extra} ORDER BY f.rowid DESC LIMIT ${POOL}`;
  const { results = [] } = await c.db.prepare(sql).bind(match, ...bind).all().catch((err) => {
    console.error('[temas]', t.id, err.message);
    return { results: [] };
  });
  return dailyMix(toItems(await withPlus(c, t, results)), `${day}|${t.id}`);
}

// «Nuevos lanzamientos»: lo más popular de este año y el anterior que se puede ver (películas y series). 1 consulta que
// recorre search_fts por popularidad hasta juntar POOL (una vez al día)
async function newItems(c, day) {
  const year = Number(day.slice(0, 4)) - 1;
  const { results = [] } = await c.db
    .prepare(`SELECT ${FTS_COLS} FROM search_fts f ${JOIN_OK} WHERE CAST(f.year AS INTEGER) >= ? ORDER BY f.rowid DESC LIMIT ${POOL}`)
    .bind(year)
    .all()
    .catch((err) => {
      console.error('[nuevos]', err.message);
      return { results: [] };
    });
  return dailyMix(toItems(results), `${day}|nuevos`);
}

// Una fila de fecha (fechas.js): de su lista, de un tema que ya existe o de un año. 1 consulta
async function seasonItems(c, x, day) {
  if (x.theme) {
    const t = themeById(x.theme) || (await import('./mas.js')).MORE.find((m) => m.id === x.theme);
    return t ? themeItems(c, t, day) : [];
  }
  if (x.year) {
    // «Lo mejor de 2026»: por nota y qué tan conocido es aquí, del índice de gustos (1 consulta por clave); sin él, por popularidad
    const g = await import('./gustos.js'), ix = await g.recIndex(c, 3000).catch(() => null);
    if (ix) {
      const v = (i) => ix.qual[i] / 255 + (0.9 * ix.core.fama.v[i]) / 255, l = [];
      for (let i = 0; i < ix.n; i++) if (ix.yr[i] === x.year - 1880 && ix.flags[i] & 1) l.push(i);
      const top = l.sort((a, b) => v(b) - v(a)).slice(0, POOL), data = await g.hydrate(c, ix, top).catch(() => new Map());
      const items = toItems(top.map((i) => data.get(i)).filter(Boolean));
      if (items.length >= MIN_ROW) return items;
    }
  }
  const q = x.ids
    ? c.db.prepare(`SELECT t.type AS type, t.id AS id, t.title AS title, t.year AS year, t.poster AS poster FROM json_each(?) j CROSS JOIN titles t
        ON t.type = json_extract(j.value, '$[0]') AND t.id = json_extract(j.value, '$[1]') WHERE t.ok = 1 ORDER BY j.key`).bind(JSON.stringify(x.ids))
    : c.db.prepare(`SELECT ${FTS_COLS} FROM search_fts f ${JOIN_OK} WHERE CAST(f.year AS INTEGER) = ? ORDER BY f.rowid DESC LIMIT ${POOL}`).bind(x.year);
  const { results = [] } = await q.all().catch((err) => { console.error('[fechas]', x.id, err.message); return { results: [] }; });
  return toItems(results); // en el orden de la lista: lo más propio de la fecha primero
}

// Filas del día (temas + «Nuevos lanzamientos»), ya solo con lo que se puede ver. Guardadas 1 día para todos; con más
// títulos que los que se muestran (por si algo deja de poder verse en el día)
export async function dailyRows(c, day = chileDay()) {
  return c.cache.swr(`${DAILY_KEY}${day}`, 26 * 3600 * 1000, async () => {
    const rows = [];
    const fresh = await newItems(c, day);
    if (fresh.length >= MIN_ROW) rows.push({ id: 'nuevos~hoy', type: '', title: NEW_NAME, items: fresh });
    for (const x of seasons(day)) {
      const items = await seasonItems(c, x, day);
      if (items.length >= MIN_ROW) rows.push({ id: `fecha~${x.id}`, type: '', title: x.title, items });
    }
    for (const t of themesOf(day)) {
      const items = await themeItems(c, t, day);
      if (items.length >= MIN_ROW) rows.push({ id: `tema~${t.id}`, type: t.type || '', title: nameOf(t, day), items });
    }
    return rows;
  }, 2 * 24 * 3600 * 1000);
}

// /v1/catalogs/tema~<id> («Ver más» de la web): la lista del tema de hoy entera
export const isThemeCatalog = (id) => String(id).startsWith('tema~') || id === 'nuevos~hoy';
export async function themeCatalogPage(c, catId) {
  if (catId === 'nuevos~hoy') return { id: catId, page: 1, hasMore: false, items: await newItems(c, chileDay()) };
  const t = [...THEMES, XMAS].find((x) => `tema~${x.id}` === catId);
  if (!t) return null;
  const items = await themeItems(c, t, chileDay());
  return { id: catId, page: 1, hasMore: false, items };
}

// «Destacados» del día (app 1.9.314+, `v=2`): como la portada de Netflix, otros títulos cada día. Mezcla lo de Mi fuente
// (siempre entra, con más chance de ir adelante) con lo mejor de hoy: los primeros de populares, aclamadas y temas
function featured(mine, base, themes, size, day) {
  const seen = new Set();
  const pool = [];
  const add = (i) => { if (i?.poster && !seen.has(i.id)) { seen.add(i.id); pool.push(i); } };
  for (const r of mine) for (const i of r.items) add(i);
  const nMine = pool.length;
  const lists = [...base.filter((r) => r.id.startsWith('cinemeta~')), ...themes].map((r) => dailyMix(r.items, `${day}|dest|${r.id}`, 6));
  for (let k = 0; k < 6; k++) for (const l of lists) add(l[k]);
  // Mi fuente: todos, repartidos entre los primeros; los demás, al azar del día
  const mineItems = dailyMix(pool.slice(0, nMine), `${day}|dest-mine`);
  const rest = dailyMix(pool.slice(nMine), `${day}|dest`, Math.max(0, size - mineItems.length));
  const out = [];
  while (mineItems.length || rest.length) {
    if (rest.length) out.push(rest.shift());
    if (mineItems.length) out.push(mineItems.shift());
    if (rest.length) out.push(rest.shift());
  }
  return out.slice(0, size);
}

// Nombres de las filas de siempre como los de Netflix (14-12, el usuario: «que no tenga nombres como "Películas nuevas" o
// "Destacados", se ve muy amateur»). Hasta la app 1.9.448 / LG 1.11.30 los ponía la app (Api.arrange, ROW_NAMES); desde
// la 1.9.449 / LG 1.11.31 (v=3) llegan listos de la API y la app no los cambia: un nombre nuevo ya no necesita APK
export const NEW_NAME = 'Estrenos imperdibles';
export const BASE_NAMES = {
  'cinemeta~movie.top': 'Películas de las que todos hablan',
  'cinemeta~series.top': 'Series que todos están viendo',
  'cinemeta~movie.imdbRating': 'Aclamadas por la crítica',
  'cinemeta~series.imdbRating': 'Series aclamadas por la crítica',
  'videoapi~movie': 'Películas para esta noche',
  'videoapi~tv': 'Series para descubrir',
  'videoapi~anime': 'Lo mejor del anime',
  'videoapi~novel': 'Telenovelas que enganchan',
  'videoapi~wwe': 'Lo último de la lucha libre',
};
const PLATFORM_NAMES = { series: 'Series para maratonear', movie: 'Películas que arrasan' };
// El Top 10: «de la semana en Chile» si la mayoría sale del Top 10 oficial de Netflix en Chile (top10.js); si no
// alcanzó (sin datos), lo más popular del momento y se llama distinto (no se dice «Chile» sin sustento)
export const TOP10_CL = 'Top 10 de la semana en Chile';
const TOP10_NOW = 'Top 10 del momento';

// El Top 10 de hoy: los de Chile que se pueden ver (top10.js, ya filtrados) y, si no llegan a 10, lo más popular del
// momento (Cinemeta), intercalando películas y series, sin repetir
export function top10Row(chile, tops) {
  const seen = new Set(), items = [];
  for (const it of chile || []) if (items.length < 10 && it?.poster && !seen.has(it.id)) { seen.add(it.id); items.push(it); }
  const fromChile = items.length;
  const lists = tops.map((r) => r.items);
  for (let k = 0; items.length < 10 && lists.some((l) => k < l.length); k++)
    for (const l of lists) if (l[k] && items.length < 10 && !seen.has(l[k].id)) { seen.add(l[k].id); items.push(l[k]); }
  if (items.length < 5) return null;
  return { id: 'top10~hoy', type: '', title: fromChile >= 6 ? TOP10_CL : TOP10_NOW, items };
}

// Ordena el inicio del día como Netflix: Destacados (la portada), Top 10, estrenos, populares y los temas del día
// intercalados con las demás filas (otro orden cada día). Cada fila con su mezcla del día, `size` títulos; las que
// quedan cortas (< MIN_ROW) no se muestran (salvo Mi fuente, que la app usa para saber qué títulos son suyos).
// v2 (app 1.9.314+): la fila «Destacados» de hoy va arriba y las de Mi fuente al final (la app no las muestra: solo
// lee sus títulos). Sin v2 (apps anteriores y la web), Mi fuente arriba como siempre.
// v3 (app 1.9.449+ / LG 1.11.31+): además, los nombres finales (BASE_NAMES) y las filas de plataformas ya juntas en una
// sola por tipo (antes las juntaba la app). La fila de la portada no lleva nombre visible: las apps no la muestran como
// fila (es el banner de la TV y el carrusel del celular)
export function arrangeDay({ mine, base, themes, v2, v3, chileTop }, size, day = chileDay()) {
  const mix = (r) => ({ ...r, items: /^fecha~/.test(r.id) ? r.items.slice(0, size) : dailyMix(r.items, `${day}|${r.id}`, size) });
  const long = (r) => r.items.length >= MIN_ROW;
  const named = (r) => (v3 && BASE_NAMES[r.id] ? { ...r, title: BASE_NAMES[r.id] } : r);
  const tops = base.filter((r) => /^cinemeta~(movie|series)\.top$/.test(r.id));
  // Un solo Top 10 con películas y series juntas (pedido del usuario 07-12: «es tonto hacer 2»)
  const top10 = top10Row(chileTop, tops);
  const rest = pick(base.filter((r) => !tops.includes(r)), base.length, `orden${day}`);
  // Las filas de una plataforma (Netflix, Disney+…) juntas: hasta v2 las une la app en «Series para maratonear» (por eso
  // no se descartan las cortas: juntas hacen una fila larga); con v3 las une la API, una por tipo
  let platforms = rest.filter((r) => !/^(cinemeta|videoapi|mifuente)~/.test(r.id));
  if (v3 && platforms.length) {
    const byType = new Map();
    for (const r of platforms) {
      const type = r.type === 'movie' ? 'movie' : 'series';
      const e = byType.get(type) || { id: `plataformas~${type}`, type, title: PLATFORM_NAMES[type], items: [] };
      const seen = new Set(e.items.map((i) => i.id));
      e.items.push(...r.items.filter((i) => !seen.has(i.id)));
      byType.set(type, e);
    }
    platforms = [...byType.values()].filter(long);
  }
  const others = rest.filter((r) => !platforms.includes(r) && !/^(plataformas)~/.test(r.id) && /^(cinemeta|videoapi|mifuente)~/.test(r.id) && long(r));
  const dates = themes.filter((r) => /^fecha~/.test(r.id) && long(r)); // las de la fecha, arriba (la primera antes que todo)
  const th = themes.filter((r) => r.id !== 'nuevos~hoy' && !dates.includes(r) && long(r));
  const fresh = themes.find((r) => r.id === 'nuevos~hoy');
  const out = [];
  if (v2 || v3) {
    const f = featured(mine, base, [...dates, ...th], size, day);
    if (f.length) out.push({ id: 'destacados~hoy', type: '', title: v3 ? '' : 'Destacados', items: f });
  } else out.push(...mine.map(mix));
  if (dates.length) out.push(mix(dates.shift()));
  if (th[0]?.id === 'tema~navidad') out.push(mix(th.shift()));
  if (top10) out.push(top10);
  if (dates.length) out.push(mix(dates.shift()));
  if (fresh && long(fresh)) out.push(mix(fresh));
  th.splice(1, 0, ...dates);
  // Bloques ya listos; después de cada bloque, un tema del día (las de plataformas van juntas en un solo bloque)
  const blocks = [
    ...tops.filter(long).map((r) => [mix(named(r))]),
    ...(platforms.length ? [platforms.map(mix)] : []),
    ...others.map((r) => [mix(named(r))]),
  ];
  for (const blk of blocks) {
    out.push(...blk);
    if (th.length) out.push(mix(th.shift()));
  }
  out.push(...th.map(mix));
  if (v2 || v3) out.push(...mine);
  return out.filter((r) => r.items.length);
}
