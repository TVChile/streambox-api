// Top 10 de Chile con sustento (14-12, pedido del usuario: «que el top10 tenga sustento»). Antes el «Top 10 hoy» era
// el orden de popularidad de IMDb en todo el mundo (Cinemeta), sin nada de Chile. Ahora la base es el TOP 10 OFICIAL
// DE NETFLIX EN CHILE: Netflix publica cada martes, por país, las 10 películas y las 10 series más vistas de la semana
// anterior (lunes a domingo), en un archivo público (`all-weeks-countries.tsv`, ~33 MB, todas las semanas desde 2021 y
// todos los países). Netflix es la plataforma más vista en Chile: es lo más parecido a «lo que se está viendo en Chile».
//
// Pasos (en cada publicación completa de la web, GitHub; el archivo se baja como mucho cada 12 h):
//   1. Las filas de Chile de las últimas 6 semanas: semana, película/serie, puesto, nombre (en inglés), temporada y
//      cuántas semanas lleva en el Top 10.
//   2. El id de IMDb de cada nombre con /v1/resolve de la API (TMDB, en inglés: así viene el nombre de Netflix; con el
//      año de la semana si recién entró, para no confundir «Pride and Prejudice» 2026 con la de 1995). Cada nombre se
//      averigua UNA vez y queda guardado (los no encontrados se vuelven a mirar a los 3 días).
//   3. Sale en Pages: top10/cl.json = { at, source, weeks: [semana más nueva primero], items: [{ id, type, week, rank,
//      cum, name }] }. La API (worker/src/top10.js) le da puntos por puesto y semana, suma lo que se ve en la app (si lo
//      ven 2 o más hogares) y deja solo lo que se puede ver (REGLA 2).
//
// Consumo: GitHub, 1 bajada de ~33 MB cada 12 h como mucho; API, 1 pedido a /v1/resolve por cada 12 nombres nuevos
// (~20 por semana) y 1–3 subpeticiones a TMDB por nombre nuevo, una sola vez.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const TSV = 'https://www.netflix.com/tudum/top10/data/all-weeks-countries.tsv';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const HOUR = 3600 * 1000;
const DAY = 24 * HOUR;
const WEEKS = 6; // semanas que se guardan (la API usa las 4 más nuevas)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** Las filas de Chile del archivo de Netflix: [{ week, type, rank, name, season, cum }], las `weeks` semanas más nuevas */
export function parseChile(text, weeks = WEEKS) {
  const rows = [];
  for (const line of text.split('\n')) {
    if (!line.startsWith('Chile\tCL\t')) continue;
    const [, , week, cat, rank, show, season, cum] = line.replace(/\r$/, '').split('\t');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(week) || !show) continue;
    const type = cat === 'Films' ? 'movie' : cat === 'TV' ? 'series' : null;
    if (!type) continue;
    rows.push({ week, type, rank: Number(rank) || 0, name: show.trim(), season: season && season !== 'N/A' ? season.trim() : '', cum: Number(cum) || 1 });
  }
  const keep = [...new Set(rows.map((r) => r.week))].sort().reverse().slice(0, weeks);
  return rows.filter((r) => keep.includes(r.week) && r.rank >= 1 && r.rank <= 10);
}

// ¿Recién estrenada? (lleva pocas semanas y es la temporada 1, una miniserie o una película): entonces el año de la
// semana sirve para elegir entre títulos con el mismo nombre
export function freshHint(r) {
  if (r.cum > 3) return null;
  if (r.type === 'series' && r.season && !/(season 1|limited series|miniseries|volume 1|part 1)\b/i.test(r.season)) return null;
  return Number(r.week.slice(0, 4));
}

async function apiConfig() {
  const cfg = await (await fetch('https://tvchile.pages.dev/config.js', { signal: AbortSignal.timeout(15000) })).text();
  const base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
  const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
  return base ? { base: base.replace(/\/$/, ''), key } : null;
}

// [{ name, year, type, lang }] → [id | null (no está) | undefined (no se supo)], de a 12
async function resolveNames(api, list) {
  const out = [];
  for (let i = 0; i < list.length; i += 12) {
    const part = list.slice(i, i + 12);
    let res = null;
    for (let k = 0; k < 3 && !res; k++) {
      try {
        const r = await fetch(`${api.base}/v1/resolve?key=${encodeURIComponent(api.key)}`, {
          method: 'POST', headers: { 'Content-Type': 'application/json', 'x-api-key': api.key },
          body: JSON.stringify({ items: part }),
          signal: AbortSignal.timeout(30000),
        });
        if (r.ok) res = (await r.json())?.results || null;
      } catch {}
      if (!res) await sleep(2000 * (k + 1));
    }
    part.forEach((x, j) => {
      const hit = res ? res[j] : undefined;
      out.push(hit === undefined ? undefined : hit?.id && hit.type === x.type ? hit.id : null);
    });
  }
  return out;
}

const nameKey = (r) => `${r.type}|${r.name.toLowerCase()}`;

export async function buildTop10Index(dir, now = Date.now()) {
  const stDir = join(dir, 'top10');
  mkdirSync(stDir, { recursive: true });
  const stFile = join(stDir, 'state.json');
  const st = existsSync(stFile) ? JSON.parse(readFileSync(stFile, 'utf8')) : {};
  st.names ||= {};

  // 1) El archivo de Netflix (como mucho cada 12 h; Netflix lo cambia una vez por semana)
  if (!st.rows?.length || now - (st.fetchedAt || 0) > 12 * HOUR) {
    try {
      const r = await fetch(TSV, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(120000) });
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      const rows = parseChile(await r.text());
      if (rows.length >= 10) { st.rows = rows; st.fetchedAt = now; }
      console.log(`[top10] Netflix Chile: ${rows.length} filas, semanas ${[...new Set(rows.map((x) => x.week))].join(', ')}`);
    } catch (err) {
      console.warn('[top10] no se pudo bajar el archivo de Netflix:', err.message);
    }
  }
  if (!st.rows?.length) throw new Error('sin datos de Netflix');

  // 2) IMDb de cada nombre (una vez; los no encontrados se reintentan a los 3 días)
  const api = await apiConfig().catch(() => null);
  if (api) {
    const need = [];
    const seen = new Set();
    for (const r of st.rows) {
      const k = nameKey(r);
      if (seen.has(k)) continue;
      seen.add(k);
      const n = st.names[k];
      if (n?.id || (n && n.id === null && now - n.at < 3 * DAY)) continue;
      need.push(r);
    }
    if (need.length) {
      // a) con el año de la semana si recién entró; b) sin año (en inglés); c) en latino, por si Netflix usa ese nombre
      const ids = new Array(need.length).fill(null); // id, o null = no se encontró
      const unknown = new Set(); // la API no respondió: no se guarda nada (se pregunta en la vuelta siguiente)
      const pass = async (pick, make) => {
        const idx = need.map((r, i) => i).filter((i) => !ids[i] && pick(need[i]));
        if (!idx.length) return;
        const got = await resolveNames(api, idx.map((i) => make(need[i])));
        idx.forEach((i, j) => { if (got[j]) { ids[i] = got[j]; unknown.delete(i); } else if (got[j] === undefined) unknown.add(i); });
      };
      await pass((r) => freshHint(r), (r) => ({ name: r.name, year: freshHint(r), type: r.type, lang: 'en' }));
      await pass(() => true, (r) => ({ name: r.name, type: r.type, lang: 'en' }));
      await pass(() => true, (r) => ({ name: r.name, type: r.type }));
      need.forEach((r, i) => { if (ids[i] || !unknown.has(i)) st.names[nameKey(r)] = { id: ids[i] || null, at: now }; });
      console.log(`[top10] identificados ${ids.filter(Boolean).length} de ${need.length} nombres nuevos`);
    }
  }
  // Nombres viejos que ya no están en las semanas guardadas: fuera
  const live = new Set(st.rows.map(nameKey));
  for (const k of Object.keys(st.names)) if (!live.has(k) && now - (st.names[k].at || 0) > 60 * DAY) delete st.names[k];
  writeFileSync(stFile, JSON.stringify(st));

  // 3) Lo que lee la API
  const weeks = [...new Set(st.rows.map((r) => r.week))].sort().reverse();
  const items = st.rows
    .map((r) => ({ id: st.names[nameKey(r)]?.id || null, type: r.type, week: r.week, rank: r.rank, cum: r.cum, name: r.name }))
    .filter((x) => x.id);
  const outDir = join(dir, 'out', 'top10');
  mkdirSync(outDir, { recursive: true });
  writeFileSync(join(outDir, 'cl.json'), JSON.stringify({ at: now, source: 'netflix-cl', fetchedAt: st.fetchedAt, weeks, items }));
  console.log(`[top10] ${items.length} de ${st.rows.length} puestos con IMDb (semana más nueva ${weeks[0]})`);
  return items.length;
}

if (process.argv[1] && process.argv[1].endsWith('top10-index.mjs')) {
  buildTop10Index(process.argv[2] || '.home-copias').catch((err) => { console.error(err); process.exit(1); });
}
