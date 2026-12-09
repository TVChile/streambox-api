// Fondo, logo y descripción de Disney+ (pedido del usuario 09-12: «me encantan las imágenes de fondo, el logo y las
// descripciones que coloca Disney+; quiero usar esas»). Las saca de las páginas públicas de Disney+ (se ven sin cuenta)
// el índice de Pages que arma scripts/disney-index.mjs: disney/<2 últimos dígitos del id>.json = { "tt…": [fondo,
// logo, descripción] }. Se pone encima de la ficha al entregarla (withEdit, edits.js): sirve con las fichas ya
// guardadas y con la app ya instalada (usa backPick, logo y overview). Lo cambiado a mano en /mifuente sigue mandando.
// Consumo: 1 subpetición a Pages por archivo del índice cada 6 h por instancia; 0 D1. Las imágenes las baja la app
// directo del servidor de imágenes de Disney+.
const IMG = 'https://disney.images.edge.bamgrid.com/ripcut-delivery/v2/variant/disney';
const URL_DEF = 'https://tvchile.pages.dev/disney';
const shards = new Map(); // '24' → { at, value }
const TTL = 6 * 3600000;

export const disneyBack = (id) => `${IMG}/${id}/compose?format=jpeg&width=1280`;
export const disneyLogo = (id) => `${IMG}/${id}/trim?format=png&max=800%7C300`;

async function shardFor(c, imdb) {
  const k = imdb.slice(-2);
  const m = shards.get(k);
  if (m && Date.now() - m.at < TTL) return m.value;
  const base = String(c.env?.DISNEY_INDEX_URL || URL_DEF).replace(/\/$/, '');
  try {
    const r = await fetch(`${base}/${k}.json`, { signal: AbortSignal.timeout(3000) });
    if (!r.ok || !(r.headers.get('content-type') || '').includes('json')) throw new Error(`HTTP ${r.status}`);
    const value = await r.json();
    shards.set(k, { at: Date.now(), value });
    return value;
  } catch {
    shards.set(k, { at: Date.now() - TTL + 3600000, value: m?.value || {} }); // reintenta en 1 h
    return m?.value || {};
  }
}

/** Lo de Disney+ de un título: { back, logo, text } o null. */
export async function disneyOf(c, id) {
  if (!/^tt\d+$/.test(String(id || ''))) return null;
  const v = (await shardFor(c, id))[id];
  if (!v) return null;
  return { back: v[0] ? disneyBack(v[0]) : null, logo: v[1] ? disneyLogo(v[1]) : null, text: v[2] || null };
}

/** La ficha con el fondo, el logo y la descripción de Disney+ encima (copia; sin Disney+, la misma). */
export async function withDisney(c, d) {
  if (!d) return d;
  const x = await disneyOf(c, d.id).catch(() => null);
  if (!x) return d;
  const out = { ...d, disney: true };
  // El fondo manda: backPick (la app lo usa y no elige otro) y sin otros candidatos
  if (x.back) { out.backdrop = x.back; out.backPick = x.back; out.backdrops = []; }
  // Los logos de Disney+ ya vienen pensados para fondo oscuro (blancos o de color)
  if (x.logo) { out.logo = x.logo; out.logos = []; delete out.logoDark; }
  if (x.text) out.overview = x.text;
  return out;
}
