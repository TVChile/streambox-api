// TEMPORAL (21-11, el usuario: «¿Gnula? ¿en serio tampoco?»): prueba GnulaHD y sus servidores de video desde
// Cloudflare, con las mismas direcciones y cabeceras que la app. Se quita apenas se lean los resultados.
// ~8 subpeticiones por llamada, máx. 1 cada 2 min por instancia; 0 D1.
let last = 0;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
async function hit(url, headers = {}, init = {}) {
  const t = Date.now();
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA, 'Accept-Language': 'es-419,es;q=0.9', ...headers }, redirect: 'manual', signal: AbortSignal.timeout(12000), ...init });
    const body = await r.text();
    return { status: r.status, ms: Date.now() - t, location: r.headers.get('location'), body: body.slice(0, 220).replace(/\s+/g, ' ') };
  } catch (e) { return { error: String(e?.message || e), ms: Date.now() - t }; }
}
export async function probeGnula(c) {
  if (Date.now() - last < 2 * 60000) return { error: 'espera 2 min' };
  last = Date.now();
  const b = 'https://ww3.gnulahd.nu';
  const ref = { Referer: `${b}/` };
  return {
    colo: c.colo || null,
    buscadorJson: await hit(`${b}/wp-json/gnrd/v1/search?q=batman`, { ...ref, Accept: 'application/json' }),
    buscadorPagina: await hit(`${b}/?s=batman`, ref),
    ficha: await hit(`${b}/ver/batman-2/`, ref),
    portada: await hit(`${b}/`),
    otroDominio: await hit('https://gnulahd.nu/'),
    vidara: await hit('https://vidara.to/api/stream', { 'Content-Type': 'application/json', Accept: 'application/json', Origin: 'https://vidara.to', Referer: 'https://vidara.to/e/abc' }, { method: 'POST', body: JSON.stringify({ filecode: 'abc' }) }),
    savefiles: await hit('https://savefiles.com/'),
  };
}
