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
import { cleanTitle } from './text.js';

// Clave de lo guardado por día (subir el número si cambian los temas: si no, se ve lo de antes hasta mañana)
export const DAILY_KEY = 'daily5:';
const POOL = 90; // candidatos por fila del día
export const MIN_ROW = 12; // una fila con menos no se muestra (Netflix no muestra filas de 3 títulos)

// Títulos sin «max», «star», «prime», «apple», «disney»…: la app junta en «Series para maratonear» las filas cuyo
// nombre parece de una plataforma (Api.arrange, PLATFORM)
// Comedias de verdad (02-12, el usuario con foto: «¿Breaking Bad de comedia?»): Wikidata le pone «humor negro» junto a
// drama, crimen y suspenso. Cuenta lo que es sitcom o comedia, pero no lo de crimen, suspenso o terror con algo de humor
export const COMEDY = 'sitcom OR "comedia situacion" OR ((comedia OR comedy) NOT (crime OR crimen OR policiaca OR policial OR thriller OR suspenso OR suspense OR terror OR horror))';

export const THEMES = [
  { id: 'accion', type: 'movie', q: 'accion OR action', live: true, title: 'Acción sin pausa' },
  { id: 'comedia', type: 'movie', q: COMEDY, title: 'Comedias para reír' },
  { id: 'terror', type: 'movie', q: 'terror OR horror', live: true, title: 'Noche de terror' },
  { id: 'animadas', type: 'movie', q: 'animacion OR animated OR animation', title: 'Animadas para toda la familia' },
  { id: 'romance', type: 'movie', q: 'romance OR romantica OR romantico OR romantic', live: true, title: 'Historias de amor' },
  { id: 'suspenso', type: 'movie', q: 'suspenso OR suspense OR thriller', live: true, title: 'Suspenso que atrapa' },
  { id: 'scifi', type: 'movie', q: '"ciencia ficcion" OR "science fiction"', title: 'Ciencia ficción' },
  { id: 'aventura', type: 'movie', q: 'aventura OR aventuras OR adventure', title: 'Grandes aventuras' },
  { id: 'drama', type: 'movie', q: 'drama', live: true, title: 'Dramas que emocionan' },
  { id: 'crimen', type: 'movie', q: 'crimen OR crime OR policiaco OR policial', live: true, title: 'Crimen y misterio' },
  { id: 'fantasia', type: 'movie', q: 'fantasia OR fantasy', title: 'Mundos de fantasía' },
  { id: 'belicas', type: 'movie', q: 'guerra OR war OR belico OR belica', live: true, title: 'Películas bélicas' },
  { id: 'documentales', type: 'movie', q: 'documental OR documentary', title: 'Documentales' },
  { id: 'heroes', type: 'movie', q: 'superheroes OR superhero OR superheroe', title: 'Superhéroes' },
  { id: 'mexicanas', type: 'movie', q: '(mexico OR mexicana OR mexicano) AND (espanol OR spanish)', title: 'Cine mexicano' },
  { id: 'coreanas', type: 'movie', q: '(corea OR korea) AND (coreano OR korean)', title: 'Cine coreano' },
  { id: 'zombis', type: 'movie', q: 'zombi OR zombie OR zombies OR zombis', title: 'Zombis' },
  { id: 'western', type: 'movie', q: 'western', title: 'Vaqueros del oeste' },
  { id: 'musicales', type: 'movie', q: 'musical', title: 'Musicales' },
  { id: 'infantiles', type: 'movie', q: 'infantil OR children OR family OR familiar', title: 'Para los más chicos' },
  { id: 'misterio', type: 'movie', q: 'misterio OR mystery', live: true, title: 'Misterios por resolver' },
  { id: 'japonesas', type: 'movie', q: '(japon OR japan) AND (japones OR japanese)', title: 'Cine japonés' },
  { id: 's-comedia', type: 'series', q: COMEDY, title: 'Series de comedia' },
  { id: 's-crimen', type: 'series', q: 'crimen OR crime OR policiaco OR policial', live: true, title: 'Series policiales' },
  { id: 's-drama', type: 'series', q: 'drama', live: true, title: 'Series dramáticas' },
  { id: 's-doramas', type: 'series', q: '(corea OR korea) AND (coreano OR korean)', title: 'Doramas' },
  { id: 's-turcas', type: 'series', q: '(turquia OR turkey) AND (turco OR turkish)', title: 'Series turcas' },
  { id: 's-misterio', type: 'series', q: 'misterio OR mystery', live: true, title: 'Series de misterio' },
  { id: 's-animadas', type: 'series', q: 'animacion OR animated OR animation', title: 'Series animadas' },
  { id: 's-scifi', type: 'series', q: '"ciencia ficcion" OR "science fiction" OR fantasia OR fantasy', title: 'Series de ciencia ficción' },
  { id: 's-documentales', type: 'series', q: 'documental OR documentary', title: 'Series documentales' },
  { id: 's-accion', type: 'series', q: 'accion OR action OR aventura OR adventure', live: true, title: 'Series de acción y aventura' },
  { id: 's-infantiles', type: 'series', q: 'infantil OR children OR family OR familiar', title: 'Series para niños' },
  { id: 's-mexicanas', type: 'series', q: '(mexico OR mexicana OR mexicano) AND (espanol OR spanish)', title: 'Series mexicanas' },
  { id: 's-espanolas', type: 'series', q: '(espana OR spain) AND (espanol OR spanish)', title: 'Series españolas' },
];
const XMAS = { id: 'navidad', type: '', q: 'navidad OR christmas OR navidena OR navideno OR grinch OR noel', cols: 'names', title: 'Especial de Navidad' };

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
function themesOf(day) {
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
  if (day.slice(5, 7) === '12') out.unshift(XMAS); // diciembre: Navidad siempre, arriba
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
async function themeItems(c, t, day) {
  const cols = t.cols || 'tags'; // Navidad: solo por el nombre (por etiqueta traía películas que solo pasan en Navidad)
  const match = `${cols} : (${t.q})` + (t.live ? ` NOT tags : (${ANIM})` : '');
  const sql = `SELECT ${FTS_COLS} FROM search_fts f ${JOIN_OK} WHERE search_fts MATCH ?${t.type ? ' AND f.type = ?' : ''} ORDER BY f.rowid DESC LIMIT ${POOL}`;
  const stmt = c.db.prepare(sql);
  const { results = [] } = await (t.type ? stmt.bind(match, t.type) : stmt.bind(match)).all().catch((err) => {
    console.error('[temas]', t.id, err.message);
    return { results: [] };
  });
  return dailyMix(toItems(results), `${day}|${t.id}`);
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

// Filas del día (temas + «Nuevos lanzamientos»), ya solo con lo que se puede ver. Guardadas 1 día para todos; con más
// títulos que los que se muestran (por si algo deja de poder verse en el día)
export async function dailyRows(c, day = chileDay()) {
  return c.cache.swr(`${DAILY_KEY}${day}`, 26 * 3600 * 1000, async () => {
    const rows = [];
    const fresh = await newItems(c, day);
    if (fresh.length >= MIN_ROW) rows.push({ id: 'nuevos~hoy', type: '', title: 'Nuevos lanzamientos', items: fresh });
    for (const t of themesOf(day)) {
      const items = await themeItems(c, t, day);
      if (items.length >= MIN_ROW) rows.push({ id: `tema~${t.id}`, type: t.type || '', title: t.title, items });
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

// Ordena el inicio del día como Netflix: Destacados, Top 10 de hoy, Nuevos lanzamientos, populares y los temas del día
// intercalados con las demás filas (otro orden cada día). Cada fila con su mezcla del día, `size` títulos; las que
// quedan cortas (< MIN_ROW) no se muestran (salvo Mi fuente, que la app usa para saber qué títulos son suyos).
// v2 (app 1.9.314+): la fila «Destacados» de hoy va arriba y las de Mi fuente al final (la app no las muestra: solo
// lee sus títulos). Sin v2 (apps anteriores y la web), Mi fuente arriba como siempre
export function arrangeDay({ mine, base, themes, v2 }, size, day = chileDay()) {
  const mix = (r) => ({ ...r, items: dailyMix(r.items, `${day}|${r.id}`, size) });
  const long = (r) => r.items.length >= MIN_ROW;
  const tops = base.filter((r) => /^cinemeta~(movie|series)\.top$/.test(r.id));
  // Un solo «Top 10 hoy» con películas y series juntas (pedido del usuario 07-12: «es tonto hacer 2»): se intercalan
  // por puesto (1.ª película, 1.ª serie, 2.ª película…), sin repetir
  const top10 = [];
  {
    const lists = tops.map((r) => r.items), seen = new Set(), items = [];
    for (let k = 0; items.length < 10 && lists.some((l) => k < l.length); k++)
      for (const l of lists) if (l[k] && items.length < 10 && !seen.has(l[k].id)) { seen.add(l[k].id); items.push(l[k]); }
    if (items.length >= 5) top10.push({ id: 'top10~hoy', type: '', title: 'Top 10 hoy', items });
  }
  const rest = pick(base.filter((r) => !tops.includes(r)), base.length, `orden${day}`);
  // Las filas de una plataforma (Netflix, Disney+…) juntas: la app las une en «Series para maratonear» (por eso no se
  // descartan las cortas: juntas hacen una fila larga)
  const platforms = rest.filter((r) => !/^(cinemeta|videoapi|mifuente)~/.test(r.id));
  const others = rest.filter((r) => !platforms.includes(r) && long(r));
  const th = themes.filter((r) => r.id !== 'nuevos~hoy' && long(r));
  const fresh = themes.find((r) => r.id === 'nuevos~hoy');
  const out = [];
  if (v2) {
    const f = featured(mine, base, th, size, day);
    if (f.length) out.push({ id: 'destacados~hoy', type: '', title: 'Destacados', items: f });
  } else out.push(...mine.map(mix));
  if (th[0]?.id === 'tema~navidad') out.push(mix(th.shift()));
  if (top10[0]) out.push(top10[0]);
  if (fresh && long(fresh)) out.push(mix(fresh));
  // Bloques ya listos; después de cada bloque, un tema del día (las de plataformas van juntas en un solo bloque)
  const blocks = [
    ...tops.filter(long).map((r) => [mix(r)]),
    ...(platforms.length ? [platforms.map(mix)] : []),
    ...others.map((r) => [mix(r)]),
  ];
  for (const blk of blocks) {
    out.push(...blk);
    if (th.length) out.push(mix(th.shift()));
  }
  out.push(...th.map(mix));
  if (v2) out.push(...mine);
  return out.filter((r) => r.items.length);
}
