// TEMPORAL (21-11, el usuario: «evalúa moviedays.lat y si funciona desde Cloudflare»): ¿su API pública y sus
// servidores responden a la API? Sin clave (solo se ve si contesta o bloquea). Se quita apenas se lea.
// ~4 subpeticiones por llamada, máx. 1 cada 2 min por instancia; 0 D1.
let last = 0;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
async function hit(url) {
  const t = Date.now();
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA, Accept: 'application/json, text/html' }, redirect: 'manual', signal: AbortSignal.timeout(12000) });
    const body = await r.text();
    return { status: r.status, ms: Date.now() - t, server: r.headers.get('server'), body: body.slice(0, 200).replace(/\s+/g, ' ') };
  } catch (e) { return { error: String(e?.message || e), ms: Date.now() - t }; }
}
export async function probeMovieDays(c) {
  if (Date.now() - last < 2 * 60000) return { error: 'espera 2 min' };
  last = Date.now();
  return {
    colo: c.colo || null,
    share: await hit('https://moviedays.lat/api/share.php?tmdb=13&type=pelicula'),
    portada: await hit('https://moviedays.lat/'),
    zonaaps: await hit('https://zonaaps-player.xyz/'),
    vimeus: await hit('https://vimeus.net/'),
  };
}
