// «Top 10 de la semana en Chile» con sustento (14-12, pedido del usuario: «que el top10 tenga sustento»). Antes era el
// orden de popularidad de IMDb en todo el mundo (Cinemeta). Ahora sale de datos reales, en este orden de peso:
//   1) EL TOP 10 OFICIAL DE NETFLIX EN CHILE (películas y series de las últimas semanas: lo publica Netflix cada martes;
//      lo baja scripts/top10-index.mjs a Pages, top10/cl.json). Puntos por puesto (el 1.º 10, el 10.º 1) × el peso de
//      la semana (la más nueva 1; la anterior 0,45; después 0,2 y 0,1): lo que sigue arriba varias semanas suma.
//   2) LO QUE SE VE EN LA APP: títulos que vieron 2 o más hogares distintos en los últimos 7 días (con 1 solo hogar no
//      cuenta: no es tendencia y diría qué ve una familia). Suma 2,5 por hogar (lo de hace días pesa menos).
// Solo entra lo que se puede ver (REGLA 2: /v1/home lo filtra con playable); si con eso no llegan a 10, se completa con
// lo más popular del momento (Cinemeta), intercalando películas y series (daily.js, arrangeDay).
//
// Consumo: 1 vez al día para todos (kv `top10cl:<día>`): 1 subpetición a Pages + 1 consulta a D1 sobre los estados de
// los perfiles (solo los que cambiaron en 7 días; la cuenta la hace SQLite con json_each) + 1 lectura de `titles` por
// clave primaria (≤ 60 ids) + 1 escritura. Las peticiones de la app: 0 (va dentro del inicio, que ya se pide).
const URL_DEF = 'https://tvchile.pages.dev/top10/cl.json';
const DAY = 24 * 3600 * 1000;
const WEEK_W = [1, 0.45, 0.2, 0.1];
const HH_PTS = 2.5;
const MAX = 40;

// Puntos de Netflix Chile por título: «movie:tt…» → { pts, best: { week, rank } }
export function netflixPoints(idx) {
  const weeks = (idx?.weeks || []).slice(0, WEEK_W.length);
  const out = new Map();
  for (const it of idx?.items || []) {
    const w = weeks.indexOf(it.week);
    if (w < 0 || !/^tt\d+$/.test(it.id || '') || !(it.rank >= 1 && it.rank <= 10)) continue;
    const k = `${it.type}:${it.id}`;
    const e = out.get(k) || { pts: 0, best: null };
    e.pts += (11 - it.rank) * WEEK_W[w];
    if (!e.best || w < e.best.w || (w === e.best.w && it.rank < e.best.rank)) e.best = { w, week: it.week, rank: it.rank };
    out.set(k, e);
  }
  return out;
}

// Lo que vieron los hogares en los últimos 7 días: «movie:tt…» → hogares (con su peso por cercanía). Un hogar = una
// familia (todos sus perfiles, también de visita en otra casa) o un equipo sin familia. Cuenta: una película vista al
// menos un 25 %, o una serie con algún capítulo empezado. La cuenta la hace SQLite (json_each): 1 consulta
export async function householdPlays(c, now = Date.now()) {
  const since = now - 7 * DAY;
  const { results = [] } = await c.db
    .prepare(
      `SELECT COALESCE(f.family_id, p.profile_id) AS hh, j.key AS k, json_extract(j.value, '$.l') AS l,
        json_extract(j.value, '$.mc') AS mc, json_array_length(j.value, '$.es') AS ne
       FROM fam_pstate p LEFT JOIN fam_profiles f ON f.id = p.profile_id
       JOIN json_each(p.data, '$.hist') j
       WHERE p.updated_at > ?1 AND json_extract(j.value, '$.l') > ?1`,
    )
    .bind(since)
    .all()
    .catch((e) => { console.error('[top10] hogares', e.message); return { results: [] }; });
  const by = new Map(); // k → Map(hogar → peso)
  for (const r of results) {
    if (!/^(movie|series):tt\d+$/.test(r.k || '')) continue;
    const ok = r.k.startsWith('series:') ? (r.ne || 0) > 0 : (r.mc || 0) >= 0.25;
    if (!ok) continue;
    const w = Math.pow(0.5, Math.max(0, now - (r.l || now)) / (3 * DAY)); // lo de hace 3 días pesa la mitad
    const m = by.get(r.k) || new Map();
    m.set(r.hh, Math.max(m.get(r.hh) || 0, w));
    by.set(r.k, m);
  }
  const out = new Map();
  for (const [k, m] of by) if (m.size >= 2) out.set(k, [...m.values()].reduce((a, b) => a + b, 0));
  return out;
}

// Puntaje final (sin mirar si se puede ver). Devuelve [{ k, pts, why }] ordenado
export function rankTop(nf, hh) {
  const all = new Map();
  for (const [k, e] of nf) all.set(k, { k, pts: e.pts, why: `netflix-cl #${e.best.rank} ${e.best.week}` });
  for (const [k, v] of hh) {
    const e = all.get(k) || { k, pts: 0, why: '' };
    e.pts += HH_PTS * v;
    e.why = [e.why, `app ${v.toFixed(1)} hogares`].filter(Boolean).join(' + ');
    all.set(k, e);
  }
  return [...all.values()].sort((a, b) => b.pts - a.pts);
}

// Los candidatos del día con nombre y póster del catálogo (en latino). [{ id, type, title, year, poster }] en orden
export async function top10Candidates(c, day) {
  return c.cache.swr(`top10cl:${day}`, 26 * 3600 * 1000, async () => {
    let idx = null;
    try {
      const r = await fetch(c.cfg.top10Url || URL_DEF, { signal: AbortSignal.timeout(8000), cf: { cacheTtl: 3600 } });
      if (r.ok && /json/.test(r.headers.get('content-type') || '')) idx = await r.json(); // sin índice publicado, Pages entrega HTML
    } catch (e) { console.error('[top10] índice', e.message); }
    const [nf, hh] = [netflixPoints(idx), await householdPlays(c)];
    const ranked = rankTop(nf, hh).slice(0, MAX);
    if (!ranked.length) return { items: [], week: idx?.weeks?.[0] || null };
    const ids = [...new Set(ranked.map((x) => x.k.slice(x.k.indexOf(':') + 1)))];
    const { results = [] } = await c.db
      .prepare(`SELECT type, id, title, year, poster FROM titles WHERE id IN (${ids.map(() => '?').join(',')})`)
      .bind(...ids)
      .all()
      .catch(() => ({ results: [] }));
    const meta = new Map(results.map((r) => [`${r.type}:${r.id}`, r]));
    const items = [];
    for (const x of ranked) {
      const m = meta.get(x.k);
      if (!m?.poster) continue; // no está en el catálogo (o sin póster): no se puede mostrar
      items.push({ id: m.id, type: m.type, title: m.title, year: m.year || null, poster: m.poster, top: x.why });
    }
    console.log(`[top10] ${day}: ${items.length} en el catálogo de ${ranked.length} con puntos (Netflix ${nf.size}, app ${hh.size})`);
    return { items, week: idx?.weeks?.[0] || null };
  }, 7 * DAY);
}
