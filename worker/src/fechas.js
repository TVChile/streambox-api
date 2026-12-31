// FILAS DE CADA FECHA (31-12, el usuario: «ya es 31 y no hay recomendaciones para este año viejo y un nuevo año»). Solo estaba
// Navidad, todo diciembre. Ahora un calendario: cada celebración tiene sus días y sus filas, y van arriba en el inicio de todos
// (daily.js) y de cada perfil (recomienda.js, ordenadas a su gusto). Una fecha nueva: agregarla a `seasons`.
// Una fila sale de una lista elegida a mano (ids de IMDb; con una s al final si es serie), de un tema que ya existe
// (`theme`, daily.js y mas.js) o de un año (`year`). Solo entra lo que se puede ver (REGLA 2).
// Consumo: 1 consulta por fila, una vez al día para todos (va dentro de lo guardado del día).
const IDS = {
  medianoche: `tt1598822 tt0098635 tt0243155 tt0108160 tt0069113 tt0409182 tt0146675 tt0097428 tt1000774 tt0086465 tt0053604
    tt0114924 tt2194499 tt9866072 tt0457939 tt0276751 tt0109830 tt0123099 tt15553258 tt0114558 tt0113101 tt5884796
    tt0313737 tt8075260 tt0015864 tt0475293 tt0137494 tt0294870 tt0043014 tt0093818 tt0398712 tt27218960 tt2402927
    tt0317198 tt0050105 tt0105130 tt0100140`,
  vidanueva: `tt0879870 tt0359950 tt1068680 tt2305051 tt0758758 tt0454921 tt0107048 tt0111161 tt1675434 tt2948372 tt0075148
    tt0119217 tt0097165 tt0328589 tt0825232 tt0250494 tt1135503 tt2883512 tt0458352 tt0195685 tt1045658 tt0449059
    tt1049413 tt2361509 tt1980929 tt6966692 tt9770150 tt3783958 tt2096673 tt0118799 tt0337563 tt0389860 tt0319061
    tt0105417 tt0249462 tt2446980 tt1010048 tt10366460 tt0878804 tt4846340 tt0463998 tt0129290 tt0315327 tt0343660
    tt0120382 tt0218967 tt2543472 tt1057500 tt27503384 tt7405458`,
  fiesta: `tt1119646 tt1411697 tt1636826 tt0795421 tt6911608 tt0829482 tt1478338 tt0077631 tt0076666 tt0092890 tt0087277
    tt1727824 tt1232829 tt2294449 tt0091042 tt0163651 tt1605630 tt3564472 tt2004420 tt0110475 tt0381707 tt0377092
    tt1981677 tt3704428 tt0427327 tt0396269 tt0302886 tt1204975 tt4651520 tt4799050 tt1245492 tt0085549 tt3470600
    tt6467266 tt6587640 tt1343092 tt0203009 tt1279935 tt2531344 tt1618434 tt2704998 tt1375670 tt2191701 tt1336608
    tt0332379 tt0080455 tt0120094 tt11378946 tt14205554`,
  santa: `tt0335345 tt0052618 tt2638144 tt0049833 tt0120794 tt0055047 tt0059245 tt3231054 tt0046247 tt0055774 tt7388562
    tt5360996 tt1528100 tt1959490 tt0070239 tt3210686 tt0264734 tt7967302 tt32084246 tt0095497 tt0054331 tt0060164
    tt0041838 tt2872518 tt6113488 tt1929263 tt4257926 tt8404614 tt0091530 tt0490215 tt5622316s tt15678738 tt0762121`,
  fe: `tt3832914 tt1129423 tt1630036 tt0805526 tt8186318 tt26731216 tt6450186 tt2528814 tt4824308 tt6652708 tt14578032
    tt7083526 tt10098448 tt2119532 tt1596346 tt4996328 tt4056738 tt4587656 tt0120794 tt7967302 tt7599146 tt0082158
    tt0363771 tt0052618 tt2638144 tt0049833 tt1462054 tt4183692 tt11388278 tt7084386 tt13929998 tt6951892 tt7388562
    tt3231054 tt1002563 tt15678738 tt0264734 tt2872518 tt6113488 tt1929263 tt4257926 tt0335345 tt3210686 tt9779516
    tt1230168 tt1809398 tt23638614 tt16374352 tt11365186 tt20864704 tt11729298 tt2467046 tt2347285 tt0060164
    tt0059245 tt26237514 tt33235979 tt13848804 tt0281358 tt5622316s tt30955673s tt33992125s tt34888646 tt31589872s`, // cine cristiano
  mama: `tt0795421 tt0322330 tt31956415 tt0120686 tt1217209 tt8097030 tt4925292 tt3170832 tt0878804 tt6710474 tt0086425
    tt3281548 tt0110367 tt4651520 tt0195685 tt0033563 tt0120855 tt2096673 tt5610554 tt6155172 tt2378281 tt11161474
    tt5580036 tt0824747 tt0317705 tt2953050 tt0100140 tt0275847 tt11655566 tt2380307 tt0107614 tt0109830 tt2543472
    tt0259446 tt14905854 tt0369735 tt0490084 tt4180560 tt0238784s tt3566726s tt10813940s`,
  papa: `tt0266543 tt0454921 tt0118799 tt0319061 tt0936501 tt0110357 tt0107614 tt0349205 tt0101862 tt0816692 tt0277027
    tt1323594 tt0079417 tt0068646 tt0212338 tt0317303 tt0119528 tt0116705 tt0097523 tt0433035 tt0477347 tt0481499
    tt0113198 tt0142342 tt3553976 tt2194499 tt4733624 tt2378281 tt0251160 tt9620288 tt7979580 tt7146812 tt0098067
    tt0094137 tt0389860 tt0097351 tt0097576 tt0257044 tt0075148 tt5700672 tt8111088s tt0092359s`,
};
export const seasonList = (k) => IDS[k].split(/\s+/).map((x) => (x.endsWith('s') ? ['series', x.slice(0, -1)] : ['movie', x]));

// Domingo de Pascua (algoritmo de Meeus)
export function easter(y) {
  const a = y % 19, b = Math.floor(y / 100), c = y % 100, d = b >> 2, e = b % 4, g = Math.floor((8 * b + 13) / 25), h = (19 * a + b - d - g + 15) % 30, i = c >> 2, k = c % 4;
  const l = (32 + 2 * e + 2 * i - h - k) % 7, m = Math.floor((a + 11 * h + 22 * l) / 451), n = h + l - 7 * m + 114;
  return Date.UTC(y, Math.floor(n / 31) - 1, (n % 31) + 1);
}
// El n.º domingo de un mes (1 = enero)
const sunday = (y, month, n) => { const first = Date.UTC(y, month - 1, 1); return first + (((7 - new Date(first).getUTCDay()) % 7) + 7 * (n - 1)) * 864e5; };

/** Las filas de fecha de un día (AAAA-MM-DD de Chile), la más importante primero: [{ id, title, ids? | theme? | year? }] */
export function seasons(day) {
  const [y, m, d] = day.split('-').map(Number), md = m * 100 + d, t = Date.UTC(y, m - 1, d);
  const near = (at, before, after = 0) => t >= at - before * 864e5 && t <= at + after * 864e5;
  const out = [];
  // Fin de año: del 26 de diciembre al 10 de enero
  if (md >= 1226 || md <= 103) out.push({ id: 'medianoche', title: md === 1231 ? 'Para esperar las 12' : md >= 1226 ? 'Para despedir el año' : `¡Feliz ${y}!`, ids: seasonList('medianoche') });
  if (md >= 1226 || md <= 110) out.push({ id: 'lomejor', title: `Lo mejor de ${m === 12 ? y : y - 1}`, year: m === 12 ? y : y - 1 });
  if (md >= 1230 || md <= 101) out.push({ id: 'fiesta', title: 'Para prender la fiesta', ids: seasonList('fiesta') });
  if (md >= 1231 || md <= 110) out.push({ id: 'vidanueva', title: 'Año nuevo, vida nueva', ids: seasonList('vidanueva') });
  if (md >= 207 && md <= 214) out.push({ id: 'sanvalentin', title: 'Para San Valentín', theme: 'romance' });
  if (near(easter(y), 7)) out.push({ id: 'santa', title: 'Para Semana Santa', ids: seasonList('santa') });
  if (near(sunday(y, 5, 2), 6)) out.push({ id: 'mama', title: 'Para ver con mamá', ids: seasonList('mama') });
  if (near(sunday(y, 6, 3), 6)) out.push({ id: 'papa', title: 'Para ver con papá', ids: seasonList('papa') });
  if (near(sunday(y, 8, 2), 6)) out.push({ id: 'nino', title: 'Para celebrar el Día del Niño', theme: 'infantiles' });
  if (md >= 911 && md <= 920) out.push({ id: 'patrias', title: 'Fiestas Patrias: hecho en Chile', theme: 'chilenas' }, { id: 'patrias-series', title: 'Series chilenas para el 18', theme: 's-chilenas' });
  // 31 de octubre, feriado de las iglesias evangélicas (se corre hasta 3 días). Halloween no: pedido del usuario (31-12)
  if (md >= 1025 && md <= 1102) out.push({ id: 'fe', title: 'Día de las Iglesias Evangélicas', ids: seasonList('fe') });
  return out;
}
