// Pósters en latino (pedido del usuario, 30-10). Los títulos entran al catálogo con el póster de Cinemeta (en
// inglés). El cron le pide a TMDB, de a poco, el póster de cada título en español latino (es-MX; si TMDB no tiene,
// devuelve el original o el inglés) y lo guarda en titles.poster. Las filas y la búsqueda lo entregan con la misma
// lectura de titles que ya hacen para saber si un título se puede reproducir (verify.js, statuses): 0 lecturas más.
// Coste: 1 subpetición y 1 escritura por título, una sola vez (columna lp). POSTERS_PER_RUN por vuelta, turnándose
// con el descubrimiento y la cosecha. Sin títulos pendientes, 1 lectura (índice parcial) y nada más.
import { tmdbGet } from './catalog.js';

const POSTERS_PER_RUN = 30; // subpeticiones por vuelta (tope de 50)
const EVERY_MS = 5 * 60 * 1000;

export async function posterStep(c, state) {
  const p = state.posters ? JSON.parse(state.posters) : {};
  if (Date.now() - (p.at || 0) < EVERY_MS) return { skipped: 'no toca' };
  if (!c.cfg.tmdbKey) return { skipped: 'sin TMDB_API_KEY' };
  const { results } = await c.db.prepare('SELECT type, id FROM titles WHERE lp = 0 LIMIT ?').bind(POSTERS_PER_RUN).all();
  if (!results.length) return { skipped: 'todos listos' };
  let changed = 0;
  let failed = 0;
  const stmts = await Promise.all(
    results.map(async (t) => {
      // Ids que no son de IMDb (videoapi.la y otros): TMDB no los busca así; se dejan como están
      if (!/^tt\d+$/.test(t.id)) return c.db.prepare('UPDATE titles SET lp = 1 WHERE type = ? AND id = ?').bind(t.type, t.id);
      const data = await tmdbGet(c, `/find/${t.id}`, { external_source: 'imdb_id', language: c.cfg.tmdbLang });
      if (!data) return (failed++, null); // TMDB no respondió: se reintenta en otra vuelta
      const r = (t.type === 'movie' ? data.movie_results : data.tv_results)?.[0];
      if (!r?.poster_path) return c.db.prepare('UPDATE titles SET lp = 1 WHERE type = ? AND id = ?').bind(t.type, t.id);
      changed++;
      return c.db
        .prepare('UPDATE titles SET poster = ?, lp = 1 WHERE type = ? AND id = ?')
        .bind(`https://image.tmdb.org/t/p/w342${r.poster_path}`, t.type, t.id);
    }),
  );
  await c.db.batch([
    ...stmts.filter(Boolean),
    c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('posters', ?)").bind(JSON.stringify({ at: Date.now() })),
  ]);
  return { revisados: results.length, cambiados: changed, sinRespuesta: failed };
}

// La revisión de forma corre en TODAS las vueltas del cron, por su cuenta (21-11: dentro del turno de pósters casi
// nunca le tocaba, porque ese turno solo corre cuando la verificación no tiene trabajo). Estado propio: 'postershape'
export async function posterShapeStep(c, state) {
  const p = state.postershape ? JSON.parse(state.postershape) : {};
  const shape = await shapeStep(c, p);
  if (!shape.moved) return { skipped: 'nada que revisar' };
  await c.db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('postershape', ?)").bind(JSON.stringify(shape.st)).run();
  return { revisadas: shape.revisadas, cambiadas: shape.cambiadas };
}

// ---------- Carátulas con la forma correcta (21-11, pedido del usuario con foto: «La edad dorada» mostraba en el inicio
// una imagen APAISADA de la serie, 342x192, en vez de su carátula) ----------
// Algunas fuentes entregan como «póster» un fondo apaisado. El cron revisa la carátula guardada de cada título una vez:
// pide solo el comienzo de la imagen (Range, ~24 KB) y lee su tamaño; si es más ancha que alta, o ya no existe, la
// cambia por la oficial vertical de Cinemeta (images.metahub.space, 500x750) y no la vuelve a tocar (lp = 1). Las de
// metahub ya son verticales: no se piden. Primero las de las filas del inicio (lo que se ve), después todo el
// catálogo en orden (rowid) y luego solo los títulos nuevos.
// Coste: SHAPE_PER_RUN subpeticiones a la CDN de la imagen por vuelta (no a la API de TMDB), lecturas por clave
// primaria y 1 escritura solo por carátula cambiada; con todo revisado, 1 lectura por vuelta.
const SHAPE_PER_RUN = 15; // corre en cada vuelta del cron, junto a las demás tareas: bajo el tope de 50
const HOME_RECHECK_MS = 6 * 3600 * 1000;
export const officialPoster = (id) => (/^tt\d+$/.test(id) ? `https://images.metahub.space/poster/medium/${id}/img` : null);
const isOfficial = (u) => /images\.metahub\.space\/poster\//.test(u || '');

async function shapeStep(c, p) {
  const st = { shapeCursor: p.shapeCursor || 0, shapeHome: p.shapeHome || [], shapeHomeAt: p.shapeHomeAt || 0, shapeOk: p.shapeOk || {} };
  const out = { revisadas: 0, cambiadas: 0, st, moved: false };
  const startCursor = st.shapeCursor;
  // Las filas del inicio (lo que se ve primero): se vuelven a mirar cada 6 h, sin repetir las ya revisadas
  if (Date.now() - st.shapeHomeAt > HOME_RECHECK_MS) {
    const home = (await c.cache.get('home5:20').catch(() => null))?.value || [];
    const keys = [...new Set(home.flatMap((r) => (r.items || []).map((i) => `${i.type}:${i.id}`)))];
    st.shapeHome = keys.filter((k) => !st.shapeOk[k]);
    st.shapeHomeAt = Date.now();
  }
  const rows = [];
  const fromHome = st.shapeHome.splice(0, SHAPE_PER_RUN);
  const homeSet = new Set(fromHome);
  if (fromHome.length) {
    const res = await c.db.batch(fromHome.map((k) => { const [type, ...rest] = k.split(':'); return c.db.prepare('SELECT type, id, poster FROM titles WHERE type = ? AND id = ?').bind(type, rest.join(':')); }));
    for (const r of res) if (r.results?.[0]) rows.push(r.results[0]);
  }
  if (rows.length < SHAPE_PER_RUN) {
    // 22-11: titles es WITHOUT ROWID (no tiene rowid: esta consulta fallaba siempre); se recorre por su clave (type, id)
    const [ct, ci] = typeof st.shapeCursor === 'string' && st.shapeCursor ? st.shapeCursor.split('|') : ['', ''];
    const { results } = await c.db.prepare('SELECT type, id, poster FROM titles WHERE (type, id) > (?, ?) ORDER BY type, id LIMIT ?').bind(ct, ci, SHAPE_PER_RUN * 3).all();
    // Solo las que hay que pedir cuentan para el tope (las de metahub o sin carátula se saltan gratis)
    let asked = rows.length;
    for (const r of results) {
      st.shapeCursor = `${r.type}|${r.id}`;
      if (!r.poster || isOfficial(r.poster) || homeSet.has(`${r.type}:${r.id}`)) continue;
      rows.push(r);
      if (++asked >= SHAPE_PER_RUN) break;
    }
  }
  const fixes = [];
  await Promise.all(rows.map(async (r) => {
    const key = `${r.type}:${r.id}`;
    if (!r.poster || isOfficial(r.poster)) { if (homeSet.has(key)) st.shapeOk[key] = 1; return; }
    out.revisadas++;
    const size = await imageSize(r.poster);
    const bad = size === 'missing' || (size && size.w > size.h);
    const off = bad ? officialPoster(r.id) : null;
    if (off) fixes.push(c.db.prepare('UPDATE titles SET poster = ?, lp = 1 WHERE type = ? AND id = ?').bind(off, r.type, r.id));
    // Las del inicio ya revisadas se recuerdan (para no volver a pedirlas cada 6 h)
    if (homeSet.has(key) && (size || off)) st.shapeOk[key] = 1;
  }));
  const okKeys = Object.keys(st.shapeOk);
  if (okKeys.length > 600) for (const k of okKeys.slice(0, okKeys.length - 600)) delete st.shapeOk[k];
  if (fixes.length) await c.db.batch(fixes);
  out.cambiadas = fixes.length;
  out.moved = fromHome.length > 0 || st.shapeCursor !== startCursor || st.shapeHomeAt !== (p.shapeHomeAt || 0);
  return out;
}

// Ancho y alto de una imagen leyendo solo su comienzo (JPEG, PNG o WebP). null si no se pudo saber (se deja como
// está); 'missing' si la imagen ya no existe (404/410)
export async function imageSize(url) {
  let res;
  try {
    res = await fetch(url.replace(/^http:\/\//, 'https://'), { headers: { Range: 'bytes=0-24575' }, cf: { cacheTtl: 86400 } });
  } catch { return null; }
  if (res.status === 404 || res.status === 410) return 'missing';
  if (!res.ok) return null;
  const buf = new Uint8Array(await res.arrayBuffer());
  return parseImageSize(buf);
}

export function parseImageSize(b) {
  const u16 = (i) => (b[i] << 8) | b[i + 1];
  const u32 = (i) => ((b[i] << 24) | (b[i + 1] << 16) | (b[i + 2] << 8) | b[i + 3]) >>> 0;
  // PNG
  if (b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47) return { w: u32(16), h: u32(20) };
  // WebP
  if (b[0] === 0x52 && b[1] === 0x49 && b[2] === 0x46 && b[3] === 0x46 && b[8] === 0x57 && b[9] === 0x45 && b[10] === 0x42 && b[11] === 0x50) {
    const kind = String.fromCharCode(b[12], b[13], b[14], b[15]);
    if (kind === 'VP8 ') return { w: ((b[27] << 8) | b[26]) & 0x3fff, h: ((b[29] << 8) | b[28]) & 0x3fff };
    if (kind === 'VP8L') { const bits = b[21] | (b[22] << 8) | (b[23] << 16) | (b[24] << 24); return { w: (bits & 0x3fff) + 1, h: ((bits >> 14) & 0x3fff) + 1 }; }
    if (kind === 'VP8X') return { w: (b[24] | (b[25] << 8) | (b[26] << 16)) + 1, h: (b[27] | (b[28] << 8) | (b[29] << 16)) + 1 };
    return null;
  }
  // JPEG: se recorren los bloques hasta el que trae el tamaño (SOF0..SOF15 salvo DHT/JPG/DAC)
  if (b[0] === 0xff && b[1] === 0xd8) {
    let i = 2;
    while (i + 9 < b.length) {
      if (b[i] !== 0xff) { i++; continue; }
      const m = b[i + 1];
      if (m === 0xff) { i++; continue; }
      if (m >= 0xc0 && m <= 0xcf && m !== 0xc4 && m !== 0xc8 && m !== 0xcc) return { h: u16(i + 5), w: u16(i + 7) };
      if (m === 0xd8 || (m >= 0xd0 && m <= 0xd7) || m === 0x01) { i += 2; continue; }
      i += 2 + u16(i + 2);
    }
  }
  return null;
}
