// AnimeNeon (animeneon.net), fuente de anime (pedido del usuario 06-12: «integrar AnimeNeon como fuente de video, con
// sus múltiples pistas de audio, y que aporte catálogo»). Igual que LatAnime: el Worker no le pide nada al sitio. El
// índice (scripts/animeneon-index.mjs, en GitHub al publicar la web) une cada página con IMDb por su número de
// MyAnimeList y guarda, por capítulo, el código de su servidor Filemoon/Byse. Sale en Pages:
//   animeneon/<2 últimos dígitos del id>.json = { "tt…": [[temporada, "slug.id", desfase, capítulos, "t"|"m", "lat"|"sub", [códigos]]] }
// Idiomas: cada uno es un video aparte en AnimeNeon. El latino va como cualquier fuente; el japonés subtitulado
// («AnimeNeon (japonés)», la app lo llama «Japonés (idioma original)») va al final, como AnimeAV1. Si un título solo
// está subtitulado, se muestra igual (pedido del usuario 02-12: «idealmente en latino, si no en su idioma original»).
// Verificación (REGLA 2): Filemoon/Byse resuelto en el Worker hasta su lista HLS (resolveByse de LatAnime). A la app
// (hs=1) se le manda solo el código (lo abre desde la casa); la web no recibe AnimeNeon (la dirección que saca el Worker
// no sirve desde otra red, medido con LatAnime el 06-12).
// Si AnimeNeon cae, sus videos siguen mientras Filemoon los tenga (REGLA 6).
//
// Consumo: play de la app 0 subpeticiones (índice en memoria; 1 a Pages por archivo cada 6 h por instancia); web nada;
// verificación 1 a Filemoon + hasta 3 a su CDN. Nunca se guarda la dirección (token que vence): noSave.
import { indexAddDue, indexAddStep, readAdd } from './animeav1.js';
import { indexTarget, resolveByse } from './latanime.js';
import { CODE_QUALITY, codesHave, firstCodes, parseCodes } from './codigos.js';

export const ANIMENEON_ID = 'animeneon';
const FILEMOON = 'https://filemoon.sx';
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: ANIMENEON_ID, name: 'AnimeNeon', available: true };
const POOL_SUB = { id: ANIMENEON_ID, name: 'AnimeNeon (japonés)', available: true };
const SRC = { id: ANIMENEON_ID, available: true, limit() {}, recovered() {} };
let lastError = null;
const shards = new Map(); // '24' → { at, value }

async function shardFor(c, imdb) {
  const k = imdb.slice(-2);
  const m = shards.get(k);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.animeneonIndexUrl}/${k}.json`, { signal: AbortSignal.timeout(4000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`índice HTTP ${r.status}`);
    const value = await r.json();
    shards.set(k, { at: Date.now(), value });
    return value;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    if (m) shards.set(k, { at: Date.now() - 5 * 3600000, value: m.value }); // reintenta en 1 h
    return m?.value || {};
  }
}

/** Los capítulos de AnimeNeon para este título/episodio: el latino primero y el subtitulado después (los que tengan). */
export async function animeneonTargets(c, type, id) {
  const imdb = id.split(':')[0];
  if (!/^tt\d+$/.test(imdb)) return [];
  const list = (await shardFor(c, imdb))[imdb] || [];
  const out = [];
  for (const lang of ['lat', 'sub']) {
    const t = await indexTarget(c, list.filter((x) => (x[5] || 'lat') === lang), type, id).catch(() => null);
    if (t?.code) out.push(t);
  }
  return out;
}

// ---------- Play (streams.js) ----------
export async function animeneonCandidates(c, type, id, { priority, hs = false }) {
  if (!c.cfg.animeneonEnabled || !hs) return []; // la web y las apps viejas no: el video va atado a quien lo saca
  const out = [];
  for (const t of await animeneonTargets(c, type, id)) {
    const subbed = t.lang === 'sub'; // al final (streams.js), como AnimeAV1
    const pool = subbed ? POOL_SUB : POOL;
    // 26-12: todos sus servidores, no solo Filemoon
    for (const { host, code } of parseCodes(t.code)) {
      out.push({
        stream: { url: `hoster:${host}/${code}`, name: `${pool.name} (en el dispositivo)`, title: subbed ? 'Japonés (subtitulado)' : 'Latino' },
        info: { quality: CODE_QUALITY[host] || 1080, codec: 'H264', hdr: 'SDR', languages: [subbed ? 'ja' : 'es'] },
        accountId: ANIMENEON_ID, src: SRC, pool, priority, noSave: true, subbed,
        hsExtract: { host, code, origin: ANIMENEON_ID },
        // Lo comprueba la verificación del catálogo (animeneonCheck); aquí no se gasta nada más
        check: { ok: true, checkedAt: Date.now(), finalUrl: `hoster:${host}/${code}`, contentType: 'application/vnd.apple.mpegurl' },
      });
    }
  }
  return out;
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function animeneonCheck(c, type, id) {
  if (!c.cfg.animeneonEnabled || !c.cfg.animeneonCatalog) return 0;
  try {
    if (type === 'series' && !id.includes(':')) {
      const codes = firstCodes((await shardFor(c, id))[id]);
      return codes.length ? await codesHave(codes) : 0;
    }
    let unsure = false;
    for (const t of await animeneonTargets(c, type, id)) {
      const r = await codesHave(parseCodes(t.code));
      if (r === 1) return 1;
      if (r === null) unsure = true;
    }
    return unsure ? null : 0;
  } catch {
    return null;
  }
}

// ---------- Diagnóstico: GET /v1/animeneon?type=series&id=tt…:1:3 ----------
export async function animeneonProbe(c, type, id) {
  const out = { type, id };
  try {
    out.targets = id ? await animeneonTargets(c, type, id) : [];
    out.targets = out.targets.map((t) => ({ ...t, codes: parseCodes(t.code) }));
    const k = out.targets.flatMap((t) => t.codes).find((x) => x.host === 'filemoon')?.code;
    if (k) out.video = await resolveByse(`${FILEMOON}/e/${k}`, 10000).then((x) => (x ? { ok: true, url: x.url } : { ok: false })).catch((e) => ({ error: String(e) }));
  } catch (err) {
    out.error = String(err.message || err);
  }
  out.lastError = lastError;
  return out;
}

// ---------- Cron: sumar al catálogo los animes del índice que aún no tenemos (igual que LatAnime) ----------
const ADD_KEY = 'animeneon:add';
export async function animeneonDue(c) {
  return Boolean(c.cfg.animeneonEnabled && c.cfg.animeneonCatalog) && indexAddDue(c, ADD_KEY);
}
export async function animeneonStep(c) {
  if (!c.cfg.animeneonEnabled || !c.cfg.animeneonCatalog) return { skipped: 'sin catálogo' };
  try {
    return await indexAddStep(c, ADD_KEY, c.cfg.animeneonIndexUrl);
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return { error: lastError };
  }
}

// ---------- /v1/status ----------
export async function animeneonStatus(c) {
  const on = Boolean(c.cfg.animeneonEnabled);
  return {
    id: ANIMENEON_ID,
    name: 'AnimeNeon (anime latino y japonés subtitulado; Filemoon/Byse)',
    available: on,
    accounts: [{
      account: 'AnimeNeon (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS: animeneon)',
    }],
    videoOnly: !c.cfg.animeneonCatalog,
    catalog: on && c.cfg.animeneonCatalog ? await readAdd(c, ADD_KEY).then((x) => ({ pending: x.pending.length, added: x.added, listAt: x.listAt ? new Date(x.listAt).toISOString() : null })).catch(() => null) : null,
  };
}
