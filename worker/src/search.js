// Buscador. Una sola consulta FTS5 por búsqueda.
//
// Entiende:
//   - títulos en español o inglés ("el padrino" → The Godfather), con o sin artículos
//   - errores de escritura y "de oído" ("harry poter", "jarri poter", "bengadores")
//   - palabras juntas o separadas ("spiderman", "xmen", "elpadrino"), 2 ↔ II
//   - reparto, dirección, géneros, sagas, estudios, cadenas, idioma y país ("tom cruise",
//     "nolan", "terror", "marvel", "pixar", "netflix", "doramas", "series turcas")
//   - intención: "películas de…", "serie…", "temporada 2", año ("batman 1989")
//   - la palabra que se está escribiendo (prefijo)
// y ordena por parecido con el título + popularidad.
//
// Consumo: el vocabulario para corregir errores se lee de D1 una vez por instancia (1 fila cada 30 min);
// cada búsqueda lee como mucho CANDIDATES filas del índice, empezando por las más populares
// (la popularidad va en el rowid); los resultados repetidos salen de memoria. Solo si no encuentra
// nada hace una 2ª consulta (con correcciones) y una 3ª (con parte de las palabras).
import { normalize, STOP, phon, editDistance, cleanTitle } from './text.js';
import { dbDown } from './dbguard.js';
import { recFile } from './semantico.js';

const CANDIDATES = 200;
const MAX_WORDS = 6;
const VOCAB_RELOAD_MS = 30 * 60 * 1000;
const MEMO_MS = 5 * 60 * 1000;
const MEMO_MAX = 300;

// ---------- Intención de la consulta ----------

const words = (s) => new Set(s.split(' '));
const FILLER = words(
  'ver online gratis completa completo completas completos hd fullhd full 4k 1080p 720p descargar subtitulada subtitulado subtituladas subtitulados sub subs doblada doblado doblaje audio latino castellano espanol',
);
const MOVIE_WORDS = words('pelicula peliculas peli pelis film films filme movie movies');
const SERIES_WORDS = words('serie series temporada temporadas capitulo capitulos episodio episodios');
const SERIES_HINT = words('dorama doramas kdrama kdramas novela novelas telenovela telenovelas');
const SEASON_RE = /\b(?:temporada|temp|capitulo|cap|episodio|ep)\s*\d+\b|\bs\d{1,2}\s?e\d{1,3}\b|\b\d{1,2}x\d{1,3}\b/g;
const YEAR_RE = /^(19\d\d|20[0-4]\d)$/;

// Sinónimos: lo que escribe la gente → cómo aparece en géneros/países/idiomas del índice ("a_b" = frase)
const SYNONYMS = new Map();
for (const rule of `
coreana coreanas coreano coreanos dorama doramas kdrama kdramas=corea coreano korean
turca turcas turco turcos=turquia turco turkish
mexicana mexicanas mexicano mexicanos=mexico
japonesa japonesas japones japoneses=japon japones japanese
espanola espanolas espanoles=espana
argentina argentinas argentino argentinos=argentina
colombiana colombianas colombiano colombianos=colombia
chilena chilenas chileno chilenos=chile
peruana peruanas peruano peruanos=peru
brasilena brasilenas brasileno brasilenos=brasil portugues
francesa francesas frances franceses=francia frances french
italiana italianas italiano italianos=italia italiano italian
alemana alemanas aleman alemanes=alemania aleman german
britanica britanicas britanico britanicos inglesa inglesas=reino_unido united_kingdom
gringa gringas gringo gringos estadounidense estadounidenses=estados_unidos united_states
hindu bollywood hindi=india hindi
china chinas chino chinos=china chino chinese
novela novelas telenovela telenovelas=telenovela
caricatura caricaturas animada animadas animado animados dibujos animacion animated=animacion animated animation
infantil infantiles ninos familiar familiares=infantil familiar family children
miedo horror terror=terror horror
suspenso suspense thriller=suspenso suspense thriller
accion action=accion action
comedia comedias comedy graciosa graciosas=comedia comedy
romantica romanticas romantico romanticos romance=romantica romantico romance
scifi=ciencia_ficcion science_fiction
policiaca policiacas policiaco policiacos policial policiales crimen=policiaco policial crimen crime
guerra belica belicas belico belicos=belico guerra war
documental documentales=documental documentary
musical musicales=musical
superheroe superheroes=superheroes superhero
vaqueros western=western
fantasia=fantasia fantasy
aventura aventuras=aventuras adventure
misterio=misterio mystery
zombi zombis zombie zombies=zombi zombie zombis zombies
navidad navidena navidenas navideno navidenos=navidad christmas
`.trim().split('\n')) {
  const [from, to] = rule.split('=');
  const alts = to.split(' ').map((a) => a.split('_'));
  for (const w of from.split(' ')) SYNONYMS.set(w, alts);
}

const ROMAN = { 2: 'ii', 3: 'iii', 4: 'iv', 5: 'v', 6: 'vi', 7: 'vii', 8: 'viii', 9: 'ix', 10: 'x' };
const FROM_ROMAN = { ii: '2', iii: '3', iv: '4', vi: '6', vii: '7', viii: '8', ix: '9' };

// Abreviaturas comunes (buscan en todos los campos, no solo tags)
const ABBREV = new Map([
  ['mr', [['mr'], ['mister']]],
  ['mister', [['mister'], ['mr']]],
  ['dr', [['dr'], ['doctor']]],
  ['doctor', [['doctor'], ['dr']]],
  ['st', [['st'], ['saint']]],
  ['saint', [['saint'], ['st']]],
  ['vs', [['vs'], ['versus']]],
]);

function parseQuery(q) {
  let typeHint = null;
  const text = normalize(q)
    .replace(SEASON_RE, () => ((typeHint = 'series'), ' '))
    .trim();
  const tokens = text ? text.split(/\s+/) : [];
  for (const t of tokens) {
    if (MOVIE_WORDS.has(t)) typeHint ||= 'movie';
    else if (SERIES_WORDS.has(t) || SERIES_HINT.has(t)) typeHint ||= 'series';
  }
  // Palabras que cuentan: sin artículos, relleno ni "película/serie" (salvo que no quede otra cosa)
  const all = tokens.map((t, idx) => ({ t, idx }));
  const kind = (t) => MOVIE_WORDS.has(t) || SERIES_WORDS.has(t);
  let picked = all.filter(({ t }) => !STOP.has(t) && !FILLER.has(t) && !kind(t));
  if (!picked.length) picked = all.filter(({ t }) => !STOP.has(t) && !kind(t));
  if (!picked.length) picked = all.filter(({ t }) => !STOP.has(t));
  if (!picked.length) picked = all;
  // Año ("batman 1989"): sirve para ordenar, no para filtrar
  let year = null;
  const y = picked.length > 1 && picked.findLast(({ t }) => YEAR_RE.test(t));
  if (y) {
    year = Number(y.t);
    picked = picked.filter((w) => w !== y);
  }
  const typing = !/\s$/.test(String(q || '')); // la última palabra aún se está escribiendo
  const list = [];
  let tail = null;
  for (const { t, idx } of picked.slice(0, MAX_WORDS)) {
    const prefix = typing && idx === tokens.length - 1 && !/^\d+$/.test(t);
    // Una letra suelta al final no se busca (casi todo coincide), solo ayuda a ordenar: "harry p" → Harry Potter
    if (prefix && t.length === 1 && picked.length > 1) tail = `${tokens[idx - 1]} ${t}`;
    else list.push({ text: t, idx, prefix });
  }
  const key = `${list.map((w) => w.text + (w.prefix ? '*' : '')).join(' ')}|${tail}|${typeHint}|${year}`;
  return { tokens, words: list, tail, typeHint, year, key };
}

// ---------- Vocabulario (lo escribe el cron en state.vocab: palabras ordenadas) ----------

// Primera posición de una lista ordenada con valor >= w
function lowerBound(list, w) {
  let lo = 0;
  let hi = list.length;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (list[mid] < w) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

const sorted = (list) => {
  for (let i = 1; i < list.length; i++) if (list[i - 1] >= list[i]) return list.sort(); // por si D1 no lo ordenó
  return list;
};

class Vocab {
  constructor(text) {
    const nl = text ? text.indexOf('\n') : -1;
    this.terms = nl > 0 ? sorted(text.slice(0, nl).split(' ')) : [];
    this.phText = nl > 0 ? text.slice(nl + 1) : '';
    this.phs = null; // "clave!palabra" ordenadas por sonido: se separan la primera vez que hacen falta
    this.size = this.terms.length;
    this.memo = new Map();
  }

  lower(w) {
    return lowerBound(this.terms, w);
  }

  // Palabras que suenan igual (o, si se está escribiendo, cuyo sonido empieza igual)
  soundsLike(pw, prefix) {
    this.phs ||= sorted(this.phText.split(' '));
    const key = prefix ? pw : `${pw}!`;
    const out = [];
    for (let i = lowerBound(this.phs, key); i < this.phs.length && out.length < 60 && this.phs[i].startsWith(key); i++) {
      out.push(this.phs[i].slice(this.phs[i].indexOf('!') + 1));
    }
    return out;
  }

  has(w) {
    return this.terms[this.lower(w)] === w;
  }

  // Cuántas palabras del índice empiezan así (con tope)
  prefixCount(w, cap) {
    let n = 0;
    for (let i = this.lower(w); i < this.size && n < cap && this.terms[i].startsWith(w); i++) n++;
    return n;
  }

  // Palabra pegada que en el índice va separada ("spiderman" → "spider man", "elpadrino" → "el padrino")
  split(w, prefix) {
    let best = null;
    for (let i = 1; i <= w.length - 3; i++) {
      const a = w.slice(0, i);
      const b = w.slice(i);
      // la parte izquierda corta solo si es una letra ("x men") o un artículo ("el padrino")
      if (a.length === 2 && !STOP.has(a)) continue;
      if (!this.has(a) || !(prefix ? this.prefixCount(b, 1) : this.has(b))) continue;
      if (!best || Math.min(a.length, b.length) > Math.min(best[0].length, best[1].length)) best = [a, b];
    }
    return best;
  }

  // Palabras parecidas por sonido (clave fonética: "poter" → "potter", "jarri" → "harry") o por
  // escritura (distancia de edición, entre las que empiezan por la misma letra). Primero las que suenan igual.
  fuzzy(w, prefix) {
    const m = w.length;
    const max = m < 3 ? 0 : m < 5 ? 1 : 2;
    const found = new Map();
    const add = (t, rank) => {
      if (t === w) return;
      const text = prefix ? t.slice(0, Math.max(m, 2)) : t;
      const prev = found.get(text);
      if (!prev) found.set(text, { text, rank, n: 1, dl: Math.abs(t.length - m) });
      else (prev.rank = Math.min(prev.rank, rank)), prev.n++;
    };
    const pw = m >= 3 ? phon(w) : '';
    if (pw.length >= 3) for (const t of this.soundsLike(pw, prefix)) add(t, 0);
    if (max) {
      const end = this.lower(String.fromCharCode(w.charCodeAt(0) + 1));
      for (let i = this.lower(w[0]); i < end; i++) {
        const t = this.terms[i];
        if (prefix ? t.length < m - max : Math.abs(t.length - m) > max) continue;
        const d = editDistance(w, t, max, prefix);
        if (d === 0 || d > max) continue; // d = 0: ya lo cubre la palabra tal cual
        // mismas letras en otro orden ("sherk" → "shrek"): el error más típico al teclear
        add(t, letters(w) === letters(prefix ? t.slice(0, m) : t) ? 0.5 : d);
      }
    }
    const list = [...found.values()].sort((a, b) => a.rank - b.rank || b.n - a.n || a.dl - b.dl);
    // Solo las del mejor nivel: si alguna suena igual o tiene las mismas letras, las demás sobran;
    // si hay alguna a 1 letra, las que están a 2 sobran
    const best = list[0]?.rank;
    return list
      .filter((x) => (best < 1 ? x.rank < 1 : x.rank === best))
      .slice(0, 4)
      .map((x) => x.text);
  }

  // Alternativas para una palabra de la consulta: { p: [tokens], pre: prefijo, fix: corrección,
  // tag: solo en géneros/países/idiomas }.
  // force: buscar correcciones aunque la palabra exista (cuando la búsqueda exacta no encontró nada).
  resolve(w, prefix, force = false) {
    const key = `${force ? '!' : ''}${prefix ? '*' : ''}${w}`;
    if (this.memo.has(key)) return this.memo.get(key);
    const alts = [];
    const add = (p, pre, fix = false, tag = false) => {
      const k = `${p.join(' ')}${pre ? '*' : ''}`;
      if (!alts.some((a) => a.k === k)) alts.push({ p, pre, fix, tag, k });
    };
    add([w], prefix);
    // Abreviaturas comunes: buscan en todos los campos ("mr" → "mister" y viceversa)
    for (const p of ABBREV.get(w) || []) add(p, false);
    // "turcas" → turco, pero solo como país/idioma (no la actriz Paige Turco)
    for (const p of SYNONYMS.get(w) || []) add(p, false, false, true);
    if (ROMAN[w]) add([ROMAN[w]], false);
    if (FROM_ROMAN[w]) add([FROM_ROMAN[w]], false);
    if (this.size && m3(w) && !SYNONYMS.has(w)) {
      // Existe (o, si se está escribiendo, alguna palabra empieza así): no se corrige salvo que no haya resultados
      const known = prefix ? this.prefixCount(w, 1) > 0 : this.has(w);
      // Partida en dos palabras del índice ("xmen" → "x men"). 21-11 (el usuario con fotos: «por una letra no aparece»):
      // también si la palabra existe, cuando es larga: «(Des)encanto» se indexa «des encanto» y «desencant» calzaba con
      // «Desencantos amorosos», así que nunca se probaba partirla y la serie no salía
      const parts = w.length >= (known ? 7 : 4) && this.split(w, prefix);
      if (parts) add(parts, prefix);
      if (force || !known) {
        for (const t of this.fuzzy(w, prefix)) add([t], prefix, true);
      }
    }
    if (this.memo.size > 2000) this.memo.clear();
    this.memo.set(key, alts);
    return alts;
  }
}

const letters = (w) => [...w].sort().join('');
const m3 = (w) => w.length >= 3 && !/^\d+$/.test(w);

let vocab = null;
let vocabAt = 0;
let vocabLoading = null;

async function loadVocab(c) {
  // Vacío = el cron aún no lo ha creado: se vuelve a mirar en 1 minuto en vez de 30
  if (vocab && Date.now() - vocabAt < (vocab.size ? VOCAB_RELOAD_MS : 60000)) return vocab;
  vocabLoading ||= c.db
    .prepare("SELECT value FROM state WHERE key = 'vocab'")
    .first('value')
    .then((text) => (vocab = new Vocab(text)))
    .catch(() => (vocab ||= new Vocab(null)))
    .finally(() => ((vocabAt = Date.now()), (vocabLoading = null)));
  return vocabLoading;
}

// ---------- Consulta FTS5 ----------

const altExpr = (a) => `${a.tag ? 'tags:' : ''}"${a.p.join(' ')}"${a.pre ? '*' : ''}`;
const groupExpr = (g) => (g.alts.length === 1 ? altExpr(g.alts[0]) : `(${g.alts.map(altExpr).join(' OR ')})`);

// ---------- Sin la base (31-12, pedido del usuario: «haz que la búsqueda funcione aunque la base esté caída») ----------
// Si D1 se quedó sin lecturas del día, se busca en una copia del índice que publica la vuelta diaria del índice de
// recomendaciones (scripts/rec-index.mjs → Pages `rec/buscar.json`): solo lo que se puede ver, de lo más conocido a lo
// menos, con los mismos nombres, personas y etiquetas que search_fts. Se baja una vez por instancia (1 subpetición cada
// 12 h, solo mientras la base no responde) y se busca con indexOf sobre un solo texto: poca CPU. Mismo orden que con base.
function parseOffline(buf) {
  const h = JSON.parse(new TextDecoder().decode(buf));
  const starts = (t) => { const o = [0]; for (let i = t.indexOf('\n'); i >= 0; i = t.indexOf('\n', i + 1)) o.push(i + 1); return o; };
  return { hay: h.hay, meta: h.meta, hs: starts(h.hay), ms: starts(h.meta) };
}
const lineAt = (text, st, n) => text.slice(st[n], (st[n + 1] ?? text.length + 1) - 1);
function lineOf(st, pos) {
  let lo = 0, hi = st.length - 1;
  while (lo < hi) { const m = (lo + hi + 1) >> 1; if (st[m] <= pos) lo = m; else hi = m - 1; }
  return lo;
}
const altIn = (a, [names, people, tags]) => {
  const w = ` ${a.p.join(' ')}${a.pre ? '' : ' '}`;
  return (a.tag ? [tags] : [names, people, tags]).some((f) => ` ${f} `.includes(w));
};
async function offlineQuery(c, groups, type, any) {
  const f = await Promise.race([recFile(c, 'buscar.json', parseOffline), new Promise((r) => setTimeout(() => r(null), 5000))]);
  if (!f?.hay || !groups?.length) return [];
  // Candidatas: las líneas que traen la 1.ª palabra de alguna alternativa (con todas las palabras: del 1.er grupo)
  const lines = new Set();
  for (const g of any ? groups : groups.slice(0, 1)) {
    for (const a of g.alts) {
      const needle = ` ${a.p[0]}`;
      for (let i = f.hay.indexOf(needle); i >= 0 && lines.size < 4000; i = f.hay.indexOf(needle, i + 1)) lines.add(lineOf(f.hs, i));
    }
  }
  const out = [];
  for (const n of [...lines].sort((x, y) => x - y)) {
    const fields = lineAt(f.hay, f.hs, n).split('\t');
    const hit = (g) => g.alts.some((a) => altIn(a, fields));
    if (!(any ? groups.some(hit) : groups.every(hit))) continue;
    const [t, id, title, year, pop] = lineAt(f.meta, f.ms, n).split('\t');
    if (type && t !== type) continue;
    out.push({ rowid: f.hs.length - n, names: fields[0], people: fields[1], tags: fields[2], type: t, id, title, year: Number(year) || null,
      poster: `https://images.metahub.space/poster/small/${id}/img`, pop: Number(pop) || 0 });
    if (out.length >= CANDIDATES) break;
  }
  return out;
}

async function runQuery(c, match, type, groups, any = false) {
  if (dbDown()) return offlineQuery(c, groups, type, any);
  const sql = `SELECT rowid, names, people, tags, type, id, title, year, poster, pop FROM search_fts
     WHERE search_fts MATCH ?${type ? ' AND type = ?' : ''} ORDER BY rowid DESC LIMIT ${CANDIDATES}`;
  const stmt = c.db.prepare(sql);
  try {
    return (await (type ? stmt.bind(match, type) : stmt.bind(match)).all()).results;
  } catch (err) {
    if (dbDown()) return offlineQuery(c, groups, type, any);
    console.error('[búsqueda]', match, err.message);
    return [];
  }
}

// ---------- Orden ----------

// Posición donde aparece la alternativa dentro de una lista de tokens (-1 si no aparece)
function altAt(toks, a) {
  const L = a.p.length;
  next: for (let i = 0; i + L <= toks.length; i++) {
    for (let k = 0; k < L; k++) {
      const t = toks[i + k];
      if (a.pre && k === L - 1 ? !t.startsWith(a.p[k]) : t !== a.p[k]) continue next;
    }
    return i;
  }
  return -1;
}

// Primera alternativa del grupo que aparece (las originales van antes que las correcciones)
function findGroup(toks, g, field) {
  for (const a of g.alts) {
    if (a.tag && field !== 'tags') continue;
    const pos = altAt(toks, a);
    if (pos >= 0) return { pos, len: a.p.length, a, toks };
  }
  return null;
}

const findIn = (lists, g, field) => {
  for (const toks of lists) {
    const m = findGroup(toks, g, field);
    if (m) return m;
  }
  return null;
};

// Parecido con un nombre: exacto > empieza igual > frase seguida > todas las palabras > algunas
function scoreName(toks, groups) {
  if (!toks.length) return 0;
  let hits = 0;
  let covered = 0;
  let inOrder = true;
  let first = -1;
  let prevEnd = -1;
  let loose = false;
  for (let gi = 0; gi < groups.length; gi++) {
    const m = findGroup(toks, groups[gi], 'names');
    if (!m) continue;
    hits++;
    covered += m.len;
    if (gi === 0) first = m.pos;
    else if (m.pos !== prevEnd + 1) inOrder = false;
    prevEnd = m.pos + m.len - 1;
    if (gi === groups.length - 1) loose = m.a.pre && toks[prevEnd] !== m.a.p[m.len - 1];
  }
  if (hits < groups.length) return (34 * hits) / groups.length;
  const extra = toks.length - covered;
  let score = !inOrder ? 64 : first !== 0 ? 76 : extra ? 86 : loose ? 94 : 100;
  if (extra > 0) score -= Math.min(14, extra * 1.5);
  return score;
}

const lists = (s, stops) => (s ? s.split(' | ').map((x) => (stops ? x.split(' ') : x.split(' ').filter((w) => !STOP.has(w)))) : []);

// ¿Puede aparecer alguna palabra de la consulta en este campo? (evita trocear reparto y géneros
// en cada fila cuando la búsqueda es por título: ahorra CPU)
const mayMatch = (text, groups, field) =>
  text && groups.some((g) => g.alts.some((a) => (!a.tag || field === 'tags') && text.includes(a.p[0])));

function scoreRow(r, groups, stops) {
  const names = lists(r.names, stops);
  const people = mayMatch(r.people, groups, 'people') ? lists(r.people, true) : [];
  const tags = mayMatch(r.tags, groups, 'tags') ? lists(r.tags, true) : [];
  let best = 0;
  for (const toks of names) best = Math.max(best, scoreName(toks, groups));

  let covered = 0;
  let inNames = 0;
  let inPeople = 0;
  let inTags = 0;
  let fixes = 0;
  for (const g of groups) {
    const n = findIn(names, g, 'names');
    const p = findIn(people, g, 'people');
    const t = findIn(tags, g, 'tags');
    if (n) inNames++;
    if (p) inPeople++;
    if (t) inTags++;
    if (n || p || t) covered++;
    if ([n, p, t].every((m) => !m || m.a.fix) && (n || p || t)) fixes++;
  }
  const G = groups.length;
  const onePerson = people.some((toks) => groups.every((g) => findGroup(toks, g, 'people')));
  const oneTag = tags.some((toks) => groups.every((g) => findGroup(toks, g, 'tags')));
  if (onePerson) best = Math.max(best, 58);
  else if (inPeople === G) best = Math.max(best, 50);
  if (oneTag) best = Math.max(best, 52); // "comedia romántica" como género
  else if (inTags === G) best = Math.max(best, 42);
  if (covered === G) best = Math.max(best, inNames ? 54 : 46); // p. ej. "batman nolan"
  else best = Math.max(best, (30 * covered) / G);
  return { score: best - fixes * 6, coverage: covered / G };
}

function rank(rows, groups, parsed, { partial, type }) {
  const stops = groups.some((g) => STOP.has(g.text));
  const thisYear = new Date().getFullYear();
  const yearTok = parsed.year && String(parsed.year);
  const scored = [];
  for (const r of rows) {
    const s = scoreRow(r, groups, stops);
    if (partial && s.coverage < 0.5) continue;
    let score = s.score + Math.min(15, 6 * Math.log10(1 + (r.pop || 0)));
    if (!type && parsed.typeHint === r.type) score += 12;
    if (yearTok) {
      if (r.year === parsed.year || r.names.includes(yearTok)) score += 25;
      else if (r.year && Math.abs(r.year - parsed.year) === 1) score += 8;
      else score -= 5;
    }
    if (parsed.tail && r.names.includes(parsed.tail)) score += 10;
    if (r.year >= thisYear - 1) score += 3;
    scored.push({ r, score });
  }
  scored.sort((a, b) => b.score - a.score || (b.r.pop || 0) - (a.r.pop || 0) || (b.r.year || 0) - (a.r.year || 0));
  return scored.map((x) => x.r);
}

// "Mostrando resultados para «harry potter»": solo si el mejor resultado se encontró gracias a una corrección
function correction(top, groups, parsed, q) {
  if (!top) return null;
  const fields = [...lists(top.names, true), ...lists(top.people, true), ...lists(top.tags, true)];
  const out = [...parsed.tokens];
  let changed = false;
  for (const g of groups) {
    if (!g.alts.some((a) => a.fix)) continue;
    const m = findIn(fields, g);
    if (!m?.a.fix) continue;
    out[g.idx] = m.toks.slice(m.pos, m.pos + m.len).join(' ');
    changed = true;
  }
  if (!changed) return null;
  // Se conservan las palabras tal como las escribió (con tildes) donde no hubo corrección
  const raw = String(q).trim().split(/\s+/);
  if (raw.length === parsed.tokens.length) return out.map((t, i) => (t === parsed.tokens[i] ? raw[i] : t)).join(' ');
  return out.join(' ');
}

// ¿Se buscó un género, un país, una persona o un estudio («acción», «comedia», «tom cruise», «pixar») y no un título?
// (21-11) Así index.js no deja solo los títulos que tienen esa palabra en el nombre («acción» traía solo «Acción
// Policial», «Tropa Acción»… y quitaba todas las películas de acción). Se mira en lo ya leído: 0 lecturas.
// Estudios y marcas (31-12, el usuario con foto: «disney» traía solo 5 títulos que tienen «Disney» en el nombre):
// están en las etiquetas del índice (Wikidata: estudio, P272), así que es un tema, no un nombre
const BRANDS = new Set('disney pixar marvel dreamworks ghibli lucasfilm illumination nickelodeon netflix hbo warner paramount universal'.split(' '));
const isBrand = (groups) => groups.length > 0 && groups.length <= 2 && groups.some((g) => BRANDS.has(g.text)) &&
  groups.every((g) => BRANDS.has(g.text) || g.text === 'walt' || g.text === 'studio' || g.text === 'studios');

function topical(rows, groups) {
  if (!groups.length) return false;
  if (groups.every((g) => SYNONYMS.has(g.text))) return true;
  if (isBrand(groups)) return 'brand';
  const top = rows.slice(0, 12);
  let other = 0;
  for (const r of top) {
    const names = lists(r.names, true);
    if (names.some((toks) => scoreName(toks, groups) >= 60)) continue;
    const fields = [...lists(r.people, true), ...lists(r.tags, true)];
    if (groups.every((g) => findIn(fields, g, 'tags'))) other++;
  }
  return top.length >= 3 && other * 2 >= top.length;
}

// ---------- Búsqueda ----------

const memo = new Map();
// _names: todos sus nombres (español, inglés, alternativos), solo para ordenar y quitar duplicados en
// index.js; no sale en la respuesta
const toItem = (r) => {
  const clean = cleanTitle(r.title);
  // _tags/_people (14-12): para ordenar por los gustos del perfil una búsqueda de tema (searchplus.js); no salen en la respuesta
  return { id: r.id, type: r.type, title: clean.title, year: r.year || clean.year, poster: r.poster, _names: r.names || '', _tags: r.tags || '', _people: r.people || '' };
};

export async function search(c, q, { type, limit = 30 } = {}) {
  const parsed = parseQuery(q);
  if (!parsed.words.length) return { results: [], corrected: null };
  const key = `${type || ''}|${limit}|${parsed.key}`;
  const hit = memo.get(key);
  if (hit && Date.now() - hit.at < MEMO_MS) return hit.value;

  const v = await loadVocab(c);
  let groups = parsed.words.map((w) => ({ ...w, alts: v.resolve(w.text, w.prefix) }));
  let rows = await runQuery(c, groups.map(groupExpr).join(' AND '), type, groups);
  if (!rows.length) {
    // Nada: se prueban correcciones también para palabras que existen ("harry poter" si "poter" sale en otro título)
    const forced = parsed.words.map((w) => ({ ...w, alts: v.resolve(w.text, w.prefix, true) }));
    if (forced.some((g, i) => g.alts.length > groups[i].alts.length)) {
      groups = forced;
      rows = await runQuery(c, groups.map(groupExpr).join(' AND '), type, groups);
    }
  }
  let partial = false;
  if (!rows.length && groups.length > 1) {
    // Nada con todas las palabras: se aceptan resultados con al menos la mitad
    rows = await runQuery(c, groups.map(groupExpr).join(' OR '), type, groups, true);
    partial = true;
  }
  let ranked = rank(rows, groups, parsed, { partial, type });
  // Un estudio: lo más conocido primero, lo tenga o no en el nombre («Lego Disney Princess» no le gana a El rey león)
  if (isBrand(groups)) ranked = [...ranked].sort((a, b) => (b.pop || 0) - (a.pop || 0));
  // partial: solo coincidencias con parte de las palabras (resultados flojos)
  const value = { results: ranked.slice(0, limit).map(toItem), corrected: correction(ranked[0], groups, parsed, q), partial, topical: topical(ranked, groups) };

  if (memo.size >= MEMO_MAX) memo.delete(memo.keys().next().value);
  memo.set(key, { at: Date.now(), value });
  return value;
}
