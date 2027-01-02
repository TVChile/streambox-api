// Enlaces que se sacan en la TV al reproducir (como Mega.kt, LiveResolve.kt, SimChannel.kt y NetMirror.byId de
// Android). Los pedidos con cabeceras van por el servicio de la app (js/local.js).

// ---------- Mega (mega:<id>): llave de la página → token de api-sitios.megamedia.cl → m3u8 de mdstrm.com ----------
// Consumo: 1 pedido a la API de Mega (la llave se guarda 20 min) y, si hace falta, 1 a la página. El enlace sirve 1 h.
var Mega = (function () {
  var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
  var PAGES = {
    '631a1d95d3d77c082535e614': 'https://www.mega.cl/senal-en-vivo/senal-mega-2/',
    '53d2c1a32640614e62a0e000': 'https://www.mega.cl/senal-en-vivo/',
    '561430ae330428c223687e1e': 'https://www.meganoticias.cl/senal-en-vivo/meganoticias',
    '56f97fc0b9bb39786b04a3b0': 'https://www.meganoticias.cl/senal-en-vivo/megatiempo'
  };
  var REUSE_MS = 3600000, KEY_MS = 20 * 60000;
  function load(k) { try { return JSON.parse(localStorage.getItem(k) || 'null'); } catch (e) { return null; } }
  function save(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) {} }

  function tokenFor(id, key) {
    // 26-12: Mega se cambió a api-sitios.megamedia.cl; la de antes (api.mega.cl) responde 404 y queda de respaldo
    return askToken('https://api-sitios.megamedia.cl', id, key).then(function (t) { return t || askToken('https://api.mega.cl', id, key); });
  }
  function askToken(base, id, key) {
    var api = base + '/api/v1/mdstrm?id=' + encodeURIComponent(id) + '&ua=' + encodeURIComponent(UA) +
      '&type=live&process=access_token&key=' + encodeURIComponent(key);
    return Local.text(api, { Referer: 'https://www.mega.cl/', Origin: 'https://www.mega.cl', 'User-Agent': UA }, { timeout: 9000 }).then(function (r) {
      try { return r.status === 200 ? (JSON.parse(r.text).access_token || null) : null; } catch (e) { return null; }
    }, function () { return null; });
  }
  function freshKey(id) {
    return Local.text(PAGES[id] || PAGES['53d2c1a32640614e62a0e000'], { Referer: 'https://www.mega.cl/', 'User-Agent': UA },
      { stop: "serverKey\\s*:\\s*'[^']*'", timeout: 9000 }).then(function (r) {
      var m = /serverKey\s*:\s*'([^']*)'/.exec(r.text); return m && m[1] ? m[1] : null;
    }, function () { return null; });
  }
  function keyAge(k) { var m = /(\d{10})$/.exec(k.k || ''); return Date.now() - (m ? +m[1] * 1000 : k.at); }

  // 02-01-2027, MEDIDO: el permiso vence entre los 8 y los 17 min (después mdstrm.com responde 401), pero la sesión de video de
  // su lista principal sigue sirviendo. Un enlace vale con menos de 5 min o si el servicio tiene guardada su lista
  // principal (primed: se la pidió la app en esta apertura). Antes se reusaba 1 h y a veces se abría con uno vencido
  var TOKEN_MS = 5 * 60000, primed = {};
  function link(id) {
    var m = load('mega_' + id), age = m ? Date.now() - m.at : Infinity;
    return m && (age < TOKEN_MS || (age < REUSE_MS && primed[m.u])) ? m.u : null;
  }
  function resolve(id, fresh) {
    if (!fresh && link(id)) return Promise.resolve(link(id));
    var sk = load('megaKey_' + id);
    var first = sk && keyAge(sk) < KEY_MS ? tokenFor(id, sk.k) : Promise.resolve(null);
    return first.then(function (tok) {
      if (tok) return tok;
      return freshKey(id).then(function (k) {
        if (!k) return null;
        return tokenFor(id, k).then(function (t) { if (t) save('megaKey_' + id, { k: k, at: Date.now() }); return t; });
      });
    }).then(function (tok) {
      if (!tok) return null;
      var u = 'https://mdstrm.com/live-stream-playlist/' + id + '.m3u8?an=site-mega&at=web-app&av=v7.1.8' +
        '&ref=' + encodeURIComponent('https://www.mega.cl/') + '&without_cookies=false&dnt=true&access_token=' + encodeURIComponent(tok);
      save('mega_' + id, { u: u, at: Date.now() });
      return u;
    });
  }
  // 02-01-2027: el enlace de TODOS los canales de Mega siempre al día (de a uno; solo pide algo si falta o pasó los 40 min),
  // como Mega.prefetchAll de Android: al elegir el canal no se espera el permiso. done(id, enlace) cuando hay uno nuevo
  var keeping = false, failedAt = {}; // si no se pudo, 10 min de descanso
  function keep(ids, done) {
    if (keeping) return;
    var left = ids.filter(function (id, i) { var m = load('mega_' + id); if (Date.now() - (failedAt[id] || 0) < 600000) return false; return ids.indexOf(id) === i && !(m && primed[m.u] && Date.now() - m.at < 40 * 60000); });
    if (!left.length) return;
    keeping = true;
    (function next() {
      if (!left.length) { keeping = false; return; }
      var id = left.shift();
      resolve(id, true).then(function (u) { if (u) { primed[u] = 1; done(id, u); } else failedAt[id] = Date.now(); next(); }, function () { failedAt[id] = Date.now(); next(); });
    })();
  }
  function opened(u) { primed[u] = 1; } // el canal se vio con este enlace: el servicio guardó su lista principal
  return { resolve: resolve, keep: keep, opened: opened, link: link, ua: UA, headers: { Referer: 'https://mdstrm.com/', 'User-Agent': UA } };
})();

// ---------- page:<url> — el m3u8 escrito en la página (o en sus reproductores), como LiveResolve.kt ----------
// El que sirvió se guarda en el equipo sin vencimiento; solo si deja de reproducir se busca otro.
var PageResolve = (function () {
  var M3U8 = /https?:\\?\/\\?\/(?:[^"'\s<>()\\]|\\\/)+\.m3u8(?:[^"'\s<>()\\]|\\\/)*/i;
  var IFRAME = /<iframe[^>]*\ssrc=["']([^"']+)["']/gi;
  var M3U8G = new RegExp(M3U8.source, 'gi');
  function findAll(s) {
    var out = [], m; M3U8G.lastIndex = 0;
    while ((m = M3U8G.exec(s)) && out.length < 4) { var u = m[0].replace(/\\\//g, '/').replace(/&amp;/g, '&'); if (out.indexOf(u) < 0) out.push(u); }
    return out;
  }
  // 09-12 (TV+, rudo.video): la página trae un m3u8 de adorno que viene vacío antes del de verdad: gana el primero
  // que de verdad es una lista (#EXTM3U), como LiveResolve.kt
  function isList(u, referer) {
    return Local.text(u, { Referer: referer }, { timeout: 6000 }).then(function (r) {
      return r.status >= 200 && r.status < 300 && /^\s*(\uFEFF)?#EXTM3U/.test(r.text || '');
    }, function () { return false; });
  }
  function firstList(list, referer) {
    return list.reduce(function (p, u) { return p.then(function (got) { return got || isList(u, referer).then(function (ok) { return ok ? u : null; }); }); }, Promise.resolve(null));
  }
  function abs(base, src) {
    if (/^https?:/i.test(src)) return src;
    if (src.indexOf('//') === 0) return base.split(':')[0] + ':' + src;
    try { return new URL(src, base).toString(); } catch (e) { return null; }
  }
  function dig(url, referer, depth) {
    return Local.text(url, { Referer: referer, Accept: 'text/html,*/*' }, { timeout: 9000 }).then(function (r) {
      if (r.status < 200 || r.status >= 300) return null;
      return firstList(findAll(r.text), url).then(function (f) {
      if (f) return f;
      if (depth >= 2) return null;
      var srcs = [], m; IFRAME.lastIndex = 0;
      while ((m = IFRAME.exec(r.text)) && srcs.length < 3) { var a = abs(url, m[1].replace(/&amp;/g, '&')); if (a && a !== url) srcs.push(a); }
      return srcs.reduce(function (p, s) { return p.then(function (got) { return got || dig(s, url, depth + 1); }); }, Promise.resolve(null));
      });
    }, function () { return null; });
  }
  function referer(page) { var m = /^(https?:\/\/[^\/]+)/i.exec(page); return m ? m[1] + '/' : page; }
  function known(page, server) { return localStorage.getItem('page_' + page) || server || null; }
  function resolve(page, server, fresh) {
    var k = known(page, server);
    if (!fresh && k) return Promise.resolve(k);
    return dig(page, page, 0).then(function (u) { if (u) try { localStorage.setItem('page_' + page, u); } catch (e) {} return u; });
  }
  function forget(page) { try { localStorage.removeItem('page_' + page); } catch (e) {} }
  return { resolve: resolve, known: known, forget: forget, headers: function (page) { return { Referer: referer(page) }; } };
})();

// ---------- NetMirror por id (capítulos de «Mundo Natural»), como NetMirror.byId ----------
// Pase público (código 111111, autorizado por el usuario), player.php y la lista; la pista latina sale de la lista
// (si hay dos «Spanish», la que ya decidió la API en /v1/spapick; si no se sabe, la primera). Necesita el servicio.
var NetMirror = (function () {
  var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0 /OS.GatuNewTV v1.0';
  var DOMAINS = ['aHR0cHM6Ly9tb2JpbGVkZXRlY3RzLmNvbQ==', 'aHR0cHM6Ly9tb2JpbGVkZXRlY3QuYXBw', 'aHR0cHM6Ly9tb2JpZGV0ZWN0LmFydA==',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0LmNj', 'aHR0cHM6Ly9tb2JpZGV0ZWN0LmNsaWNr', 'aHR0cHM6Ly9tb2JpZGV0ZWN0Lmluaw==',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0LmxpdmU=', 'aHR0cHM6Ly9tb2JpZGV0ZWN0LnBybw==', 'aHR0cHM6Ly9tb2JpZGV0ZWN0LnNob3A=',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0LnNpdGU=', 'aHR0cHM6Ly9tb2JpZGV0ZWN0LnNwYWNl', 'aHR0cHM6Ly9tb2JpZGV0ZWN0LnN0b3Jl',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0LnZpcA==', 'aHR0cHM6Ly9tb2JpZGV0ZWN0Lndpa2k=', 'aHR0cHM6Ly9tb2JpZGV0ZWN0Lnh5eg==',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5hcnQ=', 'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5jYw==', 'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbmZv',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5pbms=', 'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5saXZl', 'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5wcm8=',
    'aHR0cHM6Ly9tb2JpZGV0ZWN0cy5zdG9yZQ==', 'aHR0cHM6Ly9tb2JpZGV0ZWN0cy50b3A=', 'aHR0cHM6Ly9tb2JpZGV0ZWN0cy54eXo='];
  var PLACEHOLDER = /\/files\/220884\/|in=unknown/, SPAIN = /european|castil|españa/i;
  function load(k) { try { return JSON.parse(localStorage.getItem(k) || 'null'); } catch (e) { return null; } }
  function save(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) {} }
  function hdr(extra, ott) {
    var h = { 'Cache-Control': 'no-cache, no-store, must-revalidate', Pragma: 'no-cache', Expires: '0', 'X-Requested-With': 'NetmirrorNewTV v1.0',
      'User-Agent': UA, Accept: 'application/json, text/plain, */*', Ott: ott || 'nf' };
    for (var k in (extra || {})) h[k] = extra[k];
    return h;
  }
  function json(r) { if (r.status !== 200) throw new Error('NetMirror HTTP ' + r.status); return JSON.parse(r.text); }

  function apiBase() {
    var s = load('nm_base'); if (s && Date.now() - s.at < 6 * 3600000) return Promise.resolve(s.u);
    var i = 0;
    function next() {
      if (i >= DOMAINS.length) return Promise.reject(new Error('NetMirror: sin API'));
      var d = atob(DOMAINS[i++]).replace(/\/$/, '');
      return Local.text(d + '/checknewtv.php', hdr(), { timeout: 8000 }).then(function (r) {
        var t = json(r).token_hash; if (!t) return next();
        var u = atob(t).replace(/\/$/, ''); save('nm_base', { u: u, at: Date.now() }); return u;
      }).catch(next);
    }
    return next();
  }
  function token(base, force) {
    var s = load('nm_tok'); if (!force && s && Date.now() - s.at < 18 * 3600000) return Promise.resolve(s.t);
    return Local.text(base + '/newtv/otp.php', hdr({ otp: '111111' })).then(function (r) {
      var o = json(r); if (o.status !== 'ok' || !o.usertoken) throw new Error('NetMirror: sin pase');
      save('nm_tok', { t: o.usertoken, at: Date.now() }); return o.usertoken;
    });
  }
  function player(base, id, ott, force) {
    return token(base, force).then(function (tok) {
      return Local.text(base + '/newtv/player.php?id=' + encodeURIComponent(id), hdr({ Usertoken: tok }, ott)).then(json);
    });
  }
  // → { url, headers, latino, master, names }
  function byId(id, ott) {
    ott = ott || 'nf';
    if (!Local.available()) return Promise.reject(new Error('sin servicio'));
    return apiBase().then(function (base) { return playId(base, id, ott); });
  }
  function playId(base, id, ott) {
    return Promise.resolve().then(function () {
      return player(base, id, ott, false).then(function (p) {
        if (p.status === 'otp' || PLACEHOLDER.test(p.video_link || '')) return player(base, id, ott, true);
        return p;
      });
    }).then(function (p) {
      var url = p.video_link; if (!url || PLACEHOLDER.test(url)) throw nf('NetMirror: sin video');
      var headers = { Referer: p.referer || 'https://net52.cc/', Cookie: 'hd=on', 'User-Agent': UA };
      return Local.text(url, headers).then(function (r) {
        if (r.status !== 200 || r.text.indexOf('#EXTM3U') !== 0 || PLACEHOLDER.test(r.text)) throw new Error('NetMirror: lista');
        var cands = [], re = /#EXT-X-MEDIA:[^\n]*TYPE=AUDIO[^\n]*/g, m;
        while ((m = re.exec(r.text))) {
          var l = m[0], lang = (/LANGUAGE="([^"]*)"/.exec(l) || [])[1] || '', name = (/NAME="([^"]*)"/.exec(l) || [])[1] || '',
            uri = (/URI="([^"]*)"/.exec(l) || [])[1] || '';
          if (/^(spa|es-419|es-mx|es-la)$/i.test(lang) && !SPAIN.test(name)) cands.push({ name: name, num: (/\/a\/(\d+)\//.exec(uri) || [])[1] });
        }
        if (!cands.length) throw nf('NetMirror: sin latino');
        var fid = (/\/files\/([^\/]+)\//.exec(url) || [])[1];
        var done = function (lat) { return { url: url, headers: headers, latino: lat, master: r.text }; };
        if (cands.length < 2 || !fid) return done(cands[0].name);
        var saved = localStorage.getItem('spa_' + fid);
        var pick = function (num) { for (var i = 0; i < cands.length; i++) if (cands[i].num === num) return cands[i].name; return cands[0].name; };
        if (saved) return done(pick(saved));
        return Api.get(Api.url('/v1/spapick?k=' + encodeURIComponent(ott + ':' + fid)), 5000).then(function (t) {
          var lat = JSON.parse(t).lat; if (lat) try { localStorage.setItem('spa_' + fid, String(lat)); } catch (e) {}
          return done(pick(lat ? String(lat) : null));
        }, function () { return done(cands[0].name); });
      });
    });
  }

  // «No lo tiene» (la siguiente fuente; cuenta para /dead) frente a una falla de red (no cuenta)
  function nf(msg) { var e = new Error(msg); e.notFound = true; return e; }
  function norm(t) { return String(t || '').toLowerCase().normalize('NFD').replace(/[\u0300-\u036f'’`´]/g, '').replace(/[^a-z0-9]+/g, ' ').trim(); }
  function call(base, path, extra, ott) {
    return Local.text(base + path, hdr(extra, ott), { timeout: 15000 }).then(function (r) {
      if (/too many requests|stop abuse|netmirror\.app/i.test(r.text)) throw new Error('NetMirror ocupado');
      return json(r);
    });
  }
  // El título en NetMirror (como NetMirror.lookup): buscador + la ficha de los 2 primeros; guardado 1 año
  function lookup(base, ott, type, imdb, name, year) {
    var key = ott === 'nf' ? 'nm_id:' + type + ':' + imdb : 'nm_id:' + ott + ':' + type + ':' + imdb, sv = load(key);
    if (sv && Date.now() - sv.at < 365 * 86400000) return Promise.resolve(sv.show);
    return call(base, '/newtv/search.php?s=' + encodeURIComponent(name), null, ott).then(function (d) {
      var found = d.searchResult || [], n = norm(name), exact = [], rest = [];
      found.forEach(function (r) { (norm(r.t) === n ? exact : rest).push(r); });
      var cands = exact.concat(rest).slice(0, 2), i = 0;
      function next() {
        if (i >= cands.length) return null;
        var r = cands[i++];
        return call(base, '/newtv/post.php?id=' + r.id, { Lastep: '', Usertoken: '' }, ott).then(function (post) {
          var eps = post.episodes || [], series = post.type === 't' || eps.some(function (x) { return x != null; });
          if (series !== (type === 'series')) return next();
          if (year > 0 && Math.abs((parseInt(post.year, 10) || 0) - year) > 1) return next();
          var show = { id: post.main_id || r.id, title: post.title || name, seasons: (post.season || []).map(function (x) {
            return { n: parseInt((/\d+/.exec(x.s || '') || ['0'])[0], 10), id: x.id };
          }) };
          var langs = post.lang || [];
          if (langs.length && !langs.some(function (l) { return /^(spa|es)/i.test(l.s || '') || /spanish/i.test(l.l || ''); })) show.noSpanish = true;
          return show;
        });
      }
      return next();
    }).then(function (show) { save(key, { at: Date.now(), show: show || null }); return show; });
  }
  function episodeId(base, ott, show, season, episode) {
    var sid = null; (show.seasons || []).forEach(function (x) { if (x.n === season) sid = x.id; });
    if (!sid) return Promise.resolve(null);
    var page = 1;
    function next() {
      if (page > 5) return null;
      return call(base, '/newtv/episodes.php?id=' + sid + '&page=' + page++, null, ott).then(function (d) {
        var eps = d.episodes || [];
        for (var i = 0; i < eps.length; i++) if (eps[i] && parseInt(String(eps[i].ep).replace(/\D/g, ''), 10) === episode) return eps[i].id;
        return d.nextPageShow ? next() : null;
      });
    }
    return next();
  }
  function find(info, base, ott) {
    var type = info.type;
    var show = ott === 'nf' && info.id ? Promise.resolve({ id: info.id, title: info.name, seasons: (info.seasons || []).map(function (x) { return { n: x.n != null ? x.n : x.season, id: x.id }; }) })
      : lookup(base, ott, type, info.imdb, info.name || '', info.year || 0);
    return show.then(function (sh) {
      if (!sh) throw nf('NetMirror no lo tiene');
      if (sh.noSpanish) throw nf('NetMirror: sin audio latino');
      if (type !== 'series') return sh.id;
      var direct = ott === 'nf' && info.episodeId ? Promise.resolve(info.episodeId) : episodeId(base, ott, sh, info.season, info.episode);
      return direct.then(function (id) { if (!id) throw nf('NetMirror no tiene el episodio'); return id; });
    }).then(function (id) { return playId(base, id, ott); });
  }
  // El `netmirror` del play (como NetMirror.video): primero Netflix y, si no lo tiene en latino, Prime
  function video(info) {
    if (!Local.available()) return Promise.reject(new Error('sin servicio'));
    var b = load('nm_busy'); if (b && Date.now() < b) return Promise.reject(new Error('NetMirror en pausa'));
    var b0 = info.newTvBase ? Promise.resolve(String(info.newTvBase).replace(/\/$/, '')) : apiBase();
    return b0.then(function (base) {
      return find(info, base, 'nf').catch(function (e) {
        if (!e.notFound) throw e;
        return find(info, base, 'pv');
      });
    }).catch(function (e) {
      if (/ocupado/.test(e.message)) save('nm_busy', Date.now() + 600000);
      throw e;
    });
  }
  // Buscar con audio latino (NetMirror.searchLatino): Netflix y Prime a la vez, los 3 primeros de cada uno con su ficha
  // (solo los que traen pista «spa»; «European Spanish» no cuenta). Lo mismo que una persona buscando
  var OTTS = ['nf', 'pv'], SPA = /'s':\s*'(spa|es|es-419)'/i;
  function search(q, max) {
    max = max || 3;
    if (Date.now() < (+localStorage.getItem('nm_blocked') || 0)) return Promise.resolve([]);
    return apiBase().then(function (base) {
      return Promise.all(OTTS.map(function (ott) {
        return Local.text(base + '/newtv/search.php?s=' + encodeURIComponent(q), hdr(null, ott), { timeout: 8000 }).then(json).then(function (o) {
          var ids = (o.searchResult || []).slice(0, max).map(function (x) { return x && x.id; }).filter(Boolean);
          return Promise.all(ids.map(function (id) {
            return Local.text(base + '/newtv/post.php?id=' + encodeURIComponent(id), hdr({ Lastep: '', Usertoken: '' }, ott), { timeout: 6000 }).then(json).then(function (p) {
              var langs = p.lang, lat = Array.isArray(langs) ? langs.some(function (x) { return x && /^(spa|es|es-419)$/i.test(x.s || ''); }) : SPA.test(String(langs || '').replace(/"/g, "'"));
              if (!lat || !p.title) return null;
              // 16-12: con su carátula vertical (mientras la API lo identifica) y el nombre marcado en inglés
              var img = ott === 'pv' ? 'https://imgcdn.kim/pv/v/' + id + '.jpg' : 'https://imgcdn.kim/poster/v/' + id + '.jpg';
              return { name: p.title, year: parseInt(p.year, 10) || null, type: p.type === 't' ? 'series' : 'movie', img: img, en: true };
            }, function () { return null; });
          }));
        }, function () { return []; });
      }));
    }).then(function (all) {
      var out = [], seen = {};
      all.forEach(function (l) { l.forEach(function (f) { var k = f && f.name.toLowerCase() + f.year; if (f && !seen[k]) { seen[k] = 1; out.push(f); } }); });
      return out;
    }, function () { return []; });
  }
  return { byId: byId, video: video, search: search, UA: UA };
})();

// ---------- canales simulados sim:<nombre> (Heidi, Mundo Natural), como SimChannel.kt ----------
// La grilla vive en Pages (/sim/<nombre>.json): cada equipo calcula con su reloj qué capítulo va y en qué segundo.
// Consumo: la grilla 1 pedido a Pages cada 1 h (guardada en el equipo); los capítulos de un bucket (`play`), 1 pedido a
// la API (12 h en memoria); los de NetMirror, 1–2 pedidos a su API + la lista (20 min en memoria).
var Sim = (function () {
  var REFRESH = 3600000, mem = {}, links = {}, nm = {};
  function nameOf(url) { return url.replace(/^sim:/i, '').trim().toLowerCase().replace(/[^a-z0-9-]/g, ''); }
  function parse(t, at) {
    var o = JSON.parse(t), items = (o.items || []).map(function (x, i) {
      return { s: x.s || 1, e: x.e || i + 1, title: x.t || '', dur: +x.dur || 0, url: x.url || null, play: x.play || null, nm: x.nm || null, ott: x.ott || 'nf', img: x.img || null };
    }).filter(function (it) { return it.dur > 0 && (it.url || it.play || it.nm); });
    if (!items.length) return null;
    var total = 0; items.forEach(function (it) { total += it.dur; });
    return { epoch: +o.epoch, items: items, total: total, at: at };
  }
  function sched(name) {
    var m = mem[name]; if (m && Date.now() - m.at < REFRESH) return Promise.resolve(m);
    var saved = null; try { var s = JSON.parse(localStorage.getItem('sim_' + name) || 'null'); if (s) saved = parse(s.t, s.at); } catch (e) {}
    if (saved && Date.now() - saved.at < REFRESH) { mem[name] = saved; return Promise.resolve(saved); }
    return Api.get(Api.web + '/sim/' + name + '.json', 10000).then(function (t) {
      var p = parse(t, Date.now()); if (p) { mem[name] = p; try { localStorage.setItem('sim_' + name, JSON.stringify({ t: t, at: p.at })); } catch (e) {} }
      return p || saved;
    }, function () { if (saved) mem[name] = saved; return saved; });
  }
  function locate(s, now) {
    var pos = ((now - s.epoch) % s.total + s.total) % s.total, i = 0;
    while (i < s.items.length - 1 && pos >= s.items[i].dur) { pos -= s.items[i].dur; i++; }
    return [i, pos];
  }
  // → { url, headers, latino } del capítulo
  function urlOf(it) {
    if (it.url) return Promise.resolve({ url: it.url });
    if (it.nm) {
      var c = nm[it.nm]; if (c && Date.now() - c.at < 20 * 60000) return Promise.resolve(c.v);
      return NetMirror.byId(it.nm, it.ott).then(function (v) { nm[it.nm] = { v: v, at: Date.now() }; return v; });
    }
    var l = links[it.play]; if (l && Date.now() - l.at < 12 * 3600000) return Promise.resolve({ url: l.u });
    return Api.get(Api.url(it.play), 15000).then(function (t) {
      var u = JSON.parse(t).url; if (!/^http/.test(u || '')) throw new Error('sin enlace');
      links[it.play] = { u: u, at: Date.now() }; return { url: u };
    });
  }
  // Qué poner AHORA (o con [shift] ms de atraso): el capítulo, desde qué ms y a qué hora del canal empezó
  function plan(url, shift) {
    return sched(nameOf(url)).then(function (s) {
      if (!s) throw new Error('sin grilla');
      var now = Date.now() - Math.max(0, shift || 0), li = locate(s, now), i = li[0], pos = li[1], cs = now - pos;
      // A menos de 3 s del final: se parte con el siguiente (no vale la pena abrir un video para 3 s)
      if (s.items[i].dur - pos < 3000) { cs += s.items[i].dur; i = (i + 1) % s.items.length; pos = 0; }
      var it = s.items[i];
      return urlOf(it).then(function (v) { return { item: it, index: i, url: v.url, headers: v.headers || null, latino: v.latino || null, startMs: pos, contentStart: cs }; });
    });
  }
  // Los n capítulos anteriores al que va a la hora [at] y ese mismo (el último), con cuándo empezó cada uno
  function history(url, at, n) {
    var s = mem[nameOf(url)]; if (!s) return null;
    var li = locate(s, at), k = li[0], start = at - li[1], out = [{ item: s.items[k], startedAt: start }];
    for (var j = 0; j < Math.min(n || 10, s.items.length - 1); j++) {
      k = (k - 1 + s.items.length) % s.items.length; start -= s.items[k].dur; out.push({ item: s.items[k], startedAt: start });
    }
    return out.reverse();
  }
  return { plan: plan, history: history, isSim: function (u) { return /^sim:/i.test(u || ''); } };
})();
