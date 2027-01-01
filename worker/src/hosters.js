// Videos guardados por servidor (02-12, REGLA 6, pedido del usuario: «usar el link directo de los videos o el embed,
// entonces si cae [el sitio] siguen los videos»). Sitios como CineCalidad o GnulaHD son solo un ÍNDICE: el video vive
// en un servidor aparte (Filemoon, Vidara, Savefiles, Vimeos) con un código propio. Cuando la app saca un video de esos sitios,
// avisa los códigos del servidor (`/seen?emb=filemoon:abc123,vidara:xyz`) y quedan guardados PARA SIEMPRE por título
// (o episodio), para todos los equipos. Al reproducir, van como opciones más («Filemoon guardado»…): la app los abre
// directo en el servidor, sin pasar por el sitio. Si el sitio murió o fue suspendido, salen de inmediato; si está vivo,
// esperan un poco (la app). Si un código deja de existir, la app avisa (`embdead`) y se borra.
//
// El Worker no le pide nada a esos servidores (0 subpeticiones): los abre la app (la de la casa) como siempre.
// Consumo: 1 lectura (kv, en la misma vuelta del play) por play de la app 1.9.333+; 1 escritura solo cuando llega un
// código nuevo o se borra uno muerto.

import { renumberedSince, tmdbSpecial } from './epmap.js';

const DAY = 86400000;
const KEEP = 3650 * DAY; // para siempre (10 años)
const MAX = 8;
// Servidores que la app sabe abrir solo con su código. origin: el sitio del que suelen salir (para esperar si vive)
export const HOSTS = {
  filemoon: { name: 'Filemoon guardado', origin: 'cinecalidad', quality: 1080, languages: ['es', 'en'] },
  vidara: { name: 'Vidara guardado', origin: 'gnula', quality: 1080, languages: ['es'] },
  savefiles: { name: 'Savefiles guardado', origin: 'gnula', quality: 720, languages: ['es'] },
  // 03-12: el servidor de videoapi.la (y de cinecalidad.am). La app guarda el código de su reproductor (embed-<código>)
  vimeos: { name: 'Vimeos guardado', origin: 'videoapi', quality: 1080, languages: ['es'] },
  // 15-12 (PlayLatinSRC): Dropload y SuperVideo (el mismo archivo en dropcdn.io). Su enlace va atado a quien lo saca
  // (la API lo sacaba y en el teléfono daba 403): lo saca la app desde la casa (app 1.9.475+, Dropload.kt)
  dropload: { name: 'Dropload guardado', origin: 'playlatinsrc', quality: 720, languages: ['es'] },
  supervideo: { name: 'SuperVideo guardado', origin: 'playlatinsrc', quality: 720, languages: ['es'] },
  // 15-12 (embed69): StreamWish (la app lo saca por HTTP: StreamWish.kt), Vidhide y Voe (la app, con la ventana
  // escondida). Sus enlaces van atados a quien los saca: siempre desde la casa (app 1.9.476+)
  streamwish: { name: 'StreamWish guardado', origin: 'embed69', quality: 1080, languages: ['es'] },
  // 15-12 (Watchmen): Vidhide pasó a vidhigh-play.com, que NO entrega el video a navegadores automáticos («Playback needs
  // your browser»; la ventana escondida de la app lo es). No se salta: el código se sigue guardando (REGLA 6) pero no se
  // ofrece al reproducir (off)
  vidhide: { name: 'Vidhide guardado', origin: 'embed69', quality: 1080, languages: ['es'], off: true },
  // 25-12: Voe pide «Confirme que es humano» a la app (10 de 10 reportes): no se salta; no se ofrece (off)
  voe: { name: 'Voe guardado', origin: 'embed69', quality: 1080, languages: ['es'], off: true },
  // 23-12 (RetroTVE): ok.ru. La app lo saca desde la casa (EmbedHosts.okru, app 1.9.502+; LG 1.11.61+): su enlace lleva
  // la IP de quien lo pide. Las versiones anteriores lo saltan solas
  okru: { name: 'ok.ru guardado', origin: 'retrotve', quality: 720, languages: ['es'] },
  // 26-12 (pedido del usuario: «que las fuentes den todo de sí… da igual el reproductor que tenga»): los demás servidores
  // que usan LatAnime, JKAnime, MonosChinos, AnimeNeon, GnulaHD y PlayLatinSRC. `v2`: solo la app que los sabe abrir
  // (hs=2: Android 1.9.508+, LG 1.11.63+). Los saca la app desde la casa (EmbedHosts.kt / sources.js)
  mp4upload: { name: 'mp4upload guardado', origin: 'latanime', quality: 1080, languages: ['es'], v2: true },
  uqload: { name: 'Uqload guardado', origin: 'latanime', quality: 720, languages: ['es'], v2: true },
  sendvid: { name: 'Sendvid guardado', origin: 'latanime', quality: 720, languages: ['es'], v2: true },
  yourupload: { name: 'YourUpload guardado', origin: 'monoschinos', quality: 720, languages: ['es'], v2: true },
  mixdrop: { name: 'Mixdrop guardado', origin: 'playlatinsrc', quality: 720, languages: ['es'], v2: true },
  vidsonic: { name: 'Vidsonic guardado', origin: 'gnula', quality: 1080, languages: ['es'], v2: true },
  // 01-01 («Gnula está ultramega pegado»: su Vidara daba 1 Mb/s por conexión): vids.st, el MISMO archivo en MP4 directo (33 Mb/s).
  // Solo la app que lo sabe abrir (hs=3: Android 1.9.599+, LG 1.11.113+). El código «none» = ya se miró GnulaHD y no está ahí
  vidsst: { name: 'Vids guardado', origin: 'gnula', quality: 1080, languages: ['es'], v3: true },
};
/** ¿Ya se sabe si GnulaHD tiene este título en vids.st? (si no, su Vidara guardado no se adelanta: primero se mira el sitio) */
export async function vidsstKnown(c, type, id) {
  const list = (await c.cache.get(key(type, id)).catch(() => null))?.value;
  return Array.isArray(list) ? list.find((e) => e?.h === 'vidsst')?.c || null : null;
}
/** ¿Esa opción necesita una app más nueva que la que pregunta? (hs: 1 = la de siempre, 2 = sabe abrir los `v2`, 3 = los `v3`) */
export const needsNewer = (s, hs) => { const h = s?.hsExtract && HOSTS[s.hsExtract.host]; return Boolean(h && Number(hs || 0) < (h.v3 ? 3 : h.v2 ? 2 : 0)); };
const CODE = /^[A-Za-z0-9_-]{4,64}$/;
const key = (type, id) => `emb:${type}:${id}`;

/** «filemoon:abc,vidara:xyz» → [{h,c}] válidos. */
export function parseEmb(list) {
  const out = [];
  for (const x of list || []) {
    const [h, code] = String(x).split(':');
    if (HOSTS[h] && CODE.test(code || '') && !out.some((o) => o.h === h && o.c === code)) out.push({ h, c: code });
  }
  return out.slice(0, MAX);
}

/** Guarda los códigos nuevos y borra los muertos. 0–1 lectura + 0–1 escritura. */
export async function reportEmbeds(c, type, id, { found = [], dead = [] }) {
  if (!found.length && !dead.length) return false;
  const k = key(type, id);
  const cur = (await c.cache.live(k))?.value || []; // la lista de verdad: con la memoria se perdían los códigos que sumó otra instancia
  let list = Array.isArray(cur) ? cur.filter((e) => HOSTS[e?.h] && CODE.test(e?.c || '')) : [];
  const before = JSON.stringify(list);
  list = list.filter((e) => !dead.some((d) => d.h === e.h && d.c === e.c));
  // «vidsst:none» solo marca que se miró: no le quita el lugar a un código de verdad ni se queda si aparece uno
  const real = [...list, ...found].some((e) => e.h === 'vidsst' && e.c !== 'none' && !dead.some((d) => d.h === e.h && d.c === e.c));
  if (real) list = list.filter((e) => !(e.h === 'vidsst' && e.c === 'none'));
  for (const f of found) {
    if (real && f.h === 'vidsst' && f.c === 'none') continue;
    if (dead.some((d) => d.h === f.h && d.c === f.c)) continue;
    const at = list.findIndex((e) => e.h === f.h && e.c === f.c);
    if (at >= 0) continue;
    list.unshift({ h: f.h, c: f.c, at: Date.now() });
  }
  list = [...list.filter((e) => e.h === 'vidsst'), ...list.filter((e) => e.h !== 'vidsst')].slice(0, MAX);
  if (JSON.stringify(list) === before) return false;
  if (list.length) await c.cache.set(k, list, KEEP, KEEP);
  else await c.cache.del?.(k).catch(() => {});
  return true;
}

/** Una opción del play para un código de servidor (también la usa LaMovie: sus servidores en línea son Vimeos). */
export function hosterItem(h, code, priority, name) {
  const hh = HOSTS[h];
  if (!hh || hh.off || code === 'none' || !CODE.test(code || '')) return null;
  const pool = { id: `hoster.${h}`, name: name || hh.name, available: true };
  return {
    stream: { url: `hoster:${h}/${code}`, name: `${name || hh.name} (en el dispositivo)` },
    info: { quality: hh.quality, codec: 'H264', hdr: 'SDR', languages: hh.languages },
    accountId: pool.id,
    src: { id: pool.id, available: true, limit() {}, recovered() {} },
    pool,
    priority,
    hsExtract: { host: h, code, origin: hh.origin },
    check: { ok: true, checkedAt: Date.now(), finalUrl: `hoster:${h}/${code}`, contentType: 'application/vnd.apple.mpegurl' },
  };
}

/** Opciones para el play (solo la app que sabe abrirlas: hs=1). */
export async function hosterCandidates(c, type, id, { priority }) {
  let list = (await c.cache.get(key(type, id)).catch(() => null))?.value;
  if (!Array.isArray(list) || !list.length) return [];
  // 12-12 (Futurama: «Robots y abejas» era otro capítulo): los videos de Vimeos salen de fuentes que numeran como TMDB
  // (videoapi.la, AllCalidad, LaMovie). En una serie que TMDB numera distinto, los guardados antes del mapa de capítulos
  // (epmap.js) eran de OTRO capítulo: no se ofrecen (los nuevos ya llegan con el número correcto). 0–1 lectura
  // 12-12 (2.ª parte, «Robots y abejas» mostraba la película de Bender): tampoco los nuevos. Esos archivos de Vimeos
  // (videoapi.la, AllCalidad y LaMovie en línea comparten los mismos) están desordenados justo en los capítulos que
  // TMDB numera distinto: en ellos no se ofrece ningún Vimeos guardado
  if (type === 'series' && list.some((e) => e?.h === 'vimeos') && (await renumberedSince(c, id))) list = list.filter((e) => e?.h !== 'vimeos');
  // En un capítulo que en TMDB es un especial (las películas de Futurama en su T6), lo guardado vino de GnulaHD, que ahí
  // tiene las películas partidas en 16 (su 6×2 es la 2.ª parte de la 1.ª película): nada guardado se ofrece
  if (type === 'series' && list.length && (await tmdbSpecial(c, id))) return [];
  return list.map((e) => hosterItem(e?.h, e?.c, priority)).filter(Boolean);
}
