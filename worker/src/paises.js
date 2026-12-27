// Filas por país (27-12, el usuario con foto: Condorito en «Lo mejor del cine argentino»: «Condorito es chileno, no
// argentino»). Las etiquetas del índice (Wikidata) traen TODOS los países que pusieron parte de la producción, así que una
// coproducción salía en cada uno: Neruda en cine argentino, Assassin's Creed en cine español, El Padrino en cine italiano,
// Karate Kid en cine chino. Ahora en la fila de un país entra solo lo que es de ESE país y de ningún otro; las
// coproducciones conocidas que sí son de ahí van por su id (PLUS). Vale para los temas del día (daily.js), «30 filas más»
// (mas.js) y las filas de cada perfil (recomienda.js). Un tema nuevo por país: agregarlo a LAND.
// Consumo: la misma consulta con más términos; +1 lectura por id de PLUS al armar esa fila (1 vez cada 1–3 días).
const WORDS = {
  mexico: ['mexico'], argentina: ['argentina'], chile: ['chile'], colombia: ['colombia'], espana: ['espana', 'spain'],
  corea: ['corea', 'korea'], japon: ['japon', 'japan'], turquia: ['turquia', 'turkey'], india: ['india'],
  francia: ['francia', 'france'], italia: ['italia', 'italy'], china: ['china', 'hong kong', 'taiwan'],
  uk: ['reino unido', 'united kingdom'],
};
const OTHERS = ['estados unidos', 'united states', 'canada', 'australia', 'nueva zelanda', 'new zealand', 'alemania', 'germany',
  'irlanda', 'ireland', 'belgica', 'belgium', 'paises bajos', 'netherlands', 'suiza', 'switzerland', 'austria', 'portugal',
  'polonia', 'poland', 'suecia', 'sweden', 'dinamarca', 'denmark', 'noruega', 'norway', 'finlandia', 'finland', 'hungria', 'hungary',
  'rusia', 'russia', 'union sovietica', 'soviet union', 'peru', 'uruguay', 'brasil', 'brazil', 'venezuela', 'bolivia', 'ecuador', 'cuba',
  'israel', 'sudafrica', 'south africa', 'tailandia', 'thailand', 'filipinas', 'philippines'];

// Tema → su país
export const LAND = {
  mexicanas: 'mexico', 's-mexicanas': 'mexico', argentinas: 'argentina', 's-argentinas': 'argentina', chilenas: 'chile', 's-chilenas': 'chile',
  colombianas: 'colombia', 's-colombianas': 'colombia', espanolas: 'espana', 's-espanolas': 'espana', coreanas: 'corea', 's-doramas': 'corea',
  's-coreacomedia': 'corea', 's-coreasuspenso': 'corea', japonesas: 'japon', 's-japonesas': 'japon', 's-turcas': 'turquia', indias: 'india',
  francesas: 'francia', italianas: 'italia', chinas: 'china', 's-britanicas': 'uk',
};

// Coproducciones (o títulos con el país mal puesto en Wikidata) que sí son de ese país
const PLUS = {
  chile: ['tt4494382', 'tt5639354', 'tt4698584', 'tt4375438', 'tt21113540', 'tt11394298', 'tt1556190', 'tt4377864', 'tt0072685', 'tt0078831',
    'tt10728764', 'tt5538670', 'tt31796256', 'tt24082488', 'tt13354802', 'tt0342853'],
  argentina: ['tt3011894', 'tt1305806', 'tt4411504', 'tt0247586', 'tt1542852', 'tt10948718', 'tt15301048', 'tt6047298', 'tt28231777', 'tt0089276',
    'tt10384744', 'tt1634003', 'tt0300270', 'tt8405810'],
  mexico: ['tt0245574', 'tt0245712', 'tt6155172', 'tt2378281', 'tt1692190', 'tt0405393', 'tt0457430'],
  espana: ['tt0457430', 'tt0464141', 'tt0256009', 'tt1189073', 'tt8291806', 'tt12618926', 'tt1242422', 'tt8228288', 'tt21909764'],
  colombia: ['tt15399372', 'tt6386748', 'tt11385336', 'tt0157154'],
};

const NOT = {};
/** « NOT tags : (…)» con los demás países, para la consulta de un país; '' si no es un país. */
export function onlyLand(key) {
  if (!WORDS[key]) return '';
  return (NOT[key] ||= ` NOT tags : (${[...Object.entries(WORDS).filter(([k]) => k !== key).flatMap(([, w]) => w), ...OTHERS].map((w) => `"${w}"`).join(' OR ')})`);
}

/** Las coproducciones de ese país que se pueden ver (películas). 1 lectura por id. */
export async function plusOf(db, key) {
  const ids = PLUS[key];
  if (!ids) return [];
  const { results = [] } = await db.prepare(`SELECT t.type AS type, t.id AS id, t.title AS title, t.year AS year, t.poster AS poster FROM json_each(?) j
    CROSS JOIN titles t ON t.type = 'movie' AND t.id = j.value WHERE t.ok = 1`).bind(JSON.stringify(ids)).all().catch(() => ({ results: [] }));
  return results;
}
