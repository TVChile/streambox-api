// TEMPORAL (21-11, el usuario: «hay fuentes que pueden funcionar desde la API pero no has querido»): prueba UNA vez
// cada fuente desde Cloudflare y dice qué responde. Se quita apenas se lean los resultados. Consumo: ~10
// subpeticiones por llamada, como mucho 1 llamada cada 5 min por instancia; 0 lecturas/escrituras de D1.
let last = 0;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const BROWSER = {
  'User-Agent': UA,
  'Accept-Language': 'es-419,es;q=0.9,en;q=0.8',
  'sec-ch-ua': '"Chromium";v="131", "Not_A Brand";v="24", "Google Chrome";v="131"',
  'sec-ch-ua-mobile': '?0',
  'sec-ch-ua-platform': '"Windows"',
  'sec-fetch-dest': 'empty',
  'sec-fetch-mode': 'cors',
  'sec-fetch-site': 'cross-site',
};

async function hit(url, headers = {}) {
  const t = Date.now();
  try {
    const r = await fetch(url, { headers: { ...BROWSER, ...headers }, redirect: 'follow', signal: AbortSignal.timeout(12000) });
    const body = await r.text();
    return { status: r.status, ms: Date.now() - t, final: r.url, server: r.headers.get('server'), body };
  } catch (e) {
    return { error: String(e?.message || e), ms: Date.now() - t };
  }
}
const short = (r) => ({ ...r, body: r.body ? r.body.slice(0, 300).replace(/\s+/g, ' ') : undefined });

export async function probeSources(c) {
  if (Date.now() - last < 5 * 60000) return { error: 'espera 5 min entre pruebas' };
  last = Date.now();
  const out = { colo: c.colo || null, at: new Date().toISOString() };
  const cfg = c.cfg;
  // VidRift: boot de «Sueño de fuga» (TMDB 278) + su maestro BigBang
  const embed = (cfg.vidriftUrl || 'https://embed.vidrift.net').replace(/\/$/, '');
  const parent = (cfg.vidriftParent || 'https://7movies.ac').replace(/\/$/, '');
  const boot = await hit(`${embed}/api/boot/movie/278?shell=1`, { Accept: 'application/json', 'x-embed-parent': parent, Origin: parent, Referer: `${parent}/` });
  out.vidrift = short(boot);
  try {
    const meta = JSON.parse(boot.body || '{}').meta || {};
    const abs = (u) => (u.startsWith('/') ? embed + u : u);
    if (meta.bigbangUrl) {
      const m = await hit(abs(meta.bigbangUrl));
      out.vidriftMaster = { status: m.status, ms: m.ms, latino: /latin|es[-_]419|es-mx/i.test(m.body || ''), audios: [...(m.body || '').matchAll(/TYPE=AUDIO[^\n]*NAME="([^"]*)"/gi)].map((x) => x[1]).slice(0, 5) };
      const seg = (m.body || '').split('\n').find((l) => l && !l.startsWith('#'));
      if (seg) {
        const v = await hit(new URL(seg.trim(), abs(meta.bigbangUrl)).href);
        const sub = (v.body || '').split('\n').find((l) => l && !l.startsWith('#'));
        out.vidriftVariante = { status: v.status, ms: v.ms };
        if (sub) {
          const s = await fetch(new URL(sub.trim(), new URL(seg.trim(), abs(meta.bigbangUrl))).href, { headers: { ...BROWSER, Range: 'bytes=0-0' }, signal: AbortSignal.timeout(12000) }).catch((e) => ({ status: String(e) }));
          out.vidriftTrozo = { status: s.status };
        }
      }
    }
    out.vidriftOrion = (meta.orionStreams || []).map((s) => s.name).slice(0, 6);
  } catch (e) { out.vidriftParse = String(e); }
  // LaMovie
  out.lamovie = short(await hit(`${(cfg.lamovieUrl || 'https://lamovie.org').replace(/\/$/, '')}/wp-api/v1/single/movies?slug=sueno-de-fuga&postType=movies`, { Accept: 'application/json' }));
  // Peerflix
  const pf = await hit(`${(cfg.peerflixUrl || 'https://peerflix.mov').replace(/\/$/, '')}/stream/movie/tt0111161.json`, { Accept: 'application/json' });
  let pfn = null; try { pfn = JSON.parse(pf.body).streams?.length; } catch {}
  out.peerflix = { ...short(pf), streams: pfn };
  // GnulaHD (para confirmar que sigue rechazando a Cloudflare)
  out.gnula = short(await hit(`${(cfg.gnulaUrl || 'https://ww3.gnulahd.nu').replace(/\/$/, '')}/wp-json/gnrd/v1/search?s=batman`, { Accept: 'application/json' }));
  // NetMirror
  out.netmirror = short(await hit(`${(cfg.netmirrorUrl || 'https://net52.cc').replace(/\/$/, '')}/`));
  // NasriPlay
  out.nasriplay = short(await hit('https://nsrplay.space/'));
  return out;
}
