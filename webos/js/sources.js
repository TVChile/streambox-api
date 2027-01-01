// Fuentes que se sacan EN LA TV al tocar Reproducir (como los extractores de la app de Android: Videoapi.kt, Gnula.kt,
// CineCalidad.kt (solo el camino rápido), VidRift.kt y MovieDays.kt). Los pedidos con cabeceras (Referer, Origin,
// User-Agent) y los POST pasan por el servicio de la app (Local.text). NetMirror está en resolve.js.
// Cada una devuelve { url, headers, latino?, master? } o falla: con e.notFound = «no lo tiene» (cuenta para /dead),
// sin él = falla de red o del servidor (no se sabe: no oculta el título).
// Desde la LG 1.10.0 también Nuve+ (REGLA 4: solo al tocar Reproducir) los torrents (LaMovie, Peerflix; sin compartir) y Mi fuente en Telegram. La ventana escondida de Filemoon no (una app web no ve los pedidos de otra página).
// Consumo (REGLA 1): 0 Worker/D1; a cada fuente, los mismos pedidos que la app de Android, solo al tocar Reproducir.
var Src = (function () {
  var CHROME = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

  function nf(msg) { var e = new Error(msg); e.notFound = true; return e; }
  function norm(t) { return String(t || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ'’`´]/g, '').replace(/[^a-z0-9]+/g, ' ').trim(); }
  function get(url, headers, timeout) { return Local.text(url, headers || {}, { timeout: timeout || 12000 }); }
  function post(url, body, type, headers, timeout) {
    var h = {}; for (var k in (headers || {})) h[k] = headers[k];
    h['Content-Type'] = type;
    return Local.text(url, h, { body: body, method: 'POST', timeout: timeout || 12000 });
  }
  function abs(base, u) { try { return new URL(u, base).toString(); } catch (e) { return u; } }
  function decode(s) { return String(s).replace(/&amp;/g, '&').replace(/&#0?39;/g, "'").replace(/&#8217;/g, "'").replace(/&quot;/g, '"').replace(/&#8211;/g, '–'); }

  // Pistas de audio de una lista HLS principal: [{ name, lang }]
  function audios(master) {
    var out = [], re = /#EXT-X-MEDIA:[^\n]*TYPE=AUDIO[^\n]*/g, m;
    while ((m = re.exec(master || ''))) {
      out.push({ name: (/NAME="([^"]*)"/.exec(m[0]) || [])[1] || '', lang: (/LANGUAGE="([^"]*)"/.exec(m[0]) || [])[1] || '' });
    }
    return out;
  }

  // ---------- videoapi.la / Vimeos (Videoapi.kt): GET → formulario de desafío → POST con Origin ----------
  // Cada pedido del video lleva la cabecera X-XVS-Playback (la credencial de la respuesta del POST)
  var VA_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36';
  var PLAYER = /^https:\/\/vimeos\.net\/embed-[\w-]+\.html/;
  function m3u8In(html) { var m = /https?:\/\/[^\s"']+\.m3u8[^\s"']*/.exec(String(html).replace(/\\\//g, '/')); return m ? m[0] : null; }
  function formBody(html) {
    var out = [], re = /<input\b[^>]*>/gi, m;
    while ((m = re.exec(html))) {
      var name = (/\bname="([^"]*)"/i.exec(m[0]) || [])[1]; if (!name) continue;
      out.push(encodeURIComponent(name) + '=' + encodeURIComponent((/\bvalue="([^"]*)"/i.exec(m[0]) || [])[1] || ''));
    }
    return out.join('&');
  }
  // Los subtítulos de la página de donde salió el video (y de su script empaquetado)
  function note(url, html, base) { try { SideSubs.put(url, SideSubs.inPage(html, unpackPacker(html), base)); } catch (e) {} }
  function vimeosOnce(player) {
    return get(player, { 'User-Agent': VA_UA, Referer: 'https://videoapp.zip/' }, 8000).then(function (r) {
      if (r.status !== 200) { if (r.status >= 400 && r.status < 500) throw nf('Vimeos no lo tiene'); throw new Error('Vimeos HTTP ' + r.status); }
      var direct = m3u8In(r.text); if (direct) { note(direct, r.text, player); return { url: direct, guard: null }; }
      var action = (/<form[^>]*\baction="([^"]+)"/i.exec(r.text) || [])[1];
      if (!action) throw nf('Vimeos: sin video');
      return post(abs(player, action), formBody(r.text), 'application/x-www-form-urlencoded',
        { 'User-Agent': VA_UA, Referer: player, Origin: 'https://vimeos.net' }, 9000).then(function (r2) {
        if (r2.status !== 200) { if (r2.status >= 400 && r2.status < 500) throw nf('Vimeos rechazó'); throw new Error('Vimeos HTTP ' + r2.status); }
        var u = m3u8In(r2.text); if (!u) throw nf('Vimeos: sin video');
        note(u, r2.text, player); // sus subtítulos vienen aquí, aparte del video (28-12)
        return { url: u, guard: (/"credential"\s*:\s*"([0-9a-f]{64})"/.exec(r2.text) || [])[1] || null };
      });
    });
  }
  function vimeos(player) {
    var tries = 0;
    function next() {
      return vimeosOnce(player).then(function (v) {
        // p3.vimeos.zip tiene el certificado vencido: se pide otro servidor (como Android)
        if (/^https?:\/\/p3\.vimeos\.zip\//i.test(v.url) && ++tries < 4) return next();
        var h = { 'User-Agent': VA_UA }; if (v.guard) h['X-XVS-Playback'] = v.guard;
        return { url: v.url, headers: h };
      });
    }
    return next();
  }
  function videoapi(va) {
    if (va.url && /\.m3u8/.test(va.url)) return Promise.resolve({ url: va.url, headers: { 'User-Agent': VA_UA } });
    if (va.player && PLAYER.test(va.player)) return vimeos(va.player);
    if (!/^https:/.test(va.embed || '')) return Promise.reject(nf('videoapi.la: sin datos'));
    return get(va.embed, { 'User-Agent': VA_UA, Referer: va.referer || 'https://videoapi.la/' }, 8000).then(function (r) {
      if (r.status === 404) throw nf('videoapi.la no lo tiene');
      if (r.status !== 200) throw new Error('videoapi.la HTTP ' + r.status);
      var p = (/src="(https:\/\/vimeos\.net\/embed-[^"]+)"/.exec(r.text) || [])[1];
      if (!p) throw nf('videoapi.la no lo tiene');
      return vimeos(p);
    });
  }

  // ---------- Filemoon / Byse (CineCalidad.direct): /api/videos/<código> + AES-GCM en la TV ----------
  var FM_HOSTS = ['https://bysedikamoum.com', 'https://filemoon.sx', 'https://bysewihe.com', 'https://bysekoze.com'];
  function b64u(s) {
    s = String(s).trim().replace(/-/g, '+').replace(/_/g, '/'); while (s.length % 4) s += '=';
    var bin = atob(s), a = new Uint8Array(bin.length); for (var i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i); return a;
  }
  function join(list) { var n = 0, i; for (i = 0; i < list.length; i++) n += list[i].length; var o = new Uint8Array(n), p = 0; for (i = 0; i < list.length; i++) { o.set(list[i], p); p += list[i].length; } return o; }
  function decrypt(pb) {
    var subtle = window.crypto && window.crypto.subtle;
    if (!subtle) return Promise.resolve(null);
    var iv = b64u(pb.iv), blob = b64u(pb.payload), parts = pb.key_parts || [], v = parseInt(pb.version, 10), cands = [];
    if (v >= 1 && v <= 20 && parts.length > v - 1 && parts.length > 30 - v) cands.push([parts[v - 1], parts[30 - v]]);
    cands.push(parts);
    var i = 0;
    function next() {
      if (i >= cands.length) return null;
      var key; try { key = join(cands[i++].map(b64u)); } catch (e) { return next(); }
      if ([16, 24, 32].indexOf(key.length) < 0) return next();
      return subtle.importKey('raw', key, { name: 'AES-GCM' }, false, ['decrypt']).then(function (k) {
        return subtle.decrypt({ name: 'AES-GCM', iv: iv, tagLength: 128 }, k, blob);
      }).then(function (buf) {
        var txt = new TextDecoder('utf-8').decode(buf).replace(/^﻿/, '');
        var o = JSON.parse(txt), u = o.sources[0].url; if (u) SideSubs.put(u, SideSubs.inJson(o, FM_HOSTS[0])); return u || next();
      }, next);
    }
    return Promise.resolve().then(next);
  }
  // El audio en español de la lista (null = una sola pista). Un archivo «dual» con una sola pista no es latino (07-12)
  function fmLatino(master, title) {
    var a = audios(master);
    if (!a.length) { if (/(^|[^a-z])dual([^a-z]|$)/i.test(title || '')) throw nf('Filemoon: archivo dual con un solo audio'); return null; }
    for (var i = 0; i < a.length; i++) if (/^es/i.test(a[i].lang) || /espa|latino/i.test(a[i].name)) return a[i].name;
    throw nf('Filemoon: sin audio latino');
  }
  // 20-12 (como CineCalidad.kt, Android 1.9.496): el «404 – SprintCDN» de su lista NO siempre es definitivo (en un
  // celular salió el video 6 s después con una dirección nueva). Antes (1.11.57) se saltaba Filemoon 12 h al verlo:
  // ahora nunca se apaga; por vuelta se pide una dirección nueva y la lista 2 veces (hasta 4 vueltas, ~10 s)
  try { localStorage.removeItem('fm_decoy'); } catch (e) {}
  var FM_ROUNDS = 4;
  function wait(ms) { return new Promise(function (ok) { setTimeout(ok, ms); }); }
  // 25-12 (como CineCalidad.kt): desde el 23-12 su /api/videos responde 404 a TODO código. Con 2 videos distintos seguidos
  // Filemoon se salta 6 h (la LG no tiene la ventana escondida: solo hacía perder 2–4 s) y después se prueba de nuevo
  var FM_OFF = 6 * 3600000, fmRefused = null;
  function fmOff() { var t = parseInt(localStorage.getItem('fm_off') || '0', 10); return t > 0 && Date.now() - t < FM_OFF; }
  function fmNo(code) { if (fmRefused && fmRefused !== code) try { localStorage.setItem('fm_off', String(Date.now())); } catch (e) {} fmRefused = code; }
  function filemoon(code) {
    if (fmOff()) return Promise.reject(new Error('Filemoon no está entregando el video'));
    var round = 0;
    function attempt() {
      var i = 0, no = 0;
      function host() {
        if (i >= FM_HOSTS.length) { if (no === FM_HOSTS.length) fmNo(code); return Promise.reject(new Error('Filemoon no respondió')); }
        var h = FM_HOSTS[i++];
        return get(h + '/api/videos/' + code, { Accept: 'application/json', Referer: h + '/e/' + code, Origin: h, 'User-Agent': CHROME }, 8000).then(function (r) {
          if (r.status === 404) no++;
          if (r.status !== 200) return host();
          var o; try { o = JSON.parse(r.text); } catch (e) { return host(); }
          fmRefused = null;
          return decrypt(o.playback || {}).then(function (url) {
            if (!url) return host();
            SideSubs.put(url, SideSubs.inJson(o, h));
            var headers = { Referer: h + '/', Origin: h, 'User-Agent': CHROME }, tries = 0;
            function master() {
              return get(url, headers, 8000).then(function (m) {
                if (m.status === 200 && m.text.indexOf('#EXTM3U') === 0) return { url: url, headers: headers, latino: fmLatino(m.text, o.title), master: m.text };
                if (++tries < 2) return wait(1000).then(master);
                // esta dirección no sirvió: otra vuelta con una dirección nueva
                if (++round < FM_ROUNDS) return wait(1000).then(attempt);
                throw new Error('Filemoon: la lista no respondió');
              });
            }
            return master();
          });
        }, function () { return host(); });
      }
      return host();
    }
    return attempt();
  }

  // ---------- Vidara y Savefiles (Gnula.kt) ----------
  function vidara(code) {
    var page = 'https://vidara.to/e/' + code;
    return post('https://vidara.to/api/stream', JSON.stringify({ filecode: code, device: 'desktop', codecs: ['h264', 'aac'] }), 'application/json',
      { Referer: page, Origin: 'https://vidara.to', Accept: 'application/json', 'User-Agent': CHROME }).then(function (r) {
      if (r.status === 404) throw nf('Vidara: ya no está');
      if (r.status !== 200) throw new Error('Vidara HTTP ' + r.status);
      var u = ''; try { var vo = JSON.parse(r.text); u = vo.streaming_url || ''; SideSubs.put(u, SideSubs.inJson(vo, page)); } catch (e) {}
      if (!/^http/.test(u)) throw nf('Vidara: sin video');
      return { url: u, headers: { Referer: page, 'User-Agent': CHROME } };
    });
  }
  function savefiles(code) {
    var page = 'https://savefiles.com/e/' + code;
    var form = 'op=embed&file_code=' + encodeURIComponent(code) + '&auto=1&referer=' + encodeURIComponent('https://ww3.gnulahd.nu/');
    return post('https://savefiles.com/dl', form, 'application/x-www-form-urlencoded', { Referer: page, Origin: 'https://savefiles.com', 'User-Agent': CHROME }).then(function (r) {
      if (r.status === 404) throw nf('Savefiles: ya no está');
      if (r.status !== 200) throw new Error('Savefiles HTTP ' + r.status);
      var u = m3u8In(r.text); if (!u) throw nf('Savefiles: sin video');
      note(u, r.text, page);
      return { url: u, headers: { Referer: page, 'User-Agent': CHROME } };
    });
  }
  // ---------- Dropload / SuperVideo (Dropload.kt, 15-12: PlayLatinSRC) ----------
  // Su página trae el m3u8 en un script «eval(function(p,a,c,k,e,d)…)» que se decodifica como TEXTO (no se ejecuta).
  // El enlace va atado a quien lo saca: se saca aquí (la TV) y se reproduce con el MISMO User-Agent y el Referer
  var DL_ORIGIN = { dropload: 'https://dr0pstream.com', supervideo: 'https://superplayer.ws' };
  function unpackPacker(html) {
    var m = /\}\('([\s\S]*)',(\d+),(\d+),'([\s\S]*?)'\.split\('\|'\)/.exec(html || '');
    if (!m) return '';
    var p = m[1], a = Number(m[2]), n = Number(m[3]), k = m[4].split('|');
    if (!(a >= 2 && a <= 62) || n > 20000) return '';
    var D = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';
    function b(x) { return (x >= a ? b(Math.floor(x / a)) : '') + D[x % a]; }
    var dic = {};
    for (var i = 0; i < n; i++) dic[b(i)] = k[i] || b(i);
    return p.replace(/\b\w+\b/g, function (w) { return Object.prototype.hasOwnProperty.call(dic, w) ? dic[w] : w; });
  }
  function dropload(host, code) {
    var origin = DL_ORIGIN[host];
    return get(origin + '/e/' + code, { 'User-Agent': CHROME, Referer: 'https://playlatinsrc.co/' }, 10000).then(function (r) {
      if (r.status === 404) throw nf(host + ': ya no está');
      if (r.status !== 200) throw new Error(host + ' HTTP ' + r.status);
      if (/no longer available|expired or has been deleted/i.test(r.text)) throw nf(host + ': ya no está');
      var u = (/file\s*:\s*"(https:\/\/[^"]+\.m3u8[^"]*)"/.exec(unpackPacker(r.text) || r.text) || [])[1];
      if (!u) throw nf(host + ': sin video');
      note(u, r.text, origin + '/');
      return { url: u, headers: { Referer: origin + '/', 'User-Agent': CHROME } };
    });
  }

  // ---------- StreamWish y Voe (EmbedHosts.kt, 15-12: embed69) ----------
  // StreamWish: la página de un espejo que responde a programas trae `var links={hls2,hls4,hls3}` dentro del script
  // empaquetado (se decodifica como texto). Voe: su página trae el video cifrado en un JSON (rot13, base64, corrimiento,
  // reverso); si su control anti-robots no deja, no hay (la LG no tiene ventana escondida). Vidhide: solo Android
  var SW_MIRRORS = ['https://hanerix.com', 'https://embedwish.com', 'https://hglink.to', 'https://streamwish.to'];
  var GONE_RE = /file (?:was )?(?:not found|deleted)|no longer available|expired or has been deleted|video (?:is )?not found/i;
  // 15-12 (Watchmen): todas las listas de la página (hls4, hls2 y hls3 «master.txt»), para probarlas a la vez
  function swLinks(html, origin) {
    var text = unpackPacker(html) || html, m = /var\s+links\s*=\s*(\{[^}]*\})/.exec(text), out = [];
    function add(u) {
      u = String(u || '').replace(/\\\//g, '/');
      var a = /^https?:/.test(u) ? u : u.charAt(0) === '/' ? origin + u : null;
      if (a && out.indexOf(a) < 0) out.push(a);
    }
    if (m) {
      var o = null; try { o = JSON.parse(m[1]); } catch (e) {}
      if (o) ['hls4', 'hls2', 'hls3'].forEach(function (k) { var u = String(o[k] || ''); if (/\.m3u8|\/master\.txt/.test(u)) add(u); });
    }
    if (!out.length) { var a = /https?:\/\/[^"'\s\\]+\.m3u8[^"'\s\\]*/.exec(text); if (a) add(a[0]); }
    return out;
  }
  // La primera lista que de verdad contesta (#EXTM3U), pedidas A LA VEZ y con paciencia (su servidor la arma en el
  // momento: en Watchmen la 1.ª tardó más de 5 s)
  function swPick(urls, headers) {
    return new Promise(function (resolve, reject) {
      var left = urls.length, won = false, why = [];
      urls.forEach(function (u) {
        get(u, headers, 15000).then(function (r) {
          if (won) return;
          if (r.status >= 200 && r.status < 300 && /^\s*#EXTM3U/.test(r.text || '')) { won = true; resolve(u); return; }
          why.push(u.split('/')[2] + ': ' + (r.status >= 200 && r.status < 300 ? 'no es una lista' : 'HTTP ' + r.status));
        }, function (e) { why.push(u.split('/')[2] + ': ' + ((e && e.message) || 'no contestó')); })
          .then(function () { if (!won && --left === 0) reject(new Error('StreamWish: el video no respondió (' + why.join('; ') + ')')); });
      });
    });
  }
  function streamwish(code) {
    var i = 0, gone = 0;
    function next() {
      if (i >= SW_MIRRORS.length) return Promise.reject(gone ? nf('StreamWish: ya no está') : new Error('StreamWish: la página no trae el video'));
      var origin = SW_MIRRORS[i++], page = origin + '/e/' + code;
      return get(page, { 'User-Agent': CHROME, Referer: page }, 9000).then(function (r) {
        if (r.status === 404 || (r.status === 200 && GONE_RE.test(r.text))) { gone++; return next(); }
        var urls = r.status === 200 ? swLinks(r.text, origin) : [];
        if (!urls.length) return next();
        var h = { Referer: origin + '/', Origin: origin, 'User-Agent': CHROME };
        return swPick(urls, h).then(function (u) { note(u, r.text, page); return { url: u, headers: h, contentType: 'application/vnd.apple.mpegurl' }; });
      }, function () { return next(); });
    }
    return next();
  }
  function rot13(s) { return s.replace(/[a-zA-Z]/g, function (c) { var b = c <= 'Z' ? 65 : 97; return String.fromCharCode((c.charCodeAt(0) - b + 13) % 26 + b); }); }
  function voeIn(html) {
    var m = /<script type="application\/json">([\s\S]*?)<\/script>/.exec(html);
    if (m) {
      try {
        var p = JSON.parse(m[1].trim()), enc = Array.isArray(p) ? p[0] : p;
        var s = rot13(String(enc));
        ['@$', '^^', '~@', '%?', '*~', '!!', '#&'].forEach(function (n) { s = s.split(n).join(''); });
        var b1 = atob(s), sh = '';
        for (var j = 0; j < b1.length; j++) sh += String.fromCharCode(b1.charCodeAt(j) - 3);
        var d = JSON.parse(atob(sh.split('').reverse().join('')));
        var src = d.source || d.direct_access_url;
        if (/^https?:/.test(src || '')) { SideSubs.put(src, SideSubs.inJson(d)); return src; }
      } catch (e) {}
    }
    var a = /["'](https?:\/\/[^"']+?\.m3u8[^"']*?)["']/.exec(html);
    return a ? a[1] : null;
  }
  function voe(code) {
    function load(page, hops) {
      return get(page, { 'User-Agent': CHROME }, 9000).then(function (r) {
        if (r.status === 404) throw nf('Voe: ya no está');
        if (r.status !== 200) throw new Error('Voe HTTP ' + r.status);
        var go = /window\.location\.href\s*=\s*['"]([^'"]+)['"]/.exec(r.text);
        if (go && r.text.length < 4000 && hops < 2) return load(go[1], hops + 1);
        if (GONE_RE.test(r.text)) throw nf('Voe: ya no está');
        var u = voeIn(r.text); if (!u) throw new Error('Voe: sin video');
        return { url: u, headers: { Referer: page, 'User-Agent': CHROME } };
      });
    }
    return load('https://voe.sx/e/' + code, 0);
  }

  // ---------- ok.ru (EmbedHosts.kt, 23-12: RetroTVE) ----------
  // Su página de video trae en data-options un JSON con la lista HLS (ondemandHls) o los MP4 por calidad. El enlace va
  // atado a quien lo saca: se saca en la TV, 1 pedido
  var OK_ORDER = ['full', 'quad', 'hd', 'sd', 'low', 'lowest', 'mobile'];
  function okruIn(html) {
    var m = /data-options="([^"]+)"/.exec(html); if (!m) return null;
    var raw = m[1].replace(/&quot;|&#34;/g, '"').replace(/&#39;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
    try {
      var fv = JSON.parse(raw).flashvars || {}, md = typeof fv.metadata === 'string' ? JSON.parse(fv.metadata) : fv.metadata;
      if (!md) return null;
      var ss = SideSubs.inJson(md, 'https://ok.ru/'); SideSubs.put(md.ondemandHls, ss); SideSubs.put(md.hlsManifestUrl, ss); (md.videos || []).forEach(function (v) { SideSubs.put(v.url, ss); });
      if (/^https?:/.test(md.ondemandHls || '')) return { url: md.ondemandHls, hls: true };
      if (/^https?:/.test(md.hlsManifestUrl || '')) return { url: md.hlsManifestUrl, hls: true };
      var best = null, bi = 99;
      (md.videos || []).forEach(function (v) { var i = OK_ORDER.indexOf(v.name); if (i < 0) i = 98; if (/^https?:/.test(v.url || '') && i < bi) { bi = i; best = v.url; } });
      return best ? { url: best, hls: false } : null;
    } catch (e) { return null; }
  }
  function okru(code) {
    return get('https://ok.ru/videoembed/' + code, { 'User-Agent': CHROME, Referer: 'https://ok.ru/' }, 9000).then(function (r) {
      if (r.status === 404) throw nf('ok.ru: ya no está');
      if (r.status !== 200) throw new Error('ok.ru HTTP ' + r.status);
      var v = okruIn(r.text);
      if (!v) throw (/Видео заблокировано|vp_video_stub|не найден или заблокирован/i.test(r.text) ? nf('ok.ru: bloqueado') : new Error('ok.ru: sin video'));
      var o = { url: v.url, headers: { Referer: 'https://ok.ru/', Origin: 'https://ok.ru', 'User-Agent': CHROME } };
      if (v.hls) o.contentType = 'application/vnd.apple.mpegurl';
      return o;
    });
  }

  // ---------- mp4upload, Uqload, YourUpload, Mixdrop y Vidsonic (EmbedHosts.page, 26-12) ----------
  // Traen el video en su página (los «empaquetados» se decodifican como texto). Con estos el anime se ve también en la LG
  // y la Samsung, que no pueden abrir Filemoon
  // Sin Sendvid: a veces entrega un video de relleno de 36 KB y aquí no se puede mirar el tamaño antes (Android sí)
  var PAGES = { mp4upload: 'https://www.mp4upload.com/embed-%s.html', uqload: 'https://uqload.vc/embed-%s.html',
    yourupload: 'https://www.yourupload.com/embed/%s', mixdrop: 'https://mxdrop.st/e/%s', vidsonic: 'https://vidsonic.net/e/%s',
    vidsst: 'https://vids.st/e/%s' }; // 01-01: el primer servidor de lo nuevo de GnulaHD, el mismo archivo que Vidara en MP4 directo y mucho más rápido
  var PAGE_GONE = /^\s*not found\s*$|video removed|novideo\.mp4|can't find the (?:video|file)|no longer available|expired or has been deleted|file (?:was )?(?:not found|deleted)|video (?:is )?not found/i;
  function pageVideo(host, html) {
    var m, un = function (s) { return s.replace(/&amp;/g, '&'); };
    var js = /src\s*:\s*["'](https?:\/\/[^"']+\.mp4[^"']*)["']/.exec(html), og = /property="og:video(?::secure_url)?"\s+content="(https?:\/\/[^"]+)"/.exec(html);
    if (host === 'uqload') {
      m = /file\s*:\s*"(https:\/\/[^"]+\.m3u8[^"]*)"/.exec(unpackPacker(html) || html); if (m) return { url: m[1], hls: true };
      m = js || /sources\s*:\s*\[["'](https?:\/\/[^"']+\.mp4[^"']*)["']/.exec(html); return m ? { url: m[1] } : null;
    }
    if (host === 'mixdrop') { m = /MDCore\.wurl\s*=\s*"([^"]+)"/.exec(unpackPacker(html)); return m ? { url: /^\/\//.test(m[1]) ? 'https:' + m[1] : m[1] } : null; }
    if (host === 'vidsonic') {
      m = /_0x\w+\s*=\s*'([0-9a-fA-F|]{60,})'/.exec(html); if (!m) return null;
      var h = m[1].replace(/\|/g, ''), s = ''; for (var i = 0; i < h.length; i += 2) s = String.fromCharCode(parseInt(h.substr(i, 2), 16)) + s;
      return /^http/.test(s) ? { url: s, hls: /\.m3u8/.test(s) } : null;
    }
    if (host === 'vidsst') {
      m = /(?:const|let|var)\s+\w+\s*=\s*"(https?:(?:\\?\/){2}[^"]+?\.(?:mp4|mkv|m3u8)[^"]*)"/.exec(html); if (!m) return null;
      m = m[1].replace(/\\\//g, '/'); return { url: m, hls: /\.m3u8/.test(m) };
    }
    m = host === 'yourupload' ? og : /<(?:video|source)[^>]*?\ssrc="(https?:\/\/[^"]+\.mp4[^"]*)"/.exec(html) || js || og;
    return m ? { url: un(m[1]) } : null;
  }
  function pageHost(host, code) {
    var page = PAGES[host].replace('%s', code), origin = page.split('/').slice(0, 3).join('/');
    return get(page, { 'User-Agent': CHROME }, 9000).then(function (r) {
      if (r.status === 404) throw nf(host + ': ya no está');
      if (r.status !== 200) throw new Error(host + ' HTTP ' + r.status);
      var v = pageVideo(host, r.text);
      if (!v || /novideo/.test(v.url)) throw PAGE_GONE.test(r.text) ? nf(host + ': ya no está') : new Error(host + ': sin video');
      note(v.url, r.text, page);
      return { url: v.url, headers: { Referer: origin + '/', 'User-Agent': CHROME }, contentType: v.hls ? 'application/vnd.apple.mpegurl' : 'video/mp4', file: !v.hls };
    });
  }

  // REGLA 6: el video guardado en su servidor (Filemoon, Vidara, Savefiles, Vimeos), sin pasar por el sitio
  function hoster(h) {
    if (h.host === 'okru') return okru(h.code);
    if (PAGES[h.host]) return pageHost(h.host, h.code);
    if (h.host === 'streamwish') return streamwish(h.code);
    if (h.host === 'voe') return voe(h.code);
    if (h.host === 'dropload' || h.host === 'supervideo') return dropload(h.host, h.code);
    if (h.host === 'vidara') return vidara(h.code);
    if (h.host === 'savefiles') return savefiles(h.code);
    if (h.host === 'filemoon') return filemoon(h.code);
    if (h.host === 'vimeos') return vimeos('https://vimeos.net/embed-' + h.code + '.html');
    return Promise.reject(nf('servidor desconocido'));
  }

  // ---------- GnulaHD (Gnula.kt): buscar → ficha (confirmada por las imágenes) → servidores latinos ----------
  function gnula(info) {
    var base = String(info.base || '').replace(/\/$/, ''); if (!base) return Promise.reject(nf('sin datos'));
    var names = [info.name, info.original].filter(function (x, i, a) { return x && a.indexOf(x) === i; });
    var year = info.year || 0, images = info.images || [], tried = {}, triedLight = {}, triedN = 0, qi = 0;
    var H = { 'User-Agent': CHROME, 'Accept-Language': 'es-419,es;q=0.9' };
    function hh(extra) { var o = {}; for (var k in H) o[k] = H[k]; for (k in extra) o[k] = extra[k]; return o; }
    function same(a, b) { return !!b && norm(a) === norm(b); }
    function cards(html) {
      var out = [], re = /<a class="gnrd-card(?:\s[^"]*)?" href="([^"]+)" title="([^"]+)">([\s\S]*?)<\/a>/g, m;
      while ((m = re.exec(html))) out.push({ url: m[1], title: decode(m[2]), year: parseInt((/<div class="gnrd-card-metaline">[\s\S]*?<span>((?:19|20)\d\d)<\/span>/.exec(m[3]) || [])[1], 10) || null });
      return out;
    }
    function jsonCards(q) {
      return get(base + '/wp-json/gnrd/v1/search?q=' + encodeURIComponent(q), hh({ Referer: base + '/', Accept: 'application/json' })).then(function (r) {
        if (r.status !== 200) return [];
        try { return (JSON.parse(r.text).results || []).map(function (o) { return { url: o.url, title: decode(o.title || ''), year: parseInt(String(o.year || '').slice(0, 4), 10) || null }; }).filter(function (c) { return c.url; }); } catch (e) { return []; }
      }, function () { return []; });
    }
    function episode(html, s, e) {
      var re = /class="gnrd-epc"[^>]*>/g, m;
      while ((m = re.exec(html))) {
        var a = m[0], at = function (n) { return (new RegExp('data-' + n + '="([^"]*)"').exec(a) || [])[1]; };
        if (parseInt(at('s'), 10) === s && parseInt(at('e'), 10) === e && at('id') && at('t')) return [at('id'), at('t')];
      }
      return null;
    }
    // 19-12 (como Gnula.kt): la página del título en GnulaHD se recuerda 30 días (hasta 300): la próxima vez se va
    // directo a ella en vez de buscar en el sitio. Si ya no sirve, se olvida y se busca
    var PK = 'gnula_pages', pkey = [info.type, info.name, info.original, info.year || 0].join('|');
    function pages() { try { return JSON.parse(localStorage.getItem(PK) || '{}') || {}; } catch (e) { return {}; } }
    function knownPage() { var e = pages()[pkey]; return e && Date.now() - e[0] < 30 * 864e5 ? e[1] : null; }
    function rememberPage(url) { try { var m = pages(); if (Object.keys(m).length > 800) m = {}; m[pkey] = [Date.now(), url]; localStorage.setItem(PK, JSON.stringify(m)); } catch (e) {} }
    function forgetPage() { try { var m = pages(); delete m[pkey]; localStorage.setItem(PK, JSON.stringify(m)); } catch (e) {} }
    function fromPage(text) {
      if (info.type === 'series') { var ep = episode(text, info.season, info.episode); if (!ep) throw nf('GnulaHD no tiene ese episodio'); return ep; }
      var pid = (/_gnrdPid\s*=\s*(\d+)/.exec(text) || [])[1], tok = (/_gnrdTok\s*=\s*"([^"]+)"/.exec(text) || [])[1];
      return pid && tok ? [pid, tok] : null;
    }
    // 31-12 (como Gnula.kt): el id y el token del título o del capítulo (y los 3 que siguen) también se recuerdan: se va directo a
    // sus servidores, sin abrir la página
    function tkey(e) { return 't|' + pkey + (info.type === 'series' ? '|' + info.season + '|' + e : ''); }
    function rememberToken(text, url, own) {
      try {
        var m = pages(); m[tkey(info.episode)] = [Date.now(), url, own[0], own[1]];
        if (info.type === 'series') for (var n = 1; n <= 3; n++) { var ep = episode(text, info.season, info.episode + n); if (ep) m[tkey(info.episode + n)] = [Date.now(), url, ep[0], ep[1]]; }
        localStorage.setItem(PK, JSON.stringify(m));
      } catch (e) {}
    }
    function knownToken() { var e = pages()[tkey(info.episode)]; return e && e[2] && Date.now() - e[0] < 30 * 864e5 ? [e[2], e[3], e[1]] : null; }
    function forgetToken() { try { var m = pages(); delete m[tkey(info.episode)]; localStorage.setItem(PK, JSON.stringify(m)); } catch (e) {} }
    function locateKnown() {
      var url = knownPage();
      if (!url) return locate();
      return get(url, hh({ Referer: base + '/' }), 15000).then(function (p) {
        var r = p.status === 200 ? fromPage(p.text) : null;
        if (!r) throw new Error('página vieja');
        rememberToken(p.text, url, r);
        return [r[0], r[1], url];
      }).catch(function (e) { if (e && e.notFound) throw e; forgetPage(); return locate(); });
    }
    function locate() {
      if (qi >= names.length || triedN >= 2) return Promise.reject(nf('GnulaHD no lo tiene'));
      // 31-12 (como Gnula.kt): primero su buscador JSON (0,4 KB, la mitad del tiempo); la página de resultados solo si ahí no está
      var q = names[qi], light = !triedLight[q];
      if (light) triedLight[q] = 1; else qi++;
      return (light ? jsonCards(q) : get(base + '/?s=' + encodeURIComponent(q), hh({ Referer: base + '/' }), 15000).then(function (r) {
        if (r.status !== 200) throw new Error('GnulaHD buscador HTTP ' + r.status);
        return cards(r.text);
      })).then(function (found) {
        var list = found.filter(function (k) { return (!year || !k.year || Math.abs(k.year - year) <= 1) && !tried[k.url]; })
          .sort(function (a, b) { return (same(b.title, info.name) || same(b.title, info.original) ? 1 : 0) - (same(a.title, info.name) || same(a.title, info.original) ? 1 : 0); })
          .slice(0, 2 - triedN), i = 0;
        function card() {
          if (i >= list.length) return locate();
          var k = list[i++]; tried[k.url] = 1; triedN++;
          return get(k.url, hh({ Referer: base + '/' }), 15000).then(function (p) {
            if (p.status !== 200) return card();
            var sameArt = images.some(function (im) { return p.text.indexOf(im) >= 0; });
            if (!sameArt && !((same(k.title, info.name) || same(k.title, info.original)) && k.year === year)) return card();
            rememberPage(k.url);
            var r = fromPage(p.text);
            if (r) rememberToken(p.text, k.url, r);
            return r ? [r[0], r[1], k.url] : card();
          });
        }
        return card();
      });
    }
    function ask(l) {
      return get(base + '/wp-json/gnrd/v1/player?id=' + l[0] + '&t=' + encodeURIComponent(l[1]), hh({ Referer: l[2], Accept: 'application/json' })).then(function (r) {
        if (r.status !== 200) throw new Error('GnulaHD servidores HTTP ' + r.status);
        var p = ''; try { p = JSON.parse(r.text).p || ''; } catch (e) {}
        if (!p) throw nf('GnulaHD: sin servidores');
        return p;
      });
    }
    var kt = knownToken();
    return (kt ? ask(kt).catch(function () { forgetToken(); return locateKnown().then(ask); }) : locateKnown().then(ask)).then(function (p) {
      return Promise.resolve().then(function () {
        var b = atob(p), k = [103, 78, 55, 100], bytes = new Uint8Array(b.length);
        for (var i = 0; i < b.length; i++) bytes[i] = b.charCodeAt(i) ^ k[i & 3];
        var data = JSON.parse(new TextDecoder('utf-8').decode(bytes)), servers = [];
        (data.langs || []).forEach(function (lg) {
          if (!/latino|^lat$/i.test(String(lg.label || '').trim()) && lg.flag !== 'MX') return;
          (lg.servers || []).forEach(function (s) {
            var src = s.src || '', m;
            if ((m = /\/\/(?:www\.)?vids\.st\/(?:e|v)\/(\d{4,12})/i.exec(src))) servers.push({ host: 'vidsst', code: m[1] });
            else if ((m = /\/\/(?:www\.)?vidara+\.[a-z]+\/(?:e\/)?([A-Za-z0-9_-]+)/i.exec(src))) servers.push({ host: 'vidara', code: m[1] });
            else if ((m = /\/\/(?:www\.)?(?:byse[a-z0-9]*|filemoon)\.[a-z]+\/(?:e|d)\/([A-Za-z0-9]+)/i.exec(src))) servers.push({ host: 'filemoon', code: m[1] });
            else if ((m = /\/\/(?:www\.)?savefiles\.[a-z]+\/(?:e\/)?([A-Za-z0-9_-]+)/i.exec(src))) servers.push({ host: 'savefiles', code: m[1] });
            // 26-12 (como Gnula.kt): también ok.ru (casi todos sus estrenos), Vidsonic, uqload y mp4upload
            else if ((m = /\/\/(?:www\.|m\.)?ok\.ru\/video(?:embed)?\/(\d{5,20})/i.exec(src))) servers.push({ host: 'okru', code: m[1] });
            else if ((m = /\/\/(?:www\.)?mp4upload\.com\/(?:embed-)?([A-Za-z0-9]{8,20})/i.exec(src))) servers.push({ host: 'mp4upload', code: m[1] });
            else if ((m = /\/\/(?:www\.)?uqload\.[a-z]+\/(?:embed-)?([A-Za-z0-9]{8,20})/i.exec(src))) servers.push({ host: 'uqload', code: m[1] });
            else if ((m = /\/\/(?:www\.)?vidsonic\.[a-z]+\/e\/([A-Za-z0-9]{6,32})/i.exec(src))) servers.push({ host: 'vidsonic', code: m[1] });
          });
        });
        if (!servers.length) throw nf('GnulaHD no lo tiene en latino');
        info.found = true; // la carrera ya sabe que lo tiene: se la espera hasta su tope (Race.hold)
        var order = { vidsst: -1, vidara: 0, filemoon: 1, okru: 2, savefiles: 3, mp4upload: 4, uqload: 5, vidsonic: 6 };
        servers.sort(function (a, c) { return order[a.host] - order[c.host]; });
        // 13-12 (como Gnula.kt): el video de Vidara/Savefiles se comprueba; si no responde, el siguiente servidor
        // (antes, un Vidara caído dejaba fuera a GnulaHD entera aunque su Filemoon sirviera). Filemoon ya viene comprobado
        // 19-12 (como Gnula.kt): todos los servidores se sacan A LA VEZ; gana el de más arriba que sirve (se espera a los
        // de más arriba mientras sigan, nunca a los de más abajo)
        var tries = servers.map(function (sv) {
          return hoster(sv).then(function (v) {
            if (sv.host === 'filemoon' || v.file) return v;
            return get(v.url, v.headers, 8000).then(function (m) {
              if (m.status === 200 && m.text.indexOf('#EXTM3U') === 0) return v;
              throw new Error(sv.host + ': el video no respondió (HTTP ' + m.status + ')');
            });
          }).then(function (v) { return { v: v }; }, function (e) { return { e: e }; });
        });
        var j = 0, last = null;
        function next() {
          if (j >= tries.length) { if (last) throw last; throw nf('GnulaHD: los servidores no dieron el video'); }
          return tries[j++].then(function (r) { if (r.v) return r.v; if (r.e && !r.e.notFound) last = r.e; return next(); });
        }
        return next();
      });
    });
  }

  // ---------- CineCalidad (CineCalidad.kt, solo el camino rápido: sin la ventana escondida) ----------
  function cinecalidad(info) {
    var base = String(info.base || '').replace(/\/$/, ''), year = info.year || 0;
    var names = [info.name, info.original].filter(function (x, i, a) { return x && a.indexOf(x) === i; }), i = 0;
    var wanted = names.map(norm);
    function next() {
      if (i >= names.length) return Promise.reject(nf('CineCalidad no lo tiene'));
      return get(base + '/?s=' + encodeURIComponent(names[i++]), { Referer: base + '/', 'User-Agent': CHROME }, 15000).then(function (r) {
        if (r.status !== 200) throw new Error('CineCalidad HTTP ' + r.status);
        var re = /href=["']?(https?:\/\/[^\s"'>]+\/pelicula\/[^\s"'>]+)["']?\s*>\s*<img[^>]*?alt="([^"]*?)\s*\(((?:19|20)\d\d)\)"/g, m, page = null;
        while ((m = re.exec(r.text))) if ((!year || Math.abs(+m[3] - year) <= 1) && wanted.indexOf(norm(decode(m[2]))) >= 0) { page = m[1]; break; }
        if (!page) return next();
        return get(page, { Referer: base + '/', 'User-Agent': CHROME }, 15000).then(function (p) {
          var code = (/service=["']?OnlineFilemoon["']?\s+data=["']?([A-Za-z0-9]+)/.exec(p.text) || [])[1];
          if (!code) throw nf('CineCalidad: sin Filemoon');
          return filemoon(code);
        });
      });
    }
    return next();
  }

  // ---------- VidRift (VidRift.kt): maestros BigBang y Vexon; el que trae latino ----------
  var VR_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
  var VR_BROWSER = { 'Accept-Language': 'es-419,es;q=0.9,en;q=0.8', 'sec-ch-ua': '"Chromium";v="131", "Not_A Brand";v="24", "Google Chrome";v="131"',
    'sec-ch-ua-mobile': '?0', 'sec-ch-ua-platform': '"Windows"', 'sec-fetch-dest': 'empty', 'sec-fetch-mode': 'cors', 'sec-fetch-site': 'cross-site' };
  var VR_LAT = /latin|latino|es[-_](419|mx|la|us)|\bmx\b|m[eé]xic/i, VR_EN = /\b(en|eng|english|ingl[eé]s|original)\b|en[-_](us|gb)/i;
  function vrh(extra) { var o = { 'User-Agent': VR_UA }, k; for (k in VR_BROWSER) o[k] = VR_BROWSER[k]; for (k in (extra || {})) o[k] = extra[k]; return o; }
  function vrMaster(t) {
    var lat = null, en = false, h = 0, re = /RESOLUTION=\d+x(\d+)/gi, m;
    audios(t).forEach(function (a) { var l = a.name + ' ' + a.lang; if (VR_LAT.test(l)) { if (!lat) lat = a.name; } else if (VR_EN.test(l)) en = true; });
    while ((m = re.exec(t))) h = Math.max(h, +m[1]);
    return { latino: lat, english: en, height: h };
  }
  // en (28-12): el inglés, solo cuando alguien lo elige en el panel; sin nombre de audio cuenta si el título es de habla inglesa
  function vidrift(info, en, original) {
    var embed = String(info.embed).replace(/\/$/, ''), parent = String(info.parent).replace(/\/$/, '');
    var path = info.type === 'series' ? 'tv/' + info.tmdb + '/' + info.season + '/' + info.episode : 'movie/' + info.tmdb;
    var play = { Origin: embed, Referer: embed + '/embed2/play' };
    function A(u) { return u.charAt(0) === '/' ? embed + u : u; }
    return get(embed + '/api/boot/' + path + '?shell=1', vrh({ Accept: 'application/json', 'x-embed-parent': parent, Origin: parent, Referer: parent + '/' })).then(function (r) {
      if (r.status === 404) throw nf('VidRift no lo tiene');
      if (r.status !== 200) throw new Error('VidRift HTTP ' + r.status);
      var meta = JSON.parse(r.text).meta; if (!meta) throw new Error('VidRift: respuesta rara');
      var masters = [meta.bigbangUrl, meta.vexonUrl].filter(Boolean).map(A);
      return Promise.all(masters.map(function (u) {
        return get(u, vrh({}), 12000).then(function (m) { return m.status === 200 ? { u: u, t: m.text, m: vrMaster(m.text) } : null; }, function () { return null; });
      })).then(function (read) {
        var best = read.filter(function (x) { return x && (en ? x.m.english || (original === 'en' && !/TYPE=AUDIO/.test(x.t)) : x.m.latino); }).sort(function (a, b) { return (b.m.english - a.m.english) || (b.m.height - a.m.height); })[0];
        var vs = SideSubs.inJson(meta, embed); // los que traiga aparte
        if (best) SideSubs.put(best.u, vs);
        if (best) return { url: best.u, headers: { 'User-Agent': VR_UA }, latino: best.m.latino, master: best.t, spoken: en ? 'en' : null };
        // El doblaje latino de Orion (un solo idioma)
        var or = (meta.orionStreams || []).filter(function (s) { var n = String(s.name || s.provider || '').split('·').pop(); return s.url && (en ? /\b(en|eng|english|original)\b/i.test(n) : VR_LAT.test(n)); })[0];
        if (or) { var u = A(or.url); SideSubs.put(u, vs); return { url: u, headers: u.indexOf('/api/orion/') >= 0 ? vrh(play) : { 'User-Agent': VR_UA }, spoken: en ? 'en' : null }; }
        throw nf('VidRift no lo tiene en ' + (en ? 'inglés' : 'latino'));
      });
    });
  }

  // ---------- MovieDays (MovieDays.kt): página → configId → config → MP4 ----------
  function moviedays(md) {
    var list = (md.embeds || []).filter(function (u) { return /^https:/.test(u); }).slice(0, 2), i = 0, last = nf('MovieDays: sin MP4');
    var MD_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36';
    function next() {
      if (i >= list.length) return Promise.reject(last);
      var e = list[i++], base = (/^(https:\/\/[^\/]+)/.exec(e) || [])[1];
      return get(e, { 'User-Agent': MD_UA, Accept: '*/*' }, 7000).then(function (r) {
        var id = (/const configId = "([0-9a-f]{16,64})"/.exec(r.text) || [])[1]; if (!id) throw nf('MovieDays: sin video');
        return get(base + '/get_video_config.php?id=' + id + '&r=' + Date.now(), { 'User-Agent': MD_UA, Accept: '*/*', Referer: e }, 7000);
      }).then(function (r) {
        var mc = JSON.parse(r.text), src = (mc.sources || []).filter(function (s) { return /^https:/.test(s.file || ''); })[0];
        if (!src) throw nf('MovieDays: sin MP4');
        SideSubs.put(src.file, SideSubs.inJson(mc, e));
        return { url: src.file, headers: null };
      }).catch(function (e) { last = e; return next(); });
    }
    return next();
  }


  // ---------- Nuve+ (Nuve.kt; LG 1.10.0, 09-12, pedido del usuario: «no dejes nada fuera») ----------
  // REGLA 4: solo al tocar Reproducir (nunca al preparar la ficha) y desde esta TV (la IP de la casa). La lista y UNA
  // redirección (2 pedidos por play); el video sacado se reusa 2 h; una cuenta con límite descansa 2 h (doblando hasta
  // 24 h) y una rechazada o con el acceso gratuito en pausa, 24 h, y se avisa a la API (POST /v1/nuve report). El mismo
  // agente para la lista, la redirección y el video, que va por UNA conexión (sin adelanto: `ra` apagado para Nuve+).
  var NV_UA = 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36';
  var NV_LIMIT_H = /^x-(?!ratelimit)[\w-]*(limit|quota|blocked)/i;
  var NV_DECOY = /\/(notice|notices|limit|limited|quota|blocked|banned|denied|error|errors|captcha|warning|aviso)(\/|\.|$)/i;
  var NV_PAUSED_T = /acceso gratuito|gratuito en pausa|free access|access (is )?paused/i, NV_PAUSED_U = /supporter|free-?access|paused/i;
  var NV_REUSE = 2 * 3600000, NV_LIMIT = 2 * 3600000, NV_MAX = 24 * 3600000;
  var nvCache = {}, nvPicks = {};
  function nvErr(msg, kind) { var e = new Error(msg); e[kind] = true; if (kind === 'notFound') e.notFound = true; return e; }
  function nvKey(base) { var h = 0; for (var i = 0; i < base.length; i++) h = (h * 31 + base.charCodeAt(i)) | 0; return 'nuve:' + (h >>> 0).toString(16); }
  function nvLs(k, v) { if (v === undefined) return parseInt(localStorage.getItem(k) || '0', 10) || 0; if (v === null) localStorage.removeItem(k); else localStorage.setItem(k, String(v)); }
  function nvPaused(base) { return nvLs(nvKey(base) + ':until') > Date.now(); }
  function nvPause(base, rejected) {
    var k = nvKey(base), last = nvLs(k + ':ms'), ms = rejected ? NV_MAX : (last <= 0 ? NV_LIMIT : Math.min(last * 2, NV_MAX));
    nvLs(k + ':until', Date.now() + ms); nvLs(k + ':ms', ms);
  }
  function nvRecovered(base) { nvLs(nvKey(base) + ':ms', null); }
  function nvReport(slot, state) {
    try {
      var x = new XMLHttpRequest(); x.open('POST', Api.url('/v1/nuve'), true); x.setRequestHeader('Content-Type', 'application/json');
      x.send(JSON.stringify({ action: 'report', slot: slot || 0, state: state }));
    } catch (e) {}
  }
  function nvBad(url) { var t = nvLs('nuvebad:' + url.length + ':' + url.slice(-60)); return t && Date.now() - t < 30 * 86400000; }
  function nvQuality(t) {
    return /2160p|\b4k\b|uhd/i.test(t) ? 2160 : /1440p|\b2k\b/i.test(t) ? 1440 : /1080p|full ?hd|fhd/i.test(t) ? 1080 : /720p|\bhd\b/i.test(t) ? 720 : /480p|\bsd\b/i.test(t) ? 480 : 0;
  }
  function canPlay(codec) { try { return !!(window.MediaSource && MediaSource.isTypeSupported('video/mp4; codecs="' + codec + '"')); } catch (e) { return false; } }
  var DEV = { hevc: canPlay('hvc1.1.6.L120.90') || canPlay('hev1.1.6.L120.90'), av1: canPlay('av01.0.08M.08'), dv: canPlay('dvh1.05.06'),
    maxq: screen.height >= 2000 ? 2160 : 1080 };
  // Sigue los saltos a mano hasta salir del servidor de Nuve+ (1 byte: no baja video)
  function nvResolve(start, headers) {
    var host = new URL(start).host, url = start, n = 0;
    function step() {
      if (n++ >= 6) return Promise.resolve(url);
      var h = { 'User-Agent': NV_UA, Range: 'bytes=0-0' }; for (var k in (headers || {})) h[k] = headers[k];
      return Local.text(url, h, { noRedirect: true, timeout: 15000 }).then(function (r) {
        var j = {}; try { j = JSON.parse(r.text); } catch (e) {}
        var code = j.status || 0, hd = j.headers || {};
        if (!code) throw new Error('Nuve+: sin respuesta (' + (j.error || 'red') + ')');
        for (var name in hd) if (NV_LIMIT_H.test(name)) throw nvErr('Nuve+ avisa límite de reproducciones', 'limited');
        if (code === 429) throw nvErr('Nuve+: demasiadas peticiones', 'limited');
        if (code >= 300 && code < 400 && j.location) {
          var next = new URL(j.location, url);
          if (NV_PAUSED_U.test(next.href) || (next.host !== host && /nuvehub\.app$/i.test(next.host))) throw nvErr('Nuve+: acceso gratuito en pausa', 'rejected');
          if (NV_DECOY.test(next.pathname)) throw nvErr('Nuve+ redirige a un aviso', 'limited');
          if (next.host !== host) return next.href;
          url = next.href; return step();
        }
        if (code === 401 || code === 403) throw nvErr('Nuve+ rechazó la cuenta (HTTP ' + code + ')', 'rejected');
        if (code !== 200 && code !== 206) throw nvErr('Nuve+: el enlace no responde (HTTP ' + code + ')', 'notFound');
        if (/nuvehub\.app$/i.test(new URL(url).host)) throw nvErr('Nuve+: acceso gratuito en pausa (aviso en vez del video)', 'rejected');
        var total = parseInt(String(hd['content-range'] || '').split('/').pop(), 10), ct = String(hd['content-type'] || '');
        if (total > 0 && total < 20000000 && !/mpegurl/i.test(ct) && url.indexOf('.m3u8') < 0) throw nvErr('Nuve+: el enlace es un aviso, no una película', 'rejected');
        return url;
      });
    }
    return step();
  }
  function nuve(nv) {
    var base = String(nv.base).replace(/\/+$/, ''), ck = base + '|' + nv.type + '|' + nv.id;
    if (nvPaused(base)) return Promise.reject(nvErr('Nuve+: la cuenta descansa', 'limited'));
    var c = nvCache[ck]; if (c && Date.now() - c.at < NV_REUSE) return Promise.resolve(c.v);
    var id = encodeURIComponent(nv.id).replace(/%3A/g, ':');
    return Local.text(base + '/stream/' + nv.type + '/' + id + '.json', { 'User-Agent': NV_UA, Accept: 'application/json' }, { timeout: 20000 }).then(function (r) {
      if (r.status === 401 || r.status === 403) throw nvErr('Nuve+ rechazó la cuenta (HTTP ' + r.status + ')', 'rejected');
      if (r.status === 429) throw nvErr('Nuve+: demasiadas peticiones', 'limited');
      if (r.status !== 200) throw new Error('Nuve+ HTTP ' + r.status);
      var streams = (JSON.parse(r.text).streams) || [], cands = [], paused = 0;
      streams.forEach(function (st) {
        var u = st && st.url; if (!u || u.indexOf('http') !== 0) return;
        var t = (st.name || '') + ' ' + (st.title || '') + ' ' + (st.description || '');
        if (NV_PAUSED_T.test(t) || NV_PAUSED_U.test(u)) { paused++; return; }
        var q = nvQuality(t), hevc = /\b(h\.?265|hevc|x265)\b/i.test(t), av1 = /\bav1\b/i.test(t), dv = /dolby ?vision|\bdv\b/i.test(t);
        var plays = !(hevc && !DEV.hevc) && !(av1 && !DEV.av1) && !(dv && !DEV.dv);
        var limit = q > 1080 && (!hevc || DEV.hevc) ? Math.max(DEV.maxq, 1080) : 1080;
        var hh = (st.behaviorHints && st.behaviorHints.proxyHeaders && st.behaviorHints.proxyHeaders.request) || {};
        cands.push({ url: u, headers: hh, subs: SideSubs.inJson(st.subtitles || null, base), score: (nvBad(u) ? -1e6 : 0) + (plays ? 1e5 : 0) + (q <= limit ? 1e4 : 0) + q });
      });
      if (!cands.length && paused) throw nvErr('Nuve+: acceso gratuito en pausa', 'rejected');
      if (!cands.length) throw nvErr('Nuve+ no lo tiene', 'notFound');
      cands.sort(function (a, b) { return b.score - a.score; });
      nvPicks[ck] = { cands: cands, chosen: cands[0].url };
      return nvResolve(cands[0].url, cands[0].headers).then(function (fin) {
        SideSubs.put(fin, cands[0].subs);
        var h = { 'User-Agent': NV_UA }; for (var k in cands[0].headers) h[k] = cands[0].headers[k];
        var v = { url: fin, headers: h, contentType: cands[0].url.indexOf('.m3u8') >= 0 ? 'application/vnd.apple.mpegurl' : null, nuve: base };
        nvCache[ck] = { v: v, at: Date.now() };
        return v;
      });
    }).catch(function (e) {
      if (e.limited || e.rejected) { nvPause(base, !!e.rejected); nvReport(nv.slot, e.rejected ? 'rejected' : 'limit'); }
      throw e;
    });
  }
  // El enlace elegido no se ve en esta TV (formato): otro de la MISMA lista (1 redirección más, sin pedir la lista)
  function nuveAlternative(nv) {
    var base = String(nv.base).replace(/\/+$/, ''), ck = base + '|' + nv.type + '|' + nv.id, p = nvPicks[ck];
    if (!p) return Promise.resolve(null);
    nvLs('nuvebad:' + p.chosen.length + ':' + p.chosen.slice(-60), Date.now()); delete nvCache[ck];
    var next = p.cands.filter(function (c) { return c.url !== p.chosen && !nvBad(c.url); })[0];
    if (!next) return Promise.resolve(null);
    p.chosen = next.url;
    return nvResolve(next.url, next.headers).then(function (fin) {
      SideSubs.put(fin, next.subs);
      var h = { 'User-Agent': NV_UA }; for (var k in next.headers) h[k] = next.headers[k];
      var v = { url: fin, headers: h, contentType: next.url.indexOf('.m3u8') >= 0 ? 'application/vnd.apple.mpegurl' : null, nuve: base };
      nvCache[ck] = { v: v, at: Date.now() }; return v;
    }, function () { return null; });
  }
  function nuveForget() { nvCache = {}; }


  // ---------- Torrents: LaMovie y Peerflix (Torrent.kt + LaMovie.kt; LG 1.10.0, 09-12) ----------
  // Los baja el servicio de la TV (service/torrent.js) SIN COMPARTIR (nunca le sube nada a nadie) y entrega el archivo
  // al reproductor mientras baja. Solo audio latino. Van al final (la API los pone últimos) y se abren solo cuando les
  // toca (vod.js): si otra fuente lo tiene, no se conecta a nadie.
  var LATINO = /\blat(ino|am)?\b|🇲🇽|es-419|\bmx\b/i, MAGNET = /^magnet:\?xt=urn:btih:([0-9a-fA-F]{40})/;
  function fromMagnet(m) {
    var x = MAGNET.exec(m || ''); if (!x) return null;
    var tr = []; (m.match(/[?&]tr=([^&]+)/g) || []).forEach(function (p) { try { tr.push(decodeURIComponent(p.slice(4))); } catch (e) {} });
    return { hash: x[1].toLowerCase(), fileIdx: -1, trackers: tr };
  }
  function lmNorm(t) { return norm(String(t || '').replace(/\(\s*(19|20)\d\d\s*\)\s*$/, '')); }
  function lamovie(lm) {
    var c = fromMagnet(lm.magnet); if (c) return Promise.resolve([c]);
    var base = String(lm.base || '').replace(/\/+$/, ''); if (!base) return Promise.reject(nf('LaMovie: sin datos'));
    var H = { 'User-Agent': CHROME, Referer: base + '/', Accept: 'application/json' };
    var names = [lm.name, lm.original].filter(function (x, i, a) { return x && a.indexOf(x) === i; }).slice(0, 2), want = names.map(lmNorm), year = lm.year || 0, i = 0;
    var types = lm.type === 'series' ? ['tvshows', 'animes'] : ['movies'];
    function findPost() {
      if (i >= names.length) return Promise.reject(nf('LaMovie no lo tiene'));
      return get(base + '/wp-api/v1/search?postType=any&q=' + encodeURIComponent(names[i++]) + '&postsPerPage=12', H).then(function (r) {
        var posts = ((JSON.parse(r.text).data || {}).posts) || [];
        for (var k = 0; k < posts.length; k++) {
          var p = posts[k]; if (types.indexOf(p.type) < 0 || !p._id) continue;
          var py = parseInt(String(p.release_date || '').slice(0, 4), 10) || parseInt((/\((\d{4})\)\s*$/.exec(p.title || '') || [])[1], 10) || 0;
          if (year && py && Math.abs(py - year) > 1) continue;
          if (want.indexOf(lmNorm(p.title)) >= 0 || want.indexOf(lmNorm(p.original_title)) >= 0) return p._id;
        }
        return findPost();
      }, findPost);
    }
    return findPost().then(function (id) {
      if (lm.type !== 'series') return id;
      return get(base + '/wp-api/v1/single/episodes/list?_id=' + id + '&season=' + lm.season + '&page=1&postsPerPage=200', H).then(function (r) {
        var d = JSON.parse(r.text).data || {}, list = d.posts || d.episodes || [];
        for (var k = 0; k < list.length; k++) {
          var e = list[k]; if ((e.season_number || lm.season) !== lm.season) continue;
          if (e.episodeNumber === lm.episode || e.episode_number === lm.episode) return e._id;
        }
        throw nf('LaMovie no tiene ese episodio');
      });
    }).then(function (pid) {
      return get(base + '/wp-api/v1/player?postId=' + pid + '&demo=0', H);
    }).then(function (r) {
      var dl = ((JSON.parse(r.text).data || {}).downloads) || [];
      for (var k = 0; k < dl.length; k++) {
        var lang = (dl[k].language || '') + ' ' + (dl[k].legacyLanguageLabel || '');
        if (!/dual|latino\s*\/\s*ingl[eé]s/i.test(lang) || !/utorrent/i.test(dl[k].provider || '')) continue;
        var c2 = fromMagnet(String(dl[k].url || '').trim()); if (c2) return [c2];
      }
      throw nf('LaMovie: sin torrent dual latino');
    });
  }
  var pfDown = 0; // 25-12: Peerflix dejó de contestar: 6 s como mucho y, si falla, 20 min sin preguntarle (antes 15 s cada vez)
  function peerflix(pf) {
    if (!pf.streams && Date.now() < pfDown) return Promise.reject(new Error('Peerflix no está respondiendo'));
    var list = pf.streams ? Promise.resolve(pf.streams) : get(String(pf.base).replace(/\/+$/, '') + '/stream/' + pf.type + '/' + encodeURIComponent(pf.id).replace(/%3A/g, ':') + '.json', { 'User-Agent': CHROME }, 6000)
      .then(function (r) { if (r.status !== 200) throw new Error('Peerflix HTTP ' + r.status); return JSON.parse(r.text).streams || []; })
      .catch(function (e) { pfDown = Date.now() + 20 * 60000; throw e; });
    var minutes = pf.type === 'series' ? 45 : 110;
    return list.then(function (streams) {
      var out = [];
      streams.forEach(function (s) {
        var hash = String(s.infoHash || '').toLowerCase(); if (!/^[0-9a-f]{40}$/.test(hash)) return;
        var desc = String(s.description || ''), langs = s.languages || [];
        if (!langs.some(function (l) { return /^es-(419|mx)$/i.test(l); }) && !LATINO.test(desc)) return;
        var seeds = s.seed != null ? s.seed : 1; if (seeds <= 0) return;
        var t = (s.quality || '') + ' ' + (s.name || ''), q = /4k|2160/i.test(t) ? 2160 : /1080/.test(t) ? 1080 : /720/.test(t) ? 720 : /480/.test(t) ? 480 : 0;
        if (q > Math.max(DEV.maxq, 1080)) return;
        if (/x265|hevc|h\.?265/i.test(desc) && !DEV.hevc) return;
        if (/\bav1\b/i.test(desc) && !DEV.av1) return;
        var size = s.sizebytes || 0, kbps = size > 0 ? size * 8 / (minutes * 60) / 1000 : 6000;
        var score = Math.log(1 + seeds) * 10 + (q === 1080 ? 4 : q === 720 ? 2.5 : q === 2160 ? 2 : 0) - (kbps > 25000 ? 14 : kbps > 15000 ? 7 : kbps > 10000 ? 2 : 0) - (/\.avi\b/i.test(desc) ? 3 : 0);
        out.push({ hash: hash, fileIdx: s.fileIdx != null ? s.fileIdx : -1, score: score,
          trackers: (s.sources || []).filter(function (x) { return /^tracker:/.test(x); }).map(function (x) { return x.slice(8); }) });
      });
      if (!out.length) throw nf('Peerflix no lo tiene en latino');
      return out.sort(function (a, b) { return b.score - a.score; }).slice(0, 6);
    });
  }
  function torrent(o) {
    if (!Local.available()) return Promise.reject(new Error('sin servicio'));
    return (o.lamovie ? lamovie(o.lamovie) : peerflix(o.peerflix)).then(function (cands) {
      return Local.torOpen(cands).then(function (r) {
        if (!r || !r.ok) throw new Error('Torrent: ' + ((r && r.error) || 'no se pudo abrir'));
        var type = /\.mp4$|\.m4v$/i.test(r.name) ? 'video/mp4' : 'video/x-matroska';
        return { url: r.url, headers: null, contentType: type, torrent: true };
      });
    });
  }


  // ---------- Mi fuente en Telegram (Telegram.kt; LG 1.10.0, 09-12) ----------
  // El servicio de la TV entra solo a Telegram (la API aprueba el inicio, como en Android) y entrega el video al
  // reproductor mientras lo baja de a 1 MB. La sesión de esta TV queda guardada en el equipo (`tgsess`).
  function telegram(t) {
    if (!Local.available()) return Promise.reject(new Error('sin servicio'));
    var sess = null; try { sess = JSON.parse(localStorage.getItem('tgsess') || 'null'); } catch (e) {}
    return Local.tgOpen({ channel: t.channel, msg: t.msg, msgs: t.msgs || null, api: Api.url('/v1/telegram'), session: sess }).then(function (r) {
      if (r && r.session) try { localStorage.setItem('tgsess', JSON.stringify(r.session)); } catch (e) {}
      if (!r || !r.ok) { var e2 = new Error('Telegram: ' + ((r && r.error) || 'no respondió')); if (r && r.notFound) e2.notFound = true; throw e2; }
      return { url: r.url, headers: null, contentType: /\.mp4$|\.m4v$/i.test(r.name || '') ? 'video/mp4' : 'video/x-matroska', telegram: true };
    });
  }

  // ¿Esta opción del play la sabe abrir la LG?
  function supported(o) {
    return !!(o.telegram || o.lamovie || o.peerflix || o.netmirror || o.gnula || o.vidrift || o.cinecalidad || o.moviedays || o.videoapi || o.extract || o.videoapiPlayer ||
      (o.hoster && /^(vidara|savefiles|filemoon|vimeos|dropload|supervideo|streamwish|voe|okru|mp4upload|uqload|yourupload|mixdrop|vidsonic|vidsst)$/.test(o.hoster.host)) ||
      !!o.nuve || (o.url && !o.telegram && !o.nuve && !o.lamovie && !o.peerflix && !o.nasriplay && !o.tonplayer && !o.needsExtension));
  }

  // Una opción del play (la principal o una de la carrera) → { url, headers, latino?, master? }
  function resolve(o) {
    if (!Local.available() && !(o.url && !o.headers && /^https:/.test(o.url) && !o.netmirror)) return Promise.reject(new Error('sin servicio'));
    if (o.telegram) return telegram(o.telegram);
    if (o.nuve) return nuve(o.nuve);
    if (o.lamovie || o.peerflix) return torrent(o);
    if (o.netmirror) return NetMirror.video(o.netmirror);
    if (o.gnula) return gnula(o.gnula);
    if (o.vidrift) return vidrift(o.vidrift);
    if (o.cinecalidad) return cinecalidad(o.cinecalidad);
    if (o.moviedays) return moviedays(o.moviedays);
    if (o.hoster) return hoster(o.hoster);
    if (o.videoapi) return videoapi(o.videoapi);
    if (o.extract && o.extract.player) return videoapi({ player: o.extract.player });
    if (o.videoapiPlayer) return videoapi({ url: o.url, player: o.videoapiPlayer });
    if (o.url) SideSubs.put(o.url, SideSubs.inJson(o.sideSubs || null));
    if (o.url) return Promise.resolve({ url: o.url, headers: o.headers || null, contentType: o.contentType || null });
    return Promise.reject(nf('sin datos'));
  }

  return { resolve: resolve, vidriftEn: function (i, original) { return vidrift(i, true, original); }, supported: supported, audios: audios, nuveAlternative: nuveAlternative, nuveRecovered: nvRecovered, nuveForget: nuveForget };
})();
