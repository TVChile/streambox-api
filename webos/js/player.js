// Reproductor de En vivo (como el ExoPlayer de LiveActivity + LiveFallback.kt).
// - HLS (.m3u8): con el reproductor propio de la TV (<video src>). Si el servicio de la app está (js/local.js), pasa por
//   él: así lleva las cabeceras del canal (24 Horas, ESPN Premium, Mega) y se puede pausar y retroceder (LiveRewind).
// - DASH (.mpd) y canales con DRM ClearKey: con Shaka Player (librería libre, en lib/).
// - mega: y page: sacan su enlace al reproducir (js/resolve.js); sim: (Heidi, Mundo Natural) calcula el capítulo.
// - Respaldos: si un enlace no llega a verse, pasa al siguiente; el que funcionó se recuerda 3 h (`liveAlt`).
// - Un enlace que no muestra imagen en 20 s se da por caído (DEAD_MS, como 1.9.181).
// - Volumen del canal sobre 100 %: con el sonido de la página (Web Audio), solo si la TV lo deja (si no, queda en 100 %).
var LivePlayer = (function () {
  var video = document.getElementById('liveVideo');
  var DEAD_MS = 20000, ALT_KEEP = 3 * 3600 * 1000;
  var shakaPlayer = null, usingShaka = false, flvPlayer = null, token = 0, deadTimer = null, curFail = null, curTime = null;
  var hasNativeHls = !!video.canPlayType('application/vnd.apple.mpegurl') || !!video.canPlayType('application/x-mpegURL');
  var cur = null; // lo que suena: { ch, cb, a (intento), sim (plan), lag (atraso pedido, ms), pausedAt, user, shownAt }

  if (window.shaka) { try { shaka.polyfill.installAll(); } catch (e) {} }
  var shakaOk = !!(window.shaka && shaka.Player.isBrowserSupported());

  function b64urlToHex(s) {
    s = String(s).replace(/-/g, '+').replace(/_/g, '/'); while (s.length % 4) s += '=';
    var bin = atob(s), out = '';
    for (var i = 0; i < bin.length; i++) { var h = bin.charCodeAt(i).toString(16); out += h.length < 2 ? '0' + h : h; }
    return out;
  }
  function hexish(s) { return /^[0-9a-f]{32}$/i.test(s) ? s.toLowerCase() : b64urlToHex(s); }
  function hasH(h) { for (var k in (h || {})) return true; return false; }
  function isDash(v) { return /\.mpd(\?|$)/i.test(v.url) || !!v.drm; }

  // El principal y sus respaldos, en orden (Api.Channel.variants)
  function variants(ch) {
    var raw = [{ url: ch.url, drm: ch.drm, headers: ch.headers, main: true }], list = [];
    (ch.backups || []).forEach(function (b) { if (b && b.url) raw.push({ url: b.url, drm: b.drm || null, headers: b.headers || null }); });
    // Canales bloqueados por país: una variante por proxy de la lista (LiveProxy, = Api.Channel.variants + LiveProxy.expand)
    raw.forEach(function (v) {
      var urls = typeof LiveProxy !== 'undefined' ? LiveProxy.expand(v.url) : [v.url];
      urls.forEach(function (u, i) { list.push({ url: u, drm: v.drm, headers: v.headers, main: v.main && i === 0 }); });
    });
    return list;
  }
  function ordered(ch) {
    var list = variants(ch), alt = altGet(ch.id);
    if (alt) list.sort(function (a, b) { return (b.url === alt) - (a.url === alt); });
    return list;
  }

  function altGet(id) {
    try { var m = JSON.parse(localStorage.getItem('liveAlt') || '{}'); var a = m[id]; return a && Date.now() - a.at < ALT_KEEP ? a.url : null; } catch (e) { return null; }
  }
  function altSet(id, url) {
    try { var m = JSON.parse(localStorage.getItem('liveAlt') || '{}'); m[id] = { url: url, at: Date.now() }; localStorage.setItem('liveAlt', JSON.stringify(m)); } catch (e) {}
  }

  // Intentos para un HLS: por el servicio (con cabeceras y retroceder) y, si el servicio aún no mostró nada en esta
  // apertura y el canal no pide cabeceras, también directo (por si el servicio no anda en esta TV)
  function hls(url, headers, ch, extra) {
    var out = [], c = 'ch' + ch.id;
    var viaLocal = Local.available() ? Local.media(url, headers, c) : null;
    if (viaLocal) out.push(mix({ src: viaLocal, proxied: true, c: c }, extra));
    if (!hasH(headers) && (!viaLocal || !Local.proven())) out.push(mix({ src: url, proxied: false }, extra));
    return out;
  }
  function mix(a, b) { for (var k in (b || {})) a[k] = b[k]; return a; }

  // Lo que hay que probar para un enlace del canal (puede pedir cosas a internet: Mega, page:)
  function attempts(ch, v, fresh) {
    var u = v.url;
    if (/^mega:/i.test(u)) {
      var id = u.replace(/^mega:/i, '').trim();
      return Mega.resolve(id, fresh).then(function (m) { return m ? hls(m, Mega.headers, ch, { mega: id, url: m }) : []; }, function () { return []; });
    }
    if (/^page:/i.test(u)) {
      var page = u.replace(/^page:/i, '').trim();
      return PageResolve.resolve(page, v.main ? ch.resolved : null, fresh).then(function (m) {
        return m ? hls(m, PageResolve.headers(page), ch, { page: page }) : [];
      }, function () { return []; });
    }
    if (/^sim:/i.test(u)) return Promise.resolve([]);
    if (isDash(v)) return Promise.resolve(shakaOk ? [{ src: u, drm: v.drm, shaka: true }] : []);
    if (/\.(flv|mp4|ts)(\?|$)/i.test(u) && !/\.m3u8/i.test(u)) {
      // Archivo o flujo directo: por el servicio solo si pide cabeceras.
      // FLV en vivo (Los Simpson, Futurama, El Chavo): la TV no lo abre sola; lo lee mpegts.js y se lo pasa al
      // reproductor de la TV ya convertido (MSE). Si la TV no tiene MSE, se prueba directo igual.
      var flv = /\.flv(\?|$)/i.test(u) && flvOk();
      if (hasH(v.headers)) { var l = Local.media(u, v.headers, null); return Promise.resolve(l ? [{ src: l, proxied: true, flv: flv }] : []); }
      return Promise.resolve([{ src: u, flv: flv }]);
    }
    return Promise.resolve(hls(u, v.headers, ch));
  }

  function flvOk() { return !!(window.mpegts && mpegts.isSupported && mpegts.isSupported()); }
  function stopFlv() {
    if (!flvPlayer) return;
    var p = flvPlayer; flvPlayer = null;
    try { p.pause(); } catch (e) {}
    try { p.unload(); } catch (e) {}
    try { p.detachMediaElement(); } catch (e) {}
    try { p.destroy(); } catch (e) {}
  }

  function stopAll() {
    clearTimeout(deadTimer);
    stopFlv();
    video.onerror = null; video.onended = null; video.onloadedmetadata = null;
    if (shakaPlayer && usingShaka) { try { shakaPlayer.unload(); } catch (e) {} }
    if (!usingShaka) { try { video.removeAttribute('src'); video.load(); } catch (e) {} }
  }

  function useShaka(a) { return shakaOk && (a.shaka || !hasNativeHls); }

  function loadOne(a, my, onFirst, onFail) {
    prepareGain(a); // puede cambiar el <video> por uno nuevo: antes de escucharlo
    var shown = false;
    function first() { if (shown || my !== token) return; shown = true; clearTimeout(deadTimer); onFirst(); }
    function fail(why) {
      if (my !== token) return;
      if (!Net.online()) { offline(); return; }
      if (shown) { if (curLost) curLost(why); return; }
      shown = true; clearTimeout(deadTimer); video.removeEventListener('timeupdate', onTime); onFail(why);
    }
    curFail = fail;
    deadTimer = setTimeout(function () { fail('no se vio en 20 s'); }, DEAD_MS);
    if (curTime) video.removeEventListener('timeupdate', curTime);
    function onTime() { Net.gotResponse(); if (video.currentTime > 0) { video.removeEventListener('timeupdate', onTime); first(); } }
    curTime = onTime;
    video.addEventListener('timeupdate', onTime);

    if (useShaka(a)) {
      usingShaka = true;
      if (!shakaPlayer) {
        shakaPlayer = new shaka.Player(video);
        // 11-12 (sin reconexiones): solo cuentan los errores graves; los «recuperables» los reintenta Shaka solo, sin
        // que la app cierre y vuelva a abrir el canal (antes cualquier aviso de Shaka reabría el canal)
        shakaPlayer.addEventListener('error', function (e) {
          if (e.detail && e.detail.severity === 1) return; // shaka.util.Error.Severity.RECOVERABLE
          if (usingShaka && curFail) curFail('shaka ' + (e.detail && e.detail.code));
        });
      }
      var cfg = { drm: { clearKeys: {} }, streaming: { lowLatencyMode: false } };
      if (a.drm && a.drm.type === 'clearkey' && a.drm.keys) a.drm.keys.forEach(function (k) { cfg.drm.clearKeys[hexish(k.kid)] = hexish(k.k); });
      else if (a.drm && a.drm.license) cfg.drm.servers = a.drm.type === 'playready' ? { 'com.microsoft.playready': a.drm.license } : { 'com.widevine.alpha': a.drm.license };
      shakaPlayer.resetConfiguration(); shakaPlayer.configure(cfg);
      // Siempre la mejor calidad, fija (1.9.27): sin bajar de calidad por un titubeo
      shakaPlayer.configure({ abr: { enabled: false } });
      shakaPlayer.load(a.src, a.startAt || undefined).then(function () {
        var tracks = shakaPlayer.getVariantTracks().sort(function (x, y) { return (y.bandwidth || 0) - (x.bandwidth || 0); });
        if (tracks[0]) shakaPlayer.selectVariantTrack(tracks[0], true);
        video.play().catch(function () {});
      }).catch(function (e) { fail('shaka ' + (e && e.code)); });
    } else if (a.flv) {
      usingShaka = false;
      // Sin worker (más liviano en la TV), con atraso corto y alcanzando el vivo si se queda atrás
      flvPlayer = mpegts.createPlayer({ type: 'flv', isLive: true, url: a.src, hasAudio: true, hasVideo: true }, {
        enableWorker: false, enableStashBuffer: false, lazyLoad: false, liveBufferLatencyChasing: true,
        liveBufferLatencyMaxLatency: 8, liveBufferLatencyMinRemain: 2, autoCleanupSourceBuffer: true
      });
      var me = flvPlayer;
      flvPlayer.on(mpegts.Events.ERROR, function (type, detail) { if (me === flvPlayer) fail('flv ' + type + ' ' + detail); });
      video.onerror = function () { if (me === flvPlayer) fail('video ' + (video.error && video.error.code)); };
      flvPlayer.attachMediaElement(video);
      flvPlayer.load();
      var pr = flvPlayer.play(); if (pr && pr.catch) pr.catch(function () {});
    } else {
      usingShaka = false;
      video.onerror = function () { fail('video ' + (video.error && video.error.code)); };
      if (a.startAt) video.onloadedmetadata = function () { video.onloadedmetadata = null; try { video.currentTime = a.startAt; } catch (e) {} };
      video.src = a.src;
      video.play().catch(function () {});
    }
  }

  // Un canal que ya se veía y se corta (11-12, pedido del usuario: «quitarle todas las reconexiones, que solo reconecte
  // cuando se va el internet y vuelve»; antes se volvía a abrir hasta 2 veces por minuto): sin internet, se espera y
  // live.js lo reabre al volver la conexión; con internet, el reproductor de la TV ya insistió por su cuenta, así que
  // sale el aviso de canal caído. Única excepción: los canales FLV (Los Simpson, Futurama, El Chavo), porque mpegts.js
  // no sabe seguir una transmisión FLV en vivo que se cortó (en Android lo hace el propio reproductor sin rearmar nada):
  // ahí se vuelve a pedir, como mucho 2 veces por minuto
  var curLost = null, lostAt = [];
  function lost(why) {
    if (!cur) return;
    if (!Net.online()) { offline(); return; }
    var now = Date.now(); lostAt = lostAt.filter(function (t) { return now - t < 60000; });
    var flv = !!(cur.a && cur.a.flv);
    if (!flv || lostAt.length >= 2) { var c0 = cur; stop(); failedNow = true; c0.cb.onDown && c0.cb.onDown(why); return; }
    lostAt.push(now);
    play(cur.ch, cur.cb, {});
  }

  // Reproduce el canal: prueba sus enlaces en orden (empezando por el que funcionó la última vez)
  function play(ch, cb, opts) {
    opts = opts || {};
    var my = ++token;
    stopAll(); failedNow = false;
    cur = { ch: ch, cb: cb, a: null, sim: null, lag: 0, pausedAt: 0, user: false, shownAt: 0 };
    curLost = lost;
    setVolume(ch);
    Local.ready().then(function () {
      // Canal recién elegido: sin atraso (el servicio olvida el diferido de antes)
      return Sim.isSim(ch.url) || !Local.available() ? null : Local.delay('ch' + ch.id, 0);
    }).then(function () {
      if (my !== token) return;
      if (Sim.isSim(ch.url)) return playSim(ch, cb, my, opts.shift || 0);
      var list = ordered(ch), i = 0;
      function nextVariant(why) {
        if (my !== token) return;
        if (i >= list.length) { failedNow = true; cb.onDown && cb.onDown(why || 'sin enlaces'); return; }
        var v = list[i++];
        (function go(fresh) {
        attempts(ch, v, fresh).then(function (as) {
          if (my !== token) return;
          var j = 0;
          (function nextAttempt(w) {
            if (my !== token) return;
            if (j >= as.length) return nextVariant(w);
            var a = as[j++];
            stopAll();
            cur.a = a;
            loadOne(a, my, function () {
              if (a.proxied) Local.markProven();
              if (a.mega && a.proxied) Mega.opened(a.url);
              altSet(ch.id, v.url);
              cur.shownAt = Date.now();
              startGain(a);
              cb.onFirstFrame && cb.onFirstFrame();
            }, function (w2) {
              if (a.page && !opts.fresh) PageResolve.forget(a.page); // el m3u8 guardado ya no sirve: la próxima vez, otro
              if (a.mega && !fresh) return go(true); // el enlace de Mega guardado ya no servía: uno nuevo, 1 vez (02-01-2027)
              nextAttempt(w2);
            });
          })();
        });
        })(!!opts.fresh);
      }
      nextVariant();
    });
  }

  // ---------- canales simulados ----------
  function playSim(ch, cb, my, shift) {
    Sim.plan(ch.url, shift).then(function (p) {
      if (my !== token) return;
      var src = p.headers ? Local.media(p.url, p.headers, null, p.latino) : p.url;
      if (!src) { cb.onDown && cb.onDown('sin servicio'); return; }
      cur.sim = p; cur.user = shift > 5000;
      var a = { src: src, startAt: p.startMs / 1000, proxied: !!p.headers };
      cur.a = a;
      loadOne(a, my, function () { cur.shownAt = Date.now(); startGain(a); cb.onFirstFrame && cb.onFirstFrame(); }, function (w) { cb.onDown && cb.onDown(w); });
      // Al terminar el capítulo, el siguiente (igual de atrasado que se venía)
      video.onended = function () { if (my === token) play(ch, cb, { shift: behindMs() }); };
    }, function (e) { if (my === token) cb.onDown && cb.onDown(String(e && e.message)); });
  }

  // ---------- pausar y retroceder (LiveTimeshift) ----------
  // Canales HLS por el servicio: el servicio entrega el canal «diferido» (lo de hace N segundos) y en pausa sigue
  // guardando lo nuevo; así funciona con el reproductor propio de la TV, que en vivo no deja ir hacia atrás.
  // Hasta 1,5 min atrás desde que se empezó a ver el canal (como Android) y, en pausa, hasta 30 min.
  // Canales simulados: es video guardado, se salta dentro del capítulo o al anterior (shift).
  var BACK_MAX = 90000;
  function behindMs() {
    if (!cur) return 0;
    if (cur.sim) return Math.max(0, Date.now() - (cur.sim.contentStart + video.currentTime * 1000));
    var r = dashRange();
    if (r) return Math.max(0, (r.end - video.currentTime) * 1000); // en pausa el borde avanza solo: no sumar la pausa
    return cur.lag + (cur.pausedAt ? Date.now() - cur.pausedAt : 0);
  }
  function canShift() { return !!(cur && cur.a && (cur.sim || (cur.a.proxied && cur.a.c) || dashRange())); }
  // Canales DASH en vivo (Shaka): el propio manifiesto guarda una ventana hacia atrás (timeShiftBufferDepth) y Shaka
  // deja moverse dentro de ella; no hace falta el servicio. null si no es DASH en vivo o la ventana es muy corta.
  function dashRange() {
    if (!usingShaka || !shakaPlayer || !cur || !cur.a || !cur.a.shaka) return null;
    try {
      if (!shakaPlayer.isLive()) return null;
      var r = shakaPlayer.seekRange();
      return r && r.end - r.start >= 8 ? r : null;
    } catch (e) { return null; }
  }
  function state() {
    if (!canShift() || !cur.shownAt) return null;
    var b = behindMs();
    if (b < 5000 && !video.paused) cur.user = false;
    return { paused: video.paused, behindMs: b, sim: !!cur.sim, user: cur.user };
  }
  // Vuelve a abrir el mismo enlace (el servicio ya lo entrega con el atraso nuevo)
  function reload() {
    var my = ++token, a = cur.a, cb = cur.cb;
    stopAll();
    loadOne(a, my, function () { startGain(a); }, function (w) { if (cur) lost(w); });
  }
  function setLag(ms) {
    cur.lag = Math.max(0, ms); cur.pausedAt = 0;
    return Local.delay(cur.a.c, cur.lag).then(function () { if (cur) reload(); });
  }
  function pauseToggle() {
    if (!canShift()) return;
    if (dashRange()) {
      if (video.paused) { cur.pausedAt = 0; video.play().catch(function () {}); }
      else { cur.pausedAt = Date.now(); cur.user = true; video.pause(); }
      return;
    }
    if (video.paused) {
      if (cur.pausedAt) { cur.lag += Date.now() - cur.pausedAt; cur.pausedAt = 0; }
      if (!cur.sim) Local.pause(cur.a.c, false);
      video.play().catch(function () {});
    } else {
      cur.pausedAt = Date.now(); cur.user = true;
      if (!cur.sim) Local.pause(cur.a.c, true);
      video.pause();
    }
  }
  function back() {
    if (!canShift()) return;
    cur.user = true;
    if (cur.sim) {
      if (video.currentTime > 31) { video.currentTime -= 30; return; }
      play(cur.ch, cur.cb, { shift: behindMs() + 30000 }); return;
    }
    var dr = dashRange();
    if (dr) { video.currentTime = Math.max(dr.start + 2, video.currentTime - 30); return; }
    var b = behindMs(), avail = Date.now() - cur.shownAt - 4000;
    var want = Math.min(b + 30000, Math.max(b, Math.min(avail, b + BACK_MAX)));
    if (want - b < 2000) return;
    setLag(want);
  }
  function toLive() {
    if (!canShift()) return;
    cur.user = false;
    if (cur.sim) { play(cur.ch, cur.cb, { shift: 0 }); return; }
    var dr = dashRange();
    if (dr) {
      cur.pausedAt = 0;
      try { shakaPlayer.goToLive ? shakaPlayer.goToLive() : (video.currentTime = dr.end); } catch (e) { video.currentTime = dr.end; }
      video.play().catch(function () {});
      return;
    }
    if (behindMs() < 3000 && !video.paused) return;
    setLag(0);
  }
  function pasts() { return cur && cur.sim ? Sim.history(cur.ch.url, Date.now() - behindMs(), 10) : null; }
  function pickPast(p) { if (cur) { cur.user = true; play(cur.ch, cur.cb, { shift: Date.now() - p.startedAt }); } }

  // ---------- volumen ----------
  var actx = null, gainNode = null, analyser = null, graphOn = false, gainBroken = localStorage.getItem('gainBroken') === '1';
  function setVolume(ch) {
    var v = (ch.volume || 100) / 100;
    video.volume = Math.min(1, v);
    if (gainNode) gainNode.gain.value = Math.max(1, v);
  }
  function wantsGain(a) { return !gainBroken && cur && cur.ch.volume > 100 && a.proxied && (window.AudioContext || window.webkitAudioContext); }
  // Con el sonido ya pasando por Web Audio, un video sin permiso del servidor sonaría mudo: se cambia el <video> por uno nuevo
  function prepareGain(a) {
    if (graphOn && !a.proxied) replaceVideo();
    if (wantsGain(a) || graphOn) video.crossOrigin = 'anonymous'; else video.removeAttribute('crossorigin');
  }
  function startGain(a) {
    if (!wantsGain(a)) return;
    try {
      if (!graphOn) {
        actx = actx || new (window.AudioContext || window.webkitAudioContext)();
        var src = actx.createMediaElementSource(video);
        gainNode = actx.createGain(); analyser = actx.createAnalyser(); analyser.fftSize = 256;
        var comp = actx.createDynamicsCompressor(); comp.threshold.value = -2; comp.knee.value = 4; comp.ratio.value = 12;
        src.connect(gainNode); gainNode.connect(comp); comp.connect(analyser); analyser.connect(actx.destination);
        graphOn = true;
      }
      gainNode.gain.value = Math.max(1, cur.ch.volume / 100);
      if (actx.resume) actx.resume();
      checkSilence();
    } catch (e) { markGainBroken(); }
  }
  // Si la TV no pasa el sonido por la página (lo manda directo a su chip), por ahí sale silencio: se deja en 100 %
  function checkSilence() {
    var buf = new Uint8Array(analyser.fftSize), loud = false, n = 0, my = token;
    var t = setInterval(function () {
      if (my !== token) { clearInterval(t); return; }
      if (video.paused || video.muted) return;
      analyser.getByteTimeDomainData(buf);
      for (var i = 0; i < buf.length; i++) if (Math.abs(buf[i] - 128) > 2) { loud = true; break; }
      if (loud) { clearInterval(t); return; }
      if (++n >= 12) { clearInterval(t); markGainBroken(); if (cur) play(cur.ch, cur.cb); }
    }, 250);
  }
  function markGainBroken() { gainBroken = true; try { localStorage.setItem('gainBroken', '1'); } catch (e) {} replaceVideo(); }
  function replaceVideo() {
    var nv = video.cloneNode(false);
    nv.removeAttribute('src'); nv.removeAttribute('crossorigin');
    try { video.pause(); video.removeAttribute('src'); video.load(); } catch (e) {}
    video.parentNode.replaceChild(nv, video);
    video = nv; graphOn = false; gainNode = null; analyser = null;
    if (shakaPlayer) { try { shakaPlayer.destroy(); } catch (e) {} shakaPlayer = null; }
    usingShaka = false;
  }

  // ---------- precarga del canal siguiente (LivePreheat) ----------
  // Solo con el servicio: deja abierta la conexión y la lista principal lista 60 s (0 pedidos a la API)
  // Servidores de UNA transmisión a la vez (como LiveHosts.kt, Android 1.9.401): casi 25 canales van por el mismo
  // servidor de GTD y rechaza la conexión si desde la misma casa se le piden varios canales juntos. A los canales de
  // esos servidores no se les hace precarga (el canal que suena es la única transmisión que se le pide)
  var SOLO_HOSTS = ['tv-mgmt.gtd.cl'];
  function soloHost(u) {
    var m = /^https?:\/\/([^\/:?#]+)/i.exec(String(u || '')), h = m ? m[1].toLowerCase() : '';
    for (var i = 0; i < SOLO_HOSTS.length; i++) if (h === SOLO_HOSTS[i]) return true;
    return false;
  }
  function warm(ch, seg) {
    if (!Local.available() || !ch || Sim.isSim(ch.url)) return;
    var v = ordered(ch)[0], u = v.url, h = v.headers;
    if (/^mega:/i.test(u)) {
      u = Mega.link(u.replace(/^mega:/i, '').trim());
      if (u) Local.warm(u, Mega.headers, 'ch' + ch.id, seg); // 02-01-2027: con su comienzo listo
      return;
    } else if (/^page:/i.test(u)) {
      var page = u.replace(/^page:/i, '').trim(); u = PageResolve.known(page, v.main ? ch.resolved : null); h = PageResolve.headers(page);
      if (u) Local.warm(u, h, 'ch' + ch.id, seg);
      return;
    } else if (isDash(v) || /\.(flv|mp4)(\?|$)/i.test(u)) return;
    if (soloHost(u)) return;
    Local.warm(u, h);
  }

  // Los enlaces de Mega de la lista, al día, y su lista principal lista en el servicio
  function megaKeep(list) {
    if (!Local.available()) return;
    Mega.keep(list.filter(function (c) { return /^mega:/i.test(c.url); }).map(function (c) { return c.url.replace(/^mega:/i, '').trim(); }),
      function (id, u) { Local.warm(u, Mega.headers, 'mega', false); });
  }

  // Sin internet (1.9.197): el canal no está caído; se para y se avisa (al volver la conexión lo reabre live.js)
  var failedNow = false;
  function offline() {
    if (!cur) return;
    var c0 = cur; token++; stopAll(); failedNow = true;
    c0.cb.onOffline ? c0.cb.onOffline() : (c0.cb.onDown && c0.cb.onDown('sin internet'));
  }
  function stop() { token++; stopAll(); cur = null; }
  function pause() { try { video.pause(); } catch (e) {} }

  return {
    play: play, stop: stop, pause: pause, warm: warm, megaKeep: megaKeep, failed: function () { return failedNow; },
    el: function () { return video; },
    state: state, pauseToggle: pauseToggle, back: back, toLive: toLive, pasts: pasts, pickPast: pickPast,
    playable: function (ch) { return variants(ch).length > 0; },
    // 15-12: el canal que suena (panel /familias, presence.js)
    watching: function () { return cur && cur.ch ? { t: 'l', k: 'canal:' + cur.ch.id, n: cur.ch.name || '' } : null; }
  };
})();
