// Adaptador para televisores Samsung (Tizen), 10-12, pedido del usuario: «haz un .wgt».
// La app de Samsung es LA MISMA de LG (webos/): este archivo se carga primero y hace que el resto funcione en Tizen:
//  - Pide a la TV las teclas del control que una app no recibe sola (números, CH+/CH−, Play/Pausa, Guía, Info, CC…).
//  - Traduce los códigos de tecla de Samsung a los de LG, que es lo que entiende el código de la app
//    (Atrás 10009 → 461, CH+ 427 → 33, CH− 428 → 34, Play/Pausa 10252 → 463 en En vivo, CC 10221 → 460).
//  - Enciende el servicio de la app (el mismo service.js de LG, que en Tizen corre como «servicio web»).
//  - Salir de la app y abrir el tráiler en YouTube a la manera de Tizen.
// En el PC (sin Tizen) no hace nada. Consumo: 0 peticiones.
(function () {
  window.TVPLAT = { ui: 'samsung', name: 'Samsung Tizen', tizen: typeof tizen !== 'undefined' };
  if (!window.TVPLAT.tizen) return;

  var KEYS = ['ChannelUp', 'ChannelDown', 'MediaPlay', 'MediaPause', 'MediaPlayPause', 'MediaRewind', 'MediaFastForward',
    'MediaStop', 'Guide', 'Info', 'Caption', 'ColorF0Red', 'Exit', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9'];
  var code = {};
  KEYS.forEach(function (n) {
    try { tizen.tvinputdevice.registerKey(n); } catch (e) {}
    try { code[n] = tizen.tvinputdevice.getKey(n).code; } catch (e) {}
  });
  function c(n, def) { return code[n] || def; }
  var BACK = 10009, EXIT = c('Exit', 10182), PLAYPAUSE = c('MediaPlayPause', 10252);

  function exit() { try { tizen.application.getCurrentApplication().exit(); } catch (e) {} }
  window.TVPLAT.exit = exit;

  // Código de Samsung → código de LG (el que usa la app)
  function map(k) {
    if (k === BACK) return 461;
    if (k === c('ChannelUp', 427)) return 33;
    if (k === c('ChannelDown', 428)) return 34;
    if (k === c('Caption', 10221)) return 460;
    if (k === c('Guide', 458)) return 458;
    if (k === c('Info', 457)) return 457;
    if (k === c('ColorF0Red', 403)) return 403;
    // En el reproductor de películas Play/Pausa ya es 10252; en En vivo es 463 (como en LG)
    if (k === PLAYPAUSE) return (window.App && App.section && App.section() === 'vod') ? 10252 : 463;
    return k;
  }

  window.addEventListener('keydown', function (e) {
    if (e.__tv) return; // ya traducida
    var k = e.keyCode;
    // Escribiendo con el teclado de Samsung (búsqueda por voz): las teclas son del teclado, no de la app
    if (voiceInput && document.activeElement === voiceInput) {
      e.stopImmediatePropagation();
      if (k === 65376 || k === 13) { e.preventDefault(); voiceDone(true); }       // Listo
      else if (k === 65385 || k === BACK) { e.preventDefault(); voiceDone(false); } // Cancelar / Atrás
      return;
    }
    if (k === EXIT) { e.preventDefault(); e.stopImmediatePropagation(); exit(); return; }
    var m = map(k);
    if (m === k) return;
    e.preventDefault(); e.stopImmediatePropagation();
    // Se vuelve a mandar la misma tecla con el código de LG (un Event simple deja poner keyCode en cualquier versión)
    var ev = document.createEvent('Event');
    ev.initEvent('keydown', true, true);
    ev.keyCode = m; ev.which = m; ev.__tv = true;
    (document.activeElement || document.body).dispatchEvent(ev);
  }, true);

  // Búsqueda por voz (10-12, el usuario: «la búsqueda por voz no funciona»). Una app web de Samsung 2017 no recibe el
  // micrófono directo: se abre el teclado de la TV sobre un campo de texto y ahí se dicta con el micrófono (o se escribe).
  // Lo que se va dictando pasa a la búsqueda; Listo cierra el teclado, Atrás/Cancelar lo cierra sin cambiar nada.
  var voiceInput = null, voiceCb = null, voiceStart = '';
  function voiceDone(ok) {
    var el = voiceInput, cb = voiceCb; if (!el) return;
    voiceInput = null; voiceCb = null;
    var t = String(el.value || '').trim();
    try { el.blur(); } catch (e) {}
    if (el.parentNode) el.parentNode.removeChild(el);
    if (cb) cb(ok ? t : voiceStart, true);
  }
  window.TVPLAT.voice = function (start, cb) {
    if (voiceInput) voiceDone(false);
    var el = document.createElement('input');
    el.type = 'text'; el.value = start || ''; el.setAttribute('autocomplete', 'off');
    el.style.cssText = 'position:absolute;left:120px;top:40px;width:600px;height:50px;font-size:26px;opacity:0.01;z-index:50;';
    el.addEventListener('input', function () { if (voiceCb) voiceCb(String(el.value || ''), false); });
    el.addEventListener('blur', function () { setTimeout(function () { if (voiceInput === el) voiceDone(true); }, 0); });
    document.body.appendChild(el);
    voiceInput = el; voiceCb = cb; voiceStart = start || '';
    setTimeout(function () { try { el.focus(); } catch (e) {} }, 0);
  };

  // Servicio de la app: se enciende y la app espera a que conteste en 127.0.0.1 (local.js)
  var SERVICE_ID = 'TvChileApp.Servicio';
  window.TVPLAT.startService = function (cb) {
    try {
      tizen.application.launchAppControl(
        new tizen.ApplicationControl('http://tizen.org/appcontrol/operation/service'), SERVICE_ID,
        function () { cb(true); }, function () { cb(false); });
    } catch (e) { cb(false); }
  };

  // Tráiler: la app de YouTube de Samsung
  window.TVPLAT.youtube = function (id, fail) {
    try {
      var data = [new tizen.ApplicationControlData('PAYLOAD', [JSON.stringify({ values: 'v=' + id })])];
      tizen.application.launchAppControl(
        new tizen.ApplicationControl('http://tizen.org/appcontrol/operation/view', null, null, null, data),
        '111299001912', function () {}, function () { fail(); });
    } catch (e) { fail(); }
  };

  // Al volver a la app desde otra (YouTube, menú de la TV) el video sigue como en LG: lo maneja visibilitychange
})();
