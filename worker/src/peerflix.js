// Peerflix (peerflix.mov, addon Stremio de torrents en español). Pedido del usuario (02-11): solo en la app de
// Android y solo lo que trae audio LATINO (es-419 / bandera de México).
//
// Sus enlaces son torrents (infoHash), no direcciones de video: ni el Worker ni la web pueden reproducirlos. Lo hace
// la app de Android (1.8.0+, avisa con pf=1) con su propio motor de torrents (Torrent.kt, libtorrent), igual que
// Stremio: baja los trozos en orden y se los pasa a ExoPlayer desde el teléfono. **Sin compartir**: la app no le
// sube nada a nadie (subida en 0, sin "unchoke" ni piezas "allowed fast") y borra lo bajado al salir.
//
// Consumo (REGLA 1): el Worker NO llama a Peerflix (0 subpeticiones, 0 lecturas y 0 escrituras de D1). Solo agrega
// un candidato al play con los datos del título; la lista de torrents la pide el teléfono directo a peerflix.mov
// (1 petición por play, solo cuando se llega a esta opción). El video va de los otros usuarios al teléfono:
// nada pasa por Cloudflare.
//
// REGLA 2: un torrent no se puede verificar desde el servidor (no hay video que pedir con 1 byte), así que Peerflix
// NO agrega títulos al catálogo ni los marca reproducibles: solo es una opción más al reproducir lo que ya existe.
// REGLA 12b: nunca se guarda (no es una dirección fija). REGLA 3: no son IPTV.

export const PEERFLIX_ID = 'peerflix';

// Candidato del play (streams.js). Va con las de "en el dispositivo" (last): después de las fuentes configuradas.
// La app pide la lista a Peerflix, se queda con lo latino, elige el mejor torrent y lo reproduce; si no hay latino o
// no arranca, pide la siguiente opción (attempt).
export function peerflixCandidate(c, type, id, { priority }) {
  if (!c.cfg.peerflixEnabled) return [];
  const [titleId, season, episode] = id.split(':');
  if (!/^tt\d+$/.test(titleId)) return []; // Peerflix solo conoce ids de IMDb
  const extract = {
    base: c.cfg.peerflixUrl,
    type,
    id: type === 'series' ? `${titleId}:${Number(season)}:${Number(episode)}` : titleId,
  };
  return [{
    stream: { url: `${c.cfg.peerflixUrl}/`, name: 'Peerflix (torrent en el dispositivo)' },
    info: { quality: 0, codec: null, hdr: 'SDR', languages: ['es'] },
    accountId: PEERFLIX_ID,
    src: { id: PEERFLIX_ID, available: true, limit() {}, recovered() {} },
    pool: { id: PEERFLIX_ID, name: 'Peerflix', available: true },
    priority,
    last: true,
    pfExtract: extract,
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${c.cfg.peerflixUrl}/`, contentType: 'video/x-matroska' },
  }];
}

// ---------- /v1/status ----------
export function peerflixStatus(c) {
  return {
    id: PEERFLIX_ID,
    name: 'Peerflix (torrents, solo latino, solo app de Android)',
    available: c.cfg.peerflixEnabled,
    accounts: [{
      account: 'Peerflix (sin cuenta)',
      loaded: true,
      paused: false,
      pausedForSeconds: 0,
      available: c.cfg.peerflixEnabled,
      lastError: c.cfg.peerflixEnabled ? null : 'apagada (PEERFLIX_ENABLED)',
    }],
  };
}
