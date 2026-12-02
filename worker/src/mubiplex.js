// Mubiplex (mubiplex.lat, el catálogo detrás de cuevana4prohd.blogspot.com), pedido del usuario 02-12: «agrégalo pero
// como fuente de baja prioridad». ~5.000 películas (no series) por número de TMDB; su reproductor
// (`/embed.php?id=<tmdb>`) trae un JW Player cuyo `file` pasa por un Worker ajeno (`…workers.dev/?token=<base64>`): el
// token es SOLO la dirección del video en base64, así que se usa el video directo y no se pasa por ese Worker.
// Medido el 02-12 desde la sesión: MP4/MKV directos (Rumble `*.rumble.cloud`/`1a-1791.com`, `pomf2.lain.la`,
// `nvmevod.btv.mx`), H.264 de 720x400 a 1080p, con rango y CORS abierto, sin cuenta ni pase que venza. Audio: casi todos
// UNA pista en español (latino de oído en 3 de 3); los de la carpeta `MOVDUAL` de btv.mx traen español + inglés (Shrek).
// Tiene protección contra robots: a la 4.ª página seguida respondió «One moment, please…» (eso se toma como «no se
// sabe» y la instancia descansa 10 min).
//
// Baja prioridad: va al final de la lista del play (antes solo de los torrents). No agrega títulos al catálogo (REGLA 2:
// no se consulta en la verificación, para no pedirle miles de páginas y que nos bloquee): es una opción más al
// reproducir lo que ya existe.
//
// Consumo: 1 subpetición a su reproductor por película UNA vez por semana (el enlace sacado se guarda 7 días en kv;
// «no lo tiene» 3 días) + la comprobación de 1 byte del video de cada play que llegue hasta aquí. 0 si ya está guardado
// (1 lectura de kv). Nunca hace esperar al play: como mucho 1,2 s, y si no alcanza termina de fondo para el próximo.
import { toTmdb } from './nasriplay.js';

export const MUBIPLEX_ID = 'mubiplex';
const BASE = 'https://mubiplex.lat';
const DAY = 86400000;
const FOUND_MS = 7 * DAY;
const MISS_MS = 3 * DAY;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
const POOL = { id: MUBIPLEX_ID, name: 'Mubiplex', available: true };
const SRC = { id: MUBIPLEX_ID, available: true, limit() {}, recovered() {} };
const MEDIA = /^https:\/\/[^\s"'<>]+\.(?:mp4|mkv|m3u8)(?:[?#][^\s"'<>]*)?$/i;

let restUntil = 0; // su protección contra robots respondió: esta instancia no le pide nada por 10 min
let lastError = null;

// El video de una película: { url } | { url: null } (no lo tiene) | lanza (no se sabe: red, protección, error)
async function extract(tmdb) {
  if (Date.now() < restUntil) throw new Error('Mubiplex descansa (protección contra robots)');
  const r = await fetch(`${BASE}/embed.php?id=${encodeURIComponent(tmdb)}`, {
    headers: { 'User-Agent': UA, Referer: 'https://cuevana4prohd.blogspot.com/', Accept: 'text/html' },
    signal: AbortSignal.timeout(6000),
  });
  if (r.status === 404) return { url: null };
  if (!r.ok) throw new Error(`Mubiplex HTTP ${r.status}`);
  const html = await r.text();
  if (/One moment, please/i.test(html) && !/jwplayer/i.test(html)) {
    restUntil = Date.now() + 10 * 60000;
    throw new Error('Mubiplex: protección contra robots');
  }
  const file = /file:\s*"([^"]+)"/.exec(html)?.[1];
  if (!file) return { url: null };
  let url = file;
  const token = /[?&]token=([^&"]+)/.exec(file)?.[1];
  if (token) {
    try {
      url = atob(decodeURIComponent(token).replace(/-/g, '+').replace(/_/g, '/'));
    } catch {
      return { url: null };
    }
  }
  return { url: MEDIA.test(url) ? url : null };
}

// Lo guardado (7 días si lo tiene, 3 si no) o, si no hay, lo pide (una vez por película para todas las instancias)
async function videoOf(c, tmdb) {
  const key = `mubiplex:${tmdb}`;
  const saved = await c.cache.get(key).catch(() => null);
  if (saved && Date.now() < saved.fresh) return saved.value?.url || null;
  try {
    const { url } = await extract(tmdb);
    lastError = null;
    await c.cache.set(key, { url }, url ? FOUND_MS : MISS_MS, url ? 30 * DAY : MISS_MS).catch(() => {});
    return url;
  } catch (err) {
    lastError = String(err.message || err).slice(0, 160);
    return saved?.value?.url || null; // si había uno viejo, se prueba igual (la comprobación de 1 byte decide)
  }
}

// ---------- Play (streams.js) ----------
export async function mubiplexCandidates(c, type, id, { priority }) {
  if (!c.cfg.mubiplexEnabled || type !== 'movie') return [];
  const tmdb = await toTmdb(c, type, id.split(':')[0]).catch(() => null);
  if (!tmdb) return [];
  const url = await videoOf(c, tmdb);
  if (!url) return [];
  const dual = /MOVDUAL/i.test(url);
  return [{
    stream: { url, name: 'Mubiplex', title: dual ? 'Dual latino/inglés' : 'Latino' },
    info: { quality: /btv\.mx/i.test(url) ? 480 : 720, codec: 'H264', hdr: 'SDR', languages: dual ? ['es', 'en'] : ['es'] },
    accountId: MUBIPLEX_ID,
    src: SRC,
    pool: POOL,
    priority,
    mubiplex: true, // baja prioridad: streams.js la deja al final
    noSave: true, // ya queda guardada aquí (kv mubiplex:<tmdb>)
  }];
}

// ---------- /v1/status ----------
export function mubiplexStatus(c) {
  const on = Boolean(c.cfg.mubiplexEnabled);
  const resting = Date.now() < restUntil;
  return {
    id: MUBIPLEX_ID,
    name: 'Mubiplex (cuevana4prohd: MP4 directo, solo películas, baja prioridad)',
    available: on && !resting,
    accounts: [{
      account: 'Mubiplex (sin cuenta)',
      loaded: on,
      paused: resting,
      pausedForSeconds: resting ? Math.round((restUntil - Date.now()) / 1000) : 0,
      available: on && !resting,
      lastError: on ? lastError : 'apagada (MUBIPLEX_ENABLED)',
    }],
  };
}
