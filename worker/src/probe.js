// TEMPORAL (21-11, el usuario: «NetMirror debería contestar de Cloudflare»): prueba la API /newtv/ que usa la app
// (no net52.cc) desde Cloudflare. Se quita apenas se lean los resultados. ~8 subpeticiones por llamada, máx. 1 cada
// 2 min por instancia; 0 D1.
let last = 0;
const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0 /OS.GatuNewTV v1.0';
const H = (extra = {}, ott = 'nf') => ({ 'Cache-Control': 'no-cache', 'X-Requested-With': 'NetmirrorNewTV v1.0', 'User-Agent': UA, Accept: 'application/json, text/plain, */*', Ott: ott, ...extra });
async function hit(url, headers) {
  const t = Date.now();
  try {
    const r = await fetch(url, { headers, signal: AbortSignal.timeout(12000) });
    const body = await r.text();
    return { status: r.status, ms: Date.now() - t, body };
  } catch (e) { return { error: String(e?.message || e), ms: Date.now() - t }; }
}
const short = (r) => ({ ...r, body: r.body ? r.body.slice(0, 260).replace(/\s+/g, ' ') : undefined });

export async function probeNetmirror(c) {
  if (Date.now() - last < 2 * 60000) return { error: 'espera 2 min' };
  last = Date.now();
  const out = { colo: c.colo || null };
  const chk = await hit(atob('aHR0cHM6Ly9tb2JpbGVkZXRlY3RzLmNvbQ==') + '/checknewtv.php', H());
  out.check = short(chk);
  let api;
  try { api = atob(JSON.parse(chk.body).token_hash).replace(/\/$/, ''); } catch { api = 'https://tv.imgcdn.kim'; }
  out.api = api;
  const s = await hit(`${api}/newtv/search.php?s=inception`, H());
  out.search = short(s);
  let id = '70131314';
  try { id = JSON.parse(s.body).searchResult[0].id; } catch {}
  out.post = short(await hit(`${api}/newtv/post.php?id=${id}`, H({ Lastep: '', Usertoken: '' })));
  const otp = await hit(`${api}/newtv/otp.php`, H({ otp: '111111' }));
  out.otp = short(otp);
  let tok = '';
  try { tok = JSON.parse(otp.body).usertoken || ''; } catch {}
  const pl = await hit(`${api}/newtv/player.php?id=${id}`, H({ Usertoken: tok }));
  out.player = short(pl);
  try {
    const p = JSON.parse(pl.body);
    out.videoLink = p.video_link;
    const ref = p.referer || 'https://net52.cc/';
    const m = await hit(p.video_link, { 'User-Agent': UA, Referer: ref, Cookie: 'hd=on' });
    out.m3u8 = { status: m.status, ms: m.ms, spa: /LANGUAGE="spa"/i.test(m.body || ''), start: (m.body || '').slice(0, 120) };
    const v = (m.body || '').split('\n').find((l) => l && !l.startsWith('#'));
    if (v) {
      const vu = new URL(v.trim(), p.video_link).href;
      const vm = await hit(vu, { 'User-Agent': UA, Referer: ref, Cookie: 'hd=on' });
      out.variante = { url: vu, status: vm.status };
      const sg = (vm.body || '').split('\n').find((l) => l && !l.startsWith('#'));
      if (sg) {
        const su = new URL(sg.trim(), vu).href;
        const r = await fetch(su, { headers: { 'User-Agent': UA, Referer: ref, Range: 'bytes=0-1023' }, signal: AbortSignal.timeout(12000) }).catch((e) => ({ status: String(e) }));
        out.trozo = { url: su, status: r.status, type: r.headers?.get?.('content-type') };
      }
    }
  } catch (e) { out.playerParse = String(e); }
  return out;
}
