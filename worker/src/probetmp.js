// TEMPORAL (15-12): prueba UNA vez si playlatinsrc.co, sus servidores (Dropload/SuperVideo) y cinecalidad.am le
// responden a Cloudflare, antes de integrarlos. Se borra al terminar la integración. Solo URLs fijas (no abierta).
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';

// Decodifica el empaquetado «p,a,c,k,e,d» como TEXTO (sin ejecutar nada)
export function unpackPacker(html) {
  const m = /\}\('([\s\S]*)',(\d+),(\d+),'([\s\S]*?)'\.split\('\|'\)/.exec(html || '');
  if (!m) return '';
  const p = m[1], a = Number(m[2]), cnt = Number(m[3]), k = m[4].split('|');
  const d = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';
  const b = (n) => (n >= a ? b(Math.floor(n / a)) : '') + d[n % a];
  const dic = {};
  for (let i = 0; i < cnt; i++) dic[b(i)] = k[i] || b(i);
  return p.replace(/\b\w+\b/g, (w) => (w in dic ? dic[w] : w));
}

async function get(url, headers = {}, opts = {}) {
  const t0 = Date.now();
  try {
    const r = await fetch(url, { headers: { 'User-Agent': UA, ...headers }, redirect: 'follow', signal: AbortSignal.timeout(8000), ...opts });
    const text = await r.text();
    return { url, status: r.status, ms: Date.now() - t0, len: text.length, text };
  } catch (e) { return { url, status: 0, ms: Date.now() - t0, error: String(e?.message || e).slice(0, 120), text: '' }; }
}
const show = (r) => ({ url: r.url, status: r.status, ms: r.ms, len: r.len, error: r.error, head: (r.text || '').slice(0, 160) });

export async function probeTmp() {
  const out = {};
  // cinecalidad.am
  const cc = await get('https://www.cinecalidad.am/ver-el-episodio/tmdb-45140-s1-e1/');
  out.cinecalidadam = { ...show(cc), options: [...(cc.text || '').matchAll(/data-option="([^"]+)"/g)].map((x) => x[1]).slice(0, 5) };
  out.ccSitemap = show(await get('https://www.cinecalidad.am/movies-sitemap.xml'));
  // playlatinsrc
  const pg = await get('https://playlatinsrc.co/movie/tt0110357');
  out.plsPage = show(pg);
  const tok = /token:\s*"([^"]+)"/.exec(pg.text || '')?.[1];
  if (tok) {
    const r = await get('https://playlatinsrc.co/api/embed-links', { 'Content-Type': 'application/json', Origin: 'https://playlatinsrc.co', Referer: 'https://playlatinsrc.co/movie/tt0110357' },
      { method: 'POST', body: JSON.stringify({ type: 'movie', id: 'tt0110357', token: tok }) });
    out.plsLinks = show(r);
    let src = [];
    try { src = JSON.parse(r.text).sources || []; } catch {}
    out.plsSources = src.map((s) => `${s.version} ${s.name} ${s.url}`).slice(0, 12);
    const dl = src.find((s) => /dropload/.test(s.name) && s.version === 'latino');
    if (dl) {
      const e = await get(dl.url, { Referer: 'https://playlatinsrc.co/' });
      out.droploadPage = show(e);
      const un = unpackPacker(e.text);
      const m3 = /file:"(https:[^"]+master\.m3u8[^"]*)"/.exec(un)?.[1];
      out.m3u8 = m3 || null;
      if (m3) {
        const host = new URL(dl.url).origin + '/';
        const mm = await get(m3, { Referer: host });
        out.master = show(mm);
        const v = (mm.text || '').split('\n').find((l) => l.startsWith('http'));
        if (v) {
          const vv = await get(v, { Referer: host });
          out.variant = show(vv);
          const seg = (vv.text || '').split('\n').find((l) => l.startsWith('http'));
          if (seg) out.segment = show(await get(seg, { Referer: host, Range: 'bytes=0-0' }));
        }
      }
    }
  }
  return out;
}
