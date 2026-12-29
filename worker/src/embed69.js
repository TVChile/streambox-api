// embed69 (embed69.org), pedido del usuario 15-12 («busca a fondo en GitHub» → «empieza con embed69 y
// StreamWish/Voe/Vidhide»). Es el servidor de reproductores que usan por debajo muchos sitios latinos (LaMovie,
// SoloLatino, Gnula, Cuevana…): se busca DIRECTO por el id de IMDb, sin cuenta.
//   GET /f/<imdb>            (película)
//   GET /f/<imdb>-<t>x<cc>   (capítulo; numeración de TMDB, como LaMovie: se traduce con tmdbParts)
// La página trae `dataLink = [{video_language: "LAT"|"ESP"|"SUB", sortedEmbeds: [{servername, link}]}]` con cada
// enlace cifrado en AES-CBC; la clave es SHA-256(LINK_CHALLENGE + LINK_SALT), que vienen en la misma página (se leen de
// ahí cada vez: si la cambian, se sigue leyendo bien). Solo se usa «LAT» (castellano y subtitulado no).
// Servidores: StreamWish (hglink.to/e/<código>), Vidhide (morencius.com/embed/<código>), Voe (voe.sx/e/<código>) y, si
// trae, Filemoon. Sus enlaces de video van atados a quien los saca (como Vimeos/Dropload): la API entrega solo el CÓDIGO
// (hoster, como los videos guardados de hosters.js) y la app lo abre desde la casa (app con hs=1: StreamWish.kt /
// Vidhide y Voe con la ventana escondida; LG: StreamWish y Voe). Las apps que no conocen el servidor lo saltan solas.
// REGLA 2: la verificación confirma que la versión latina existe y que la página de StreamWish trae el video (un archivo
// borrado no trae la lista); si en la casa no se ve en ninguna fuente, /dead lo oculta. No aporta títulos nuevos al
// catálogo (no hay listado): confirma los que ya existen.
// REGLA 6: los códigos quedan guardados en el título (reportEmbeds): si embed69 cae, siguen como «StreamWish guardado»…
// Consumo: por título o capítulo, la 1.ª vez 1 subpetición (guardada para siempre si lo tiene, 2 días si no); por play
// 0 subpeticiones; la verificación, 1–2 más a StreamWish. Se apaga con «embed69» en FUENTES_APAGADAS.
import { tmdbParts } from './epmap.js';
import { hosterItem, reportEmbeds } from './hosters.js';

export const EMBED69_ID = 'embed69';
const NAME = 'embed69';
const DAY = 86400000;
const KEEP = 3650 * DAY;
const MISS = 2 * DAY;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
// servername de embed69 → [servidor nuestro, expresión que saca el código de la dirección]
const SERVERS = [
  { name: /wish/i, host: 'streamwish', re: /\/(?:e|v|f)\/([A-Za-z0-9]{6,20})/ },
  { name: /vidhide|minochinos|vhide/i, host: 'vidhide', re: /\/(?:embed|v|e|f)\/([A-Za-z0-9]{6,20})/ },
  { name: /voe/i, host: 'voe', re: /\/(?:e\/)?([A-Za-z0-9]{8,20})(?:[/?#]|$)/ },
  { name: /vidara/i, host: 'vidara', re: /\/(?:e|v)\/([A-Za-z0-9_-]{6,32})/ }, // 26-12
  { name: /filemoon|byse/i, host: 'filemoon', re: /\/(?:e|d)\/([A-Za-z0-9]{8,20})/ },
];
// Orden de preferencia (StreamWish sale rápido por HTTP en la app y en la LG; Voe y Vidhide piden la ventana escondida)
const ORDER = ['streamwish', 'vidara', 'filemoon', 'vidhide', 'voe'];

let lastError = null;
let lastOk = null;
const fail = (e) => { lastError = String(e?.message || e).slice(0, 160); };

const b64 = (s) => Uint8Array.from(atob(String(s).replace(/\s+/g, '')), (ch) => ch.charCodeAt(0));

/** Los servidores latinos de una página de embed69: [{host, code}] (sin repetir, en orden de preferencia). */
export async function serversOfPage(html) {
  const challenge = /LINK_CHALLENGE\s*=\s*['"]([^'"]+)['"]/.exec(html || '')?.[1];
  const salt = /LINK_SALT\s*=\s*['"]([^'"]*)['"]/.exec(html || '')?.[1] ?? '';
  const data = /dataLink\s*=\s*(\[[\s\S]*?\]);/.exec(html || '')?.[1];
  if (!data) return [];
  let list;
  try { list = JSON.parse(data); } catch { return []; }
  let key = null;
  if (challenge) {
    const raw = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(challenge + salt));
    key = await crypto.subtle.importKey('raw', new Uint8Array(raw).slice(0, 32), { name: 'AES-CBC' }, false, ['decrypt']);
  }
  const out = [];
  for (const it of Array.isArray(list) ? list : []) {
    if (String(it?.video_language || '').toUpperCase() !== 'LAT') continue;
    for (const e of it?.sortedEmbeds || []) {
      const sv = SERVERS.find((s) => s.name.test(String(e?.servername || '')));
      if (!sv || String(e?.type || 'video').toLowerCase() !== 'video') continue;
      let link = typeof e?.link === 'string' ? e.link : '';
      if (!/^https?:\/\//.test(link) && key) {
        try {
          const r = b64(link);
          const plain = await crypto.subtle.decrypt({ name: 'AES-CBC', iv: r.slice(0, 16) }, key, r.slice(16));
          link = new TextDecoder().decode(plain).replace(/`/g, '').trim();
        } catch { continue; }
      }
      const code = sv.re.exec(link.replace(/^https?:\/\/[^/]+/, ''))?.[1];
      if (code && !out.some((o) => o.host === sv.host && o.code === code)) out.push({ host: sv.host, code });
    }
  }
  return out.sort((a, b) => ORDER.indexOf(a.host) - ORDER.indexOf(b.host)).slice(0, 4);
}

// Los servidores latinos del título o capítulo: [{host, code}]. Con algo: para siempre (los códigos no cambian); «no
// está» 2 días. Una falla de red sube (no se guarda)
async function serversFor(c, type, id) {
  const parts = await tmdbParts(c, type, id);
  if (!parts) return [];
  const [imdb, s, e] = parts;
  if (!/^tt\d+$/.test(imdb || '')) return [];
  const slug = type === 'series' ? `${imdb}-${Number(s)}x${String(Number(e)).padStart(2, '0')}` : imdb;
  const k = `e69:1:${slug}`;
  const saved = await c.cache.get(k).catch(() => null);
  if (saved && (saved.value?.sv?.length || Date.now() < saved.fresh)) return saved.value?.sv || [];
  const r = await fetch(`${c.cfg.embed69Url}/f/${slug}`, {
    headers: { 'User-Agent': UA, Referer: `${c.cfg.embed69Url}/`, Accept: 'text/html' },
    signal: AbortSignal.timeout(7000),
  });
  let sv = [];
  if (r.ok) sv = await serversOfPage(await r.text());
  else if (r.status !== 404) throw new Error(`embed69 HTTP ${r.status}`);
  await c.cache.set(k, { sv }, sv.length ? KEEP : MISS, sv.length ? KEEP : MISS).catch(() => {});
  return sv;
}

// ---------- Play (streams.js). Solo la app que abre servidores por código (hs=1) ----------
export async function embed69Candidates(c, type, id, { priority, hs }) {
  if (!c.cfg.embed69Enabled || !hs) return [];
  if (type === 'series' && id.split(':').length < 3) return [];
  try {
    const servers = await serversFor(c, type, id);
    if (!servers.length) return [];
    lastOk = new Date().toISOString();
    c.ctx.waitUntil(reportEmbeds(c, type, id, { found: servers.map((sv) => ({ h: sv.host, c: sv.code })) }).catch(() => {}));
    return servers
      .map((sv) => hosterItem(sv.host, sv.code, priority, NAME))
      .filter(Boolean)
      .map((it) => ({ ...it, pool: { ...it.pool, id: EMBED69_ID }, accountId: EMBED69_ID, src: { ...it.src, id: EMBED69_ID } }));
  } catch (err) {
    fail(err);
    return [];
  }
}

// La página de StreamWish (espejos que responden a programas) trae la lista del video: 1 sí, 0 borrado, null no se supo.
// 15-12: hanerix.com a veces tarda más de 7 s con Cloudflare: si no responde, embedwish.com (máx. 2 subpeticiones)
export async function streamwishHas(code) {
  for (const origin of ['https://hanerix.com', 'https://embedwish.com']) {
    try {
      const r = await fetch(`${origin}/e/${code}`, {
        headers: { 'User-Agent': UA, Referer: `${origin}/e/${code}` },
        signal: AbortSignal.timeout(5000),
      });
      if (r.status === 404) return 0;
      if (!r.ok) continue;
      const html = await r.text();
      if (/file (?:was )?(?:not found|deleted)|no longer available|expired or has been deleted/i.test(html)) return 0;
      if (/eval\(function\(p,a,c,k,e/.test(html) || /\.m3u8/.test(html)) return 1;
      // 29-12 («El Chavo animado» no reproducía): StreamWish pasa de a poco sus videos a un reproductor nuevo
      // (filesunny-play.com) que bloquea a los programas («Automated browsers are blocked»): no se salta. Para la app ese
      // código es como si no existiera, así que no confirma el título (los que siguen en la página antigua, sí)
      if (/sf-boot|filesunny/i.test(html)) return 0;
    } catch { /* el siguiente espejo */ }
  }
  return null;
}

// ---------- Verificación (verify.js): 1 tiene latino y el video existe, 0 no, null no se supo ----------
export async function embed69Check(c, type, id) {
  if (!c.cfg.embed69Enabled) return 0;
  try {
    const servers = await serversFor(c, type, type === 'series' ? `${id}:1:1` : id);
    if (!servers.length) return 0;
    const sw = servers.find((s) => s.host === 'streamwish');
    if (!sw) return null; // sin StreamWish el Worker no puede mirar el video: lo decide otra fuente o la casa
    const has = await streamwishHas(sw.code).catch(() => null);
    // Con otro servidor que la app abre (Vidara, Filemoon), que StreamWish ya no sirva no prueba que no se vea
    return has === 0 && servers.some((s) => s.host === 'vidara' || s.host === 'filemoon') ? null : has;
  } catch {
    return null;
  }
}

// ---------- Diagnóstico (/v1/embed69?type=movie&id=tt…) ----------
export async function embed69Probe(c, type, id) {
  const out = { type, id, enabled: Boolean(c.cfg.embed69Enabled), url: c.cfg.embed69Url };
  try {
    if (type === 'series') out.tmdbEpisode = await tmdbParts(c, type, id);
    out.servers = await serversFor(c, type, id);
    const sw = out.servers.find((s) => s.host === 'streamwish');
    if (sw) out.streamwish = await streamwishHas(sw.code).catch((e) => `ERR ${e?.message}`);
  } catch (err) {
    out.error = String(err?.message || err);
  }
  return out;
}

// ---------- /v1/status ----------
export function embed69Status(c) {
  const on = Boolean(c.cfg.embed69Enabled);
  return {
    id: EMBED69_ID,
    name: 'embed69 (embeds por IMDb: latino por StreamWish/Vidhide/Voe; solo las apps)',
    available: on,
    accounts: [{
      account: 'embed69 (sin cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? lastError : 'apagada (FUENTES_APAGADAS)',
      lastOk,
      host: c.cfg.embed69Url.replace(/^https?:\/\//, ''),
    }],
  };
}
