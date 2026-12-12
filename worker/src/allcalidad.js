// AllCalidad (allcalidad.re), pedido del usuario 12-12: sitio latino con catálogo amplio de películas, series y animes
// (tema «gomovies»). A diferencia de GnulaHD/CineCalidad, RESPONDE a los servidores (no da 403 a Cloudflare), así que el
// Worker hace todo con su API JSON propia:
//   buscar:     GET /api/rest/search?query=<texto>&post_type=movies|tvshows|animes
//               → data.posts[{_id,title,slug,original_title,years,release_date,type}]
//   episodios:  GET /api/rest/episodes?post_id=<serie>   → [{_id,season_number,episode_number}]
//   reproducir: GET /api/rest/player?post_id=<id de película o episodio>  → [{lang,quality,url}]
// El idioma viene MARCADO EXPLÍCITO (lang: "latino") y la calidad "Full HD". El video vive en Vimeos
// (vimeos.net/embed-<código>), el mismo servidor de videoapi.la/LaMovie que la app YA sabe abrir («Vimeos guardado»,
// hosters.js). Así que AllCalidad = una fuente más que alimenta códigos de Vimeos: integración SOLO-API, sirve con la
// app ya instalada (mismo patrón que «LaMovie en línea»). REGLA 6: el código de Vimeos queda guardado (reportEmbeds),
// si AllCalidad cae el video se sigue viendo mientras Vimeos viva.
//
// Como el video es Vimeos (atado a la IP, su CDN da 403 a Cloudflare), el Worker NO puede probar el m3u8 (igual que
// videoapi.la): la verificación confirma que AllCalidad TIENE el título con player LATINO (como videoapiHas); la prueba
// real del video la hace la app al reproducir, y si falla en todas las fuentes, /dead lo oculta (REGLA 2).
//
// Su API no trae imdb/tmdb: se empareja por nombre (latino + original) y año ±1 de TMDB (tmdbInfo, la misma caché de
// GnulaHD). Prioridad media (con las fuentes gratis), pedido del usuario 12-12.
// Consumo: por título, la 1.ª vez 1 búsqueda + 1 player (+ 1 episodes en series), todo guardado (kv allcal:*). 1–2
// lecturas de kv por play; el video NO pasa por el Worker (lo abre la app). Se apaga con «allcalidad» en FUENTES_APAGADAS.
import { tmdbInfo } from './gnula.js';
import { tmdbGet, addTitles } from './catalog.js';
import { hosterItem, reportEmbeds } from './hosters.js';

export const ALLCALIDAD_ID = 'allcalidad';
const DAY = 86400000;
const KEEP = 3650 * DAY; // para siempre (REGLA 6)
const MISS = 2 * DAY; // «no está» (puede subirse después)
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';

let lastError = null;
let lastOk = null;
const fail = (e) => { lastError = String(e?.message || e).slice(0, 160); };

// Vimeos (vimeos.net/embed-<código> o /e/<código>); videoapp.zip es el mismo video pero por ruta /e/movie/<id>, no un
// código de Vimeos extraíble: nos quedamos con el de vimeos.net, que la app abre con Videoapi.extract
const VIMEOS = /vimeos\.[a-z]+\/(?:embed-|e\/)([A-Za-z0-9]+)/i;
const LATINO = /latino/i;
const NOT_LATINO = /castellano|espa[ñn]a|subt[ií]tul|\bsub\b|vose|japon/i;
// movie → «movies»; series → «tvshows» y, si no, «animes» (AllCalidad separa el anime)
const TYPES = { movie: ['movies'], series: ['tvshows', 'animes'] };

const norm = (s) => String(s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '')
  .replace(/\(\s*(19|20)\d\d\s*\)\s*$/, '').replace(/[^a-z0-9]+/g, ' ').trim();

async function api(c, path) {
  const r = await fetch(`${c.cfg.allcalidadUrl}/api/rest/${path}`, {
    headers: { 'User-Agent': UA, Accept: 'application/json' },
    signal: AbortSignal.timeout(6000),
  });
  if (!r.ok) throw new Error(`AllCalidad HTTP ${r.status}`);
  const d = await r.json();
  if (d?.error) throw new Error(String(d.message || 'AllCalidad error').slice(0, 80));
  return d?.data;
}

/** De los resultados del buscador, el post del tipo pedido que calza por nombre (latino u original) y año ±1. */
export function pickPost(posts, type, t) {
  // api() devuelve el objeto {posts:[...]} del buscador; aceptamos tanto el array como ese objeto
  const arr = Array.isArray(posts) ? posts : (Array.isArray(posts?.posts) ? posts.posts : []);
  const names = [t.name, t.original].map(norm).filter(Boolean);
  const ok = arr.filter((p) => TYPES[type].includes(p?.type) && p?._id > 0);
  const yearOf = (p) => Number(String(p.release_date || '').slice(0, 4))
    || Number(/\((\d{4})\)\s*$/.exec(p.title || '')?.[1]) || null;
  const yearOk = (p) => !t.year || !yearOf(p) || Math.abs(yearOf(p) - t.year) <= 1;
  return ok.find((p) => yearOk(p) && (names.includes(norm(p.title)) || names.includes(norm(p.original_title)))) || null;
}

/** De la respuesta del player, los códigos de Vimeos en LATINO (hasta 3). */
export function latinoCodes(data) {
  const out = [];
  for (const it of data || []) {
    const lang = String(it?.lang || '');
    if (!LATINO.test(lang) || NOT_LATINO.test(lang)) continue;
    const code = VIMEOS.exec(String(it?.url || ''))?.[1];
    if (code && !out.includes(code)) out.push(code);
  }
  return out.slice(0, 3);
}

// El _id del post (película o serie) en AllCalidad, o null. Guardado para siempre; «no está» 2 días
async function postOf(c, type, titleId) {
  const k = `allcal:p:${type}:${titleId}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.id || Date.now() < saved.fresh)) return saved.value?.id || null;
  const t = await tmdbInfo(c, type, titleId);
  if (!t?.name) return null;
  const queries = [...new Set([t.name, t.original].filter(Boolean))].slice(0, 2);
  let id = null;
  for (const pt of TYPES[type]) {
    for (const q of queries) {
      const posts = await api(c, `search?query=${encodeURIComponent(q)}&post_type=${pt}`).catch(() => null);
      const p = pickPost(posts, type, t);
      if (p) { id = p._id; break; }
    }
    if (id) break;
  }
  await c.cache.set(k, { id }, id ? KEEP : MISS, id ? KEEP : MISS).catch(() => {});
  return id;
}

// El _id del episodio (series). La lista completa de episodios se guarda 1 día (una llamada trae todas las temporadas)
async function episodeId(c, serieId, season, episode) {
  const map = await c.cache.swr(`allcal:eps:${serieId}`, DAY, async () => {
    const eps = await api(c, `episodes?post_id=${serieId}`);
    const out = {};
    for (const e of eps || []) {
      if (e?._id > 0) out[`${Number(e.season_number)}:${Number(e.episode_number)}`] = e._id;
    }
    return out;
  }, 7 * DAY).catch(() => null);
  return map?.[`${Number(season)}:${Number(episode)}`] || null;
}

// Los códigos de Vimeos latinos del título o episodio. Guardado para siempre (REGLA 6); «no está» 2 días
async function allcalidadCodes(c, type, id) {
  const k = `allcal:c:${type}:${id}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.codes?.length || Date.now() < saved.fresh)) return saved.value?.codes || [];
  const [titleId, season, episode] = id.split(':');
  const post = await postOf(c, type, titleId);
  let codes = [];
  if (post) {
    let pid = post;
    if (type === 'series') pid = await episodeId(c, post, season, episode);
    if (pid) codes = await api(c, `player?post_id=${pid}`).then(latinoCodes).catch(() => []);
  }
  await c.cache.set(k, { codes }, codes.length ? KEEP : MISS, codes.length ? KEEP : MISS).catch(() => {});
  return codes;
}

// ---------- Catálogo (cron): recorre el listado de AllCalidad y agrega los títulos latinos que falten ----------
// Pedido del usuario 12-12 («Sí, agregar títulos nuevos»). Su API no trae IMDb/TMDB: se empareja por nombre (original +
// latino) y año ±1 con TMDB, ESTRICTO (el nombre normalizado debe coincidir), para no meter títulos equivocados. El
// video es Vimeos (el Worker no lo prueba, como videoapi.la): el título entra y la verificación lo confirma con
// allcalidadCheck; si al reproducir falla en todas las fuentes, /dead lo oculta al instante (REGLA 2). Se puede dejar
// solo como video con ALLCALIDAD_CATALOG = "0".
// Estado (kv allcal:cat): recorre movies → tvshows → animes, página por página (16/pág); al completar, espera 24 h y
// reinicia en movies (las primeras páginas son lo más nuevo). slug → IMDb se guarda (allcal:s:<slug>) para no repetir TMDB.
const CAT_KEY = 'allcal:cat';
const REFRESH = DAY;
const PTS = ['movies', 'tvshows', 'animes'];
const TMDB_KIND = { movies: 'movie', tvshows: 'tv', animes: 'tv' };

async function listingPage(c, pt, page) {
  const data = await api(c, `listing?page=${page}&post_type=${pt}&posts_per_page=16&genres=&years=`);
  return { posts: data?.posts || [], last: Number(data?.pagination?.last_page) || 1 };
}

// Un título de AllCalidad → su IMDb por TMDB (nombre + año estricto). 1–2 subpeticiones; guardado para no repetir
async function resolveImdb(c, pt, post) {
  const slug = post.slug || String(post._id || '');
  if (!slug) return null;
  const k = `allcal:s:${slug}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved) return saved.value?.imdb ? saved.value : null;
  const kind = TMDB_KIND[pt];
  const title = post.title || '';
  const original = post.original_title || '';
  const year = Number(String(post.release_date || '').slice(0, 4)) || null;
  const want = [original, title].map(norm).filter(Boolean);
  let found = null;
  for (const q of [...new Set([original, title].filter(Boolean))].slice(0, 2)) {
    const d = await tmdbGet(c, `/search/${kind}`, { query: q, ...(year ? { year } : {}), language: 'es-MX' }).catch(() => null);
    for (const r of (d?.results || []).slice(0, 5)) {
      const names = [r.title, r.name, r.original_title, r.original_name].map(norm).filter(Boolean);
      const ry = Number(String(r.release_date || r.first_air_date || '').slice(0, 4)) || null;
      if (!names.some((n) => want.includes(n))) continue;
      if (year && ry && Math.abs(ry - year) > 1) continue;
      const ext = await tmdbGet(c, `/${kind}/${r.id}/external_ids`, {}).catch(() => null);
      const imdb = ext?.imdb_id || '';
      if (/^tt\d+$/.test(imdb)) {
        found = { imdb, type: kind === 'tv' ? 'series' : 'movie', title: r.title || r.name || title, year: ry, poster: r.poster_path ? `https://image.tmdb.org/t/p/w342${r.poster_path}` : null };
        break;
      }
    }
    if (found) break;
  }
  await c.cache.set(k, found || { imdb: '' }, found ? 365 * DAY : 30 * DAY, found ? 3650 * DAY : 30 * DAY).catch(() => {});
  // Ya conocemos el _id del post en AllCalidad: lo dejamos listo bajo la clave que lee postOf (allcal:p:<tipo>:<imdb>),
  // así el play cold NO necesita el buscador (ahorra ~0,6 s) y AllCalidad cabe en el tope de 1 s de la app desde la 1.ª
  // reproducción de cualquier título ya recorrido por el cron. 0 subpeticiones (solo 1 escritura barata de kv). REGLA 6.
  if (found?.imdb && post._id > 0) {
    await c.cache.set(`allcal:p:${found.type}:${found.imdb}`, { id: post._id }, KEEP, KEEP).catch(() => {});
  }
  return found;
}

// ¿Hay recorrido pendiente? (sin subpeticiones)
export async function allcalidadDue(c) {
  if (!c.cfg.allcalidadEnabled || !c.cfg.allcalidadCatalog) return false;
  const st = (await c.cache.get(CAT_KEY).catch(() => null))?.value;
  if (!st) return true;
  if (st.pt !== 'movies' || st.page !== 1) return true; // a mitad de recorrido
  return Date.now() - (st.at || 0) > REFRESH; // completó: espera 24 h y reinicia para novedades
}

// Una vuelta del cron (dentro de /v1/internal/allcalidad, con su propio cupo de 50 subpeticiones): 1 página (16 títulos)
export async function allcalidadStep(c) {
  if (!c.cfg.allcalidadEnabled || !c.cfg.allcalidadCatalog) return { skipped: 'apagada' };
  const st = (await c.cache.get(CAT_KEY).catch(() => null))?.value || { at: 0, pt: 'movies', page: 1, pages: {} };
  if (!PTS.includes(st.pt)) { st.pt = 'movies'; st.page = 1; }
  try {
    const { posts, last } = await listingPage(c, st.pt, st.page);
    st.pages = { ...st.pages, [st.pt]: last };
    const add = [];
    for (const post of posts) {
      const t = await resolveImdb(c, st.pt, post).catch(() => null);
      if (t?.imdb) add.push({ type: t.type, id: t.imdb, title: t.title, year: t.year ?? null, poster: t.poster ?? null });
    }
    const added = add.length ? await addTitles(c, add).catch(() => 0) : 0;
    if (st.page < last) {
      st.page++;
    } else {
      const i = PTS.indexOf(st.pt);
      if (i < PTS.length - 1) { st.pt = PTS[i + 1]; st.page = 1; } else { st.pt = 'movies'; st.page = 1; st.at = Date.now(); }
    }
    await c.cache.set(CAT_KEY, st, 3650 * DAY).catch(() => {});
    lastOk = new Date().toISOString();
    return { pt: st.pt, page: st.page, last, read: posts.length, added };
  } catch (err) {
    fail(err);
    return { error: lastError };
  }
}

// ---------- Play (streams.js). Solo la app que sabe abrir Vimeos (hs=1), como «LaMovie en línea» ----------
export async function allcalidadCandidates(c, type, id, { priority, hs }) {
  if (!c.cfg.allcalidadEnabled || !hs) return [];
  if (type === 'series' && id.split(':').length < 3) return [];
  try {
    const codes = await allcalidadCodes(c, type, id);
    if (!codes.length) return [];
    lastOk = new Date().toISOString();
    // REGLA 6: los códigos quedan guardados en el título (reportEmbeds no escribe si ya estaban)
    c.ctx.waitUntil(reportEmbeds(c, type, id, { found: codes.map((code) => ({ h: 'vimeos', c: code })) }).catch(() => {}));
    return codes
      .map((code) => hosterItem('vimeos', code, priority, 'AllCalidad'))
      .filter(Boolean)
      .map((it) => ({ ...it, pool: { ...it.pool, id: ALLCALIDAD_ID }, accountId: ALLCALIDAD_ID, src: { ...it.src, id: ALLCALIDAD_ID } }));
  } catch (err) {
    fail(err);
    return [];
  }
}

// ---------- Verificación (verify.js): 1 tiene latino, 0 no lo tiene, null no se supo ----------
// El video es Vimeos (el Worker no puede probarlo, como videoapi.la): confirma que AllCalidad tiene el título en latino.
// La prueba real del video la hace la app; si falla en todas las fuentes, /dead lo oculta (REGLA 2).
export async function allcalidadCheck(c, type, id) {
  if (!c.cfg.allcalidadEnabled) return 0;
  try {
    const codes = await allcalidadCodes(c, type, type === 'series' ? `${id}:1:1` : id);
    return codes.length ? 1 : 0;
  } catch {
    return null;
  }
}

// ---------- Diagnóstico (/v1/allcalidad): paso a paso, para ver dónde falla desde el Worker ----------
export async function allcalidadProbe(c, type, id) {
  const out = { type, id, enabled: Boolean(c.cfg.allcalidadEnabled), url: c.cfg.allcalidadUrl };
  try {
    const [titleId, season, episode] = id.split(':');
    out.tmdb = await tmdbInfo(c, type, titleId).catch((e) => ({ error: String(e?.message || e) }));
    const t = out.tmdb;
    if (t?.name || t?.original) {
      out.queries = [];
      for (const pt of TYPES[type]) {
        for (const q of [...new Set([t.name, t.original].filter(Boolean))].slice(0, 2)) {
          const posts = await api(c, `search?query=${encodeURIComponent(q)}&post_type=${pt}`).catch((e) => ({ error: String(e?.message || e) }));
          const arr = Array.isArray(posts?.posts) ? posts.posts : (Array.isArray(posts) ? posts : []);
          const p = pickPost(arr, type, t);
          out.queries.push({ pt, q, got: arr.length, titles: arr.slice(0, 4).map((x) => `${x.title} [${x.type}]`), picked: p?._id || null });
          if (p) {
            out.post = p._id;
            let pid = p._id;
            if (type === 'series') pid = await episodeId(c, p._id, season, episode).catch(() => null);
            out.playerId = pid;
            if (pid) {
              const player = await api(c, `player?post_id=${pid}`).catch((e) => ({ error: String(e?.message || e) }));
              out.player = Array.isArray(player) ? player.map((x) => ({ lang: x.lang, quality: x.quality, url: x.url })) : player;
              out.codes = Array.isArray(player) ? latinoCodes(player) : [];
            }
            break;
          }
        }
        if (out.post) break;
      }
    }
  } catch (err) {
    out.error = String(err?.message || err);
  }
  return out;
}

// ---------- /v1/status ----------
export async function allcalidadStatus(c) {
  const on = Boolean(c.cfg.allcalidadEnabled);
  const st = on && c.cfg.allcalidadCatalog ? (await c.cache.get(CAT_KEY).catch(() => null))?.value : null;
  return {
    id: ALLCALIDAD_ID,
    name: 'AllCalidad (gomovies: latino Full HD por Vimeos, películas, series y animes; la saca la app)',
    available: on,
    catalog: c.cfg.allcalidadCatalog ? (st ? { pt: st.pt, page: st.page, pages: st.pages, lastFullAt: st.at ? new Date(st.at).toISOString() : null } : 'pendiente') : 'solo video',
    accounts: [{
      account: 'AllCalidad (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: c.cfg.allcalidadUrl.replace(/^https?:\/\//, ''),
    }],
  };
}
