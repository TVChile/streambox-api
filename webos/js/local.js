// Conexión con el servicio de la app (service/service.js), que corre en la misma TV y hace lo que la página no puede:
// poner las cabeceras Referer/Origin/User-Agent, guardar lo visto para retroceder y precargar el canal siguiente.
// La app se suscribe a «start» por el bus de webOS (luna): mientras siga suscrita, webOS no apaga el servicio.
// Fuera de la TV (pruebas en el PC) se usa si está corriendo con `node webos/service/service.js`.
// Sin servicio, todo sigue funcionando como antes (esos canales usan sus respaldos).
var Local = (function () {
  var base = null, settled = false, waiters = [], bridge = null;
  var proven = false; // ¿ya se vio algún canal por el servicio en esta apertura?

  function settle(b) {
    if (settled) return; settled = true; base = b;
    var w = waiters; waiters = []; w.forEach(function (f) { f(b); });
  }
  function ready() { return new Promise(function (ok) { if (settled) ok(base); else waiters.push(ok); }); }

  function ping(port, cb) {
    var x = new XMLHttpRequest();
    x.open('GET', 'http://127.0.0.1:' + port + '/ping', true); x.timeout = 1500;
    x.onload = function () { cb(x.status === 200); }; x.onerror = x.ontimeout = function () { cb(false); };
    try { x.send(); } catch (e) { cb(false); }
  }

  (function start() {
    if (typeof PalmServiceBridge !== 'undefined') {
      try {
        bridge = new PalmServiceBridge();
        bridge.onservicecallback = function (msg) {
          try { var r = JSON.parse(msg); if (r.port) settle('http://127.0.0.1:' + r.port); } catch (e) {}
        };
        bridge.call('luna://tv.chile.service/start', JSON.stringify({ subscribe: true }));
      } catch (e) {}
    }
    // Samsung (tizen/tizen.js): se enciende el servicio y se espera a que conteste (hasta ~6 s)
    if (window.TVPLAT && TVPLAT.startService) {
      TVPLAT.startService(function () {});
      var tries = 0;
      (function again() { ping(47811, function (ok) { if (ok) settle('http://127.0.0.1:47811'); else if (++tries < 12) setTimeout(again, 500); else settle(null); }); })();
      return;
    }
    // Por si ya está escuchando (o fuera de la TV, donde no hay bus de webOS: se decide con el ping)
    ping(47811, function (ok) { if (ok) settle('http://127.0.0.1:47811'); else if (!bridge) settle(null); });
    setTimeout(function () { settle(base); }, 3000);
  })();

  function b64(o) {
    var s = btoa(unescape(encodeURIComponent(JSON.stringify(o || {}))));
    return s.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  // Cuerpo de un POST (Vimeos, Vidara, Savefiles: el servicio lo manda tal cual)
  function b64s(t) { return btoa(unescape(encodeURIComponent(String(t)))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); }
  function hasHeaders(h) { for (var k in (h || {})) return true; return false; }

  // Dirección del video pasando por el servicio. c = canal (para retroceder); al = nombre de la pista latina
  // aq: películas y series, se dejan todas las calidades (la TV elige según la red); En vivo, solo la mejor
  // ra: películas y series HLS: el servicio baja ~90 s por delante (adelanto, como ReadAhead.kt)
  function media(url, headers, c, al, aq, ra) {
    if (!base) return null;
    return base + '/v?u=' + encodeURIComponent(url) + (hasHeaders(headers) ? '&h=' + b64(headers) : '') +
      (c ? '&c=' + encodeURIComponent(c) : '') + (al ? '&al=' + encodeURIComponent(al) : '') + (aq ? '&aq=1' : '') + (ra ? '&ra=1' : '');
  }

  // Pedido de texto con cualquier cabecera. Sin servicio: pedido normal (sin las cabeceras que el navegador no deja)
  var FORBIDDEN = /^(referer|origin|user-agent|cookie|host|connection|content-length|accept-encoding)$/i;
  function text(url, headers, opts) {
    opts = opts || {};
    return new Promise(function (ok, fail) {
      var x = new XMLHttpRequest(), viaLocal = !!base;
      var u = viaLocal ? base + '/f?u=' + encodeURIComponent(url) + (hasHeaders(headers) ? '&h=' + b64(headers) : '') +
        (opts.stop ? '&stop=' + encodeURIComponent(opts.stop) : '') + (opts.timeout ? '&t=' + opts.timeout : '') +
        (opts.body != null ? '&b=' + b64s(opts.body) : '') + (opts.method ? '&m=' + opts.method : '') + (opts.noRedirect ? '&nr=1' : '') : url;
      x.open(viaLocal ? 'GET' : (opts.method || (opts.body != null ? 'POST' : 'GET')), u, true);
      x.timeout = (opts.timeout || 15000) + 3000;
      if (!viaLocal) for (var k in (headers || {})) if (!FORBIDDEN.test(k)) try { x.setRequestHeader(k, headers[k]); } catch (e) {}
      x.onload = function () {
        var st = viaLocal ? parseInt(x.getResponseHeader('X-Status') || '0', 10) : x.status;
        ok({ status: st, text: x.responseText || '', url: (viaLocal && x.getResponseHeader('X-Final-Url')) || url });
      };
      x.onerror = function () { fail(new Error('red')); };
      x.ontimeout = function () { fail(new Error('tiempo')); };
      try { x.send(viaLocal ? null : (opts.body != null ? opts.body : null)); } catch (e) { fail(e); }
    });
  }

  function fire(path) {
    if (!base) return;
    var x = new XMLHttpRequest(); x.open('GET', base + path, true); x.timeout = 5000;
    try { x.send(); } catch (e) {}
  }
  // Comienzo guardado (VideoStart.kt): ~10 s desde `at` quedan listos en el servicio
  function pre(url, headers, hls, at, al) {
    fire('/pre?u=' + encodeURIComponent(url) + (hasHeaders(headers) ? '&h=' + b64(headers) : '') + (hls ? '&hls=1' : '') + '&at=' + Math.round(at || 0) + (al ? '&al=' + encodeURIComponent(al) : ''));
  }
  // Subtítulos internos del archivo (MKV/MP4, embsubs.js del servicio): pistas, y frases de una pista (v = versión)
  function embSubs(url, n, v) { return call('/subs?u=' + encodeURIComponent(url) + (n != null ? '&n=' + n + '&v=' + (v || 0) : '')); }
  // Torrents (torrent.js del servicio): abrir los candidatos (responde cuando llegó el comienzo, máx. ~50 s) y soltar
  function torOpen(cands) {
    return new Promise(function (ok) {
      if (!base) return ok(null);
      var x = new XMLHttpRequest(); x.open('GET', base + '/tor/open?c=' + b64(cands), true); x.timeout = 55000;
      x.onload = function () { try { ok(JSON.parse(x.responseText)); } catch (e) { ok(null); } };
      x.onerror = x.ontimeout = function () { ok(null); };
      try { x.send(); } catch (e) { ok(null); }
    });
  }
  function torStop() { fire('/tor/stop'); fire('/tg/stop'); }
  // Telegram (tg.js del servicio): entra solo (la API aprueba) y ubica el video. La sesión de esta TV se guarda aquí
  function tgOpen(o) {
    return new Promise(function (ok) {
      if (!base) return ok(null);
      var x = new XMLHttpRequest(); x.open('GET', base + '/tg/open?o=' + b64(o), true); x.timeout = 65000;
      x.onload = function () { try { ok(JSON.parse(x.responseText)); } catch (e) { ok(null); } };
      x.onerror = x.ontimeout = function () { ok(null); };
      try { x.send(); } catch (e) { ok(null); }
    });
  }
  // c: canal mega: o page:, queda listo también su comienzo; seg: con el primer trozo de video
  function warm(url, headers, c, seg) { fire('/warm?u=' + encodeURIComponent(url) + (hasHeaders(headers) ? '&h=' + b64(headers) : '') + (c ? '&c=' + encodeURIComponent(c) : '') + (seg ? '&seg=1' : '')); }
  function call(path) {
    return new Promise(function (ok) {
      if (!base) return ok(null);
      var x = new XMLHttpRequest(); x.open('GET', base + path, true); x.timeout = 4000;
      x.onload = function () { try { ok(JSON.parse(x.responseText)); } catch (e) { ok(null); } };
      x.onerror = x.ontimeout = function () { ok(null); };
      try { x.send(); } catch (e) { ok(null); }
    });
  }
  // Pausar y retroceder: el servicio entrega el canal atrasado (diferido) y en pausa sigue guardando lo nuevo
  function pause(c, on) { return call('/pause?c=' + encodeURIComponent(c) + '&on=' + (on ? 1 : 0)); }
  function delay(c, ms) { return call('/delay?c=' + encodeURIComponent(c) + '&ms=' + Math.round(ms)); }

  return {
    ready: ready, media: media, text: text, warm: warm, pre: pre, embSubs: embSubs, torOpen: torOpen, torStop: torStop, tgOpen: tgOpen, pause: pause, delay: delay,
    available: function () { return !!base; },
    proven: function () { return proven; }, markProven: function () { proven = true; }
  };
})();
