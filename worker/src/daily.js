// Catálogo que cambia cada día, como Netflix (02-12, pedido del usuario: «siempre tiene la misma estructura, mismos
// títulos; Netflix lo cambia cada día»).
//
// 1) Filas por tema del día: de una lista de ~35 temas (géneros, países, sagas…) se eligen 10 distintos cada día
//    (mismo día = mismos temas para todos los equipos; en diciembre siempre «Especial de Navidad»). Cada fila sale del
//    índice por etiqueta (género, país…) y popularidad (1 consulta a search_fts) y de sus 60 mejores se eligen 20
//    al azar del día, con más chance para los más populares.
// 2) Las filas de siempre (populares, aclamadas, plataformas, Mi fuente) también cambian: se guardan con el doble de
//    títulos y cada día se muestra otra mezcla (los más populares con más chance). Así la portada (primer título de
//    «Destacados») también cambia cada día.
// 3) El orden de las filas cambia cada día: populares arriba y entre medio las del tema del día.
//
// Consumo: las filas por tema se arman UNA vez al día para todos (kv `daily2:<fecha>`: ~11 consultas a search_fts de
// ≤ 60 filas = ~700 lecturas de D1 al día, 1 escritura); 0 subpeticiones. Mezclar es cálculo en memoria (< 1 ms).
// El inicio sigue con huella (ETag): cambia una vez al día, el resto del día la app recibe 304.
import { cleanTitle } from './text.js';

// Clave de lo guardado por día (subir el número si cambian los temas: si no, se ve lo de antes hasta mañana)
export const DAILY_KEY = 'daily2:';
const ROW = 20; // títulos por fila
const POOL = 60; // candidatos por tema

// Títulos sin «max», «star», «prime», «apple», «disney»…: la app junta en «Series para maratonear» las filas cuyo
// nombre parece de una plataforma (Api.arrange, PLATFORM)
const THEMES = [
  { id: 'accion', type: 'movie', q: 'accion OR action', live: true, title: 'Acción sin pausa' },
  { id: 'comedia', type: 'movie', q: 'comedia OR comedy', title: 'Comedias para reír' },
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
  { id: 's-comedia', type: 'series', q: 'comedia OR comedy', title: 'Series de comedia' },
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
  const m = take(THEMES.filter((t) => t.type === 'movie'), 6, 'temas-peliculas');
  const s = take(THEMES.filter((t) => t.type === 'series'), 4, 'temas-series');
  const out = [];
  for (let i = 0; i < 6; i++) {
    out.push(m[i]);
    if (s[i]) out.push(s[i]);
  }
  if (day.slice(5, 7) === '12') out.unshift(XMAS); // diciembre: Navidad siempre, arriba
  return out;
}

// Lo más popular con esa etiqueta (géneros, país, estudio: tags del índice, no el nombre del título: «western» no trae
// «Sin novedad en el frente», el Western Front). `live`: sin animación (las de animación tienen su propia fila).
// 1 consulta a search_fts por índice FTS + rowid (= popularidad), ≤ 60 filas
const ANIM = 'animacion OR animated OR animation OR anime';
async function themeItems(c, t, day) {
  const cols = t.cols || 'tags'; // Navidad: solo por el nombre (por etiqueta traía películas que solo pasan en Navidad)
  const match = `${cols} : (${t.q})` + (t.live ? ` NOT tags : (${ANIM})` : '');
  const sql = `SELECT type, id, title, year, poster FROM search_fts WHERE search_fts MATCH ?${t.type ? ' AND type = ?' : ''} ORDER BY rowid DESC LIMIT ${POOL}`;
  const stmt = c.db.prepare(sql);
  const { results = [] } = await (t.type ? stmt.bind(match, t.type) : stmt.bind(match)).all().catch((err) => {
    console.error('[temas]', t.id, err.message);
    return { results: [] };
  });
  const items = results
    .filter((r) => /^tt\d+$/.test(r.id) && r.poster)
    .map((r) => {
      const clean = cleanTitle(r.title);
      return { id: r.id, type: r.type, title: clean.title, year: r.year || clean.year || null, poster: r.poster };
    });
  return dailyMix(items, `${day}|${t.id}`);
}

// Filas por tema de hoy (sin filtrar por «se puede ver»: eso lo hace /v1/home como con todas, REGLA 2). Guardadas
// 1 día para todos; con más títulos que los que se muestran (el filtro de reproducible saca algunos)
export async function dailyRows(c, day = chileDay()) {
  return c.cache.swr(`${DAILY_KEY}${day}`, 26 * 3600 * 1000, async () => {
    const rows = [];
    for (const t of themesOf(day)) {
      const items = await themeItems(c, t, day);
      if (items.length >= 6) rows.push({ id: `tema~${t.id}`, type: t.type || '', title: t.title, items: items.slice(0, ROW * 2) });
    }
    return rows;
  }, 2 * 24 * 3600 * 1000);
}

// /v1/catalogs/tema~<id> («Ver más» de la web): la lista del tema de hoy entera
export const isThemeCatalog = (id) => String(id).startsWith('tema~');
export async function themeCatalogPage(c, catId) {
  const t = [...THEMES, XMAS].find((x) => `tema~${x.id}` === catId);
  if (!t) return null;
  const items = await themeItems(c, t, chileDay());
  return { id: catId, page: 1, hasMore: false, items };
}

// Ordena el inicio del día: Mi fuente arriba, después las de siempre (las dos de populares primero, el resto en otro
// orden cada día) intercaladas con las del tema de hoy. Cada fila, con su mezcla del día y como mucho `limit`
export function arrangeDay(mine, base, themes, limit, day = chileDay()) {
  const mix = (r) => ({ ...r, items: dailyMix(r.items, `${day}|${r.id}`, limit) });
  const top = base.filter((r) => /^cinemeta~(movie|series)\.top$/.test(r.id));
  const rest = pick(base.filter((r) => !top.includes(r)), base.length, `orden${day}`);
  // Las filas de una plataforma (Netflix, Disney+…) juntas: la app las une en «Series para maratonear»
  const platforms = rest.filter((r) => !/^(cinemeta|videoapi|mifuente)~/.test(r.id));
  const others = rest.filter((r) => !platforms.includes(r));
  const baseOrder = [...top, ...(platforms.length ? [platforms] : []), ...others];
  const out = [...mine.map(mix)];
  const th = themes.slice();
  // Navidad (si está) va justo después de Mi fuente
  if (th[0]?.id === 'tema~navidad') out.push(mix(th.shift()));
  for (let i = 0; i < baseOrder.length || th.length; i++) {
    const b = baseOrder[i];
    if (Array.isArray(b)) out.push(...b.map(mix));
    else if (b) out.push(mix(b));
    if (th.length) out.push(mix(th.shift()));
    if (i >= baseOrder.length && !th.length) break;
  }
  return out.filter((r) => r.items.length);
}
