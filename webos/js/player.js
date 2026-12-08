// Reproductor de En vivo (como el ExoPlayer de LiveActivity + LiveFallback.kt).
// - HLS (.m3u8): con el reproductor propio de la TV (<video src>), que no necesita permisos del servidor (CORS).
// - DASH (.mpd) y canales con DRM ClearKey: con Shaka Player (librería libre, en lib/).
// - Respaldos: si un enlace no llega a verse, pasa al siguiente; el que funcionó se recuerda 3 h (`liveAlt`).
// - Un enlace que no muestra imagen en 20 s se da por caído (DEAD_MS, como 1.9.181).
// Pendiente (ver README): canales `mega:` y `page:` sin enlace guardado, `sim:`, cabeceras (Referer) y volumen > 100 %.
var LivePlayer = (function () {
  var video = document.getElementById('liveVideo');
  var DEAD_MS = 20000, ALT_KEEP = 3 * 3600 * 1000;
  var shakaPlayer = null, usingShaka = false, token = 0, deadTimer = null, curFail = null, curTime = null;
  var hasNativeHls = !!video.canPlayType('application/vnd.apple.mpegurl') || !!video.canPlayType('application/x-mpegURL');

  if (window.shaka) { try { shaka.polyfill.installAll(); } catch (e) {} }
  var shakaOk = !!(window.shaka && shaka.Player.isBrowserSupported());

  function b64urlToHex(s) {
    s = String(s).replace(/-/g, '+').replace(/_/g, '/'); while (s.length % 4) s += '=';
    var bin = atob(s), out = '';
    for (var i = 0; i < bin.length; i++) { var h = bin.charCodeAt(i).toString(16); out += h.length < 2 ? '0' + h : h; }
    return out;
  }
  function hexish(s) { return /^[0-9a-f]{32}$/i.test(s) ? s.toLowerCase() : b64urlToHex(s); }

  // El principal y sus respaldos, en orden (Api.Channel.variants)
  function variants(ch) {
    var list = [{ url: ch.url, drm: ch.drm, headers: ch.headers }];
    (ch.backups || []).forEach(function (b) { if (b && b.url) list.push({ url: b.url, drm: b.drm || null, headers: b.headers || null }); });
    // page: con el m3u8 que dejó guardado otra app; mega:/sim:/page: sin guardado aún no se pueden en LG
    return list.map(function (v) {
      if (/^page:/.test(v.url)) return ch.resolved && v.url === ch.url ? { url: ch.resolved, drm: null, headers: v.headers } : null;
      if (/^(mega|sim):/.test(v.url)) return null;
      return v;
    }).filter(Boolean);
  }

  function altGet(id) {
    try { var m = JSON.parse(localStorage.getItem('liveAlt') || '{}'); var a = m[id]; return a && Date.now() - a.at < ALT_KEEP ? a.url : null; } catch (e) { return null; }
  }
  function altSet(id, url) {
    try { var m = JSON.parse(localStorage.getItem('liveAlt') || '{}'); m[id] = { url: url, at: Date.now() }; localStorage.setItem('liveAlt', JSON.stringify(m)); } catch (e) {}
  }

  function stopAll() {
    clearTimeout(deadTimer);
    video.onerror = null;
    if (shakaPlayer && usingShaka) { try { shakaPlayer.unload(); } catch (e) {} }
    if (!usingShaka) { try { video.removeAttribute('src'); video.load(); } catch (e) {} }
  }

  function useShaka(v) {
    if (!shakaOk) return false;
    if (/\.mpd(\?|$)/i.test(v.url) || v.drm) return true;
    return !hasNativeHls; // navegador de PC (pruebas): sin HLS propio
  }

  function loadOne(v, my, onFirst, onFail) {
    var shown = false;
    function first() {
      if (shown || my !== token) return; shown = true; clearTimeout(deadTimer); onFirst();
    }
    function fail(why) {
      if (shown || my !== token) return; shown = true; clearTimeout(deadTimer); video.removeEventListener('timeupdate', onTime); onFail(why);
    }
    curFail = fail;
    deadTimer = setTimeout(function () { fail('no se vio en 20 s'); }, DEAD_MS);
    if (curTime) video.removeEventListener('timeupdate', curTime);
    function onTime() { if (video.currentTime > 0) { video.removeEventListener('timeupdate', onTime); first(); } }
    curTime = onTime;
    video.addEventListener('timeupdate', onTime);

    if (useShaka(v)) {
      usingShaka = true;
      if (!shakaPlayer) {
        shakaPlayer = new shaka.Player(video);
        shakaPlayer.addEventListener('error', function (e) { if (usingShaka && curFail) curFail('shaka ' + (e.detail && e.detail.code)); });
      }
      var cfg = { drm: { clearKeys: {} }, streaming: { lowLatencyMode: false } };
      if (v.drm && v.drm.type === 'clearkey' && v.drm.keys) v.drm.keys.forEach(function (k) { cfg.drm.clearKeys[hexish(k.kid)] = hexish(k.k); });
      else if (v.drm && v.drm.license) cfg.drm.servers = v.drm.type === 'playready' ? { 'com.microsoft.playready': v.drm.license } : { 'com.widevine.alpha': v.drm.license };
      shakaPlayer.resetConfiguration(); shakaPlayer.configure(cfg);
      // Siempre la mejor calidad, fija (1.9.27): sin bajar de calidad por un titubeo
      shakaPlayer.configure({ abr: { enabled: false } });
      shakaPlayer.load(v.url).then(function () {
        var tracks = shakaPlayer.getVariantTracks().sort(function (a, b) { return (b.bandwidth || 0) - (a.bandwidth || 0); });
        if (tracks[0]) shakaPlayer.selectVariantTrack(tracks[0], true);
        video.play().catch(function () {});
      }).catch(function (e) { fail('shaka ' + (e && e.code)); });
    } else {
      usingShaka = false;
      video.onerror = function () { fail('video ' + (video.error && video.error.code)); };
      video.src = v.url;
      video.play().catch(function () {});
    }
  }

  // Reproduce el canal: prueba sus enlaces en orden (empezando por el que funcionó la última vez)
  function play(ch, cb) {
    var my = ++token;
    stopAll();
    var list = variants(ch), alt = altGet(ch.id);
    if (alt) list.sort(function (a, b) { return (b.url === alt) - (a.url === alt); });
    video.volume = Math.min(1, (ch.volume || 100) / 100);
    var i = 0;
    function next(why) {
      if (my !== token) return;
      if (i >= list.length) { cb.onDown && cb.onDown(why || 'sin enlaces'); return; }
      var v = list[i++];
      stopAll();
      loadOne(v, my, function () { altSet(ch.id, v.url); cb.onFirstFrame && cb.onFirstFrame(); }, next);
    }
    next();
  }

  function stop() { token++; stopAll(); }
  function pause() { try { video.pause(); } catch (e) {} }

  return { play: play, stop: stop, pause: pause, video: video, playable: function (ch) { return variants(ch).length > 0; } };
})();
