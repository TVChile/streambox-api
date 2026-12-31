// Cuando D1 no responde porque se acabó lo gratis del día (31-12, el usuario: «no permite abrir Los Simpson»: el índice de
// recomendaciones se había gastado las 5 millones de lecturas y TODA ficha daba «no encontrado» hasta la medianoche UTC).
// La API sigue andando sin la base: lo guardado cuenta como «no está» y se arma en el momento, y nada se escribe (lo
// armado sin poder leer lo de antes no debe pisarlo). REGLA 6: tampoco se depende de una sola base.
//   - guarded(DB): la misma base; anota el límite cuando aparece y, mientras dure, falla al instante sin ir a D1 (se
//     vuelve a probar cada 3 min y al empezar el día).
//   - dbDown(): ¿está así ahora?
const LIMIT = /exceeded D1's free tier|daily row (read|write) limit/i;
const READ = /daily row read limit/i;
const RETRY_MS = 3 * 60 * 1000;
let until = 0;

export const nextDay = (now = Date.now()) => (Math.floor(now / 86400000) + 1) * 86400000;
export const dbDown = () => Date.now() < until;

function note(e) {
  const m = String(e?.message || e);
  // Solo las lecturas agotadas apagan la base: sin escrituras se sigue leyendo como siempre
  if (LIMIT.test(m) && (READ.test(m) || !/write/i.test(m))) until = Math.min(nextDay(), Date.now() + RETRY_MS);
  throw e;
}
const off = () => Promise.reject(new Error('D1 sin lecturas por hoy (daily row read limit)'));

const RAW = Symbol('stmt');
function wrap(st) {
  const run = (k) => (...a) => (dbDown() ? off() : st[k](...a).catch(note));
  return { [RAW]: st, bind: (...a) => wrap(st.bind(...a)), all: run('all'), first: run('first'), run: run('run'), raw: run('raw') };
}
const made = new WeakMap();
export function guarded(db) {
  if (!db) return db;
  let g = made.get(db);
  if (!g) {
    g = {
      prepare: (q) => wrap(db.prepare(q)),
      batch: (list) => (dbDown() ? off() : db.batch(list.map((s) => s[RAW] || s)).catch(note)),
      exec: (q) => (dbDown() ? off() : db.exec(q).catch(note)),
    };
    made.set(db, g);
  }
  return g;
}
