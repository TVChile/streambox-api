// NetMirror (net52.cc): espejo del catálogo de Netflix (no es un addon Stremio; es lo que usa el plugin
// "CNC Verse Mobile" de CloudStream). Sin cuenta ni límite de reproducciones.
//   - Pase: la cookie t_hash_t (dura ~15 h). Sin ella la búsqueda, la ficha y la playlist no sirven. La saca el
//     cron (~9 subpeticiones y ~40 s de espera, 2 veces al día) y queda en kv; una petición de usuario nunca la saca.
//   - IMDb → id de NetMirror: su buscador con el nombre en inglés (Cinemeta) y el año de su ficha (guardado).
//   - Solo español latino (pedido del usuario, 24-10): un título o episodio cuenta solo si su m3u8 trae una pista
//     de audio "spa" (Netflix llama "Spanish" al latino y "European Spanish" / eu_spa al de España). Sin latino,
//     para la API no existe (no se verifica como reproducible ni se entrega en el play).
//   - Play: el m3u8 maestro. Su CDN exige Referer net52.cc: la app de Android lo manda (headers de la respuesta);
//     la web necesita la extensión (regla declarativeNetRequest en extension/rules.json) y, sin ella, la pide.
// No se guarda ningún enlace (saved_links): el m3u8 lleva token.

import { cinemeta } from './catalog.js';
import { normalize } from './text.js';

export const NETMIRROR_ID = 'netmirror';
const UA = 'Mozilla/5.0 (Linux; Android 13; Pixel 5 Build/TQ3A.230901.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/149.0.0.0 Mobile Safari/537.36 /OS.Gatu v3.0';
const UA_PASS = 'Mozilla/5.0 (Linux; Android 12; RMX2117 Build/SP1A.210812.016; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/147.0.7727.55 Mobile Safari/537.36 /OS.Gatu v3.0';
const DAY = 86400000;
const now = () => Math.floor(Date.now() / 1000);
const base = (c) => c.cfg.netmirrorUrl;
// Lo que el reproductor debe mandar al pedir el video (sin el Referer, su CDN responde 404; hd=on da el 1080p)
export const netmirrorHeaders = (c) => ({ Referer: `${base(c)}/`, Cookie: 'hd=on' });

// ---------- Desde dónde se le habla ----------
// El pase solo sirve en la región donde se sacó (24-10: sacado en IAD, rechazado en GIG, el nodo del celular del
// usuario en Chile). Así que TODO lo que se le pide a NetMirror (pase, búsqueda, fichas, playlist, m3u8) sale de un
// mismo lugar: un Durable Object en el este de Norteamérica (locationHint "enam"), que hace la petición y devuelve la
// respuesta. El video no pasa por aquí: va directo de su CDN al reproductor (su enlace sirve desde cualquier IP).
// Sin el binding NETMIRROR_PROXY (pruebas locales), directo.
// Coste: cada petición a NetMirror es 1 petición al Durable Object (plan gratuito: 100.000 al día) en vez de 1 fetch.
export class NetMirrorProxy {
  async fetch(req) {
    if (req.method !== 'POST') return new Response('Solo POST', { status: 405 });
    const { url, method = 'GET', headers = {}, body, redirect = 'follow', timeoutMs = 6000 } = await req.json();
    if (!/^https:\/\//.test(url)) return new Response('URL inválida', { status: 400 });
    const res = await fetch(url, { method, headers, body, redirect, signal: AbortSignal.timeout(timeoutMs) });
    const out = new Headers();
    for (const h of ['content-type', 'location']) if (res.headers.get(h)) out.set(h, res.headers.get(h));
    for (const ck of res.headers.getSetCookie?.() || []) out.append('set-cookie', ck);
    return new Response(res.body, { status: res.status, headers: out });
  }
}

function nmFetch(c, url, { timeoutMs = 6000, ...init } = {}) {
  const ns = c.env?.NETMIRROR_PROXY;
  if (!ns) return fetch(url, { ...init, signal: AbortSignal.timeout(timeoutMs) });
  const stub = ns.get(ns.idFromName('netmirror'), { locationHint: 'enam' });
  return stub.fetch('https://netmirror/', {
    method: 'POST',
    body: JSON.stringify({ url, ...init, timeoutMs }),
    // La redirección (si la hay) ya la decidió el Durable Object: aquí no se sigue (su 301 del pase va a una web de
    // anuncios y, seguida, volvía al Durable Object sin cuerpo)
    redirect: 'manual',
    signal: AbortSignal.timeout(timeoutMs + 3000),
  });
}

// ---------- Pase ----------

const PASS_KEY = 'netmirror:pass';
const PASS_TTL = 15 * 3600000; // lo que dura la cookie
const PASS_RENEW = 12 * 3600000; // el cron la renueva antes de que venza
const PASS_POLLS = 7; // su servidor responde "Waiting for your ads click" unas 3-4 veces antes de "All Done"

// El pase se lee de D1 (no de la caché en memoria, que dura lo que el dato: 15 h). Cada instancia lo recuerda solo
// PASS_MEMO_MS: si no, una que lo vio rechazado no veía el nuevo del cron (pasó en GIG) y otra seguía con uno
// rechazado. Coste: 1 lectura por minuto por instancia mientras se usa.
const PASS_MEMO_MS = 60000;
let passMemo = { at: 0, value: null };

async function readPass(c) {
  if (Date.now() - passMemo.at < PASS_MEMO_MS) return passMemo.value;
  const row = await c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(PASS_KEY).first();
  passMemo = { at: Date.now(), value: row ? JSON.parse(row.value) : null };
  return passMemo.value;
}

async function getPass(c) {
  const p = await readPass(c).catch(() => null);
  return p && !p.bad && Date.now() - p.at < PASS_TTL ? p : null;
}

async function savePass(c, pass) {
  passMemo = { at: Date.now(), value: pass };
  await c.cache.set(PASS_KEY, pass, PASS_TTL);
}

// La fuente respondió "Invalid User": el pase ya no sirve. Se marca (1 escritura) y el cron saca otro
async function dropPass(c, pass) {
  if (pass.bad) return;
  console.log('[netmirror] pase rechazado', c.colo || '', `(sacado hace ${Math.round((Date.now() - pass.at) / 60000)} min en ${pass.colo || '?'})`);
  await savePass(c, { ...pass, bad: true }).catch(() => {});
}

async function newPass(c) {
  // Igual que el plugin "CNC Verse Mobile": X-Requested-With de la app; el anuncio con el agente de PC y siguiendo la redirección
  const home = await nmFetch(c, `${base(c)}/mobile/home?app=1`, { headers: { 'User-Agent': UA_PASS, 'X-Requested-With': 'app.netmirror.netmirrornew' }, timeoutMs: 10000 });
  const addhash = (await home.text()).match(/data-addhash="([^"]+)"/)?.[1];
  if (!addhash) throw new Error(`sin addhash (HTTP ${home.status})`);
  const host = new URL(base(c)).host;
  await nmFetch(c, `https://userver.${host}/?hee5=${addhash}&a=y&t=${Math.random()}`, { headers: { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36' }, timeoutMs: 10000 }).catch(() => null);
  for (let i = 0; i < PASS_POLLS; i++) {
    await new Promise((r) => setTimeout(r, 10000));
    const v = await nmFetch(c, `${base(c)}/mobile/verify2.php`, {
      method: 'POST',
      headers: { 'User-Agent': UA_PASS, 'X-Requested-With': 'XMLHttpRequest', 'Content-Type': 'application/x-www-form-urlencoded' },
      body: `verify=${encodeURIComponent(addhash)}`,
      timeoutMs: 10000,
    });
    if (!(await v.text()).includes('"statusup":"All Done"')) continue;
    const hash = v.headers.getSetCookie?.().join(';').match(/t_hash_t=([^;]+)/)?.[1];
    if (hash) return hash;
  }
  throw new Error('el pase no se confirmó');
}

// Si sacar el pase falla, no se reintenta en cada vuelta del cron (pasó el 24-10: ~150 intentos en 12 h, cada uno
// ~9 peticiones a NetMirror): se espera 30 min, 1 h, 2 h… hasta 6 h. Se guarda en el mismo registro del pase.
const RETRY_FIRST_MS = 30 * 60000;
const RETRY_MAX_MS = 6 * 3600000;

// Cron: renueva el pase cuando le quedan menos de 3 h (o si dejó de servir). Si no, 1 lectura (o ninguna: memoria)
export async function netmirrorStep(c) {
  if (!c.cfg.netmirrorEnabled) return { skipped: 'apagada' };
  passMemo.at = 0; // el cron siempre mira D1 (1 lectura cada 5 min)
  const p = await readPass(c).catch(() => null);
  if (p && !p.bad && Date.now() - p.at < PASS_RENEW) return { skipped: 'pase vigente' };
  if (p?.retryAt && Date.now() < p.retryAt) return { skipped: 'esperando para reintentar el pase' };
  let hash;
  try {
    hash = await newPass(c);
  } catch (err) {
    const fails = (p?.fails || 0) + 1;
    const wait = Math.min(RETRY_MAX_MS, RETRY_FIRST_MS * 2 ** (fails - 1));
    await savePass(c, { ...(p || { at: 0 }), bad: true, fails, retryAt: Date.now() + wait, error: err.message }).catch(() => {});
    throw new Error(`${err.message} (intento ${fails}; el próximo en ${Math.round(wait / 60000)} min)`);
  }
  // Desde qué nodo sale hacia NetMirror (el del Durable Object): lo dice /cdn-cgi/trace (1 subpetición, 2 veces al día)
  const where = (await nmFetch(c, 'https://www.cloudflare.com/cdn-cgi/trace', { timeoutMs: 3000 }).then((r) => r.text()).catch(() => ''))
    .match(/^colo=(\w+)/m)?.[1] || c.colo || null;
  await savePass(c, { hash, at: Date.now(), colo: where });
  return { pase: 'nuevo', nodo: where };
}

export async function netmirrorStatus(c) {
  // Directo de D1 (no de la memoria de esta instancia): el pase pudo rechazarse en otro nodo
  passMemo.at = 0;
  const saved = await readPass(c).catch(() => null);
  const pass = saved && !saved.bad && Date.now() - saved.at < PASS_TTL ? saved : null;
  return {
    id: NETMIRROR_ID,
    name: 'NetMirror (solo latino)',
    available: c.cfg.netmirrorEnabled && Boolean(pass),
    accounts: [{
      account: 'NetMirror (sin cuenta)',
      loaded: Boolean(pass),
      paused: false,
      pausedForSeconds: 0,
      available: c.cfg.netmirrorEnabled && Boolean(pass),
      lastError: !c.cfg.netmirrorEnabled ? 'apagada (NETMIRROR_ENABLED)' : pass ? null : saved?.bad ? 'pase rechazado: el cron saca otro' : 'sin pase: lo saca el cron',
      host: new URL(base(c)).host,
      // Edad del pase, dónde se sacó y quién pregunta (el pase puede servir solo en algunos nodos)
      pass: saved ? {
        minutes: Math.round((Date.now() - saved.at) / 60000),
        bad: Boolean(saved.bad),
        colo: saved.colo || null,
        ...(saved.fails ? { fails: saved.fails, error: saved.error, retryInMinutes: Math.max(0, Math.round((saved.retryAt - Date.now()) / 60000)) } : {}),
      } : null,
      colo: c.colo || null,
    }],
  };
}

// ---------- Peticiones ----------

async function api(c, pass, path) {
  const res = await nmFetch(c, `${base(c)}${path}`, {
    headers: { 'User-Agent': UA, Cookie: `t_hash_t=${pass.hash}; ott=nf; hd=on`, Referer: `${base(c)}/home`, 'X-Requested-With': 'app.netmirror.netmirrornew' },
  });
  if (!res.ok) throw new Error(`NetMirror HTTP ${res.status}`);
  const data = await res.json();
  if (data?.error === 'Invalid User') {
    await dropPass(c, pass);
    throw new Error('pase vencido');
  }
  return data;
}

const yearOf = (m) => Number(String(m?.year || m?.releaseInfo || '').slice(0, 4)) || null;

// IMDb → { id, seasons: [{ n, id }] } de NetMirror, o null si no lo tiene (Cinemeta + búsqueda + 1-3 fichas,
// solo la 1.ª vez). Guardado 7 días (se refresca en segundo plano: así una serie suma sus temporadas nuevas).
// Error (sin pase, red): se lanza y no se guarda nada.
async function lookup(c, pass, type, imdbId) {
  return c.cache.swr(`netmirror:id:${type}:${imdbId}`, 7 * DAY, async () => {
    const meta = await cinemeta(c, type, imdbId);
    if (!meta?.name) throw new Error('sin ficha en Cinemeta');
    const name = normalize(meta.name);
    const year = yearOf(meta);
    const found = await api(c, pass, `/mobile/search.php?s=${encodeURIComponent(meta.name)}&t=${now()}`);
    const same = (found.searchResult || []).filter((r) => normalize(r.t) === name).slice(0, 3);
    for (const r of same) {
      const post = await api(c, pass, `/mobile/post.php?id=${encodeURIComponent(r.id)}&t=${now()}`);
      const series = (post.episodes || []).some(Boolean);
      if (series !== (type === 'series')) continue;
      if (year && Math.abs((Number(post.year) || 0) - year) > 1) continue;
      return { id: String(r.id), title: post.title || meta.name, seasons: series ? (post.season || []).map((s) => ({ n: Number(s.s), id: String(s.id) })) : [] };
    }
    return null;
  }, 30 * DAY);
}

// Episodios de una temporada: número → id de NetMirror (1 subpetición por página, guardado 7 días)
async function episodeId(c, pass, show, season, episode) {
  const sid = show.seasons.find((s) => s.n === season)?.id;
  if (!sid) return null;
  const eps = await c.cache.swr(`netmirror:eps:${show.id}:${season}`, 7 * DAY, async () => {
    const out = {};
    for (let page = 1; page <= 5; page++) {
      const d = await api(c, pass, `/mobile/episodes.php?s=${sid}&series=${show.id}&t=${now()}&page=${page}`);
      for (const e of d.episodes || []) if (e?.id) out[Number(String(e.ep).replace(/\D/g, ''))] = String(e.id);
      if (!d.nextPageShow) break;
    }
    return out;
  }, 30 * DAY);
  return eps[episode] || null;
}

const attr = (line, name) => new RegExp(`${name}="([^"]*)"`).exec(line)?.[1] || '';
// Latino: "spa" (Netflix: "Spanish" = Latinoamérica). El de España viene como eu_spa / "European Spanish"
const isLatino = (t) => /^(spa|es-419|es-mx|es-la)$/i.test(t.lang) && !/europe|spain|castil|españa/i.test(t.name);

// Playlist del video y su m3u8 maestro (2 subpeticiones): la dirección, las pistas de audio y la calidad máxima
async function master(c, pass, nmId, title) {
  const list = await api(c, pass, `/mobile/playlist.php?id=${encodeURIComponent(nmId)}&t=${encodeURIComponent(title)}&tm=${now()}`);
  const sources = list?.[0]?.sources || [];
  const src = sources.find((s) => /auto/i.test(s.label || '')) || sources[0];
  if (!src?.file) return null;
  const url = new URL(src.file, base(c)).href;
  if (/in=unknown/.test(url)) {
    await dropPass(c, pass);
    throw new Error('pase vencido');
  }
  const res = await nmFetch(c, url, { headers: { 'User-Agent': UA, ...netmirrorHeaders(c) } });
  if (!res.ok) throw new Error(`m3u8 HTTP ${res.status}`);
  const text = await res.text();
  if (!text.startsWith('#EXTM3U')) throw new Error('m3u8 inválido');
  const lines = text.split('\n');
  const audio = lines.filter((l) => l.startsWith('#EXT-X-MEDIA:') && /TYPE=AUDIO/.test(l)).map((l) => ({ lang: attr(l, 'LANGUAGE'), name: attr(l, 'NAME') }));
  const quality = Math.max(0, ...lines.map((l) => Number(/RESOLUTION=\d+x(\d+)/.exec(l)?.[1]) || 0));
  return { url, audio, quality };
}

// El video de una película o episodio con audio latino, o null (no lo tiene o no trae latino; why dice por qué).
// Error (sin pase, red, NetMirror caído): se lanza: "no se sabe", nunca "no lo tiene".
async function latinoVideo(c, type, id, why = []) {
  if (!c.cfg.netmirrorEnabled) return why.push('apagada'), null;
  const [imdbId, season, episode] = id.split(':');
  if (!/^tt\d+$/.test(imdbId)) return why.push('sin IMDb'), null;
  const pass = await getPass(c);
  if (!pass) throw new Error('sin pase');
  const show = await lookup(c, pass, type, imdbId);
  if (!show) return why.push('no está en NetMirror'), null;
  const nmId = type === 'series' ? await episodeId(c, pass, show, Number(season), Number(episode)) : show.id;
  if (!nmId) return why.push(`sin el episodio (NetMirror ${show.id})`), null;
  const m = await master(c, pass, nmId, type === 'series' ? `${show.title} S${season}E${episode}` : show.title);
  if (!m) return why.push(`playlist sin video (${nmId})`), null;
  const latino = m.audio.findIndex(isLatino);
  if (latino < 0) return why.push(`sin latino: ${m.audio.map((t) => t.lang).join(',')}`), null;
  return { ...m, latino };
}

// Registro de por qué NetMirror no entregó un video (se ve con la acción "Registros" de GitHub)
const logMiss = (c, what, id, reason) => console.log('[netmirror]', what, id, c.colo || '', reason);

// ---------- Verificación (verify.js) y play (streams.js) ----------

// ¿Se puede reproducir en latino? 1 sí, 0 no, null no se sabe. Series: su 1.er episodio.
// Coste: 2 subpeticiones (más 2-4 la 1.ª vez para encontrar el título), 0 reproducciones, 0 escrituras.
export async function netmirrorCheck(c, type, id) {
  const why = [];
  try {
    if (await latinoVideo(c, type, type === 'series' ? `${id}:1:1` : id, why)) return 1;
    if (why[0] !== 'apagada') logMiss(c, 'verificación', id, why.join('; '));
    return 0;
  } catch (err) {
    logMiss(c, 'verificación', id, `error: ${err.message}`);
    return null;
  }
}

// Candidato del play (streams.js): el m3u8 ya revisado (responde y trae latino). 2 subpeticiones, en paralelo
// con las demás fuentes. web sin la extensión: va al final (lo reproduce solo con ella).
// unknown: no se pudo saber (sin pase, red): el play no debe dar el título por caído por eso
// app (nm=1): la app de Android sabe sacar NetMirror desde el teléfono. Si aquí no hay pase (desde el 24-10 NetMirror
// no se lo da a IPs de servidores), se entrega en `extract` lo que la app necesita para buscarlo ella (streams.js
// decide si va: si ya se sabe que NetMirror lo tiene, o si no hay ninguna otra opción).
export async function netmirrorCandidate(c, type, id, { web, ext, priority, app }) {
  const why = [];
  let unknown = false;
  const v = await latinoVideo(c, type, id, why).catch((err) => ((unknown = true), why.push(`error: ${err.message}`), null));
  if (!v) {
    if (why[0] !== 'sin IMDb' && why[0] !== 'apagada') logMiss(c, 'play', id, why.join('; '));
    const extract = unknown && app && !web ? await appCandidate(c, type, id, priority).catch(() => null) : null;
    return { items: [], unknown, extract };
  }
  const audio = v.audio.map((t, i) => ({ lang: i === v.latino ? 'es-419' : t.lang, title: t.name, default: i === v.latino }));
  return { items: [{
    stream: { url: v.url, name: 'NetMirror HLS' },
    info: { quality: v.quality, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: NETMIRROR_ID,
    src: { id: NETMIRROR_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NETMIRROR_ID, name: 'NetMirror', available: true },
    priority,
    headers: netmirrorHeaders(c),
    needsExtension: true,
    last: Boolean(web && !ext),
    check: { ok: true, checkedAt: Date.now(), finalUrl: v.url, contentType: 'application/vnd.apple.mpegurl', media: { audio } },
  }], unknown: false };
}

// ---------- En el teléfono (app de Android) ----------
// Lo que la app necesita para sacar el video ella misma (NetMirror.kt): el título (nombre en inglés y año, de
// Cinemeta) y, si ya se buscó antes (id guardado), su id, sus temporadas y el id del episodio, para que no busque.
// known: NetMirror lo tiene (ya se encontró). Si se sabe que NO lo tiene, nada. 0-1 lecturas de kv y, si no se
// conoce, 1 subpetición a Cinemeta.
async function appCandidate(c, type, id, priority) {
  if (!c.cfg.netmirrorEnabled) return null;
  const [imdbId, season, episode] = id.split(':');
  if (!/^tt\d+$/.test(imdbId)) return null;
  const saved = await c.cache.get(`netmirror:id:${type}:${imdbId}`).catch(() => null);
  if (saved && !saved.value) return null; // ya se buscó y NetMirror no lo tiene
  const show = saved?.value || null;
  const meta = show ? null : await cinemeta(c, type, imdbId);
  if (!show && !meta?.name) return null;
  let episodeId = null;
  if (show && type === 'series') episodeId = (await c.cache.get(`netmirror:eps:${show.id}:${season}`).catch(() => null))?.value?.[Number(episode)] || null;
  const info = {
    base: base(c),
    type,
    imdb: imdbId,
    name: show?.title || meta.name,
    year: show ? null : yearOf(meta),
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
    ...(show ? { id: show.id, seasons: show.seasons } : {}),
    ...(episodeId ? { episodeId } : {}),
  };
  return {
    stream: { url: `${base(c)}/`, name: 'NetMirror HLS (en el teléfono)' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es'] },
    accountId: NETMIRROR_ID,
    src: { id: NETMIRROR_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NETMIRROR_ID, name: 'NetMirror', available: true },
    priority,
    nmExtract: info,
    known: Boolean(show),
    // Sin saber si lo tiene: solo después de todo lo demás
    last: !show,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${base(c)}/`, contentType: 'application/vnd.apple.mpegurl' },
  };
}
