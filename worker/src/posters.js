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
  if (!c.cfg.tmdbKey) return { skipped: 'sin TMDB_API_KEY' };
  const p = state.posters ? JSON.parse(state.posters) : {};
  if (Date.now() - (p.at || 0) < EVERY_MS) return { skipped: 'no toca' };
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
