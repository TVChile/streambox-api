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
  oscar: 'oscar', // no es un país: la fila «Ganadoras del Óscar» sale solo de su lista (PLUS)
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
  // Ganadoras del Óscar a mejor película y a mejor película animada (Wikidata, P166 = Q102427 y Q106800; 30-12)
  oscar: `tt0018578 tt0019729 tt0020629 tt0021746 tt0022958 tt0023876 tt0025316 tt0026752 tt0027698 tt0029146 tt0030993 tt0031381 tt0032976 tt0033729 tt0034583
    tt0035093 tt0036868 tt0036872 tt0037884 tt0039416 tt0040416 tt0041113 tt0042192 tt0043278 tt0044672 tt0045793 tt0047296 tt0048356 tt0048960 tt0050212
    tt0051658 tt0052618 tt0053604 tt0055614 tt0056172 tt0057590 tt0058385 tt0059742 tt0060665 tt0061811 tt0063385 tt0064665 tt0066206 tt0067116 tt0068646
    tt0070735 tt0071562 tt0073486 tt0075148 tt0075686 tt0077416 tt0079417 tt0081283 tt0082158 tt0083987 tt0086425 tt0086879 tt0089755 tt0091763 tt0093389
    tt0095953 tt0097239 tt0099348 tt0102926 tt0105695 tt0108052 tt0109830 tt0112573 tt0116209 tt0120338 tt0126029 tt0138097 tt0167260 tt0169547 tt0172495
    tt0245429 tt0266543 tt0268978 tt0299658 tt0312004 tt0317705 tt0366548 tt0375679 tt0382932 tt0405159 tt0407887 tt0435761 tt0477348 tt0887912 tt0910970
    tt1010048 tt1024648 tt10366460 tt1049413 tt1192628 tt1217209 tt14205554 tt1488589 tt1504320 tt15398776 tt1655442 tt1895587 tt1979376 tt2024544
    tt2096673 tt2245084 tt2294629 tt2380307 tt2562232 tt28607951 tt2948356 tt2948372 tt2953050 tt30144839 tt4633694 tt4772188 tt4975722 tt5580390
    tt6587046 tt6710474 tt6751668 tt6966692 tt9770150`.split(/\s+/),
};
/** Los ids fijos de un tema (coproducciones de un país, ganadoras del Óscar). */
export const plusIds = (theme) => PLUS[LAND[theme]] || [];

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
