// Índice de Pro Flixs (proflixs.blogspot.com) → Pixeldrain, pedido del usuario 13-12 («¿se puede añadir como fuente?»
// → «Hazlo»). El blog publica estrenos (series y películas) con enlaces a Voe, TeleBox, GDflix… y Pixeldrain; solo
// Pixeldrain sirve: es el ARCHIVO directo (MKV 1080p, con rango y CORS abierto, sin token ni vencimiento).
//
// Pasos (en cada publicación de la web, GitHub):
//   1. el feed del blog (JSON de Blogger, 1 pedido por cada 500 entradas): nombre, año, temporada e idioma de cada
//      entrada y sus enlaces de Pixeldrain con el capítulo y la calidad que dice el blog al lado;
//   2. la ficha de cada archivo en Pixeldrain (`/api/file/<id>/info`, una sola vez en la vida, guardada): su nombre
//      real («[Capítulo 1] Dexter: Resurrección (2026) 1080p Temporada 2 Español-Latino.mkv») manda sobre lo que dice
//      el blog para temporada, capítulo y calidad, y dice si sigue existiendo y si es video;
//   3. el id de IMDb por nombre + año con /v1/resolve (TMDB; en series de temporada 2+ sin año, porque el año del blog
//      es el de la temporada). Primero en el catálogo de la API (/v1/search) y, si no está, en TMDB (/v1/resolve).
//      Los no encontrados se vuelven a mirar a los 2 días.
// Solo entra lo marcado «Latino» (lo solo «Castellano» no). De cada capítulo/película, el de mejor calidad.
//
// Sale en Pages: proflix/idx.json = { m: { tt: id }, s: { tt: { "t:e": id } } }, proflix/all.json = [[tt, "m"|"s"]]
// (lo usa el cron para sumar al catálogo, como LatAnime) y proflix/info.json. Numeración: la del blog (temporadas de
// la plataforma = las de TMDB); la API la traduce con epmap.js.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const BLOG = 'https://proflixs.blogspot.com';
const PD = 'https://pixeldrain.com/api/file';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const DAY = 86400000;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const decode = (s) => String(s || '')
  .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n)))
  .replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'").replace(/&nbsp;/g, ' ').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');

async function getJson(url, tries = 3) {
  for (let k = 0; k < tries; k++) {
    try {
      const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json' }, signal: AbortSignal.timeout(20000) });
      if (r.status === 404) return { notFound: true };
      if (r.ok) return await r.json();
    } catch {}
    await sleep(1500 * (k + 1));
  }
  return null;
}

/** «Trinity (2026) Temporada-1 Español-Latino-Inglés» → { name, alt, year, seasons, series, latino } */
export function parsePostTitle(raw, cats = []) {
  const t = decode(raw).replace(/\s+/g, ' ').trim();
  const m = /^(.*?)\((\d{4})(?:\s*-\s*\d{2,4})?\)/.exec(t);
  let name = (m ? m[1] : t.split(/\b(?:Temporada|720p|1080p|480p)\b/i)[0]).trim();
  const year = m ? Number(m[2]) : null;
  // Nombre en otro idioma entre corchetes o paréntesis: «Legevakta [De guardia]», «Guerra (War)»
  let alt = null;
  const br = /^(.*?)\s*[[(]([^\])]+)[\])]\s*$/.exec(name);
  if (br) { name = br[1].trim(); alt = br[2].trim(); }
  const rest = m ? t.slice(m.index + m[0].length) : t;
  const sm = /Temporada[\s-]*([\d,\s]+)/i.exec(rest);
  const seasons = sm ? sm[1].split(/[,\s]+/).map(Number).filter((n) => n > 0) : [];
  const series = seasons.length > 0 || (cats.includes('Series') && !cats.includes('Películas'));
  return { name, alt, year, seasons, series, latino: /latino/i.test(rest) };
}

/** Del nombre del archivo en Pixeldrain: temporada, capítulo y calidad (lo que se sepa). */
export function parseFileName(name) {
  const n = decode(name);
  const ep = /(?:Cap[ií]tulo|Capitulo|Episodio|Episode|Ep)\.?\s*0*(\d{1,4})/i.exec(n) || /\bS\d{1,2}\s*E0*(\d{1,4})\b/i.exec(n) || /\b\d{1,2}x0*(\d{1,4})\b/.exec(n);
  const se = /Temporada[\s-]*0*(\d{1,2})/i.exec(n) || /\bS0*(\d{1,2})\s*E\d/i.exec(n) || /\bT0*(\d{1,2})\b/.exec(n) || /\b0*(\d{1,2})x\d{1,4}\b/.exec(n);
  const q = /(2160|1080|720|480)p/i.exec(n);
  return { episode: ep ? Number(ep[1]) : null, season: se ? Number(se[1]) : null, quality: q ? Number(q[1]) : null };
}

/**
 * Los enlaces de Pixeldrain de una entrada, en orden, con lo que dice el blog al lado: el último «Capítulo N» /
 * «T2-Episode N» / «Temporada N» antes del enlace y la calidad escrita justo después.
 */
export function postLinks(html) {
  const s = decode(String(html || '').replace(/<script[\s\S]*?<\/script>|<style[\s\S]*?<\/style>/gi, ''));
  const out = [];
  let season = null;
  let episode = null;
  const re = /<a\b[^>]*href="https?:\/\/pixeldrain\.[a-z]+\/u\/([A-Za-z0-9]+)[^"]*"[^>]*>|Temporada[\s-]*(\d{1,2})\b|\bT(\d{1,2})\s*-\s*(?:Episode|Episodio|Cap[ií]tulo)\s*(\d{1,4})|(?:Cap[ií]tulo|Capitulo|Episodio|Episode)\s*(\d{1,4})/gi;
  let m;
  while ((m = re.exec(s))) {
    if (m[1]) {
      const after = s.slice(re.lastIndex, re.lastIndex + 160).replace(/<[^>]+>/g, ' ');
      const q = /(2160|1080|720|480)p/i.exec(after);
      out.push({ id: m[1], season, episode, quality: q ? Number(q[1]) : null });
    } else if (m[2]) season = Number(m[2]);
    else if (m[3]) { season = Number(m[3]); episode = Number(m[4]); }
    else if (m[5]) episode = Number(m[5]);
  }
  return out;
}

async function apiConfig() {
  const cfg = await (await fetch('https://tvchile.pages.dev/config.js', { signal: AbortSignal.timeout(15000) })).text();
  const base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
  const key = /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1] || '';
  return base ? { base: base.replace(/\/$/, ''), key } : null;
}

// [{ name, year, type }] → [id | null (no está) | undefined (no se supo)], de a 12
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

const norm = (s) => decode(s).normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/&/g, ' y ').replace(/[^a-z0-9]+/g, ' ').trim();

// Primero el catálogo de la API (/v1/search: nombres latinos, 1 pedido por título nuevo): mismo nombre (o el otro
// nombre), mismo tipo y año ±1 (series de temporada 2+: estrenada ese año o antes). undefined = no se supo
async function searchId(api, w) {
  const type = w.series ? 'series' : 'movie';
  const names = [w.name, w.alt].filter(Boolean).map(norm);
  const late = w.series && Math.min(...(w.seasons.length ? w.seasons : [1])) > 1;
  for (const q of [w.name, w.alt].filter(Boolean)) {
    let d = null;
    for (let k = 0; k < 2 && !d; k++) {
      try {
        const r = await fetch(`${api.base}/v1/search?q=${encodeURIComponent(q)}&key=${encodeURIComponent(api.key)}`, { headers: { 'x-api-key': api.key }, signal: AbortSignal.timeout(20000) });
        if (r.ok) d = await r.json();
      } catch {}
      if (!d) await sleep(1500);
    }
    if (!d) return undefined;
    const hit = (d.results || []).find((x) => x.type === type && /^tt\d+$/.test(x.id) && names.includes(norm(x.title))
      && (!w.year || !x.year || (late ? x.year <= w.year : Math.abs(x.year - w.year) <= 1)));
    if (hit) return hit.id;
  }
  return null;
}

async function readFeed() {
  const posts = [];
  for (let start = 1; start < 5000; start += 500) {
    const d = await getJson(`${BLOG}/feeds/posts/default?alt=json&max-results=500&start-index=${start}`);
    const entries = d?.feed?.entry;
    if (!Array.isArray(entries)) { if (start === 1) throw new Error('feed del blog sin entradas'); break; }
    for (const e of entries) {
      posts.push({
        title: e.title?.$t || '',
        cats: (e.category || []).map((c) => c.term),
        html: e.content?.$t || '',
      });
    }
    if (entries.length < 500) break;
  }
  return posts;
}

/** Escribe proflix/*.json en keepDir/proflix. Lo ya leído (fichas de Pixeldrain, ids) queda en keepDir/state.json. */
export async function buildProflixIndex(keepDir = '.proflix-copias') {
  mkdirSync(join(keepDir, 'proflix'), { recursive: true });
  const stateFile = join(keepDir, 'state.json');
  let state = { files: {}, ids: {} };
  try { if (existsSync(stateFile)) state = { files: {}, ids: {}, ...JSON.parse(readFileSync(stateFile, 'utf8')) }; } catch {}
  const posts = await readFeed();

  // 1. Enlaces de cada entrada (solo latino)
  const wanted = [];
  for (const p of posts) {
    const info = parsePostTitle(p.title, p.cats);
    if (!info.latino || !info.name) continue;
    const links = postLinks(p.html);
    if (links.length) wanted.push({ ...info, links });
  }

  // 2. Fichas de Pixeldrain (las nuevas; las que no existían se vuelven a mirar a los 7 días)
  const ids = [...new Set(wanted.flatMap((w) => w.links.map((l) => l.id)))];
  // 14-12: las que existen se vuelven a mirar cada día (son pocas, ~130). Pixeldrain le responde 403 a Cloudflare, así
  // que la API no puede probar el video: confía en esta revisión diaria (un archivo borrado sale del índice en ≤ 1 día)
  const todo = ids.filter((id) => {
    const f = state.files[id];
    return !f || Date.now() - (f.t || 0) > (f.ok ? DAY : 7 * DAY);
  });
  for (let i = 0; i < todo.length; i += 4) {
    await Promise.all(todo.slice(i, i + 4).map(async (id) => {
      const d = await getJson(`${PD}/${id}/info`);
      if (!d) return; // no se supo: la próxima vuelta
      const ok = Boolean(d.success && d.can_download !== false && !d.availability && /^video\//.test(d.mime_type || ''));
      state.files[id] = { ok, name: d.name || '', size: d.size || 0, t: Date.now() };
    }));
  }

  // 3. Ids de IMDb (los nuevos; los no encontrados a los 7 días)
  const keyOf = (w) => `${w.series ? 's' : 'm'}|${w.name}|${w.alt || ''}|${w.series && Math.min(...(w.seasons.length ? w.seasons : [1])) > 1 ? '' : w.year || ''}`;
  let need = [...new Map(wanted.map((w) => [keyOf(w), w])).values()]
    .filter((w) => { const k = state.ids[keyOf(w)]; return !k || (!k.id && Date.now() - (k.t || 0) > 2 * DAY); });
  if (need.length) {
    const api = await apiConfig().catch(() => null);
    if (api) {
      const found = [];
      for (const w of need) found.push(await searchId(api, w));
      need.forEach((w, i) => { if (found[i]) state.ids[keyOf(w)] = { id: found[i], t: Date.now() }; });
      need = need.filter((w, i) => !found[i]);
    }
    if (api && need.length) {
      const type = (w) => (w.series ? 'series' : 'movie');
      const yearOf = (w) => (keyOf(w).endsWith('|') ? undefined : w.year || undefined);
      const first = await resolveNames(api, need.map((w) => ({ name: w.name, year: yearOf(w), type: type(w) })));
      // Sin resultado con el nombre en español: el otro nombre (corchetes / paréntesis)
      const second = need.map((w, i) => (first[i] === null && w.alt ? i : -1)).filter((i) => i >= 0);
      const alt = second.length ? await resolveNames(api, second.map((i) => ({ name: need[i].alt, year: yearOf(need[i]), type: type(need[i]) }))) : [];
      second.forEach((i, j) => { if (alt[j] !== undefined) first[i] = alt[j] || null; });
      need.forEach((w, i) => { if (first[i] !== undefined) state.ids[keyOf(w)] = { id: first[i] || null, t: Date.now() }; });
    }
  }

  // 4. Índice: de cada película / capítulo, el de mejor calidad
  const idx = { m: {}, s: {} };
  const best = new Map(); // clave → calidad
  for (const w of wanted) {
    const tt = state.ids[keyOf(w)]?.id;
    if (!tt) continue;
    for (const l of w.links) {
      const f = state.files[l.id];
      if (!f?.ok) continue;
      const fromName = parseFileName(f.name);
      const quality = fromName.quality || l.quality || 0;
      let key;
      if (w.series) {
        const season = fromName.season || l.season || (w.seasons.length === 1 ? w.seasons[0] : null);
        const episode = fromName.episode || l.episode;
        if (!season || !episode) continue;
        key = `s|${tt}|${season}:${episode}`;
        if ((best.get(key) ?? -1) >= quality) continue;
        (idx.s[tt] ||= {})[`${season}:${episode}`] = l.id;
      } else {
        key = `m|${tt}`;
        if ((best.get(key) ?? -1) >= quality) continue;
        idx.m[tt] = l.id;
      }
      best.set(key, quality);
    }
  }
  const all = [...Object.keys(idx.m).map((tt) => [tt, 'm']), ...Object.keys(idx.s).map((tt) => [tt, 's'])];
  const out = join(keepDir, 'proflix');
  writeFileSync(join(out, 'idx.json'), JSON.stringify({ ...idx, at: Date.now() }));
  writeFileSync(join(out, 'all.json'), JSON.stringify(all));
  const episodes = Object.values(idx.s).reduce((n, x) => n + Object.keys(x).length, 0);
  writeFileSync(join(out, 'info.json'), JSON.stringify({ at: new Date().toISOString(), posts: posts.length, latinoConPixeldrain: wanted.length, movies: Object.keys(idx.m).length, series: Object.keys(idx.s).length, episodes, sinIdentificar: wanted.filter((w) => !state.ids[keyOf(w)]?.id).map((w) => w.name) }));
  writeFileSync(stateFile, JSON.stringify(state));
  console.log(`[proflix] ${posts.length} entradas, ${Object.keys(idx.m).length} películas, ${Object.keys(idx.s).length} series (${episodes} capítulos)`);
  return idx;
}

if (process.argv[1] && process.argv[1].endsWith('proflix-index.mjs')) {
  await buildProflixIndex(process.argv[2] || '.proflix-copias');
}
