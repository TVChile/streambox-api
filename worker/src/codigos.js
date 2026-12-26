// Códigos de video por capítulo de los índices (LatAnime, AnimeNeon, JKAnime, MonosChinos, RetroTVE, DoramasFlix) y cómo
// comprobar desde el Worker que un código existe. 26-12 (pedido del usuario: «que las fuentes den todo de sí, idealmente
// todo su catálogo, da igual el reproductor que tenga»): antes el índice solo guardaba Filemoon y 1 de cada 4 capítulos de
// LatAnime quedaba «sin video» aunque estaba en mp4upload, ok.ru o uqload.
// Formato de un capítulo: «abc,sw:xyz,ok:123» (sin prefijo = Filemoon). Lo escribe scripts/servidores.mjs.
import { streamwishHas } from './embed69.js';

const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';

// Prefijo del código → servidor de hosters.js
export const PREFIX = {
  fm: 'filemoon', sv: 'savefiles', sw: 'streamwish', vo: 'voe', ok: 'okru',
  uq: 'uqload', mp: 'mp4upload', sd: 'sendvid', yu: 'yourupload', mx: 'mixdrop', vs: 'vidsonic', va: 'vidara',
};
export const CODE_QUALITY = { savefiles: 720, okru: 720, sendvid: 720, yourupload: 720, uqload: 720 };

/** «abc,sv:xyz,ok:123» → [{ host, code }] */
export function parseCodes(s) {
  const out = [];
  for (const part of String(s || '').split(',')) {
    const [a, b] = part.includes(':') ? part.split(':') : ['fm', part];
    const host = PREFIX[a] || '';
    if (host && /^[A-Za-z0-9_-]{4,64}$/.test(b || '')) out.push({ host, code: b });
  }
  return out;
}

// Servidores cuya página se puede mirar desde el Worker: dirección, qué dice si el video ya no está y qué si está
const PAGES = {
  okru: { url: (k) => `https://ok.ru/videoembed/${k}`, ref: 'https://ok.ru/', gone: /Видео заблокировано|vp_video_stub|Видео не найдено|не найден или заблокирован/i, has: /ondemandHls|hlsManifestUrl/ /* 26-12: «okcdn» sale también en los bloqueados */ },
  uqload: { url: (k) => `https://uqload.vc/embed-${k}.html`, gone: /no longer available|file (?:was )?(?:not found|deleted)/i, has: /eval\(function\(p,a,c,k,e|\.m3u8|\.mp4/ },
  mp4upload: { url: (k) => `https://www.mp4upload.com/embed-${k}.html`, gone: /video removed|file was deleted|not found/i, has: /\/video\.mp4/ },
  yourupload: { url: (k) => `https://www.yourupload.com/embed/${k}`, gone: /novideo\.mp4/i, has: /vidcache\.net/ },
};

/** ¿El servidor tiene ese video? 1 sí, 0 ya no está, null no se supo (o no se puede mirar desde aquí). 1–2 subpeticiones */
export async function codeHas(p) {
  if (p.host === 'streamwish') return streamwishHas(p.code).catch(() => null);
  const h = PAGES[p.host];
  if (!h) return null;
  try {
    const r = await fetch(h.url(p.code), { headers: { 'User-Agent': UA, ...(h.ref ? { Referer: h.ref } : {}) }, signal: AbortSignal.timeout(6000) });
    if (r.status === 404) return 0;
    if (!r.ok) return null;
    const html = await r.text();
    if (h.gone.test(html) && !(p.host === 'okru' && h.has.test(html))) return 0;
    return h.has.test(html) ? 1 : null;
  } catch {
    return null;
  }
}

// Filemoon y Vidara: el sitio lo publicó con ese código, pero el Worker no puede mirar si sigue (desde el 23-12 Filemoon
// responde lo mismo a un código inventado; el video va atado a quien lo saca). Vale que el índice del sitio lo tenga, como
// RetroTVE, AllCalidad y videoapi.la; si en la casa no se ve con ninguna fuente, /dead lo oculta (REGLA 2)
const TRUSTED_HOSTS = new Set(['filemoon', 'vidara']);

/** De los códigos de un capítulo: 1 da video, 0 ninguno sigue, null no se supo. 0 subpeticiones si trae Filemoon */
export async function codesHave(codes, max = 3) {
  if (codes.some((p) => TRUSTED_HOSTS.has(p.host))) return 1;
  let unsure = codes.length === 0 ? false : !codes.some((p) => PAGES[p.host] || p.host === 'streamwish');
  let n = 0;
  for (const p of codes) {
    if (!PAGES[p.host] && p.host !== 'streamwish') continue;
    if (n++ >= max) { unsure = true; break; }
    const r = await codeHas(p);
    if (r === 1) return 1;
    if (r === null) unsure = true;
  }
  return unsure ? null : 0;
}

/** De una lista del índice (entradas de una serie), los códigos del 1.er capítulo con algo (latino primero). */
export function firstCodes(list, { latOnly = false } = {}) {
  for (const lang of latOnly ? ['lat'] : ['lat', 'sub']) {
    for (const e of (list || []).filter((x) => x[4] !== 'm' && (x[5] || 'lat') === lang)) {
      for (const k of e[6] || []) { const codes = parseCodes(k); if (codes.length) return codes; }
    }
  }
  return [];
}
