// Los dos servidores de archive.org (27-12, el usuario: «se pega Mr. Bean»). Cada archivo de archive.org está en dos
// servidores gemelos (ia601508 e ia801508: mismo número, 6 u 8 adelante) con la misma ruta. Medido con Mr. Bean 1x7, el mismo
// archivo a la misma hora: uno daba 1,2 Mb/s por conexión y el otro 13 veces más. La dirección quedaba con el que tocó la
// primera vez. Ahora, al reproducir, se le piden 256 KB a cada uno y se entrega el que termina antes.
// Consumo: 2 subpeticiones por play de archive.org como mucho cada 3 min por par de servidores e instancia; 0 D1.
const HOST = /^ia([68])(\d{5})\.([a-z]+)\.archive\.org$/;
const FROM = 1_000_000;
const BYTES = 256 * 1024;
const MAX_MS = 2500;
const KEEP_MS = 3 * 60_000;
const best = new Map(); // par de servidores → { host, at }

export function twinOf(url) {
  let u;
  try { u = new URL(url); } catch { return null; }
  const m = HOST.exec(u.hostname);
  if (!m) return null;
  u.hostname = `ia${m[1] === '6' ? '8' : '6'}${m[2]}.${m[3]}.archive.org`;
  return u.href;
}

async function sample(url, signal) {
  const r = await fetch(url, { headers: { Range: `bytes=${FROM}-${FROM + BYTES - 1}` }, signal });
  if (r.status !== 206) { await r.body?.cancel(); throw new Error(`HTTP ${r.status}`); }
  const size = (await r.arrayBuffer()).byteLength;
  if (size < BYTES) throw new Error('corto');
  return url;
}

/** La misma dirección en el gemelo que responde más rápido (o la misma si no es de archive.org o no se pudo medir). */
export async function fastTwin(url) {
  const twin = twinOf(url);
  if (!twin) return url;
  const pair = [new URL(url).hostname, new URL(twin).hostname].sort().join();
  const known = best.get(pair);
  if (known && Date.now() - known.at < KEEP_MS) return new URL(url).hostname === known.host ? url : twin;
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), MAX_MS);
  try {
    const won = await Promise.any([sample(url, ctl.signal), sample(twin, ctl.signal)]);
    if (best.size > 200) best.clear();
    best.set(pair, { host: new URL(won).hostname, at: Date.now() });
    return won;
  } catch {
    return url;
  } finally {
    clearTimeout(timer);
    ctl.abort();
  }
}
