// VidRift (embed.vidrift.net, el reproductor de 7movies.ac): por TMDB entrega un m3u8 maestro que suele traer
// VARIAS pistas de audio en el mismo video (latino + inglés original: "dual", pedido del usuario 11-11). Sin cuenta
// ni clave. No es addon Stremio.
//
// El Worker NO le pide nada a VidRift (0 subpeticiones): su API exige las cabeceras de su página (x-embed-parent,
// Origin, Referer) y su enlace va firmado y vence, así que lo saca el DISPOSITIVO al tocar Reproducir (VidRift.kt
// en la app de Android, que avisa con vr=1). La web no puede (el navegador no deja poner esas cabeceras).
// El Worker solo resuelve el TMDB (misma caché que NasriPlay: casi siempre 0 peticiones) y manda los datos.
//
// Solo cuenta lo que trae audio latino (como NetMirror): la app lee el maestro y lo descarta si no hay pista
// latina. No agrega títulos al catálogo (no se verifica desde el servidor: REGLA 2), solo es una opción más al
// reproducir lo que ya existe. Nunca se guarda (enlace firmado: regla 12b).

import { toTmdb } from './nasriplay.js';
import { tmdbParts } from './epmap.js';

export const VIDRIFT_ID = 'vidrift';

// ---------- Play (streams.js) ----------
export async function vidriftCandidate(c, type, id, { priority }) {
  if (!c.cfg.vidriftEnabled) return [];
  // 12-12: numeración de TMDB (epmap.js); sin equivalente seguro, no se ofrece (entregaría otro capítulo)
  const parts = await tmdbParts(c, type, id);
  if (!parts) return [];
  const [titleId, season, episode] = parts;
  const tmdb = await toTmdb(c, type, titleId).catch(() => null);
  if (!tmdb) return [];
  const extract = {
    embed: c.cfg.vidriftUrl,
    parent: c.cfg.vidriftParent,
    type,
    tmdb,
    ...(type === 'series' ? { season: Number(season), episode: Number(episode) } : {}),
  };
  return [{
    stream: { url: `${c.cfg.vidriftUrl}/`, name: 'VidRift (dual, en el dispositivo)' },
    info: { quality: 0, codec: null, hdr: 'SDR', languages: ['es', 'en'] },
    accountId: VIDRIFT_ID,
    src: { id: VIDRIFT_ID, available: true, limit() {}, recovered() {} },
    pool: { id: VIDRIFT_ID, name: 'VidRift', available: true },
    priority,
    vrExtract: extract,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${c.cfg.vidriftUrl}/`, contentType: 'application/vnd.apple.mpegurl' },
  }];
}

// ---------- Por qué falló en el teléfono (para verlo en /v1/status sin preguntarle al usuario) ----------
// La app manda vrerr en el pedido siguiente. Se guardan las últimas 15 (1 lectura + 1 escritura por fallo; nada si
// VidRift funciona)
const ERR_KEY = 'vidrift:errors';
export async function vidriftReport(c, type, id, msg) {
  const prev = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  const list = [{ at: new Date().toISOString(), title: `${type}:${id}`, error: String(msg).slice(0, 200) }, ...prev].slice(0, 15);
  await c.cache.set(ERR_KEY, list, 7 * 86400000);
}

// ---------- /v1/status ----------
export async function vidriftStatus(c) {
  const on = Boolean(c.cfg.vidriftEnabled);
  const errors = (await c.cache.get(ERR_KEY).catch(() => null))?.value || [];
  return {
    id: VIDRIFT_ID,
    name: 'VidRift (dual latino + inglés, solo app de Android)',
    available: on,
    accounts: [{
      account: 'VidRift (sin cuenta)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: !on ? 'apagada (VIDRIFT_ENABLED)' : errors[0]?.error || null,
      host: c.cfg.vidriftUrl.replace(/^https?:\/\//, ''),
      first: Boolean(c.cfg.vidriftFirst),
      recentErrors: errors,
    }],
  };
}
