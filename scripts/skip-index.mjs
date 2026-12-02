// Índice IMDb → MyAnimeList para «Omitir intro» en anime (02-12, pedido del usuario: «que cubra todo»).
// AniSkip (api.aniskip.com) tiene la intro (op) y los créditos (ed) de casi todo el anime, pero busca por el número de
// MyAnimeList y nuestros títulos usan el de IMDb. La lista pública Fribb/anime-lists (GitHub, ~7,5 MB) une los dos, con
// la temporada de TVDB y el desfase de capítulos (temporadas partidas en dos).
// Sale como archivos estáticos en Pages: skip/mal/<2 últimos dígitos del id de IMDb>.json, ~100 archivos chicos:
//   { "tt0409591": [[temporada, mal, desfase], …] }   (temporada -1 = numeración absoluta, sin temporada de TVDB)
// La API lee solo el archivo del título (skip.js, en memoria 6 h). 0 Worker/D1 aquí. Corre en cada publicación de la
// web (scripts/deploy-web.mjs); si la lista no se puede bajar se publica la de la vuelta anterior (.anime-copias/skip).
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const FRIBB = 'https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-full.json';

// Arma los archivos a partir de la lista de Fribb (exportada para la prueba)
export function malShards(fribb) {
  const shards = {};
  let n = 0;
  for (const e of fribb || []) {
    const mal = Number(e?.mal_id);
    if (!mal || !e.imdb_id) continue;
    const type = String(e.type || '').toUpperCase();
    if (type === 'MOVIE') continue; // las películas no tienen intro que saltar
    const imdbs = Array.isArray(e.imdb_id) ? e.imdb_id : [e.imdb_id];
    const tvdb = Number(e.season?.tvdb);
    const season = Number.isFinite(tvdb) && e.season?.tvdb != null ? tvdb : -1;
    const offset = Number(e.episode_offset?.tvdb ?? 0) || 0;
    for (const id of imdbs) {
      if (!/^tt\d+$/.test(id)) continue;
      const k = id.slice(-2);
      const list = ((shards[k] ||= {})[id] ||= []);
      if (!list.some((x) => x[1] === mal)) { list.push([season, mal, offset]); n++; }
    }
  }
  for (const body of Object.values(shards)) for (const list of Object.values(body)) list.sort((a, b) => a[0] - b[0] || a[2] - b[2]);
  return { shards, n };
}

export async function buildSkipIndex(keepDir, outDir) {
  mkdirSync(keepDir, { recursive: true });
  let fribb = null;
  try {
    const r = await fetch(FRIBB, { signal: AbortSignal.timeout(60000) });
    if (!r.ok) throw new Error(`HTTP ${r.status}`);
    fribb = await r.json();
  } catch (err) {
    console.warn('[skip] sin lista IMDb↔MyAnimeList nueva:', err.message);
  }
  const dir = join(keepDir, 'mal');
  if (fribb) {
    const { shards, n } = malShards(fribb);
    mkdirSync(dir, { recursive: true });
    for (let i = 0; i < 100; i++) {
      const k = String(i).padStart(2, '0');
      writeFileSync(join(dir, `${k}.json`), JSON.stringify(shards[k] || {}));
    }
    console.log(`[skip] índice de anime: ${n} uniones IMDb → MyAnimeList`);
  }
  if (!existsSync(join(dir, '00.json'))) return false;
  mkdirSync(join(outDir, 'skip', 'mal'), { recursive: true });
  for (let i = 0; i < 100; i++) {
    const k = String(i).padStart(2, '0');
    writeFileSync(join(outDir, 'skip', 'mal', `${k}.json`), readFileSync(join(dir, `${k}.json`)));
  }
  return true;
}

// Para probarlo a mano: node scripts/skip-index.mjs <carpeta de salida>
if (import.meta.url === `file://${process.argv[1]}`) await buildSkipIndex('.anime-copias/skip', process.argv[2] || '.web-dist');
