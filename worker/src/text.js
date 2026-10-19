// Utilidades de texto compartidas por el índice (cron) y el buscador: lo que se indexa y lo
// que se busca pasa por la misma normalización.

// Minúsculas, sin acentos ni signos. Los apóstrofos se quitan sin dejar espacio ("ocean's" → "oceans").
export function normalize(s) {
  s = String(s || '').toLowerCase();
  if (/[^\x00-\x7f]/.test(s)) s = s.normalize('NFD'); // la mayoría de títulos son ASCII: se ahorra CPU
  return s
    .replace(/[\u0300-\u036f'’`´]/g, '')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

// Artículos, preposiciones y conjunciones (es/en). No hace falta que coincidan para encontrar un título.
export const STOP = new Set(
  'el la lo los las un una unos unas de del al a ante con en entre para por sin sobre y e o u que se su sus the an of and or to in on at for with from by is'.split(' '),
);

const VOWEL = new Set(['a', 'e', 'i', 'o', 'u']);

// Clave fonética "a oído" para errores típicos en español: v=b, z=s, ce/ci=se/si, qu=k, ll=y=i,
// h muda, j≈h inglesa ("jarri" = "harry"), ph=f, letras dobles = una, "es" inicial ("espiderman").
export function phon(w) {
  let out = '';
  let i = w.length > 3 && w[0] === 'e' && w[1] === 's' && !VOWEL.has(w[2]) ? 1 : 0;
  for (; i < w.length; i++) {
    let ch = w[i];
    const next = w[i + 1];
    if (ch === 'h' || ch === 'j') continue;
    if (ch === 'p' && next === 'h') (ch = 'f'), i++;
    else if (ch === 'q' && next === 'u') (ch = 'k'), i++;
    else if ((ch === 'c' || ch === 's') && next === 'h') (ch = 'x'), i++;
    else if (ch === 'l' && next === 'l') (ch = 'i'), i++;
    else if (ch === 'c') ch = next === 'e' || next === 'i' ? 's' : 'k';
    else if (ch === 'z') ch = 's';
    else if (ch === 'v') ch = 'b';
    else if (ch === 'y') ch = 'i';
    else if (ch === 'w') ch = 'u';
    if (out[out.length - 1] !== ch) out += ch;
  }
  return out;
}

// Distancia de edición con transposiciones (Damerau restringida), con corte en `max`:
// devuelve max + 1 en cuanto se pasa. Con prefix = true compara `a` con el comienzo de `b`
// (para la palabra que se está escribiendo).
const ROWS = [new Int16Array(64), new Int16Array(64), new Int16Array(64)];
export function editDistance(a, b, max, prefix = false) {
  const m = a.length;
  if (prefix) b = b.slice(0, m + max);
  const n = b.length;
  if (m > 60 || n > 60) return max + 1;
  if (!prefix && Math.abs(m - n) > max) return max + 1;
  if (prefix && n < m - max) return max + 1;
  let [pp, p, cur] = ROWS;
  for (let j = 0; j <= n; j++) p[j] = j;
  for (let i = 1; i <= m; i++) {
    cur[0] = i;
    let best = i;
    const ai = a.charCodeAt(i - 1);
    for (let j = 1; j <= n; j++) {
      const bj = b.charCodeAt(j - 1);
      let v = p[j - 1] + (ai === bj ? 0 : 1);
      if (p[j] + 1 < v) v = p[j] + 1;
      if (cur[j - 1] + 1 < v) v = cur[j - 1] + 1;
      if (i > 1 && j > 1 && ai === b.charCodeAt(j - 2) && a.charCodeAt(i - 2) === bj && pp[j - 2] + 1 < v) v = pp[j - 2] + 1;
      cur[j] = v;
      if (v < best) best = v;
    }
    if (best > max) return max + 1;
    [pp, p, cur] = [p, cur, pp];
  }
  if (!prefix) return p[n];
  let best = max + 1;
  for (let j = Math.max(0, m - max); j <= n; j++) if (p[j] < best) best = p[j];
  return best;
}

// Títulos con basura de la fuente: "Home Alone 2 (1992) WEB-DL", "Solo en casa 3 (1997) .", "Título - 1989".
// Devuelve el título limpio y el año que traía (si lo traía).
const JUNK_TAIL = /[\s._|-]*(?:web-?dl|web-?rip|hd-?rip|br-?rip|blu-?ray|dvd-?rip|hdtv|remux|1080p|720p|480p|2160p|4k|uhd|hd|latino|castellano|dual|subtitulad[oa]|sub)\s*$/i;
const YEAR_TAIL = /\s*(?:\((\d{4})\)|\[(\d{4})\]|-\s*(\d{4}))\s*$/;
export function cleanTitle(title) {
  let t = String(title || '').trim();
  let year = null;
  for (let i = 0; i < 4; i++) {
    const before = t;
    t = t.replace(/[\s.·,_|-]+$/, '').replace(JUNK_TAIL, '');
    const y = YEAR_TAIL.exec(t);
    if (y) {
      year ||= Number(y[1] || y[2] || y[3]);
      t = t.slice(0, y.index);
    }
    if (t === before) break;
  }
  return { title: t.trim() || String(title || '').trim(), year };
}
