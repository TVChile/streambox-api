// Fuentes de anime por índice (06-12, pedido del usuario: «busca e integra muchas fuentes de animé, las mejores,
// idealmente multipista; lo más importante latino o con subtítulos en latino; buena calidad»). Mismo molde que LatAnime y
// AnimeNeon, pero general: cada sitio tiene su índice en Pages (scripts/anime-sitios-index.mjs, al publicar la web) con,
// por capítulo, el código de su video en Filemoon/Byse (1080p) y Savefiles de respaldo. El Worker no le pide nada a los
// sitios. Sitios:
//   JKAnime (jkanime.org): ~5.100 animes; latino y japonés subtitulado en español, a veces los dos en el mismo capítulo.
//   MonosChinos (monoschinos.st): ~4.500 animes subtitulados en español.
//   AnimeFenix (ww1.animefenix.vip, 12-12): ~7.500 animes, latino y japonés subtitulado; usa Filemoon (bysesukior).
// Idiomas: el latino va como cualquier fuente; el subtitulado («<sitio> (japonés)», la app lo llama «Japonés (idioma
// original)») va al final, como AnimeAV1 y AnimeNeon. Un anime solo subtitulado se muestra igual (pedido del usuario 02-12).
// Verificación (REGLA 2): Filemoon resuelto en el Worker hasta su lista HLS (resolveByse de LatAnime). A la app (hs=1)
// se le manda solo el código (lo abre desde la casa); la web no los recibe (la dirección que saca el Worker no sirve
// desde otra red, medido con LatAnime el 06-12).
// Si un sitio cae, sus videos siguen mientras Filemoon/Savefiles los tengan (REGLA 6), y entre los dos sitios casi todo
// el anime subtitulado queda repetido (un sitio menos no deja títulos sin video).
// Cada sitio se apaga con su nombre en FUENTES_APAGADAS («jkanime», «monoschinos»).
//
// Consumo: play de la app 0 subpeticiones (índice en memoria; 1 a Pages por archivo cada 6 h por instancia); web nada;
// verificación 1 a Filemoon + hasta 3 a su CDN (solo si ninguna fuente anterior lo confirmó). Nunca se guarda la
// dirección (token que vence): noSave.
import { indexAddDue, indexAddStep, readAdd } from './animeav1.js';
import { indexTarget, resolveByse } from './latanime.js';
import { lightCheck } from './health.js';

const FILEMOON = 'https://filemoon.sx';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';

export const ANIME_SITES = [
  { id: 'jkanime', name: 'JKAnime', site: 'jkanime.org' },
  { id: 'monoschinos', name: 'MonosChinos', site: 'monoschinos.st' },
  { id: 'animefenix', name: 'AnimeFenix', site: 'animefenix.vip' },
];
const errors = new Map(); // id → último error
const shards = new Map(); // `${id}:24` → { at, value }

const enabled = (c) => ANIME_SITES.filter((s) => c.cfg.animeSites?.[s.id]);
const indexUrl = (c, s) => `${c.cfg.animeSitesIndexBase}/${s.id}`;

async function shardFor(c, s, imdb) {
  const k = `${s.id}:${imdb.slice(-2)}`;
  const m = shards.get(k);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${indexUrl(c, s)}/${imdb.slice(-2)}.json`, { signal: AbortSignal.timeout(4000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    shards.set(k, { at: Date.now(), value });
    return value;
  } catch (err) {
    errors.set(s.id, String(err.message || err).slice(0, 160));
    if (m) shards.set(k, { at: Date.now() - 5 * 3600000, value: m.value }); // reintenta en 1 h
    return m?.value || {};
  }
}

/** «abc,sv:xyz» → [{ host, code }] */
export function parseCodes(s) {
  const out = [];
  for (const part of String(s || '').split(',')) {
    const [a, b] = part.includes(':') ? part.split(':') : ['fm', part];
    const host = a === 'sv' ? 'savefiles' : a === 'fm' ? 'filemoon' : '';
    if (host && /^[A-Za-z0-9_-]{4,64}$/.test(b || '')) out.push({ host, code: b });
  }
  return out;
}

/** Lo que cada sitio tiene para este título/episodio: [{ site, lang, codes: [{host, code}] }], latino primero. */
export async function animeSiteTargets(c, type, id, only = null) {
  const imdb = id.split(':')[0];
  if (!/^tt\d+$/.test(imdb)) return [];
  const out = [];
  await Promise.all(enabled(c).filter((s) => !only || s.id === only).map(async (s) => {
    const list = (await shardFor(c, s, imdb))[imdb] || [];
    for (const lang of ['lat', 'sub']) {
      const t = await indexTarget(c, list.filter((x) => x[5] === lang), type, id).catch(() => null);
      const codes = parseCodes(t?.code);
      if (codes.length) out.push({ site: s, lang, codes });
    }
  }));
  // Latino de todos los sitios primero, después el subtitulado; dentro de cada idioma, el orden de ANIME_SITES
  return out.sort((a, b) => (a.lang === b.lang ? ANIME_SITES.indexOf(a.site) - ANIME_SITES.indexOf(b.site) : a.lang === 'lat' ? -1 : 1));
}

// ---------- Play (streams.js): solo la app que sabe abrir Filemoon/Savefiles (hs=1) ----------
export async function animeSitesCandidates(c, type, id, { priority, hs = false, skipUrls = new Set() }) {
  if (!hs || !enabled(c).length) return [];
  const out = [];
  const seen = new Set(skipUrls);
  for (const t of await animeSiteTargets(c, type, id)) {
    const subbed = t.lang === 'sub'; // al final (streams.js), como AnimeAV1
    const pool = { id: t.site.id, name: subbed ? `${t.site.name} (japonés)` : t.site.name, available: true };
    const src = { id: t.site.id, available: true, limit() {}, recovered() {} };
    for (const { host, code } of t.codes) {
      const url = `hoster:${host}/${code}`;
      if (seen.has(url)) continue; // el mismo video en dos sitios: una sola opción
      seen.add(url);
      out.push({
        stream: { url, name: `${pool.name} (en el dispositivo)`, title: subbed ? 'Japonés (subtitulado)' : 'Latino' },
        info: { quality: host === 'savefiles' ? 720 : 1080, codec: 'H264', hdr: 'SDR', languages: [subbed ? 'ja' : 'es'] },
        accountId: t.site.id, src, pool, priority, noSave: true, subbed,
        hsExtract: { host, code, origin: t.site.id },
        // Lo comprueba la verificación del catálogo (animeSitesCheck); aquí no se gasta nada más
        check: { ok: true, checkedAt: Date.now(), finalUrl: url, contentType: 'application/vnd.apple.mpegurl' },
      });
    }
  }
  return out;
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
// Solo con Filemoon (Savefiles no se puede comprobar desde el Worker). Una serie sin capítulo: el 1.º capítulo con
// Filemoon de la primera entrada (latino primero) de cualquier sitio
export async function animeSitesCheck(c, type, id, off = () => false) {
  // off: las suspendidas por fallar en varios títulos (srchealth.js) no cuentan
  const sites = enabled(c).filter((s) => c.cfg.animeSitesCatalog && !off(s.id));
  if (!sites.length) return 0;
  let code = '';
  try {
    if (type === 'series' && !id.includes(':')) {
      for (const lang of ['lat', 'sub']) {
        for (const s of sites) {
          const e = ((await shardFor(c, s, id))[id] || []).find((x) => x[4] === 't' && x[5] === lang && x[6]?.some((k) => parseCodes(k).some((p) => p.host === 'filemoon')));
          if (!e) continue;
          code = e[6].map((k) => parseCodes(k).find((p) => p.host === 'filemoon')?.code).find(Boolean);
          break;
        }
        if (code) break;
      }
      if (!code) {
        // Película guardada como 't' o solo con Savefiles: no se puede verificar desde aquí
        return 0;
      }
    } else {
      const targets = (await animeSiteTargets(c, type, id)).filter((t) => sites.includes(t.site));
      code = targets.flatMap((t) => t.codes).find((p) => p.host === 'filemoon')?.code || '';
      if (!code) return targets.length ? null : 0;
    }
  } catch {
    return null;
  }
  const res = await resolveByse(`${FILEMOON}/e/${code}`, c.cfg.sourceTimeoutMs).catch(() => null);
  if (!res?.url) return null; // Filemoon no respondió: no se sabe (no se oculta por esto)
  const stream = { url: res.url, headers: { Referer: res.referer, 'User-Agent': UA } };
  // Su CDN a veces responde 404 a los primeros pedidos de una lista (lo mismo que LatAnime): hasta 3 veces
  for (let i = 0; i < 3; i++) {
    if (i) await new Promise((r) => setTimeout(r, 1500));
    const check = await lightCheck(c, stream, { playlists: true }).catch(() => ({ ok: false }));
    if (check.ok) return 1;
  }
  return null;
}

// ---------- Diagnóstico: GET /v1/animesitios?type=series&id=tt…:1:3 ----------
export async function animeSitesProbe(c, type, id) {
  const out = { type, id };
  try {
    out.targets = (await animeSiteTargets(c, type, id)).map((t) => ({ site: t.site.id, lang: t.lang, codes: t.codes }));
    const k = out.targets.flatMap((t) => t.codes).find((p) => p.host === 'filemoon')?.code;
    if (k) out.video = await resolveByse(`${FILEMOON}/e/${k}`, 10000).then((x) => (x ? { ok: true, url: x.url } : { ok: false })).catch((e) => ({ error: String(e) }));
  } catch (err) {
    out.error = String(err.message || err);
  }
  out.errors = Object.fromEntries(errors);
  return out;
}

// ---------- Cron: sumar al catálogo los animes de cada índice que aún no tenemos (igual que LatAnime) ----------
// De a 8 por vuelta y por sitio, solo el primer sitio con algo pendiente (1 lectura de kv por sitio si no hay nada)
const addKey = (s) => `animesitios:add:${s.id}`;
export async function animeSitesDue(c) {
  if (!c.cfg.animeSitesCatalog) return false;
  for (const s of enabled(c)) if (await indexAddDue(c, addKey(s)).catch(() => false)) return true;
  return false;
}
export async function animeSitesStep(c) {
  if (!c.cfg.animeSitesCatalog) return { skipped: 'sin catálogo' };
  for (const s of enabled(c)) {
    if (!(await indexAddDue(c, addKey(s)).catch(() => false))) continue;
    try {
      return { site: s.id, ...(await indexAddStep(c, addKey(s), indexUrl(c, s))) };
    } catch (err) {
      errors.set(s.id, String(err.message || err).slice(0, 160));
      return { site: s.id, error: errors.get(s.id) };
    }
  }
  return { skipped: 'nada pendiente' };
}

// ---------- /v1/status ----------
export async function animeSitesStatus(c) {
  const out = [];
  for (const s of ANIME_SITES) {
    const on = Boolean(c.cfg.animeSites?.[s.id]);
    out.push({
      id: s.id,
      name: `${s.name} (${s.site}: anime latino y japonés subtitulado; Filemoon/Savefiles por código)`,
      available: on,
      accounts: [{
        account: `${s.name} (sin cuenta)`,
        loaded: on,
        paused: false,
        pausedForSeconds: 0,
        available: on,
        lastError: on ? errors.get(s.id) || null : `apagada (FUENTES_APAGADAS: ${s.id})`,
      }],
      catalog: on && c.cfg.animeSitesCatalog ? await readAdd(c, addKey(s)).then((x) => ({ pending: x.pending.length, added: x.added, listAt: x.listAt ? new Date(x.listAt).toISOString() : null })).catch(() => null) : null,
      savedLinks: 0,
    });
  }
  return out;
}
