// Cosecha de enlaces fijos (la hace el cron, de a poco): así un título tiene su video de dirección fija
// guardado (saved_links) aunque nadie lo haya reproducido todavía, y sigue funcionando si la fuente se cae.
//   - Solo fuentes sin límite de reproducciones (las de PLAY_LIMITED_ADDONS nunca: gastarían cupo).
//   - Solo películas: en series cada episodio es una lista aparte (se guardan al reproducirlos).
//   - Por película y fuente: se miran sus 2 mejores enlaces con una verificación de 1 byte (sin bajar video)
//     y se guarda el primero que sea fijo. Las que ya tienen uno guardado se saltan.
//   - harvestPerRun películas cada harvestEveryMinutes; recorre el catálogo y vuelve a empezar a los 30 días.
// Coste por vuelta: hasta harvestPerRun × (1 lista + 2 verificaciones) subpeticiones, unas pocas lecturas
// por clave y 1 escritura por enlace nuevo + 1 de avance.
import { getPools } from './accounts.js';
import { lightCheck, streamAllowed } from './health.js';
import { describe, permanentUrl, saveLink } from './streams.js';

const PASS_EVERY_MS = 30 * 24 * 3600 * 1000;
const PER_SOURCE = 2;

export async function harvestStep(c, state) {
  const { db, cfg } = c;
  if (!cfg.harvestPerRun) return { skipped: 'desactivada' };
  const h = state.harvest ? JSON.parse(state.harvest) : {}; // { cursor, at, done }
  if (Date.now() - (h.at || 0) < cfg.harvestEveryMinutes * 60000) return { skipped: 'no toca' };
  if (h.done && Date.now() - h.done < PASS_EVERY_MS) return { skipped: 'pasada al día' };
  const pools = (await getPools(c)).filter((p) => p.available && !p.playOnly && !cfg.playLimitedAddons.includes(p.id));
  if (!pools.length) return { skipped: 'sin fuentes sin límite' };

  // Las más nuevas primero, por clave primaria (lee solo harvestPerRun filas)
  const cursor = (!h.done && h.cursor) || '￿';
  const { results: rows } = await db
    .prepare("SELECT id FROM titles WHERE type = 'movie' AND id < ? ORDER BY id DESC LIMIT ?")
    .bind(cursor, cfg.harvestPerRun)
    .all();
  let saved = 0;
  for (const { id } of rows) {
    const key = `movie:${id}`;
    if (await db.prepare('SELECT 1 FROM saved_links WHERE title_key = ? LIMIT 1').bind(key).first()) continue;
    for (const pool of pools.filter((p) => p.supports('stream', 'movie', id))) {
      let streams = [];
      try {
        ({ streams = [] } = (await pool.request(`/stream/movie/${encodeURIComponent(id)}.json`, undefined, cfg.listTimeoutMs)).data);
      } catch {
        continue; // la fuente no respondió: esta película queda para la próxima pasada
      }
      const best = streams
        .filter((s) => !s.behaviorHints?.proxyHeaders && streamAllowed(pool, s))
        .map((stream) => ({ stream, info: describe(stream) }))
        .sort((a, b) => b.info.quality - a.info.quality)
        .slice(0, PER_SOURCE);
      for (const s of best) {
        const check = await lightCheck(c, s.stream);
        if (check.ok && permanentUrl(check.finalUrl, pool.accounts[0].baseUrl)) {
          await saveLink(c, key, check.finalUrl, pool.id, s);
          saved++;
          break;
        }
      }
    }
  }
  const next = { at: Date.now(), cursor: rows.length ? rows[rows.length - 1].id : null, done: rows.length < cfg.harvestPerRun ? Date.now() : 0 };
  await db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('harvest', ?)").bind(JSON.stringify(next)).run();
  return { revisadas: rows.length, guardadas: saved, terminada: Boolean(next.done) };
}
