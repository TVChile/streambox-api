// Catálogo de Nuve+ guardado en D1 (17-11, pedido del usuario: «haz la descarga del catálogo de Nuve y guárdalo en
// D1, así de simple; después se consulta a D1 y no a Nuve»). EXCEPCIÓN a la REGLA 4 autorizada por el usuario SOLO
// para esto: se piden las LISTAS del catálogo (como una persona navegando la app), nunca videos ni enlaces.
// Cuidado de la cuenta: solo la principal y solo si no está descansando (límite/rechazo); 3 páginas cada 5 min (el
// cron), de a una; si Nuve+ responde mal (401/403/429/5xx) se detiene 24 h. Cuando el catálogo completo ya está, una
// vez al día solo las 2 primeras páginas de cada lista (las novedades). Cada título entra al índice (búsqueda, filas)
// como reproducible de confianza (`trust`, igual que antes del 02-11), así la búsqueda y el catálogo consultan D1.
// Se apaga con NUVE_CATALOG = "0" en wrangler.toml.
// Consumo: 3 subpeticiones a Nuve+ por vuelta mientras baja (luego ~2 por lista al día); D1: los títulos nuevos (1
// fila + búsqueda) y 1 escritura por título que pasa a reproducible; el avance, 1 escritura por vuelta.
import { nuveCatalogAccount } from './nuve.js';
import { addTitles } from './catalog.js';
import { trust } from './verify.js';

const KEY = 'nuvecat';
const PAGES_PER_RUN = 3;
const DAY = 24 * 3600 * 1000;
const REFRESH_PAGES = 2;

export async function nuveCatalogStep(c) {
  if (!c.cfg.nuveCatalog) return { skipped: 'apagado' };
  const st = (await c.cache.get(KEY).catch(() => null))?.value || {};
  const now = Date.now();
  if (st.pauseUntil && now < st.pauseUntil) return { skipped: 'en pausa' };
  const all = st.lists?.length && st.lists.every((l) => l.done);
  if (all && now - (st.doneAt || 0) < DAY) return { skipped: 'al día' };
  const account = await nuveCatalogAccount(c);
  if (!account) return { skipped: 'sin cuenta o descansando' };
  const base = account.replace(/\/manifest\.json$/i, '');
  const get = async (path) => {
    const res = await fetch(base + path, { headers: { 'User-Agent': 'Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36' }, signal: AbortSignal.timeout(15000) });
    if (!res.ok) { const e = new Error(`HTTP ${res.status}`); e.status = res.status; throw e; }
    return res.json();
  };
  const out = { pages: 0, titles: 0 };
  try {
    if (!st.lists?.length) {
      // Las listas del catálogo (sin las que exigen un filtro, como «por género»)
      const m = await get('/manifest.json');
      st.lists = (m.catalogs || [])
        .filter((x) => (x.type === 'movie' || x.type === 'series') && !(x.extra || []).some((e) => e.isRequired) && !(x.extraRequired || []).length)
        .map((x) => ({ type: x.type, id: x.id, skip: 0, done: false, pages: 0 }));
      out.lists = st.lists.length;
    } else if (all) {
      // Catálogo completo: hoy solo las novedades (primeras páginas de cada lista)
      st.lists.forEach((l) => Object.assign(l, { skip: 0, done: false, pages: 0 }));
      st.refresh = true;
    }
    for (let i = 0; i < PAGES_PER_RUN; i++) {
      const l = st.lists.find((x) => !x.done);
      if (!l) break;
      const data = await get(`/catalog/${l.type}/${encodeURIComponent(l.id)}${l.skip ? `/skip=${l.skip}` : ''}.json`);
      out.pages++;
      const metas = data.metas || [];
      const items = metas.filter((x) => /^tt\d+$/.test(x.imdb_id || x.id || '')).map((x) => ({
        type: l.type === 'series' ? 'series' : 'movie',
        id: x.imdb_id || x.id,
        title: x.name || '',
        year: Number(String(x.releaseInfo || x.year || '').slice(0, 4)) || null,
        poster: x.poster || null,
      })).filter((x) => x.title);
      if (items.length) {
        await addTitles(c, items);
        await trust(c, items);
        out.titles += items.length;
      }
      l.skip += metas.length;
      l.pages++;
      if (!metas.length || (st.refresh && l.pages >= REFRESH_PAGES)) l.done = true;
    }
    if (st.lists.every((x) => x.done)) { st.doneAt = now; st.refresh = false; out.finished = true; }
  } catch (err) {
    // Nuve+ respondió mal: se deja tranquila 24 h (REGLA 4: nunca insistir)
    out.error = err.message;
    if (err.status === 401 || err.status === 403 || err.status === 429 || (err.status >= 500)) st.pauseUntil = now + DAY;
  }
  st.at = now;
  await c.cache.set(KEY, st, 365 * DAY);
  return out;
}

// Para /v1/status: cuánto lleva
export async function nuveCatalogStatus(c) {
  const st = (await c.cache.get(KEY).catch(() => null))?.value || {};
  const lists = st.lists || [];
  return { lists: lists.length, done: lists.filter((l) => l.done).length, titlesSeen: lists.reduce((n, l) => n + (l.skip || 0), 0), doneAt: st.doneAt ? new Date(st.doneAt).toISOString() : null, pauseUntil: st.pauseUntil ? new Date(st.pauseUntil).toISOString() : null };
}
