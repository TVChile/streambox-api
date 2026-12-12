// CineCalidad (www.cinecalidad.my), pedido del usuario 02-12: películas en latino; se usa SOLO su servidor Filemoon
// (1080p con audio latino + inglés en el mismo video, H.264). Sin series (el sitio no tiene). Sin cuenta.
//
// El Worker NO le pide nada a CineCalidad ni a Filemoon (0 subpeticiones): Filemoon entrega la dirección del video
// cifrada y solo después de comprobar el navegador (desafío + «captcha» invisible), así que lo saca la APP desde la
// casa (CineCalidad.kt, cc=1): busca la película en el sitio, toma el código de Filemoon y abre su reproductor en una
// ventana web escondida; al tocar «play» el reproductor pide el m3u8 y la app se queda con esa dirección (dura 3 h;
// se reproduce con el Referer del reproductor). Probado el 02-12 desde la sesión con Chromium: ~6 s.
// El Worker solo manda lo que sabe de TMDB (la misma caché de GnulaHD): { base, name, original, year }.
//
// Como GnulaHD y VidRift: no agrega títulos al catálogo (no se puede verificar desde el servidor: REGLA 2), es una
// opción más al reproducir lo que ya existe. Nunca se guarda su enlace (lleva token). La web no la usa.
import { tmdbInfo } from './gnula.js';

export const CINECALIDAD_ID = 'cinecalidad';
const DAY = 86400000;
const POOL = { id: CINECALIDAD_ID, name: 'CineCalidad', available: true };
const SRC = { id: CINECALIDAD_ID, available: true, limit() {}, recovered() {} };

// ---------- Play (streams.js) ----------
// Solo películas y solo para la app que sabe sacarlo (cc=1). TMDB casi siempre de la caché
const SPORT_EVENT = /^(WWE|WWF|AEW|NXT|WCW|ECW|TNA|ROH|NJPW|UFC|Bellator|Impact Wrestling|Lucha Underground|AAA)\b/i;

export async function cinecalidadCandidate(c, type, id, { priority }) {
  if (!c.cfg.cinecalidadEnabled || type !== 'movie') return [];
  const t = await tmdbInfo(c, type, id).catch(() => null);
  if (!t?.name) return [];
  // 12-12 (el usuario: «se demora en abrir» con «WWE King and Queen of the Ring»): CineCalidad es un sitio de películas y
  // nunca tiene eventos de lucha libre ni de MMA, pero la carrera de la app la esperaba igual (buscar en su sitio: 1–4 s)
  // antes de dejar pasar a videoapi.la. Esos eventos ya no la ofrecen (0 subpeticiones)
  if (SPORT_EVENT.test(t.name) || SPORT_EVENT.test(t.original || '')) return [];
  const base = c.cfg.cinecalidadUrl;
  return [{
    stream: { url: `${base}/`, name: 'CineCalidad (Filemoon, en el dispositivo)' },
    info: { quality: 1080, codec: 'H264', hdr: 'SDR', languages: ['es', 'en'] },
    accountId: CINECALIDAD_ID,
    src: SRC,
    pool: POOL,
    priority,
    ccExtract: { base, name: t.name, original: t.original, year: t.year },
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${base}/`, contentType: 'application/vnd.apple.mpegurl' },
  }];
}

// ---------- Por qué falló en el teléfono (ccerr; se ve en /v1/status). 1 lectura + 1 escritura por fallo ----------
const ERR_KEY = 'cinecalidad:errors';
export async function cinecalidadReport(c, type, id, msg) {
  const prev = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  await c.cache.set(ERR_KEY, [{ at: new Date().toISOString(), title: `${type}:${id}`, error: String(msg).slice(0, 300) }, ...prev].slice(0, 15), 7 * DAY);
}

export async function cinecalidadStatus(c) {
  const on = Boolean(c.cfg.cinecalidadEnabled);
  const errors = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  return {
    id: CINECALIDAD_ID,
    name: 'CineCalidad (Filemoon, latino + inglés 1080p, solo app de Android)',
    available: on,
    accounts: [{
      account: 'CineCalidad (sin cuenta)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: !on ? 'apagada (CINECALIDAD_ENABLED)' : errors[0]?.error || null,
      host: c.cfg.cinecalidadUrl.replace(/^https?:\/\//, ''),
      recentErrors: errors,
    }],
  };
}
