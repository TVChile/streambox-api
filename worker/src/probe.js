// TEMPORAL (21-11, el usuario: «evalúa moviedays.lat y si funciona desde Cloudflare»): el camino completo desde la API:
// su API pública (con la clave del usuario, que llega en la consulta: no va en el código) → reproductor CineLink → MP4
// (1 byte) y Vimeus. Se quita apenas se lea. ~8 subpeticiones por llamada, máx. 1 cada 2 min; 0 D1.
let last = 0;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
async function hit(url, headers = {}) {
  const t = Date.now();
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA, ...headers }, signal: AbortSignal.timeout(15000) });
    const body = headers.Range ? '' : await r.text();
    return { status: r.status, ms: Date.now() - t, type: r.headers.get('content-type'), len: r.headers.get('content-length'), body };
  } catch (e) { return { error: String(e?.message || e), ms: Date.now() - t }; }
}
const short = (r) => ({ ...r, body: r.body ? r.body.slice(0, 160).replace(/\s+/g, ' ') : undefined });
export async function probeMovieDays(c, key) {
  if (Date.now() - last < 2 * 60000) return { error: 'espera 2 min' };
  last = Date.now();
  const out = { colo: c.colo || null };
  const api = await hit(`https://moviedays.lat/api/share.php?tmdb=1022789&type=pelicula&key=${encodeURIComponent(key)}`);
  out.api = { status: api.status, ms: api.ms };
  let embeds = [];
  try { embeds = JSON.parse(api.body).embeds || []; } catch { out.apiBody = short(api).body; }
  out.embeds = embeds.map((e) => `${e.name} · ${e.lang} · ${e.embed_url}`);
  const cl = embeds.find((e) => /moviedays\.top/.test(e.embed_url));
  if (cl) {
    const page = await hit(cl.embed_url);
    out.cinelinkPagina = { status: page.status, ms: page.ms };
    const id = /const configId = "([0-9a-f]+)"/.exec(page.body || '')?.[1];
    if (id) {
      const base = new URL(cl.embed_url).origin;
      const cfg = await hit(`${base}/get_video_config.php?id=${id}&r=${Date.now()}`, { Referer: cl.embed_url });
      out.cinelinkConfig = short(cfg);
      try {
        const file = JSON.parse(cfg.body).sources[0].file;
        out.mp4 = file;
        out.mp4Byte = await hit(file, { Range: 'bytes=0-0' });
      } catch {}
    } else out.cinelinkPaginaBody = short(page).body;
  }
  const vm = embeds.find((e) => /vimeos\.net/.test(e.embed_url));
  if (vm) out.vimeus = short(await hit(vm.embed_url));
  return out;
}
