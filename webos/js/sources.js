// Fuentes que se sacan EN LA TV al tocar Reproducir (como los extractores de la app de Android: Videoapi.kt, Gnula.kt,
// CineCalidad.kt (solo el camino rápido), VidRift.kt y MovieDays.kt). Los pedidos con cabeceras (Referer, Origin,
// User-Agent) y los POST pasan por el servicio de la app (Local.text). NetMirror está en resolve.js.
// Cada una devuelve { url, headers, latino?, master? } o falla: con e.notFound = «no lo tiene» (cuenta para /dead),
// sin él = falla de red o del servidor (no se sabe: no oculta el título).
// Nuve+ (REGLA 4), los torrents (LaMovie, Peerflix), Telegram y la ventana escondida de Filemoon NO están en la LG.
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
  function vimeosOnce(player) {
    return get(player, { 'User-Agent': VA_UA, Referer: 'https://videoapp.zip/' }, 8000).then(function (r) {
      if (r.status !== 200) { if (r.status >= 400 && r.status < 500) throw nf('Vimeos no lo tiene'); throw new Error('Vimeos HTTP ' + r.status); }
      var direct = m3u8In(r.text); if (direct) return { url: direct, guard: null };
      var action = (/<form[^>]*\baction="([^"]+)"/i.exec(r.text) || [])[1];
      if (!action) throw nf('Vimeos: sin video');
      return post(abs(player, action), formBody(r.text), 'application/x-www-form-urlencoded',
        { 'User-Agent': VA_UA, Referer: player, Origin: 'https://vimeos.net' }, 9000).then(function (r2) {
        if (r2.status !== 200) { if (r2.status >= 400 && r2.status < 500) throw nf('Vimeos rechazó'); throw new Error('Vimeos HTTP ' + r2.status); }
        var u = m3u8In(r2.text); if (!u) throw nf('Vimeos: sin video');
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
        return JSON.parse(txt).sources[0].url || next();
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
  function filemoon(code) {
    var i = 0;
    function host() {
      if (i >= FM_HOSTS.length) return Promise.reject(new Error('Filemoon no respondió'));
      var h = FM_HOSTS[i++];
      return get(h + '/api/videos/' + code, { Accept: 'application/json', Referer: h + '/e/' + code, Origin: h, 'User-Agent': CHROME }, 8000).then(function (r) {
        if (r.status !== 200) return host();
        var o; try { o = JSON.parse(r.text); } catch (e) { return host(); }
        return decrypt(o.playback || {}).then(function (url) {
          if (!url) return host();
          var headers = { Referer: h + '/', Origin: h, 'User-Agent': CHROME }, tries = 0;
          // Su CDN a veces responde 404 al primer pedido de la lista y al rato la entrega
          function master() {
            return get(url, headers, 8000).then(function (m) {
              if (m.status === 200 && m.text.indexOf('#EXTM3U') === 0) return { url: url, headers: headers, latino: fmLatino(m.text, o.title), master: m.text };
              if (++tries < 3) return new Promise(function (ok) { setTimeout(ok, 1000); }).then(master);
              throw new Error('Filemoon: la lista no respondió');
            });
          }
          return master();
        });
      }, function () { return host(); });
    }
    return host();
  }

  // ---------- Vidara y Savefiles (Gnula.kt) ----------
  function vidara(code) {
    var page = 'https://vidara.to/e/' + code;
    return post('https://vidara.to/api/stream', JSON.stringify({ filecode: code, device: 'desktop', codecs: ['h264', 'aac'] }), 'application/json',
      { Referer: page, Origin: 'https://vidara.to', Accept: 'application/json', 'User-Agent': CHROME }).then(function (r) {
      if (r.status === 404) throw nf('Vidara: ya no está');
      if (r.status !== 200) throw new Error('Vidara HTTP ' + r.status);
      var u = ''; try { u = JSON.parse(r.text).streaming_url || ''; } catch (e) {}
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
      return { url: u, headers: { Referer: page, 'User-Agent': CHROME } };
    });
  }
  // REGLA 6: el video guardado en su servidor (Filemoon, Vidara, Savefiles, Vimeos), sin pasar por el sitio
  function hoster(h) {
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
    var year = info.year || 0, images = info.images || [], tried = {}, triedN = 0, qi = 0;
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
    function locate() {
      if (qi >= names.length || triedN >= 2) return Promise.reject(nf('GnulaHD no lo tiene'));
      var q = names[qi++];
      return get(base + '/?s=' + encodeURIComponent(q), hh({ Referer: base + '/' }), 15000).then(function (r) {
        if (r.status !== 200) throw new Error('GnulaHD buscador HTTP ' + r.status);
        var c = cards(r.text);
        return c.length ? c : jsonCards(q);
      }).then(function (found) {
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
            if (info.type === 'series') { var ep = episode(p.text, info.season, info.episode); if (!ep) throw nf('GnulaHD no tiene ese episodio'); return [ep[0], ep[1], k.url]; }
            var pid = (/_gnrdPid\s*=\s*(\d+)/.exec(p.text) || [])[1], tok = (/_gnrdTok\s*=\s*"([^"]+)"/.exec(p.text) || [])[1];
            return pid && tok ? [pid, tok, k.url] : card();
          });
        }
        return card();
      });
    }
    return locate().then(function (l) {
      return get(base + '/wp-json/gnrd/v1/player?id=' + l[0] + '&t=' + encodeURIComponent(l[1]), hh({ Referer: l[2], Accept: 'application/json' })).then(function (r) {
        if (r.status !== 200) throw new Error('GnulaHD servidores HTTP ' + r.status);
        var p = ''; try { p = JSON.parse(r.text).p || ''; } catch (e) {}
        if (!p) throw nf('GnulaHD: sin servidores');
        var b = atob(p), k = [103, 78, 55, 100], bytes = new Uint8Array(b.length);
        for (var i = 0; i < b.length; i++) bytes[i] = b.charCodeAt(i) ^ k[i & 3];
        var data = JSON.parse(new TextDecoder('utf-8').decode(bytes)), servers = [];
        (data.langs || []).forEach(function (lg) {
          if (!/latino|^lat$/i.test(String(lg.label || '').trim()) && lg.flag !== 'MX') return;
          (lg.servers || []).forEach(function (s) {
            var src = s.src || '', m;
            if ((m = /\/\/(?:www\.)?vidara+\.[a-z]+\/(?:e\/)?([A-Za-z0-9_-]+)/i.exec(src))) servers.push({ host: 'vidara', code: m[1] });
            else if ((m = /\/\/(?:www\.)?(?:byse[a-z0-9]*|filemoon)\.[a-z]+\/(?:e|d)\/([A-Za-z0-9]+)/i.exec(src))) servers.push({ host: 'filemoon', code: m[1] });
            else if ((m = /\/\/(?:www\.)?savefiles\.[a-z]+\/(?:e\/)?([A-Za-z0-9_-]+)/i.exec(src))) servers.push({ host: 'savefiles', code: m[1] });
          });
        });
        if (!servers.length) throw nf('GnulaHD no lo tiene en latino');
        var order = { vidara: 0, filemoon: 1, savefiles: 2 };
        servers.sort(function (a, c) { return order[a.host] - order[c.host]; });
        var j = 0, last = null;
        function next() {
          if (j >= servers.length) { if (last) throw last; throw nf('GnulaHD: los servidores no dieron el video'); }
          return hoster(servers[j++]).catch(function (e) { if (!e.notFound) last = e; return next(); });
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
  function vidrift(info) {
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
        var best = read.filter(function (x) { return x && x.m.latino; }).sort(function (a, b) { return (b.m.english - a.m.english) || (b.m.height - a.m.height); })[0];
        if (best) return { url: best.u, headers: { 'User-Agent': VR_UA }, latino: best.m.latino, master: best.t };
        // El doblaje latino de Orion (un solo idioma)
        var or = (meta.orionStreams || []).filter(function (s) { return s.url && VR_LAT.test(String(s.name || s.provider || '').split('·').pop()); })[0];
        if (or) { var u = A(or.url); return { url: u, headers: u.indexOf('/api/orion/') >= 0 ? vrh(play) : { 'User-Agent': VR_UA } }; }
        throw nf('VidRift no lo tiene en latino');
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
        var src = (JSON.parse(r.text).sources || []).filter(function (s) { return /^https:/.test(s.file || ''); })[0];
        if (!src) throw nf('MovieDays: sin MP4');
        return { url: src.file, headers: null };
      }).catch(function (e) { last = e; return next(); });
    }
    return next();
  }

  // ¿Esta opción del play la sabe abrir la LG?
  function supported(o) {
    return !!(o.netmirror || o.gnula || o.vidrift || o.cinecalidad || o.moviedays || o.videoapi || o.extract || o.videoapiPlayer ||
      (o.hoster && /^(vidara|savefiles|filemoon|vimeos)$/.test(o.hoster.host)) ||
      (o.url && !o.telegram && !o.nuve && !o.lamovie && !o.peerflix && !o.nasriplay && !o.tonplayer && !o.needsExtension));
  }

  // Una opción del play (la principal o una de la carrera) → { url, headers, latino?, master? }
  function resolve(o) {
    if (!Local.available() && !(o.url && !o.headers && /^https:/.test(o.url) && !o.netmirror)) return Promise.reject(new Error('sin servicio'));
    if (o.netmirror) return NetMirror.video(o.netmirror);
    if (o.gnula) return gnula(o.gnula);
    if (o.vidrift) return vidrift(o.vidrift);
    if (o.cinecalidad) return cinecalidad(o.cinecalidad);
    if (o.moviedays) return moviedays(o.moviedays);
    if (o.hoster) return hoster(o.hoster);
    if (o.videoapi) return videoapi(o.videoapi);
    if (o.extract && o.extract.player) return videoapi({ player: o.extract.player });
    if (o.videoapiPlayer) return videoapi({ url: o.url, player: o.videoapiPlayer });
    if (o.url) return Promise.resolve({ url: o.url, headers: o.headers || null, contentType: o.contentType || null });
    return Promise.reject(nf('sin datos'));
  }

  return { resolve: resolve, supported: supported, audios: audios };
})();
