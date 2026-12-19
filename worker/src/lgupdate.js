// Actualizaciones de la app de TV LG (y la «LG de prueba»).
// - Cada `npm run build:ipk` deja en Pages `lg/tvchile-<versión>.ipk` y la lista `lg/versions.json` (de la más vieja a
//   la más nueva).
// - Las TV preguntan `GET /v1/lgupdate` (al abrir la app y al volver a ella, como mucho 1 vez cada 6 h) y reciben la
//   versión MÁS NUEVA publicada.
// Historia: del 09-12 al 19-12 cada versión esperaba aprobación en /lg (o se mandaba sola con 3 sin aprobar). 19-12
// (pedido del usuario: «que todos se actualicen solos… sin molestar», «en LG sin la aprobación»): sin aprobación; la
// LG 1.11.56+ la instala en silencio al dejar la app (las anteriores muestran su cuadro «Actualizar ahora» una vez).
// Consumo: por pregunta 0 lecturas de D1 (antes 1 cada 5 min por instancia) y, cada 10 min por instancia, 1
// subpetición a Pages.
const LIST_MS = 10 * 60 * 1000;
let listMem = null, listAt = 0;

export function cmpVer(a, b) {
  const x = String(a).split('.'), y = String(b).split('.');
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (parseInt(x[i], 10) || 0) - (parseInt(y[i], 10) || 0);
    if (d) return d;
  }
  return 0;
}

async function builds(c) {
  if (listMem && Date.now() - listAt < LIST_MS) return listMem;
  const base = String(c.env.LG_URL || 'https://tvchile.pages.dev/lg').replace(/\/$/, '');
  try {
    const r = await fetch(`${base}/versions.json?t=${Date.now()}`);
    if (r.ok) {
      const j = await r.json();
      const list = (Array.isArray(j) ? j : [])
        .filter((b) => b && /^\d+(\.\d+)*$/.test(b.version) && b.size > 0 && /^[0-9a-f]{64}$/.test(b.sha256))
        .map((b) => ({ version: b.version, size: b.size, sha256: b.sha256, url: `${base}/${b.file || `tvchile-${b.version}.ipk`}`, at: b.at || 0 }))
        .sort((a, b) => cmpVer(a.version, b.version));
      listMem = list; listAt = Date.now();
    }
  } catch { /* sin Pages: lo último que se supo */ }
  return listMem || [];
}

// Qué versión se ofrece a las TV: siempre la más nueva publicada
export function decide(list) {
  return { offer: list.length ? list[list.length - 1] : null };
}

export async function lgUpdateGet(c, full) {
  const list = await builds(c);
  const d = decide(list);
  if (!full) return d.offer ? { version: d.offer.version, size: d.offer.size, sha256: d.offer.sha256, url: d.offer.url } : {};
  return { ...d, builds: list };
}

// El panel ya no aprueba (19-12): una página vieja que lo pida recibe el estado de siempre
export async function lgUpdateAdmin(c, body) {
  if (!body || body.action !== 'approve') return { status: 400, body: { ok: false, error: 'Acción desconocida' } };
  return { status: 200, body: { ok: true, ...(await lgUpdateGet(c, true)) } };
}
