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
// 21-11 (pedido del usuario: «hay fuentes que pueden funcionar desde la API»; probado: Peerflix sí le responde a
// Cloudflare): la API pide la lista y manda SOLO los torrents latinos (`streams`); el teléfono elige igual que antes
// (espacio, códec, pantalla) sin pedirle nada a Peerflix. Si no hay ninguno latino, ni se ofrece. Se guarda 6 h por
// título/episodio; si Peerflix no contesta en 0,8 s, el teléfono la pide como antes. Consumo: 1 subpetición por
// título/episodio cada 6 h y 1 lectura de D1 por play.
const LATINO = /\blat(ino|am)?\b|🇲🇽|es-419|\bmx\b/i;
async function peerflixLatino(c, type, pid) {
  const r = await fetch(`${c.cfg.peerflixUrl.replace(/\/$/, '')}/stream/${type}/${encodeURIComponent(pid).replace(/%3A/g, ':')}.json`, { headers: { 'User-Agent': 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36', Accept: 'application/json' }, signal: AbortSignal.timeout(4000) });
  if (r.status !== 200) throw new Error(`Peerflix HTTP ${r.status}`);
  const all = (await r.json())?.streams || [];
  return {
    streams: all.filter((s) => /^[0-9a-f]{40}$/i.test(s.infoHash || '') &&
      ((s.languages || []).some((l) => /^es-(419|mx)$/i.test(l)) || LATINO.test(s.description || ''))).slice(0, 15),
  };
}

export async function peerflixCandidate(c, type, id, { priority }) {
  if (!c.cfg.peerflixEnabled) return [];
  const [titleId, season, episode] = id.split(':');
  if (!/^tt\d+$/.test(titleId)) return []; // Peerflix solo conoce ids de IMDb
  const pid = type === 'series' ? `${titleId}:${Number(season)}:${Number(episode)}` : titleId;
  // No hace esperar al play: como mucho 0,8 s; si no alcanzó, termina de fondo (queda para el próximo) y esta vez
  // lo busca el teléfono como antes
  const job = c.cache.swr(`peerflix:lat:${type}:${pid}`, 6 * 3600000, () => peerflixLatino(c, type, pid), 2 * 86400000).catch(() => null);
  c.ctx.waitUntil(job);
  const found = await Promise.race([job, new Promise((r) => setTimeout(() => r(null), 800))]);
  if (found && !found.streams.length) return []; // sin torrents latinos: el teléfono no pregunta
  const extract = {
    base: c.cfg.peerflixUrl,
    type,
    id: pid,
    ...(found ? { streams: found.streams } : {}),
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
