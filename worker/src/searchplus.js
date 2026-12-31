// La búsqueda como la de Netflix, o mejor (30-12, pedido del usuario: «dedícate a full… tanto en feed como en búsqueda»;
// 1.ª versión el 14-12). Sobre lo que ya hace /v1/search (índice, corrección, búsqueda en vivo, sagas en orden):
//  1) ENTIENDE LO QUE SE PIDE (`understand`): «series como Dark», «parecidas a Titanic», «terror de los 90», «mejores
//     comedias», «series coreanas nuevas», «películas cortas para niños», «estrenos»… Se responde con el índice de gustos en
//     memoria (gustos.js), no buscando esas palabras en los títulos.
//  2) BUSCA POR DE QUÉ TRATA (semantico.js): «la del barco que se hunde», «profesor que hace drogas». Entra cuando lo
//     escrito no es el nombre de un título (3 palabras o más, o el índice encontró poco).
//  3) CADA PERFIL VE LO SUYO PRIMERO: un tema («terror», «tom cruise») y los nombres que empiezan igual («ma…») van en el
//     orden de lo que más le gustaría a ese perfil (el mismo puntaje del inicio).
//  4) RELACIONADOS: tras un título que calza, los más parecidos (`rel: 1`; la app los deja al final). También si lo buscado
//     existe pero hoy no se puede ver: antes salía casi vacío.
// Consumo: el índice de gustos y el de significado, 1 subpetición a Pages cada 12 h por instancia; por búsqueda nueva de 3+
// palabras, 1–6 archivos de palabras (en memoria después); 1 consulta por clave primaria para los títulos que se agregan
// (REGLA 2); con perfil, 2–3 lecturas (equipo, perfil y estado; 10 min en memoria).
import { seasonList } from './fechas.js';
import { matchScore } from './live.js';
import { onlyTrusted, unreleased } from './verify.js';
import { tasteOf } from './recomienda.js';
import { COUNTRY_BITS, GENRE_BITS, hydrate, numOfKey, recIndex, scoreAll, similarTo, withFeatures } from './gustos.js';
import { meaningOf, prepare, semanticTop, topicSize } from './semantico.js';
import { toItems } from './daily.js';
import { deviceOf, profileFor, readState } from './familias.js';
import { normalize, STOP } from './text.js';

const REL_MAX = 14;
const IX_WAIT = 1100; // el índice de gustos no hace esperar más que esto (queda en memoria para la siguiente)

// ---------- Lo que le gustaría a quien busca ----------

// El puntaje de todo el catálogo para el perfil (o el equipo) que busca; sin perfil, lo mejor y más conocido
const scores = new Map(); // perfil → { at, p }
const NONE = { scored: [], movieShare: 0.5, kids: false, strength: 0, aff: () => 0 };
const plain = new WeakMap();
const general = (ix) => { let p = plain.get(ix); if (!p) plain.set(ix, (p = scoreAll(ix, NONE, new Set()).p)); return p; };
async function scoresFor(c, req, pid, ticket, ix) {
  if (!ix) return null;
  if (!pid) return general(ix);
  const dev = await deviceOf(c, req).catch(() => null);
  const prof = dev ? await profileFor(c, dev, pid, ticket).catch(() => null) : null;
  if (!prof || prof.locked) return general(ix);
  const hit = scores.get(prof.id);
  if (hit && Date.now() - hit.at < 10 * 60000 && hit.ix === ix) return hit.p;
  const { s } = await readState(c, prof.id).catch(() => ({ s: null }));
  const t = s ? tasteOf(withFeatures(ix, s)) : null;
  const p = t && t.strength >= 0.15 ? scoreAll(ix, t, new Set()).p : general(ix);
  if (scores.size > 40) scores.clear();
  scores.set(prof.id, { at: Date.now(), p, ix });
  return p;
}
const items = async (c, ix, list, disabled) => {
  const data = await hydrate(c, ix, list, { disabled, onlyTrusted, unreleased });
  return toItems(list.map((i) => data.get(i)).filter(Boolean));
};

// ---------- 1) Entender lo que se pide ----------

const W = (o) => { const m = new Map(); for (const [k, v] of Object.entries(o)) for (const w of v.split(' ')) m.set(w, k); return m; };
const GENRE_W = W({
  accion: 'accion', terror: 'terror horror miedo', comedia: 'comedia comedias graciosa graciosas graciosos risa reir reirse chistosa chistosas divertida divertidas humor',
  romance: 'romance romantica romanticas romantico romanticos amor', suspenso: 'suspenso suspense thriller thrillers', drama: 'drama dramas dramatica dramaticas',
  animadas: 'animada animadas animado animados animacion dibujos caricatura caricaturas', infantiles: 'infantil infantiles nino nina ninos ninas familiar familiares familia chicos',
  documentales: 'documental documentales', belicas: 'guerra belica belicas belico', western: 'western westerns vaqueros', misterio: 'misterio misterios',
  crimen: 'crimen crimenes policial policiales policiaca policiacas', fantasia: 'fantasia', aventura: 'aventura aventuras', musicales: 'musical musicales',
  historia: 'historica historicas historico historicos', scifi: 'cienciaficcion scifi', anime: 'anime animes', telenovela: 'telenovela telenovelas novela novelas teleserie teleseries', reality: 'reality realities',
});
const COUNTRY_W = W({
  mexico: 'mexicana mexicanas mexicano mexicanos', corea: 'coreana coreanas coreano coreanos dorama doramas kdrama kdramas', japon: 'japonesa japonesas japones japoneses',
  turquia: 'turca turcas turco turcos', espana: 'espanola espanolas espanoles', colombia: 'colombiana colombianas colombiano', argentina: 'argentina argentinas argentino argentinos',
  chile: 'chilena chilenas chileno chilenos', india: 'hindu hindues bollywood',
});
const MOVIE_W = new Set('cine pelicula peliculas peli pelis film films movie movies'.split(' '));
const SERIES_W = new Set('serie series miniserie miniseries'.split(' '));
const FILL = new Set('de del la las el los lo un una unos unas y e o en con para ver que sean sea muy mas algo buenisima hoy noche tarde esta este mi mis por favor quiero busco dame ponme todas todos ano anos decada epoca'.split(' '));
const BEST_W = new Set('mejor mejores top buena buenas bueno buenos recomendada recomendadas recomendacion recomendaciones imperdible imperdibles aclamada aclamadas premiada premiadas excelentes'.split(' '));
const NEW_W = new Set('nueva nuevas nuevo nuevos reciente recientes ultima ultimas ultimos estreno estrenos actuales'.split(' '));
const OLD_W = new Set('antigua antiguas antiguo antiguos vieja viejas viejos viejitas clasica clasicas clasico clasicos'.split(' '));
const SHORT_W = new Set('corta cortas cortita cortitas'.split(' '));
const TENS = { cincuenteras: 1950, sesenteras: 1960, setentera: 1970, setenteras: 1970, ochentera: 1980, ochenteras: 1980, ochentero: 1980, noventera: 1990, noventeras: 1990, noventero: 1990 };
const LIKE_RE = /^(?:(?:ver |busco |quiero |algo |alguna? |unas? |una? )*)(peliculas?|pelis?|series?|algo|titulos?)?\s*(?:que sean? )?(?:muy )?(?:parecid[oa]s? a|similar(?:es)? a|del? estilo (?:de|a)|estilo|tipo|como|(?:que )?se parezcan? a|si me gusto)\s+(?:la (?:serie|pelicula) (?:de )?)?(.+)$/;

// «asesinos en serie»: ahí «serie» no es una serie
const IN_SERIES = /\b(\w+(?:es)?) en serie\b/g;

// Las palabras de un pedido: tipo, géneros, países, años, orden… y las que sobran (`extra`)
const plainText = (q) => normalize(q).replace(/\bciencia ficcion\b/g, 'cienciaficcion').replace(/\bk drama/g, 'kdrama').replace(IN_SERIES, '$1');
function parse(text) {
  const f = { genres: [], countries: [], type: null, from: 0, to: 0, sort: null, short: false };
  const extra = [];
  let mods = 0;
  let rest = ` ${text} `
    .replace(/ (?:de |en )?(?:los |las |anos |decada (?:de )?(?:los )?)+(19|20)?(\d)0s? /, (_, c, d) => { mods++; f.from = c ? Number(`${c}${d}0`) : Number(d) >= 3 ? 1900 + d * 10 : 2000 + d * 10; f.to = f.from + 9; return ' '; })
    .replace(/ (\d)0s /, (_, d) => { mods++; f.from = Number(d) >= 3 ? 1900 + d * 10 : 2000 + d * 10; f.to = f.from + 9; return ' '; });
  for (const w of rest.trim().split(' ').filter(Boolean)) {
    if (MOVIE_W.has(w)) f.type = 'movie';
    else if (SERIES_W.has(w)) f.type = 'series';
    else if (GENRE_W.has(w)) { const k = GENRE_W.get(w); if (!f.genres.includes(k)) f.genres.push(k); if (/^teleserie/.test(w)) f.type ||= 'series'; } else if (COUNTRY_W.has(w)) { const k = COUNTRY_W.get(w); if (!f.countries.includes(k)) f.countries.push(k); if (/^(dorama|kdrama)/.test(w)) f.type ||= 'series'; } else if (BEST_W.has(w)) { f.sort = 'best'; mods++; } else if (NEW_W.has(w)) { f.sort = 'new'; mods++; } else if (OLD_W.has(w)) { f.to = f.to || 1989; mods++; } else if (SHORT_W.has(w)) { f.short = true; mods++; } else if (TENS[w]) { f.from = TENS[w]; f.to = f.from + 9; mods++; } else if (/^(19[2-9]\d|20[0-3]\d)$/.test(w) && !f.from) { f.from = f.to = Number(w); mods++; } else if (!FILL.has(w)) extra.push(w); // una palabra que no se conoce: un título, una persona o de qué trata
  }
  return { f, mods, extra };
}
// Pedidos que son una fila ya hecha (daily.js, mas.js)
// «fecha:»: una lista de fechas.js
const ASK_ROW = [[/\b(anos? (nuevo|viejo)|fin de ano|nochevieja)\b/, 'fecha:medianoche'], [/\b(semana santa|pascua)\b/, 'fecha:santa'], [/\b(peliculas?|pelis?|series?|cine) (cristian|evangelic)[ao]s?\b|\bevangelic[ao]s?\b/, 'fecha:fe'], [/\bdia de (la mama|la madre|las madres)\b/, 'fecha:mama'], [/\bdia del? (papa|padre|los padres)\b/, 'fecha:papa'], [/\b(oscars|(ganador\w*|premi\w*|mejor pelicula)\b.*\boscar|oscar a (la )?mejor pelicula)\b/, 'oscar'], [/\b(hechos|historias?|casos?) (de la vida )?real(es)?\b/, 'biograficas']];

// null = es un nombre o una descripción (sigue la búsqueda de siempre)
export function understand(q) {
  const text = plainText(q);
  const like = LIKE_RE.exec(text);
  if (like && like[2].length >= 2 && (like[1] || /parecid|similar|estilo|parezca|gusto|^(?:algo|alguna?|una?|unas) .*(?:tipo|como) /.test(text))) {
    return { like: like[2], type: like[1] ? (/^peli/.test(like[1]) ? 'movie' : /^serie/.test(like[1]) ? 'series' : null) : null };
  }
  const { f, mods, extra } = parse(text);
  f.row = ASK_ROW.find(([re]) => re.test(text))?.[1] || null;
  if (f.row) return { facets: { ...f, sort: null }, text };
  if (extra.length) return null;
  const kinds = f.genres.length + f.countries.length;
  // «terror», «guerra», «películas de guerra», «series turcas», «comedia romántica»: un género o un país basta («familia» no)
  if ((!mods && (!kinds || /^famili/.test(text))) || (!kinds && !f.type && !f.sort && !f.from && !f.to)) return null;
  return { facets: f, text };
}

// Responde lo entendido: { results, label } o null (no se pudo: sigue la búsqueda de siempre)
export async function answer(c, req, u, { pid, ticket, disabled, search, limit = 40 }) {
  const ix = await recIndex(c, 1500);
  if (!ix) return null;
  const P = await scoresFor(c, req, pid, ticket, ix);
  if (u.like) {
    const found = (await search(u.like)).results || [];
    const hit = found.find((r) => /^tt/.test(r.id) && matchScore([u.like], r.title) >= 80 || String(r._names || '').split(' | ').some((n) => matchScore([u.like], n) >= 92));
    const i = hit && ix.pos.get(numOfKey(`${hit.type}:${hit.id}`));
    if (i == null) return null;
    const want = u.type || null;
    let near = similarTo(ix, i).map(([j, w]) => ({ j, v: 1.1 * w + 0.25 * Math.max(0, P[j]) }));
    if (want) { const bit = want === 'series' ? 1 : 0; const same = near.filter((x) => (ix.ids[x.j] & 1) === bit); near = same.length >= 8 ? same : [...same, ...near.filter((x) => !same.includes(x))]; }
    const list = near.sort((a, b) => b.v - a.v).map((x) => x.j);
    const out = await items(c, ix, [i, ...list], disabled);
    return out.length >= 4 ? { results: out.slice(0, limit) } : null;
  }
  const f = u.facets;
  const gm = f.genres.reduce((m, k) => m | (1 << GENRE_BITS[k]), 0), cm = f.countries.reduce((m, k) => m | (1 << COUNTRY_BITS[k]), 0);
  const y0 = f.from ? f.from - 1880 : 1, y1 = f.to ? f.to - 1880 : 255;
  const Y = new Date().getFullYear() - 1880;
  const byDate = f.row?.startsWith('fecha:') ? new Map(seasonList(f.row.slice(6)).map(([type, id], n) => [ix.pos.get(numOfKey(`${type}:${id}`)), n])) : null;
  if (byDate) { f.from = f.to = f.short = null; f.genres = []; f.countries = []; }
  const row = f.row && !byDate ? ix.themeAt.get(f.row) : null;
  if (f.row && !byDate && (row == null || f.type === 'series')) return null;
  const inRow = byDate || (row == null ? null : new Set(ix.flat.subarray(ix.off[row], ix.off[row + 1])));
  const anim = 1 << GENRE_BITS.animadas;
  const fits = (gm) => {
    const list = [];
    for (let i = 0; i < ix.n; i++) {
      if (P[i] <= -1 && !(ix.flags[i] & 1)) continue;
      if (inRow && !inRow.has(i)) continue;
      if (f.type && (ix.ids[i] & 1) !== (f.type === 'series' ? 1 : 0)) continue;
      if ((ix.g[i] & gm) !== gm || (cm && !(ix.co[i] & cm))) continue;
      if (!ix.yr[i] || ix.yr[i] < y0 || ix.yr[i] > y1) continue;
      if (f.short && !(ix.mins[i] >= 30 && ix.mins[i] <= 47)) continue;
      // «comedias de los 90» son de imagen real: los dibujos tienen su palabra
      if (gm && !(gm & (anim | (1 << GENRE_BITS.infantiles) | (1 << GENRE_BITS.anime) | (1 << GENRE_BITS.fantasia))) && ix.g[i] & anim) continue;
      list.push(i);
    }
    return list;
  };
  let list = fits(gm);
  // «Novela turca»: si con el género casi no hay, vale lo de ese país
  if (list.length < 10 && gm && cm) { const s = new Set(list); list = [...list, ...fits(0).filter((i) => !s.has(i))]; }
  // Entre los que cumplen, los que de verdad tratan de eso: «comedia romántica» no es Forrest Gump aunque lleve las dos etiquetas
  const near = f.genres.length ? await Promise.race([meaningOf(c, u.text || ''), new Promise((r) => setTimeout(r, IX_WAIT, null))]).catch(() => null) : null;
  const on = near ? new Map(list.map((i) => [i, near(ix.ids[i])])) : null;
  const fit = (i) => (on ? 0.7 * on.get(i) : 0);
  // Una comedia que es solo comedia antes que un drama con algo de comedia
  const pure = (i) => { let n = 0; for (let m = ix.g[i]; m; m &= m - 1) n++; return (gm ? -0.035 * Math.max(0, n - f.genres.length) : 0) + (land?.has(i) ? 0.5 : 0); };
  // «Películas chilenas»: primero las que son solo de ahí (paises.js), no una filmada allá con estrellas de afuera
  const landOf = f.countries.length === 1 && f.type !== 'series' ? ix.themeAt.get(`${{ mexico: 'mexicanas', corea: 'coreanas', japon: 'japonesas', espana: 'espanolas', colombia: 'colombianas', argentina: 'argentinas', chile: 'chilenas', india: 'indias' }[f.countries[0]]}`) : null;
  const land = landOf == null ? null : new Set(ix.flat.subarray(ix.off[landOf], ix.off[landOf + 1]));
  const val = byDate ? (i) => P[i] - 0.06 * byDate.get(i) // las más propias de la fecha primero
    : f.sort === 'best' ? (i) => pure(i) + 0.6 * fit(i) + ix.qual[i] / 255 + 0.12 * Math.max(0, P[i]) + 0.12 * (ix.votes[i] / 255)
    : f.sort === 'new' ? (i) => fit(i) - 0.22 * Math.max(0, Y - ix.yr[i]) + 0.8 * P[i] + 0.25 * (ix.votes[i] / 255)
      : (i) => pure(i) + fit(i) + P[i] + 0.3 * (ix.votes[i] / 255);
  list.sort((a, b) => val(b) - val(a));
  const out = await items(c, ix, list.slice(0, limit + 12), disabled);
  return out.length >= 3 ? { results: out.slice(0, limit) } : null;
}

// ---------- 2) Por de qué trata ----------

// «Documentales de animales», «comedias con perros», «película coreana de zombies», «terror de payasos de los 80»: un género
// adelante (o un país, o una década) y de qué trata. Devuelve si un título cumple eso, o null si no se pidió así («una niña
// poseída» no pide películas de niños: el género tiene que ir primero)
const NOT_LEAD = /^(nin|famil|chico|amor|crimen|guerra|miedo|risa|reir|divertid|gracios|chistos|humor|aventura|misterio|histori|fantasia)/;
function lead(ix, q) {
  const text = plainText(q), { f, extra } = parse(text), words = text.split(' ').filter((w) => !FILL.has(w) && !MOVIE_W.has(w) && !SERIES_W.has(w));
  if (!extra.length) return null;
  let gm = 0;
  for (const w of words.slice(0, 2)) { if (!GENRE_W.has(w) || (!gm && NOT_LEAD.test(w))) break; gm |= 1 << GENRE_BITS[GENRE_W.get(w)]; }
  const cm = words.length <= 5 ? f.countries.reduce((m, k) => m | (1 << COUNTRY_BITS[k]), 0) : 0;
  if (!gm && !cm && !f.from) return null;
  const y0 = f.from ? f.from - 1880 : 0, y1 = f.from && f.to ? f.to - 1880 : 255;
  return (i) => (ix.g[i] & gm) === gm && (!cm || ix.co[i] & cm) && ix.yr[i] >= y0 && ix.yr[i] <= y1;
}

const content = (q) => normalize(q).split(' ').filter((w) => w.length > 1 && !STOP.has(w));
// ¿Vale la pena buscar por significado? (el resultado se usa solo si ningún título se llama así)
export const wantsMeaning = (q) => content(q).length >= 2 && normalize(q).split(' ').length >= 3;
// «la del…», «esa donde…», «película de…»: palabras de más que no dicen de qué trata
const about = (q0) => {
  const q = normalize(q0).replace(IN_SERIES, '$1 seriales');
  const text = q.replace(/^(?:(?:la|el|una|un|unas|unos|esa|ese|esta|quiero|busco|ver)\s+)*(?:peliculas?|pelis?|series?|una|esa)?\s*(?:sobre|de|del|donde|en que|en la que|en el que|que|acerca de|trata de)?\s+/, '');
  return content(text).length ? text : q;
};
// Lo que necesita (archivos del índice y lo escrito, leído) se pide a la vez que lo demás; el cálculo, solo si hace falta
export const readyMeaning = (c, q) => prepare(c, about(q));
export function meaning(c, q, type, opts = {}) {
  const words = normalize(q).replace(IN_SERIES, '$1').split(' ');
  const kind = type || (words.some((w) => SERIES_W.has(w)) ? 'series' : words.some((w) => MOVIE_W.has(w)) ? 'movie' : undefined);
  return semanticTop(c, about(q), { type: kind, limit: 120, ...opts });
}

// Junta lo encontrado por nombre con lo encontrado por significado. Si algún título se llama así, no cambia nada
export async function withMeaning(c, queries, results, topOf, disabled) {
  const qs = queries.filter(Boolean);
  const nameOf = (r) => Math.max(0, ...[r.title, ...(r._names ? String(r._names).split(' | ') : [])].filter(Boolean).map((n) => matchScore(qs, n)));
  const s = results.map(nameOf);
  if (s.some((x) => x >= 78)) return results;
  const top = await topOf();
  if (!top?.length) return results;
  const ix = await recIndex(c, IX_WAIT);
  if (!ix) return results;
  // Lo que calza de verdad: ni muy lejos del que mejor calza ni casi nada (medido: los buenos tienen 0,31 o más)
  const cut = Math.max(0.27, 0.45 * Math.max(...top.map((x) => x.m0 ?? x.m)));
  let list = top.filter((x) => x.m >= cut).map((x) => ix.pos.get(x.num)).filter((i) => i != null);
  if (!list.length) return results;
  const own = lead(ix, qs[0]), yes = own ? list.filter(own) : [];
  if (yes.length >= 4) { const s2 = new Set(yes); list = [...yes, ...list.filter((i) => !s2.has(i)).slice(0, yes.length >= 12 ? 0 : 12)]; results = results.filter((r) => { const i = ix.pos.get(numOfKey(`${r.type}:${r.id}`)); return i == null || own(i); }); s.length = 0; s.push(...results.map(nameOf)); }
  list = list.slice(0, 40);
  const found = await items(c, ix, list, disabled);
  const seen = new Set();
  const out = [];
  const put = (r) => { const k = `${r.type}:${r.id}`; if (!seen.has(k)) { seen.add(k); out.push(r); } };
  results.forEach((r, i) => s[i] >= 60 && put(r)); // tiene todas las palabras en el nombre
  found.forEach(put);
  results.forEach(put);
  return out;
}

// Un TEMA («zombies», «navidad», «viajes en el tiempo»): lo que se llama así y lo que trata de eso, juntos y en orden de lo
// que más calza y es más conocido (antes «zombies» traía solo los que llevan esa palabra en el nombre). null = no es un tema
export async function byTopic(c, req, pid, ticket, queries, results, disabled, type) {
  const qs = queries.filter(Boolean);
  if (normalize(qs[0]).split(' ').some((w) => GENRE_W.has(w)) || !(await topicSize(c, qs[0]))) return null; // un género va por sus etiquetas
  // En un tema calzar bien basta: entre «Mafia S.A.» y El Padrino manda lo conocido
  const top = await meaning(c, qs[0], type, { known: 0.85, cap: 0.6, limit: 60 });
  const ix = await recIndex(c, IX_WAIT);
  if (!ix || !top?.length) return null;
  const P = await scoresFor(c, req, pid, ticket, ix);
  const nameOf = (r) => Math.max(0, ...[r.title, ...(r._names ? String(r._names).split(' | ') : [])].filter(Boolean).map((n) => matchScore(qs, n)));
  const cut = Math.max(0.3, 0.5 * Math.max(...top.map((x) => x.m0 ?? x.m)));
  const by = new Map(top.filter((x) => x.m >= cut).map((x) => [x.num, x.s]));
  const have = new Set(results.map((r) => numOfKey(`${r.type}:${r.id}`)));
  const more = await items(c, ix, [...by.keys()].filter((n) => !have.has(n)).map((n) => ix.pos.get(n)).filter((i) => i != null), disabled);
  const value = (r) => {
    const num = numOfKey(`${r.type}:${r.id}`), i = ix.pos.get(num), name = nameOf(r);
    return (by.get(num) ?? (name >= 60 ? 0.35 : 0) + 0.85 * (i == null ? 0 : ix.votes[i] / 255)) + (name >= 100 ? 0.6 : name >= 78 ? 0.08 : 0) + (i == null || !pid ? 0 : 0.3 * Math.max(-0.2, P[i]));
  };
  const keep = results.filter((r) => nameOf(r) >= 60 || by.has(numOfKey(`${r.type}:${r.id}`)));
  const list = [...keep, ...more].map((r) => ({ r, v: value(r) })).sort((a, b) => b.v - a.v).map((x) => x.r);
  return list.length >= 6 ? list : null;
}

// ---------- 3) y 4) Orden de quien busca y relacionados ----------

export async function personalOrder(c, req, pid, ticket, results, queries, topical) {
  if (!results?.length) return results;
  const ix = await recIndex(c, IX_WAIT);
  const P = await scoresFor(c, req, pid, ticket, ix);
  const qs = (queries || []).filter(Boolean);
  const nq = normalize(qs[0] || '');
  const nameOf = (r) => Math.max(0, ...[r.title, ...(r._names ? String(r._names).split(' | ') : [])].filter(Boolean).map((n) => matchScore(qs, n)));
  const pOf = (r) => { const i = ix?.pos.get(numOfKey(`${r.type}:${r.id}`)); return i == null || !P ? null : Math.max(P[i], -0.3); };
  if (topical) {
    // Un tema o una persona: lo que se llama así, primero; lo demás, lo que más le gustaría (y es conocido)
    const head = results.filter((r) => nameOf(r) >= 60), rest = results.filter((r) => !head.includes(r));
    if (!P) return results;
    // «terror»: las etiquetas de Wikidata traen de más (Gravedad, Terminator); lo que no es de ese género va detrás
    const gm = [...new Set(normalize(qs[0]).replace(/ciencia ficcion/g, 'cienciaficcion').split(' ').map((w) => GENRE_W.get(w)).filter(Boolean))].reduce((m, k) => m | (1 << GENRE_BITS[k]), 0);
    const off = (r) => { const i = gm && ix.pos.get(numOfKey(`${r.type}:${r.id}`)); return gm && i != null && ix.g[i] && (ix.g[i] & gm) !== gm ? 12 : 0; };
    const v = rest.map((r, i) => { const p = pOf(r); return { r, v: i * 0.35 - (p != null ? 14 * p : 2) + off(r) }; });
    return [...head, ...v.sort((a, b) => a.v - b.v).map((x) => x.r)];
  }
  // Varios que se llaman justo así («Hasta el último hombre», «Batman»): primero el más conocido
  if (ix && results.length > 1) {
    const votesOf = (r) => { const i = ix.pos.get(numOfKey(`${r.type}:${r.id}`)); return i == null ? 0 : ix.votes[i]; };
    const same = results.slice(0, 12).filter((r) => nameOf(r) >= 100);
    if (same.length > 1) results = [...same.sort((a, b) => votesOf(b) - votesOf(a)), ...results.filter((r) => !same.includes(r))];
  }
  // Se está escribiendo un nombre («ma», «har», «spi»): entre los que empiezan así, el que más probablemente busca
  if (P && nq.length >= 1 && nq.length <= 5) {
    const starts = results.filter((r) => { const x = nameOf(r); return x >= 90 && x < 100; });
    if (starts.length > 2) {
      const order = new Map(starts.map((r, i) => { const j = ix.pos.get(numOfKey(`${r.type}:${r.id}`)); return [r, 0.02 * i - (j == null ? 0 : 0.55 * Math.max(-0.2, P[j]) + 0.9 * (ix.votes[j] / 255))]; }));
      const sorted = [...starts].sort((a, b) => order.get(a) - order.get(b));
      let k = 0;
      return results.map((r) => (order.has(r) ? sorted[k++] : r));
    }
  }
  // «breaking»: si nada se llama justo así y uno de los que empiezan igual es mucho más conocido, ese va primero
  if (ix && nq.length > 5 && results.length > 1) {
    const votesOf = (r) => { const i = ix.pos.get(numOfKey(`${r.type}:${r.id}`)); return i == null ? 0 : ix.votes[i]; };
    const same = results.slice(0, 12).filter((r) => { const x = nameOf(r); return x >= 90 && x < 100; });
    const best = same.reduce((a, r) => (!a || votesOf(r) > votesOf(a) ? r : a), null);
    if (best && best !== results[0] && nameOf(results[0]) < 100 && votesOf(best) > votesOf(results[0]) + 24) return [best, ...results.filter((r) => r !== best)];
  }
  return results;
}

// Después de un título que calza (o que existe pero hoy no se puede ver: `hidden`), los más parecidos
export async function relatedTail(c, queries, results, disabled, hidden = null) {
  const q = (queries || []).filter(Boolean);
  const nq = normalize(q[0] || '');
  if (nq.length < 4) return results;
  const strong = (r) => Math.max(0, ...[r.title, ...(r._names ? String(r._names).split(' | ') : [])].filter(Boolean).map((n) => matchScore(q, n))) >= (nq.length >= 6 ? 80 : 90);
  const src = results.length && /^tt\d+$/.test(results[0].id || '') && strong(results[0]) ? results[0] : (hidden || []).find((r) => /^tt\d+$/.test(r.id || '') && strong(r));
  if (!src) return results;
  const ix = await recIndex(c, IX_WAIT);
  const i = ix?.pos.get(numOfKey(`${src.type}:${src.id}`));
  if (i == null) return results;
  const have = new Set(results.map((r) => `${r.type}:${r.id}`));
  const more = (await items(c, ix, similarTo(ix, i).map(([j]) => j), disabled)).filter((r) => !have.has(`${r.type}:${r.id}`));
  return [...results, ...more.slice(0, REL_MAX).map((r) => ({ ...r, rel: 1 }))];
}
