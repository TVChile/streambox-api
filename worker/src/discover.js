// Descubrimiento (lo hace el cron, de a poco), como Stremio: el catálogo base es lo popular de Cinemeta
// (todo IMDb). Para cada título que aún no está en el catálogo, se pregunta a las fuentes sin límite de
// reproducciones (Addon Latam…) si tienen enlaces. Si alguna lo tiene, entra al catálogo (filas, buscador)
// y, de paso, se guarda su enlace fijo (saved_links) si lo hay.
//   - Nunca se pregunta a fuentes con límite (PLAY_LIMITED_ADDONS): no gasta reproducciones.
//   - Populares y destacadas, películas y series, alternadas; en series se pregunta por el 1.er episodio.
//   - discoverPerRun títulos cada discoverEveryMinutes, hasta discoverDepth por tipo; luego espera 7 días.
// Coste por vuelta: 1 página de Cinemeta (en caché) + hasta discoverPerRun listas y 2 verificaciones de
// 1 byte por título encontrado; ~1 lectura por clave por título; escrituras solo por títulos nuevos.
import { getPools } from './accounts.js';
import { addTitles, cinemetaPage, inCatalog } from './catalog.js';
import { lightCheck } from './health.js';
import { describe, permanentUrl, saveLink } from './streams.js';

const PASS_EVERY_MS = 7 * 24 * 3600 * 1000;
const PAGE = 100;
// Listas de Cinemeta que se recorren (las mismas de las filas del inicio), alternándose
const LISTS = [
  { type: 'movie', cat: 'top' },
  { type: 'series', cat: 'top' },
  { type: 'movie', cat: 'imdbRating' },
  { type: 'series', cat: 'imdbRating' },
];

export async function discoverStep(c, state) {
  const { db, cfg } = c;
  if (!cfg.discoverPerRun) return { skipped: 'desactivado' };
  const d = state.discover ? JSON.parse(state.discover) : {}; // { pos: { 'movie.top': n, … }, turn, at, done }
  if (Date.now() - (d.at || 0) < cfg.discoverEveryMinutes * 60000) return { skipped: 'no toca' };
  if (d.done && Date.now() - d.done < PASS_EVERY_MS) return { skipped: 'pasada al día' };
  if (d.done) Object.assign(d, { pos: {}, done: 0 });
  d.pos ||= {};
  const pools = (await getPools(c)).filter((p) => p.available && !cfg.playLimitedAddons.includes(p.id));
  if (!pools.length) return { skipped: 'sin fuentes sin límite' };

  // Lista de esta vuelta: se alternan; la que ya llegó al fondo se salta
  const open = LISTS.filter((l) => (d.pos[`${l.type}.${l.cat}`] || 0) < cfg.discoverDepth);
  if (!open.length) {
    await save(db, { ...d, at: Date.now(), done: Date.now() });
    return { terminado: true };
  }
  const { type, cat } = open[(d.turn || 0) % open.length];
  const listKey = `${type}.${cat}`;
  const pos = d.pos[listKey] || 0;
  const skip = Math.floor(pos / PAGE) * PAGE;
  let page;
  try {
    page = await c.cache.swr(`discover:${listKey}:${skip}`, 6 * 3600 * 1000, () => cinemetaPage(c, type, cat, skip));
  } catch (err) {
    await save(db, { ...d, at: Date.now() }); // Cinemeta no respondió: se reintenta en la próxima vuelta, no antes
    return { error: err.message };
  }
  const slice = page.slice(pos - skip, pos - skip + cfg.discoverPerRun);
  const known = new Set((await inCatalog(db, type, slice)).map((i) => i.id));
  const fresh = slice.filter((i) => !known.has(i.id));

  // Cada título nuevo: ¿lo tiene alguna fuente sin límite? (en paralelo)
  const found = (
    await Promise.all(
      fresh.map(async (item) => {
        const streamId = type === 'series' ? `${item.id}:1:1` : item.id;
        for (const pool of pools.filter((p) => p.supports('stream', type, item.id))) {
          let streams = [];
          try {
            ({ streams = [] } = (await pool.request(`/stream/${type}/${encodeURIComponent(streamId)}.json`, undefined, cfg.listTimeoutMs)).data);
          } catch {
            continue;
          }
          const usable = streams.filter((s) => s.url);
          if (!usable.length) continue;
          // De paso, su enlace fijo (los 2 mejores, verificación de 1 byte)
          const best = usable
            .filter((s) => !s.behaviorHints?.proxyHeaders)
            .map((stream) => ({ stream, info: describe(stream) }))
            .sort((a, b) => b.info.quality - a.info.quality)
            .slice(0, 2);
          for (const s of best) {
            const check = await lightCheck(c, s.stream);
            if (check.ok && permanentUrl(check.finalUrl, pool.accounts[0].baseUrl)) {
              await saveLink(c, `${type}:${streamId}`, check.finalUrl, pool.id, s);
              break;
            }
          }
          return item;
        }
        return null;
      }),
    )
  ).filter(Boolean);
  const added = found.length ? await addTitles(c, found) : 0;

  const next = pos + slice.length;
  // Página corta o vacía: Cinemeta no tiene más de este tipo
  const end = slice.length < cfg.discoverPerRun && page.length < PAGE ? cfg.discoverDepth : next;
  await save(db, { ...d, pos: { ...d.pos, [listKey]: end }, turn: (d.turn || 0) + 1, at: Date.now() });
  return { lista: listKey, desde: pos, revisados: slice.length, nuevos: fresh.length, encontrados: found.length, agregados: added };
}

const save = (db, d) => db.prepare("INSERT OR REPLACE INTO state (key, value) VALUES ('discover', ?)").bind(JSON.stringify(d)).run();
