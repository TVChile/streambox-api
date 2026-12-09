// Fuente EPG: programación propia (09-12, pedido del usuario). Guías semanales fijas que se editan en la página /epg
// (worker/src/epgman.js). La app las baja al momento por /epg/m/<id>.json (Pages Function); esta copia va en el
// archivo fijo de cada refresco por si la API no respondiera, y para que salgan en all.json (página /epg).
//
// Consumo (REGLA 1): 1 petición a la API por refresco de la guía (cada 3 h).

export const id = 'manual';
export const name = 'Programación propia';

const WEB_URL = process.env.WEB_URL || 'https://tvchile.pages.dev';

async function apiConfig() {
  let base = process.env.WEB_API_BASE; let key = process.env.WEB_API_KEY;
  if (!base) {
    const cfg = await (await fetch(`${WEB_URL}/config.js`)).text();
    base = /API_BASE\s*=\s*"([^"]+)"/.exec(cfg)?.[1];
    key ||= /API_KEY\s*=\s*"([^"]*)"/.exec(cfg)?.[1];
  }
  if (!base) throw new Error('sin la dirección de la API');
  return { base: base.replace(/\/$/, ''), key: key || '' };
}

export async function fetchSource() {
  const { base, key } = await apiConfig();
  const res = await fetch(`${base}/v1/epgman?full=1${key ? `&key=${encodeURIComponent(key)}` : ''}`);
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  const data = await res.json();
  return (data.channels || []).map((c) => ({ id: c.id, name: c.name, tz: data.tz || 'America/Santiago', source: id, grid: c.grid, tvgId: [c.id] }));
}
