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

const DAY = 86400000;
const KEEP = 3650 * DAY; // para siempre (10 años)
const MAX = 6;
// Servidores que la app sabe abrir solo con su código. origin: el sitio del que suelen salir (para esperar si vive)
export const HOSTS = {
  filemoon: { name: 'Filemoon guardado', origin: 'cinecalidad', quality: 1080, languages: ['es', 'en'] },
  vidara: { name: 'Vidara guardado', origin: 'gnula', quality: 1080, languages: ['es'] },
  savefiles: { name: 'Savefiles guardado', origin: 'gnula', quality: 720, languages: ['es'] },
  // 03-12: el servidor de videoapi.la (y de cinecalidad.am). La app guarda el código de su reproductor (embed-<código>)
  vimeos: { name: 'Vimeos guardado', origin: 'videoapi', quality: 1080, languages: ['es'] },
};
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
  const cur = (await c.cache.get(k).catch(() => null))?.value || [];
  let list = Array.isArray(cur) ? cur.filter((e) => HOSTS[e?.h] && CODE.test(e?.c || '')) : [];
  const before = JSON.stringify(list);
  list = list.filter((e) => !dead.some((d) => d.h === e.h && d.c === e.c));
  for (const f of found) {
    if (dead.some((d) => d.h === f.h && d.c === f.c)) continue;
    const at = list.findIndex((e) => e.h === f.h && e.c === f.c);
    if (at >= 0) continue;
    list.unshift({ h: f.h, c: f.c, at: Date.now() });
  }
  list = list.slice(0, MAX);
  if (JSON.stringify(list) === before) return false;
  if (list.length) await c.cache.set(k, list, KEEP, KEEP);
  else await c.cache.del?.(k).catch(() => {});
  return true;
}

/** Opciones para el play (solo la app que sabe abrirlas: hs=1). */
export async function hosterCandidates(c, type, id, { priority }) {
  const list = (await c.cache.get(key(type, id)).catch(() => null))?.value;
  if (!Array.isArray(list) || !list.length) return [];
  return list.filter((e) => HOSTS[e?.h] && CODE.test(e?.c || '')).map((e) => {
    const h = HOSTS[e.h];
    const pool = { id: `hoster.${e.h}`, name: h.name, available: true };
    return {
      stream: { url: `hoster:${e.h}/${e.c}`, name: `${h.name} (en el dispositivo)` },
      info: { quality: h.quality, codec: 'H264', hdr: 'SDR', languages: h.languages },
      accountId: pool.id,
      src: { id: pool.id, available: true, limit() {}, recovered() {} },
      pool,
      priority,
      hsExtract: { host: e.h, code: e.c, origin: h.origin },
      check: { ok: true, checkedAt: Date.now(), finalUrl: `hoster:${e.h}/${e.c}`, contentType: 'application/vnd.apple.mpegurl' },
    };
  });
}
