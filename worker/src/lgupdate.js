// Actualizaciones de la app de TV LG aprobadas desde el panel (09-12, pedido del usuario: «quiero yo en el panel
// aprobar primero esa versión nueva y ahí le aparezca, pero si no he aprobado ya 3 seguidas se le envíe sola igual»).
// - Cada `npm run build:ipk` deja en Pages `lg/tvchile-<versión>.ipk` y la lista `lg/versions.json` (de la más vieja a
//   la más nueva; la primera es la base, ya instalada en las TV).
// - En /lg (panel) se aprueba una versión: `POST /v1/lgupdate {action:"approve", version}` (1 escritura).
// - Las TV preguntan `GET /v1/lgupdate` (al abrir la app, como mucho 1 vez cada 6 h): reciben la versión aprobada;
//   si ya hay 3 o más versiones nuevas sin aprobar, la más nueva va sola.
// Consumo: por pregunta 0 lecturas casi siempre (memoria 5 min) y, cada 10 min por instancia, 1 subpetición a Pages.
const KEY = 'lgupdate';
const FOREVER = 10 * 365 * 24 * 3600 * 1000;
export const AUTO_AFTER = 3;
const LIST_MS = 10 * 60 * 1000, STATE_MS = 5 * 60 * 1000;
let listMem = null, listAt = 0, stateMem = null, stateAt = 0;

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

async function readState(c) {
  if (stateMem && Date.now() - stateAt < STATE_MS) return stateMem;
  const row = await c.db.prepare('SELECT value FROM kv WHERE key = ?').bind(KEY).first().catch(() => null);
  let v = {};
  try { v = row ? JSON.parse(row.value) || {} : {}; } catch { v = {}; }
  stateMem = v; stateAt = Date.now();
  return v;
}

// Qué versión se ofrece a las TV. Sin nada aprobado, la base es la primera de la lista.
export function decide(list, approved) {
  if (!list.length) return { offer: null, pending: [], auto: false, approved: approved || null };
  const base = approved && list.some((b) => b.version === approved) ? approved : list[0].version;
  const done = list.filter((b) => cmpVer(b.version, base) <= 0);
  const pending = list.filter((b) => cmpVer(b.version, base) > 0);
  const auto = pending.length >= AUTO_AFTER;
  return { offer: auto ? pending[pending.length - 1] : done[done.length - 1], pending, auto, approved: base };
}

export async function lgUpdateGet(c, full) {
  const [list, st] = await Promise.all([builds(c), readState(c)]);
  const d = decide(list, st.approved);
  if (!full) return d.offer ? { version: d.offer.version, size: d.offer.size, sha256: d.offer.sha256, url: d.offer.url } : {};
  return { ...d, approvedAt: st.at || 0, autoAfter: AUTO_AFTER, builds: list };
}

export async function lgUpdateAdmin(c, body) {
  if (!body || body.action !== 'approve') return { status: 400, body: { ok: false, error: 'Acción desconocida' } };
  listAt = 0; // lista al día por si se acaba de publicar
  const list = await builds(c);
  if (!list.some((b) => b.version === body.version)) return { status: 400, body: { ok: false, error: 'Esa versión no está publicada' } };
  const value = { approved: body.version, at: Date.now() };
  await c.cache.set(KEY, value, FOREVER, FOREVER);
  stateMem = value; stateAt = Date.now();
  return { status: 200, body: { ok: true, ...(await lgUpdateGet(c, true)) } };
}
