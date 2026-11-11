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

export const VIDRIFT_ID = 'vidrift';

// ---------- Play (streams.js) ----------
export async function vidriftCandidate(c, type, id, { priority }) {
  if (!c.cfg.vidriftEnabled) return [];
  const [titleId, season, episode] = id.split(':');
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

// ---------- /v1/status ----------
export function vidriftStatus(c) {
  const on = Boolean(c.cfg.vidriftEnabled);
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
      lastError: !on ? 'apagada (VIDRIFT_ENABLED)' : null,
      host: c.cfg.vidriftUrl.replace(/^https?:\/\//, ''),
    }],
  };
}
