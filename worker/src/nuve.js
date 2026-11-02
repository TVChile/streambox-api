// Nuve+ "en el dispositivo" (pedido del usuario, 02-11). Le deshabilitaron las cuentas y pidió, explícitamente, que a
// Nuve+ no se le pida nada fuera de tocar Reproducir. Antes el Worker usaba sus cuentas todo el día desde servidores
// de Cloudflare (catálogo cada 5 min, búsquedas, listas al abrir fichas) y una misma cuenta aparecía en muchas IPs.
//
// Ahora el Worker NO usa sus cuentas para nada (config.js las saca de la lista de fuentes): ni catálogo, ni búsqueda,
// ni fichas, ni verificación, ni play. Al reproducir, la app de Android de la casa (1.8.1+, avisa con nv=1) recibe el
// enlace de la cuenta y le pide la lista a Nuve+ ella misma, desde la IP de la casa, como cualquier persona: una
// petición por play, una sola cuenta (sin turnos). Sigue la redirección una vez (eso es la reproducción) y le pasa
// a ExoPlayer la dirección final del video, para que los saltos no vuelvan a pasar por Nuve+ (Nuve.kt).
//
// Consumo (REGLA 1): 0 subpeticiones, 0 lecturas y 0 escrituras en el Worker por Nuve+. REGLA 2: sin catálogo de
// Nuve+, sus títulos ya no se dan por buenos (migración 0008): solo se muestran los que otra fuente confirma, y al
// reproducirlos se prueba primero Nuve+. Nunca se guarda su enlace (lleva la cuenta).

export const NUVE_ID = 'app.nuvehub.plus';

// Candidato del play (streams.js): siempre el primero (Nuve+ es la mejor fuente). La app pide la lista; si Nuve+
// no lo tiene o avisa límite, pide la siguiente opción (attempt).
export function nuveCandidate(c, type, id) {
  if (!c.cfg.nuveDevice || !c.cfg.nuveUrl) return [];
  const [titleId] = id.split(':');
  if (!/^tt\d+$/.test(titleId)) return []; // Nuve+ es por IMDb
  return [{
    stream: { url: `${c.cfg.nuveUrl}/`, name: 'Nuve+ (en el dispositivo)' },
    info: { quality: 0, codec: null, hdr: 'SDR', languages: ['es'] },
    accountId: NUVE_ID,
    src: { id: NUVE_ID, available: true, limit() {}, recovered() {} },
    pool: { id: NUVE_ID, name: 'Nuve+', available: true },
    priority: -1,
    nuve: true,
    nvExtract: { base: c.cfg.nuveUrl, type, id },
    check: { ok: true, checkedAt: Date.now(), finalUrl: `${c.cfg.nuveUrl}/`, contentType: null },
  }];
}

// ---------- /v1/status ----------
// Sin pedirle nada a Nuve+: solo dice si hay una cuenta puesta
export function nuveStatus(c) {
  const on = Boolean(c.cfg.nuveUrl);
  return {
    id: NUVE_ID,
    name: 'Nuve+ (solo al reproducir, desde la app de la casa)',
    available: on,
    accounts: [{
      account: 'Nuve+ (1 cuenta)',
      loaded: on,
      paused: false,
      pausedForSeconds: 0,
      available: on,
      lastError: on ? null : 'sin cuenta (poner su enlace en SOURCES_EXTRA)',
    }],
  };
}
