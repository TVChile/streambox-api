// LatAnime (latanime.org), fuente de anime en latino (pedido del usuario 06-12, tras descartar Kawaii Animes por su
// candado nativo). Cada episodio (/ver/<slug>-episodio-N) trae sus servidores como data-player="<base64 de la URL>".
// De esos servidores, Byse/Filemoon (byseraguci / bysewihe / … → /e/<code>) se resuelve ENTERO desde el Worker:
// GET /api/videos/<code> devuelve un blob AES-256-GCM cuya clave viene en key_parts; al descifrarlo sale sources[0].url
// (un master.m3u8 1080p). Probado el 06-12 desde la sesión: anónimo, sin cuenta, responde a IP de servidor. Los demás
// servidores (Savefiles, VOE, Mega, Mixdrop…) los resuelve la app (como GnulaHD); aquí solo se usan los que el Worker
// puede resolver y verificar (REGLA 2).
//
// Cómo se une con nuestro catálogo (ids de IMDb): LatAnime no expone ids. El índice (scripts/latanime-index.mjs) recorre
// su directorio y mapea cada slug a IMDb vía ani.zip/AniList (id, no título a ciegas), y lo deja en Pages:
// latanime/<2 últimos dígitos del id>.json = { "ttXXXX": [[temporada, slug, desfase, capítulos, "t"|"m", "lat"|"cast"|"sub"]] }.
// Aquí se lee solo el archivo del título (en memoria 6 h). 0 Worker/D1.
//
// Consumo: por episodio, 1 subpetición a su página + 1 a Byse la 1.ª vez (guardado), + 1 lectura de kv; índice, 1
// subpetición a Pages por archivo cada 6 h por instancia. Nunca se guarda su enlace (token que vence): noSave.
import { lightCheck } from './health.js';

export const LATANIME_ID = 'latanime';
const SITE = 'https://latanime.org';
const DAY = 86400000;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: LATANIME_ID, name: 'LatAnime', available: true };
const SRC = { id: LATANIME_ID, available: true, limit() {}, recovered() {} };
let lastError = null;
const shards = new Map(); // '24' → { at, value }

// ---------- Resolución de servidores (núcleo probado, estilo Worker: atob/crypto.subtle/fetch) ----------
// data-player="<base64 de la URL del embed>"
export function extractEmbeds(html) {
  const out = [];
  const re = /data-player="([^"]+)"/g;
  let m;
  while ((m = re.exec(html))) {
    let url = '';
    try { url = atob(m[1]); } catch { continue; }
    if (/^https?:\/\//i.test(url)) out.push(url);
  }
  return [...new Set(out)];
}

function b64u(s) {
  s = (s || '').replace(/-/g, '+').replace(/_/g, '/');
  const bin = atob(s + '='.repeat((4 - (s.length % 4)) % 4));
  const a = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i);
  return a;
}

function concatBytes(arrays) {
  let len = 0;
  for (const a of arrays) len += a.length;
  const out = new Uint8Array(len);
  let o = 0;
  for (const a of arrays) { out.set(a, o); o += a.length; }
  return out;
}

// Byse / Filemoon-family: /api/videos/<code> → playback AES-256-GCM. Clave en key_parts; con version v se prueba
// [parts[v-1], parts[30-v]] y luego todas las partes concatenadas (rotación observada). Devuelve { url, referer }.
export async function resolveByse(embedUrl, timeoutMs = 12000) {
  const mm = /^(https?:\/\/[^/]+)\/e\/([a-z0-9]+)/i.exec(embedUrl);
  if (!mm) return null;
  const [, origin, code] = mm;
  const r = await fetch(`${origin}/api/videos/${code}`, {
    headers: { 'User-Agent': UA, Accept: 'application/json', Referer: `${origin}/e/${code}`, Origin: origin },
    signal: AbortSignal.timeout(timeoutMs),
  });
  if (!r.ok) return null;
  const data = await r.json();
  const pb = data && data.playback;
  if (!pb || !pb.iv || !pb.payload || !Array.isArray(pb.key_parts)) return null;
  const iv = b64u(pb.iv);
  const blob = b64u(pb.payload);
  const parts = pb.key_parts;
  const cands = [];
  const v = parseInt(pb.version, 10);
  if (Number.isFinite(v) && v >= 1 && v < 21 && parts.length > v - 1 && parts.length > 30 - v) cands.push([parts[v - 1], parts[30 - v]]);
  cands.push(parts);
  for (const sel of cands) {
    const keyBytes = concatBytes(sel.map(b64u));
    if (![16, 24, 32].includes(keyBytes.length)) continue;
    try {
      const key = await crypto.subtle.importKey('raw', keyBytes, 'AES-GCM', false, ['decrypt']);
      const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv }, key, blob);
      const info = JSON.parse(new TextDecoder().decode(plain).replace(/^﻿/, ''));
      const url = info && info.sources && info.sources[0] && info.sources[0].url;
      if (url) return { url, referer: `${origin}/` };
    } catch { /* prueba el siguiente candidato */ }
  }
  return null;
}

// Hosts que el Worker resuelve solo (byseraguci / bysewihe / bysedikamoum / … siempre con "/e/")
const isByse = (url) => /^https?:\/\/[^/]*byse[a-z]*\.[a-z.]+\/e\//i.test(url);

// ---------- Índice (Pages) ----------
async function shardFor(c, imdb) {
  const k = imdb.slice(-2);
  const m = shards.get(k);
  if (m && Date.now() - m.at < 6 * 3600000) return m.value;
  try {
    const r = await fetch(`${c.cfg.latanimeIndexUrl}/${k}.json`, { signal: AbortSignal.timeout(4000) });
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

// Qué slug y qué capítulo de LatAnime corresponden a este título (null si LatAnime no lo tiene). Mismo criterio de
// temporada/desfase/numeración absoluta que AnimeAV1. Entrada del índice: [temporada, slug, desfase, capítulos, tipo, idioma].
export async function latanimeTarget(c, type, id) {
  const [imdb, s, e] = id.split(':');
  if (!/^tt\d+$/.test(imdb)) return null;
  const list = (await shardFor(c, imdb))[imdb];
  if (!list?.length) return null;
  if (type === 'movie') {
    const m = list.find((x) => x[4] === 'm') || (list.length === 1 ? list[0] : null);
    return m ? { slug: m[1], ep: 1, lang: m[5] || 'lat' } : null;
  }
  const season = Number.isFinite(Number(s)) ? Number(s) : 1;
  const ep = Number(e) || 1;
  const tv = list.filter((x) => x[4] !== 'm');
  const inSeason = tv.filter((x) => x[0] === season).find((x) => ep > x[2] && (!x[3] || ep <= x[2] + x[3]));
  if (inSeason) return { slug: inSeason[1], ep: ep - inSeason[2], lang: inSeason[5] || 'lat' };
  const abs = tv.find((x) => x[0] === -1);
  if (abs && season >= 1) return { slug: abs[1], ep, lang: abs[5] || 'lat' };
  return null;
}

// Servidores de un episodio (embeds), guardados 7 días ("no existe" 1 día)
async function episodeEmbeds(c, slug, ep) {
  const key = `latanime:ep:${slug}:${ep}`;
  const saved = await c.cache.get(key).catch(() => null);
  if (saved && Date.now() < saved.fresh) return saved.value;
  try {
    const r = await fetch(`${SITE}/ver/${encodeURIComponent(slug)}-episodio-${ep}`, {
      headers: { 'User-Agent': UA, Accept: 'text/html', 'Accept-Language': 'es-419,es;q=0.9' },
      signal: AbortSignal.timeout(8000),
    });
    if (r.status === 404) {
      await c.cache.set(key, null, DAY).catch(() => {});
      return null;
    }
    if (!r.ok) throw new Error(`LatAnime HTTP ${r.status}`);
    const embeds = extractEmbeds(await r.text());
    const value = embeds.length ? embeds : null;
    await c.cache.set(key, value, value ? 7 * DAY : DAY, value ? 365 * DAY : DAY).catch(() => {});
    lastError = null;
    return value;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return saved?.value || null;
  }
}

const langLabel = (lang) => (lang === 'cast' ? 'Castellano' : lang === 'sub' ? 'Subtitulado' : 'Latino');
const langCode = (lang) => (lang === 'sub' ? 'ja' : 'es');

// ---------- Play (streams.js) ----------
export async function latanimeCandidates(c, type, id, { priority }) {
  if (!c.cfg.latanimeEnabled) return [];
  const t = await latanimeTarget(c, type, id);
  if (!t) return [];
  const embeds = await episodeEmbeds(c, t.slug, t.ep);
  if (!embeds?.length) return [];
  const byse = embeds.find(isByse);
  if (!byse) return []; // sin host resoluble server-side (la app lo cubrirá en otra etapa)
  const res = await resolveByse(byse, c.cfg.sourceTimeoutMs).catch(() => null);
  if (!res?.url) return [];
  return [{
    stream: { url: res.url, name: 'LatAnime', title: langLabel(t.lang), behaviorHints: { notWebReady: false }, headers: { Referer: res.referer, 'User-Agent': UA } },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: [langCode(t.lang)] },
    accountId: LATANIME_ID, src: SRC, pool: POOL, priority, noSave: true,
    subbed: t.lang === 'sub', // subtitulado al final (streams.js), como AnimeAV1
  }];
}

// ---------- Verificación (verify.js): 1 = da video, 0 = no lo tiene, null = no se supo ----------
export async function latanimeCheck(c, type, id) {
  if (!c.cfg.latanimeEnabled) return 0;
  let list;
  try {
    list = await latanimeCandidates(c, type, id, { priority: 0 });
  } catch {
    return null;
  }
  if (!list.length) return 0;
  const check = await lightCheck(c, list[0].stream, { playlists: true }).catch(() => ({ ok: false, error: true }));
  return check.ok ? 1 : check.error ? null : 0;
}

// ---------- Diagnóstico: GET /v1/latanime?type=series&id=tt…:1:3 ----------
export async function latanimeProbe(c, type, id) {
  const out = { type, id };
  try {
    out.target = await latanimeTarget(c, type, id);
    if (out.target) {
      const r = await fetch(`${SITE}/ver/${encodeURIComponent(out.target.slug)}-episodio-${out.target.ep}`, { headers: { 'User-Agent': UA, Accept: 'text/html' }, signal: AbortSignal.timeout(8000) });
      const embeds = extractEmbeds(await r.text());
      out.page = { status: r.status };
      out.embeds = embeds;
      const byse = embeds.find(isByse);
      if (byse) out.byse = await resolveByse(byse, 10000).then((x) => (x ? { ok: true, url: x.url.slice(0, 120) } : { ok: false })).catch((e) => ({ error: String(e) }));
    }
  } catch (err) {
    out.error = String(err.message || err);
  }
  out.lastError = lastError;
  return out;
}

// ---------- /v1/status ----------
export async function latanimeStatus(c) {
  const on = Boolean(c.cfg.latanimeEnabled);
  return {
    id: LATANIME_ID,
    name: 'LatAnime (anime latino; Byse resuelto en el Worker, resto en la app)',
    available: on,
    accounts: [{
      account: 'LatAnime (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS: latanime)',
    }],
  };
}
