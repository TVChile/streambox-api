// De qué se habla en Chile AHORA (31-12, pedido del usuario: «sigue mejorando las recomendaciones de series»): cuánto se buscó
// cada película y serie en Wikipedia desde Chile (y algo desde los países vecinos) en los últimos 14 días, y el Top 10 de
// Netflix Chile de las 2 últimas semanas. Lo usa rec-index.mjs: `ahora` (0 a 255) por título.
//
// Wikimedia publica cada día las visitas por país y página (con ruido a propósito para que no se pueda saber nada de una
// persona): analytics.wikimedia.org/published/datasets/country_project_page. Un archivo de ~20 MB por día; se lee una vez y
// de él se guarda solo lo de estos países en es.wikipedia. Qué página es de qué título: scripts/rec-datos/wiki.json.gz
// (Wikidata, P345); las páginas nuevas se preguntan a Wikidata y quedan guardadas.
// Consumo: GitHub, 1 archivo nuevo al día (la primera vez 14) y 0–1 pedido a Wikidata; 0 Worker, 0 D1.
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';

const BASE = 'https://analytics.wikimedia.org/published/datasets/country_project_page';
const DAYS = 14;
const AREA = { CL: 1, AR: 0.03, PE: 0.1, CO: 0.05, MX: 0.015 }; // cuánto cuenta una visita de cada país (Chile manda)
const get = (url, ms, o = {}) => fetch(url, { ...o, signal: AbortSignal.timeout(ms) });

// Un día: { número de Wikidata: visitas (las de Chile + algo de los vecinos) }
export function readDay(text) {
  const out = {};
  for (const line of text.split('\n')) {
    const [, iso, project, , , q, v] = line.split('\t');
    if (project !== 'es.wikipedia' || !AREA[iso] || !/^Q\d+$/.test(q || '')) continue;
    out[q.slice(1)] = (out[q.slice(1)] || 0) + AREA[iso] * Math.max(0, Number(v) || 0);
  }
  for (const k of Object.keys(out)) if (out[k] < 8) delete out[k]; else out[k] = Math.round(out[k]);
  return out;
}

export async function chileNow(saved, datos, catalog, top10File, log = console.log) {
  const dir = `${saved}/wiki`;
  mkdirSync(dir, { recursive: true });
  const names = [...(await (await get(`${BASE}/`, 30000)).text()).matchAll(/href="(\d{4}-\d{2}-\d{2})\.tsv"/g)].map((m) => m[1]).sort().slice(-DAYS);
  const have = new Set(readdirSync(dir).map((f) => f.slice(0, 10)));
  const want = names.filter((d) => !have.has(d));
  await Promise.all([0, 1, 2].map(async () => {
    while (want.length) {
      const d = want.shift();
      try { const r = await get(`${BASE}/${d}.tsv`, 90000); if (r.ok) writeFileSync(`${dir}/${d}.json`, JSON.stringify(readDay(await r.text()))); } catch (e) { log(`[chile] ${d}: ${e.message}`); }
    }
  }));
  for (const d of have) if (names.length && d < names[0]) rmSync(`${dir}/${d}.json`);
  // Suma con lo reciente pesando más (a los 5 días vale la mitad)
  const sum = {}, last = Date.parse(names.at(-1));
  let total = 0;
  for (const f of readdirSync(dir)) {
    const w = 0.5 ** ((last - Date.parse(f.slice(0, 10))) / 864e5 / 5);
    total += w;
    for (const [q, v] of Object.entries(JSON.parse(readFileSync(`${dir}/${f}`, 'utf8')))) sum[q] = (sum[q] || 0) + w * v;
  }
  if (!total) return new Map();
  // De qué título es cada página
  const own = JSON.parse(gunzipSync(readFileSync(`${datos}wiki.json.gz`))), memo = `${saved}/wiki-ids.json`;
  const more = existsSync(memo) ? JSON.parse(readFileSync(memo, 'utf8')) : {}; // página → número de IMDb, o 0 si no es un título
  const ask = Object.entries(sum).filter(([q, v]) => !own.n[q] && more[q] == null && v / total >= 5).sort((a, b) => b[1] - a[1]).slice(0, 2400).map((x) => x[0]);
  for (let i = 0; i < ask.length; i += 600) {
    const part = ask.slice(i, i + 600), q = `SELECT ?i ?t WHERE { VALUES ?i {${part.map((x) => `wd:Q${x}`).join(' ')}} ?i wdt:P345 ?t. }`;
    try {
      const r = await get('https://query.wikidata.org/sparql?format=json', 60000, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded', 'user-agent': 'catalog-index/1.0' }, body: `query=${encodeURIComponent(q)}` });
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      const got = (await r.json()).results.bindings;
      for (const x of part) more[x] = 0;
      for (const b of got) if (/^tt\d+$/.test(b.t.value)) more[b.i.value.split('Q').pop()] = Number(b.t.value.slice(2));
    } catch (e) { log(`[chile] Wikidata: ${e.message}`); break; }
  }
  writeFileSync(memo, JSON.stringify(more));
  const now = new Map(); // número del catálogo → visitas por día
  for (const [q, v] of Object.entries(sum)) {
    const n = own.n[q] || (more[q] ? [more[q] * 2 + 1, more[q] * 2].find((x) => catalog.has(x)) : 0);
    if (n) now.set(n, (now.get(n) || 0) + v / total);
  }
  // Netflix Chile: el 1.º de la semana vale como 150 visitas al día; la semana anterior, la mitad
  if (existsSync(top10File)) {
    const t = JSON.parse(readFileSync(top10File, 'utf8'));
    for (const x of t.items || []) {
      const w = t.weeks.indexOf(x.week), n = Number(x.id.slice(2)) * 2 + (x.type === 'series' ? 1 : 0);
      if (w === 0 || w === 1) now.set(n, (now.get(n) || 0) + (15 * (11 - x.rank)) / (w + 1));
    }
  }
  const out = new Map();
  for (const [n, v] of now) { const x = Math.round(255 * Math.min(1, Math.log2(1 + v / 8) / Math.log2(1 + 800 / 8))); if (x > 0) out.set(n, x); }
  log(`[chile] ${names.length} días hasta ${names.at(-1)}, ${out.size} títulos`);
  return out;
}
