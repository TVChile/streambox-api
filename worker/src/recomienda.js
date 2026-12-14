// El algoritmo de cada perfil, como Netflix (14-12, pedido del usuario: «que sea como el de Netflix, muy potente»;
// sin preguntas al crear el perfil y sin botones de me gusta / no me gusta). Explicado paso a paso en PERFILES.md.
//
// 1) QUÉ APRENDE (solo mirando lo que hace cada perfil, guardado en familias.js → hist):
//    - Películas: terminada (≥ 85 %) = le gustó mucho; más de la mitad = le gustó; dejada al poco rato = no le gustó.
//    - Series: cada capítulo terminado suma (más capítulos, más gusto); un capítulo empezado y abandonado = no le gustó.
//    - Quitar algo de «Continuar viendo» habiendo visto poco = no le interesa. Mi lista = le interesa.
//    - Lo que busca («terror», «dorama»…) suma a ese tema.
//    - Todo pesa menos con el tiempo (lo de hace 2 meses vale la mitad): los gustos cambian.
// 2) GUSTOS: con lo anterior arma cuánto le gusta cada género, país (cine coreano, series turcas…), persona (director o
//    actor que aparece en 2+ títulos que le gustaron) y si prefiere películas o series.
// 3) CANDIDATOS: (a) las sugerencias de cada título que le gustó (TMDB: lo que ve la gente que vio ese título; el
//    filtrado colaborativo de millones de personas que nosotros no tenemos), sumando cuando varios títulos sugieren lo
//    mismo; (b) lo más popular de sus géneros y países; (c) lo de su persona favorita; (d) estrenos de sus géneros;
//    (e) un poco de lo popular del día, para descubrir.
// 4) ORDEN: puntaje por todo lo anterior, sin lo ya visto ni lo descartado, con variedad (no 10 seguidas de lo mismo) y
//    ~1 de cada 5 algo distinto para descubrir (cambia cada día).
// 5) RESULTADO: portada (Destacados) para ese perfil, filas «Elegidos para ti», «Porque viste…», «Sigue la saga»,
//    «Nuevos para ti», «Más de <persona>», «Volver a ver», «Porque agregaste … a Mi lista»; las filas de siempre en otro
//    orden (sus temas arriba) y dentro de cada fila lo suyo primero y lo ya visto al final.
// Perfil sin historial (o casi): el inicio de siempre, y se va acomodando a medida que ve cosas.
//
// Consumo (REGLA 1): solo cuando el perfil cambió (vio algo, tocó Mi lista) o cambió el día: 1 lectura del estado +
// 1 consulta de sugerencias guardadas (varias claves en un SELECT) + 3–6 consultas al índice (≤ 60 filas cada una) +
// el estado de los candidatos (con memoria) + 1 escritura (el inicio del perfil ya armado). Si nada cambió: 1–2
// lecturas y 304. 0 subpeticiones.
import { COMEDY, FTS_COLS, JOIN_OK, ANIM, toItems, dailyMix, chileDay } from './daily.js';
import { playable } from './verify.js';
import { normalize } from './text.js';
import { etagOf } from './cache.js';
import { withEdits } from './edits.js';

const DAY = 24 * 3600 * 1000;
const decay = (ageDays, half) => Math.pow(0.5, Math.max(0, ageDays) / half);
const ROW = 30; // títulos por fila personal
const MIN_PERSONAL = 8; // una fila personal con menos no se muestra (salvo «Sigue la saga» y «Volver a ver»)
const POOL = 60; // candidatos por consulta al índice
const REC_KEY = 'famhome1:'; // inicio ya armado de cada perfil (subir el número si cambia el algoritmo)

// ---------- Rasgos de un título (de su ficha) ----------

const GENRES = [
  [/accion|action/, 'accion'], [/aventura|adventure/, 'aventura'], [/animacion|animation/, 'animadas'],
  [/comedia|comedy/, 'comedia'], [/crimen|crime/, 'crimen'], [/documental|documentary/, 'documentales'],
  [/drama/, 'drama'], [/familia|family|infantil|kids|ninos/, 'infantiles'], [/fantasia|fantasy/, 'fantasia'],
  [/historia|history/, 'historia'], [/terror|horror/, 'terror'], [/musica|music/, 'musicales'],
  [/misterio|mystery/, 'misterio'], [/romance/, 'romance'], [/ciencia ficcion|science fiction|sci fi/, 'scifi'],
  [/suspense|suspenso|thriller/, 'suspenso'], [/belica|guerra|war/, 'belicas'], [/western/, 'western'],
  [/reality/, 'reality'], [/telenovela|soap/, 'telenovela'],
];
const COUNTRIES = { mexico: 'mexico', 'corea del sur': 'corea', corea: 'corea', japon: 'japon', turquia: 'turquia', espana: 'espana', colombia: 'colombia', argentina: 'argentina', chile: 'chile', india: 'india' };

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
// Las filas por tema del inicio (daily.js) y el gusto que representan
const THEME_KEY = {
  accion: 'accion', comedia: 'comedia', terror: 'terror', animadas: 'animadas', romance: 'romance', suspenso: 'suspenso',
  scifi: 'scifi', aventura: 'aventura', drama: 'drama', crimen: 'crimen', fantasia: 'fantasia', belicas: 'belicas',
  documentales: 'documentales', mexicanas: 'mexico', coreanas: 'corea', zombis: 'terror', western: 'western',
  musicales: 'musicales', infantiles: 'infantiles', misterio: 'misterio', japonesas: 'japon',
  's-comedia': 'comedia', 's-crimen': 'crimen', 's-drama': 'drama', 's-doramas': 'corea', 's-turcas': 'turquia',
  's-misterio': 'misterio', 's-animadas': 'animadas', 's-scifi': 'scifi', 's-documentales': 'documentales',
  's-accion': 'accion', 's-infantiles': 'infantiles', 's-mexicanas': 'mexico', 's-espanolas': 'espana',
};
// Lo que se busca y el tema que delata
const QUERY_KEY = [
  [/\b(accion)\b/, 'accion'], [/\b(terror|miedo|horror|zombi\w*)\b/, 'terror'], [/\b(comedia|risa)\b/, 'comedia'],
  [/\b(romance|romantic\w*|amor)\b/, 'romance'], [/\b(anime)\b/, 'anime'], [/\b(animad\w*|dibujos?|caricaturas?)\b/, 'animadas'],
  [/\b(dorama\w*|k ?drama|corean\w*)\b/, 'corea'], [/\b(turc[ao]s?)\b/, 'turquia'], [/\b(documental\w*)\b/, 'documentales'],
  [/\b(suspenso|thriller)\b/, 'suspenso'], [/\b(ciencia ficcion)\b/, 'scifi'], [/\b(infantil\w*|ninos)\b/, 'infantiles'],
  [/\b(guerra|belic\w*)\b/, 'belicas'], [/\b(western|vaqueros?)\b/, 'western'], [/\b(misterio)\b/, 'misterio'],
  [/\b(policial\w*|crimen)\b/, 'crimen'], [/\b(fantasia)\b/, 'fantasia'], [/\b(telenovelas?|novelas?)\b/, 'telenovela'],
  [/\b(mexican\w*)\b/, 'mexico'], [/\b(japones\w*)\b/, 'japon'],
];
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

// Al guardar el estado: los títulos nuevos del historial reciben sus rasgos de la ficha YA GUARDADA (1 consulta para
// todas; si la ficha no está, se intenta la próxima vez, como mucho 3 veces)
export function famFeatures(c) {
  return async (s, touched) => {
    const need = [...touched].filter((k) => s.hist[k] && !s.hist[k].g && (s.hist[k].fx || 0) < 3).slice(0, 8);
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

export function affinity(k, h, now = Date.now()) {
  const series = k.startsWith('series:');
  const age = (now - (h.l || h.li || h.f || now)) / DAY;
  const nf = h.ef?.length || 0, ns = h.es?.length || 0;
  let a = 0;
  if (series) {
    if (nf >= 1) a = Math.min(3.5, 1 + 0.6 * Math.log2(1 + nf));
    else if (ns >= 1) a = age > 3 && (h.lc || 0) < 0.5 ? -0.8 : 0.3; // un capítulo empezado y abandonado
  } else {
    const mc = h.mc || 0;
    if (mc >= 0.85) a = 2;
    else if (mc >= 0.6) a = 1.3;
    else if (mc >= 0.3) a = 0.7;
    else if (mc > 0) a = age > 3 ? -0.8 : 0.2; // la dejó al poco rato (pasados 3 días ya no es «la sigo después»)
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
  const scored = [];
  let mv = 0, sr = 0, strength = 0;
  for (const [k, h] of Object.entries(s.hist || {})) {
    const a = affinity(k, h, now);
    if (!a) continue;
    const age = (now - (h.l || h.li || h.f || now)) / DAY;
    const w = a * decay(age, 60);
    scored.push({ k, h, a, w, recent: a * decay(age, 21) });
    const gs = h.g || [];
    for (const x of gs) add(g, x, w / Math.sqrt(gs.length));
    const cs = h.co || [];
    for (const x of cs) add(co, x, (0.8 * w) / Math.sqrt(cs.length));
    if (a > 0) {
      strength += w;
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
    for (const [re, key] of QUERY_KEY) if (re.test(n)) add(g, key, 0.35 * decay((now - at) / DAY, 30));
  }
  for (const [k, f] of Object.entries(DAMP)) if ((g.get(k) || 0) > 0) g.set(k, g.get(k) * f);
  const all = new Map([...g, ...co]);
  const top = Math.max(0.001, ...[...all.values()].filter((v) => v > 0));
  return {
    genres: [...g].sort((a, b) => b[1] - a[1]),
    countries: [...co].sort((a, b) => b[1] - a[1]),
    people: [...pp.values()].filter((e) => e.n >= 2).sort((a, b) => b.w - a.w),
    movieShare: mv + sr ? mv / (mv + sr) : 0.5,
    scored,
    strength,
    // De −1 a 1: cuánto le gusta un tema (género o país) comparado con su favorito
    aff: (key) => Math.max(-1, Math.min(1, (all.get(key) || 0) / top)),
  };
}

// ---------- 3) Candidatos ----------

async function ftsItems(c, match, extra = '', bind = []) {
  const { results = [] } = await c.db
    .prepare(`SELECT ${FTS_COLS} FROM search_fts f ${JOIN_OK} WHERE search_fts MATCH ?${extra} ORDER BY f.rowid DESC LIMIT ${POOL}`)
    .bind(match, ...bind)
    .all()
    .catch((e) => { console.error('[recomienda]', e.message); return { results: [] }; });
  return toItems(results);
}

const keyOf = (i) => `${i.type}:${i.id}`;
const pick = (i) => ({ id: i.id, type: i.type, title: i.title, year: i.year || null, poster: i.poster || null });

// Números al azar con semilla (mismo perfil + mismo día = mismo orden)
function rng(seed) {
  let a = 2166136261;
  for (let i = 0; i < seed.length; i++) a = Math.imul(a ^ seed.charCodeAt(i), 16777619);
  a >>>= 0;
  return () => { a = (a + 0x6d2b79f5) >>> 0; let t = a; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}

// El inicio armado para un perfil: las filas de siempre (`base`, ya armadas para todos) + las suyas, en su orden.
// null = sin historial suficiente (se usa el inicio de siempre)
export async function personalRows(c, pid, s, base, disabled, day = chileDay(), now = Date.now()) {
  const t = tasteOf(s, now);
  if (t.strength < 0.6) return null;

  // Lo ya visto o descartado, y lo de Continuar viendo
  const out = new Set(s.cw.map((x) => x.k));
  for (const [k, h] of Object.entries(s.hist)) if (consumed(k, h) || affinity(k, h, now) < 0) out.add(k);
  const listKeys = new Set(s.list.map((x) => x.k));
  const typeFactor = (type) => 0.6 + 0.8 * (type === 'series' ? 1 - t.movieShare : t.movieShare);

  const cand = new Map(); // "tipo:id" → { item, score, via: Map(fuente → aporte), keys:Set(temas), saga, fresh }
  const add = (it, w, mark = {}) => {
    if (!it?.id || !it.poster) return;
    const k = keyOf(it);
    let e = cand.get(k);
    if (!e) cand.set(k, (e = { item: pick(it), score: 0, via: new Map(), keys: new Set(), saga: false, fresh: false }));
    e.score += w;
    if (mark.src) e.via.set(mark.src, (e.via.get(mark.src) || 0) + w);
    if (mark.key) e.keys.add(mark.key);
    if (mark.saga) e.saga = true;
    if (mark.fresh) e.fresh = true;
  };

  // (a) Sugerencias de lo que le gustó: las 8 fuentes más recientes y fuertes (+ las 2 últimas de Mi lista)
  const sources = t.scored.filter((x) => x.a > 0 && x.h.n).sort((a, b) => b.recent - a.recent).slice(0, 8);
  const listSrc = s.list.filter((x) => !out.has(x.k) && s.hist[x.k]?.n).slice(0, 2);
  const relKeys = [...new Set([...sources.map((x) => x.k), ...listSrc.map((x) => x.k)])].map((k) => `related3:${k}`);
  const rel = relKeys.length ? await c.cache.getMany(relKeys).catch(() => new Map()) : new Map();
  const relOf = (k) => { const v = rel.get(`related3:${k}`)?.value; return (Array.isArray(v) ? v : v?.list) || []; };
  const maxRecent = sources[0]?.recent || 1;
  for (const src of sources) {
    const ws = src.recent / maxRecent;
    relOf(src.k).forEach((it, j) => add(it, (ws * (it.saga ? 1.35 : 1)) / (1 + 0.12 * j), { src: src.k, saga: it.saga }));
  }
  for (const l of listSrc) relOf(l.k).forEach((it, j) => add(it, 0.45 / (1 + 0.12 * j), { src: `lista|${l.k}` }));

  // (b) Lo más popular de sus temas favoritos: hasta 3 géneros y 1 país (que de verdad le gusten)
  const topKeys = [
    ...t.genres.filter(([k, w]) => w > 0 && Q[k]).slice(0, 3),
    ...t.countries.filter(([k, w]) => w > 0 && Q[k] && t.aff(k) >= 0.35).slice(0, 1),
  ];
  // (c) Su persona favorita (aparece en 2+ títulos que le gustaron)
  const person = t.people[0] && t.people[0].w > 0.8 ? t.people[0] : null;
  // (d) Estrenos (este año y el anterior) de sus géneros
  const year = Number(day.slice(0, 4)) - 1;
  const freshQ = topKeys.slice(0, 3).map(([k]) => `(${Q[k]})`).join(' OR ');
  const [byKey, byPerson, fresh] = await Promise.all([
    Promise.all(topKeys.map(([k]) => ftsItems(c, `tags : (${Q[k]})` + (k === 'animadas' || k === 'anime' ? '' : ` NOT tags : (${ANIM})`)))),
    person ? ftsItems(c, `people : "${person.name.replace(/"/g, '')}"`) : Promise.resolve([]),
    freshQ ? ftsItems(c, `tags : (${freshQ})`, ' AND CAST(f.year AS INTEGER) >= ?', [year]) : Promise.resolve([]),
  ]);
  topKeys.forEach(([k], i) => {
    const gw = Math.max(0, t.aff(k));
    byKey[i].forEach((it, j) => add(it, (0.55 * gw * typeFactor(it.type)) / (1 + 0.03 * j), { key: k }));
  });
  byPerson.forEach((it, j) => add(it, 0.5 / (1 + 0.05 * j), { src: `persona|${person.name}` }));
  fresh.forEach((it, j) => add(it, (0.3 * typeFactor(it.type)) / (1 + 0.04 * j), { fresh: true }));

  // (e) Lo popular de hoy, un poco (para descubrir y desempatar)
  const popular = [];
  for (const r of base) if (r.id === 'top10~hoy' || /^cinemeta~(movie|series)\.top$/.test(r.id)) popular.push(...r.items);
  popular.forEach((it, j) => add(it, 0.18 / (1 + 0.08 * j)));

  // Temas que NO le gustan: lo de esos temas baja a la mitad
  const dislike = new Set([...t.genres, ...t.countries].filter(([, w]) => w < -0.3).map(([k]) => k));
  for (const e of cand.values()) {
    if ([...e.keys].some((k) => dislike.has(k))) e.score *= 0.5;
    if (listKeys.has(keyOf(e.item))) e.score *= 0.6; // ya lo guardó: no hace falta insistir
  }

  // Solo lo que se puede ver (REGLA 2) y no visto
  const pool = [...cand.values()].filter((e) => !out.has(keyOf(e.item)));
  const okItems = await playable(c, pool.map((e) => e.item), disabled);
  const okMap = new Map(okItems.map((i) => [keyOf(i), i]));
  const ranked = pool.filter((e) => okMap.has(keyOf(e.item))).map((e) => ({ ...e, item: okMap.get(keyOf(e.item)) })).sort((a, b) => b.score - a.score);
  if (ranked.length < MIN_PERSONAL) return null;
  const maxScore = ranked[0].score || 1;
  const scoreOf = new Map(ranked.map((e) => [keyOf(e.item), e.score / maxScore]));

  // ---------- 4) Orden con variedad ----------
  // Elegidos para ti: el mejor puntaje, pero castigando repetir la misma fuente o tema; cada 5.º lugar, algo distinto
  const rnd = rng(`${pid}|${day}`);
  const explore = dailyMix(popular.filter((i) => okMap.has(keyOf(i)) && !out.has(keyOf(i))), `${pid}|${day}|explora`);
  const chosen = [];
  const used = new Set();
  const srcCount = new Map(), keyCount = new Map();
  const mainSrc = (e) => [...e.via].sort((a, b) => b[1] - a[1])[0]?.[0] || '';
  let left = ranked.slice(0, 120);
  while (chosen.length < ROW && (left.length || explore.length)) {
    if (chosen.length % 5 === 4 && explore.length) {
      const it = explore.shift();
      if (!used.has(keyOf(it))) { used.add(keyOf(it)); chosen.push(it); }
      continue;
    }
    if (!left.length) break;
    let best = 0, bestV = -Infinity;
    for (let i = 0; i < Math.min(left.length, 40); i++) {
      const e = left[i];
      const pen = 0.18 * (srcCount.get(mainSrc(e)) || 0) + 0.08 * Math.max(0, ...[...e.keys].map((k) => keyCount.get(k) || 0));
      const v = e.score / maxScore - pen + rnd() * 0.04;
      if (v > bestV) { bestV = v; best = i; }
    }
    const e = left.splice(best, 1)[0];
    if (used.has(keyOf(e.item))) continue;
    used.add(keyOf(e.item));
    chosen.push(e.item);
    srcCount.set(mainSrc(e), (srcCount.get(mainSrc(e)) || 0) + 1);
    for (const k of e.keys) keyCount.set(k, (keyCount.get(k) || 0) + 1);
  }

  // ---------- 5) Filas ----------
  const rows = [];
  const notOut = (it) => okMap.has(keyOf(it)) && !out.has(keyOf(it));
  const byScore = (list) => list.map((it, i) => ({ it, v: i - 6 * (scoreOf.get(keyOf(it)) || 0) })).sort((a, b) => a.v - b.v).map((x) => okMap.get(keyOf(x.it)) || x.it);
  const elegidos = { id: 'parati~elegidos', type: '', title: 'Elegidos para ti', items: chosen };

  // «Porque viste X»: las 2 fuentes más recientes con suficientes sugerencias
  const porque = [];
  for (const src of sources) {
    if (porque.length >= 2) break;
    if (c.cfg.hiddenTitles.some((id) => src.k.endsWith(`:${id}`))) continue; // 14-12: sacado de la API por un rato
    const items = byScore(relOf(src.k).filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL) porque.push({ id: `porque~${src.k}`, type: '', title: `Porque viste ${src.h.n}`, items });
  }

  // «Sigue la saga»: la parte siguiente de lo que terminó (películas)
  const saga = [];
  const seenSaga = new Set();
  for (const src of sources) {
    if (src.k.startsWith('series:') || (src.h.mc || 0) < 0.85) continue;
    const n0 = norm(src.h.n || '');
    for (const it of relOf(src.k)) {
      const sameName = n0.length >= 3 && norm(it.title).startsWith(n0.split(' ').slice(0, 2).join(' '));
      if ((it.saga || sameName) && notOut(it) && (!src.h.y || !it.year || it.year >= src.h.y) && !seenSaga.has(keyOf(it))) {
        seenSaga.add(keyOf(it));
        saga.push(okMap.get(keyOf(it)));
      }
    }
  }

  const nuevos = ranked.filter((e) => e.fresh).map((e) => e.item).slice(0, ROW);
  const masDe = person ? byScore(byPerson.filter(notOut)).slice(0, ROW) : [];

  // «Volver a ver»: lo que le gustó mucho hace más de un mes
  const volverRaw = t.scored
    .filter((x) => x.h.n && x.h.p && (now - (x.h.l || 0)) > 30 * DAY && (x.k.startsWith('series:') ? (x.h.ef?.length || 0) >= 3 : (x.h.mc || 0) >= 0.85) && x.a >= 1.8)
    .sort((a, b) => b.a - a.a)
    .slice(0, 40)
    .map((x) => { const [type, id] = [x.k.slice(0, x.k.indexOf(':')), x.k.slice(x.k.indexOf(':') + 1)]; return { id, type, title: x.h.n, year: x.h.y || null, poster: x.h.p }; });
  const volver = (await playable(c, volverRaw, disabled)).slice(0, ROW);

  const porLista = [];
  for (const l of listSrc) {
    const items = byScore(relOf(l.k).filter(notOut)).slice(0, ROW);
    if (items.length >= MIN_PERSONAL) { porLista.push({ id: `porquelista~${l.k}`, type: '', title: `Porque agregaste ${s.hist[l.k].n} a Mi lista`, items }); break; }
  }

  // Destacados (la portada): lo suyo intercalado con lo destacado del día (2 de lo suyo por 1 del día)
  const head = [];
  const general = [];
  for (const r of base) (r.id === 'destacados~hoy' ? head : general).push(r);
  if (head[0]) {
    const mine = chosen.filter((i) => i.poster).slice(0, 14);
    const day0 = head[0].items.filter((i) => !out.has(keyOf(i)));
    const mix = [], seen = new Set();
    const put = (i) => { if (i && !seen.has(keyOf(i))) { seen.add(keyOf(i)); mix.push(i); } };
    while ((mine.length || day0.length) && mix.length < ROW) { put(mine.shift()); put(mine.shift()); put(day0.shift()); }
    rows.push({ ...head[0], items: mix });
  }

  // Las filas de siempre: sus temas suben, los que no le gustan bajan; dentro de cada fila lo suyo primero y lo visto al final
  const rowAff = (r) => {
    if (r.id === 'top10~hoy') return 0.5;
    if (r.id === 'nuevos~hoy') return 0.35;
    const k = r.id.startsWith('tema~') ? THEME_KEY[r.id.slice(5)] : null;
    let a = k ? t.aff(k) : 0;
    if (r.type === 'movie' || r.type === 'series') a += 0.25 * (typeFactor(r.type) - 1);
    return a;
  };
  const reorderItems = (r) => {
    if (r.id === 'top10~hoy' || /^mifuente~/.test(r.id)) return r; // el Top 10 va en su orden; Mi fuente, igual
    const items = r.items.map((it, i) => ({ it, v: out.has(keyOf(it)) ? 1000 + i : i - 8 * (scoreOf.get(keyOf(it)) || 0) })).sort((a, b) => a.v - b.v).map((x) => x.it);
    return { ...r, items };
  };
  const rest = general.map((r, i) => ({ r: reorderItems(r), v: i - 6 * rowAff(r) })).sort((a, b) => a.v - b.v).map((x) => x.r);

  // Orden final: Destacados, Elegidos, Porque viste #1, y luego las de siempre con las personales intercaladas
  rows.push(elegidos);
  if (porque[0]) rows.push(porque[0]);
  const inserts = [];
  if (saga.length >= 1) inserts.push({ id: 'saga~parati', type: '', title: 'Sigue la saga', items: saga.slice(0, ROW) });
  if (nuevos.length >= MIN_PERSONAL) inserts.push({ id: 'nuevos~parati', type: '', title: 'Nuevos para ti', items: nuevos });
  if (porque[1]) inserts.push(porque[1]);
  if (masDe.length >= 5) inserts.push({ id: `masde~${norm(person.name).replace(/ /g, '-')}`, type: '', title: `Más de ${person.name}`, items: masDe });
  if (volver.length >= 4) inserts.push({ id: 'volver~parati', type: '', title: 'Volver a ver', items: volver });
  if (porLista[0]) inserts.push(porLista[0]);
  let k = 0;
  for (const r of rest) {
    rows.push(r);
    // Una personal cada 2 de las de siempre (la 1.ª justo después del Top 10 o de la primera fila)
    if (inserts.length && (++k % 2 === 1)) rows.push(inserts.shift());
  }
  rows.push(...inserts);
  return rows.filter((r) => r.items?.length);
}

// Lo que el algoritmo sabe del perfil, en palabras (panel del administrador y pruebas)
export function explain(s, now = Date.now()) {
  const t = tasteOf(s, now);
  const fmt = (list) => list.slice(0, 6).map(([k, w]) => `${k} ${w.toFixed(2)}`);
  return {
    titulos: t.scored.length,
    fuerza: Number(t.strength.toFixed(2)),
    personalizado: t.strength >= 0.6,
    generos: fmt(t.genres),
    paises: fmt(t.countries),
    personas: t.people.slice(0, 4).map((p) => `${p.name} (${p.n})`),
    prefiere: t.movieShare > 0.6 ? 'películas' : t.movieShare < 0.4 ? 'series' : 'de todo',
    gusta: t.scored.filter((x) => x.a > 0).sort((a, b) => b.recent - a.recent).slice(0, 8).map((x) => `${x.h.n || x.k} (${x.a.toFixed(1)})`),
    noGusta: t.scored.filter((x) => x.a < 0).slice(0, 8).map((x) => x.h.n || x.k),
  };
}

// El inicio del perfil: guardado mientras no cambie su estado, el día ni el inicio de todos (1 lectura); si cambió, se
// arma de nuevo (ver arriba) y se guarda (1 escritura). Devuelve { text, etag } o null (usar el de siempre)
const memo = new Map();
export async function personalHome(c, pid, state, ver, base, baseEtag, disabled) {
  const day = chileDay();
  const k = `${ver}|${day}|${baseEtag}`;
  const hit = memo.get(pid);
  if (hit?.k === k) return hit.v;
  const saved = await c.cache.get(`${REC_KEY}${pid}`).catch(() => null);
  if (saved?.value?.k === k) { memo.set(pid, saved.value); return saved.value.v; }
  const rows = await personalRows(c, pid, state, base, disabled, day);
  let v = null;
  if (rows) {
    const withNames = await Promise.all(rows.map(async (r) => (/^(parati|porque|porquelista|saga|nuevos~parati|masde|volver)/.test(r.id) ? { ...r, items: await withEdits(c, r.items) } : r)));
    const text = JSON.stringify({ rows: withNames, personal: true });
    v = { text, etag: etagOf(text) };
  }
  const entry = { k, v };
  if (memo.size > 50) memo.clear();
  memo.set(pid, entry);
  await c.cache.set(`${REC_KEY}${pid}`, entry, DAY, 3 * DAY).catch(() => {});
  return v;
}
