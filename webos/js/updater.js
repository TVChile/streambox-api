// Actualizar la app sola.
// 1.11.56 (19-12, pedido del usuario: «que todos se actualicen solos, sin molestar al usuario, sin que se dé cuenta
// incluso, mejor sería sin abrir la app» y «en LG sin la aprobación»): EN SILENCIO y sin aprobar.
// - LG: al abrir la app (y al volver a ella), como mucho 1 vez cada 6 h, pregunta a la API cuál es la versión más nueva
//   (`GET /v1/lgupdate`). Si es más nueva que esta, el servicio de la app la baja de fondo y comprueba que esté entera
//   (`updDownload`). Sin ningún aviso: cuando la app queda ATRÁS (Home, otra entrada, apagar la TV, salir con Atrás)
//   el servicio la instala pasados 90 s (`updLeft`); si la app vuelve antes, se cancela (`updBack`). La próxima vez que
//   se abre, ya es la nueva. Nunca en medio de un canal o una película (la app está a la vista).
//   Si la instalación falla 3 veces con una versión, se deja de intentar en silencio (queda Configuración → «Buscar
//   actualizaciones», que sí pregunta). Cada falla va al registro (/v1/diag, «actualizar»).
// - Samsung: se baja el código nuevo de fondo y se usa la próxima vez que la app arranca, o al volver a ella tras
//   30 min o más fuera (tizen/boot.js), sin avisos. Si la versión nueva cambió librerías o el servicio, hay que
//   reinstalar desde el computador (no se avisa en la TV: se ve en el panel /familias).
// - Configuración → «Buscar actualizaciones» sigue preguntando (lo pidió la persona).
// Historia: 1.9.0 (09-12) cuadro «Hay una versión nueva · Actualizar ahora / Más tarde» con aprobación en /lg.
// Sin probar en una LG de verdad. Consumo: 1 petición a la API cada 6 h por TV; la .ipk (~0,8 MB) 1 vez por versión.
var Updater = (function () {
  var CHECK_MS = 6 * 3600 * 1000, FIRST_MS = 15000;
  var onTv = typeof PalmServiceBridge !== 'undefined';
  var ready = null, box = null, focus = 0, state = 'ask', waitTimer = 0, busy = false;
  function num(k) { return parseInt(localStorage.getItem(k) || '0', 10); }
  function put(k, v) { try { localStorage.setItem(k, String(v)); } catch (e) {} }
  function newer(a, b) {
    var x = String(a).split('.'), y = String(b).split('.');
    for (var i = 0; i < Math.max(x.length, y.length); i++) { var d = (parseInt(x[i], 10) || 0) - (parseInt(y[i], 10) || 0); if (d) return d > 0; }
    return false;
  }
  function luna(uri, params, cb, ms) {
    try {
      var b = new PalmServiceBridge(), done = false;
      b.onservicecallback = function (msg) { if (done) return; done = true; var r = {}; try { r = JSON.parse(msg); } catch (e) {} cb(r); };
      b.call(uri, JSON.stringify(params || {}));
      setTimeout(function () { if (!done) { done = true; cb({ returnValue: false, errorText: 'sin respuesta' }); } }, ms || 90000);
    } catch (e) { cb({ returnValue: false, errorText: String(e && e.message) }); }
  }

  // 09-12: cada falla al bajar o instalar va al registro (/v1/diag?list=1 → tiempos, k «actualizar», ui «lg»), con el
  // error exacto de la TV. Consumo: 1 petición por falla.
  function report(paso, err, v) {
    try {
      Report.add('actualizar', { paso: paso, nueva: v || '',
        error: String(err || '').slice(0, 600) }, true);
    } catch (e) {}
  }

  // Baja la .ipk con el navegador de la app y se la pasa al servicio en pedazos de 150 KB (el servicio la comprueba)
  function viaBrowser(v, cb) {
    var x = new XMLHttpRequest();
    x.open('GET', v.url, true); x.responseType = 'arraybuffer'; x.timeout = 120000;
    x.onerror = function () { cb({ returnValue: false, errorText: 'red' }); };
    x.ontimeout = function () { cb({ returnValue: false, errorText: 'tiempo' }); };
    x.onload = function () {
      if (x.status !== 200 || !x.response) return cb({ returnValue: false, errorText: 'HTTP ' + x.status });
      var b = new Uint8Array(x.response), STEP = 150000, i = 0;
      if (b.length !== v.size) return cb({ returnValue: false, errorText: 'no calza (se está publicando)' });
      (function next() {
        var part = b.subarray(i * STEP, (i + 1) * STEP), s = '';
        for (var k = 0; k < part.length; k += 8192) s += String.fromCharCode.apply(null, part.subarray(k, k + 8192));
        var last = (i + 1) * STEP >= b.length;
        luna('luna://tv.chile.service/updPut', { i: i, last: last, size: v.size, sha256: v.sha256, data: btoa(s) }, function (r) {
          if (!r.returnValue || last) return cb(r);
          i++; next();
        }, 20000);
      })();
    };
    try { x.send(); } catch (e) { cb({ returnValue: false, errorText: String(e && e.message) }); }
  }

  // Revisa y, si hay versión nueva, la baja. manual: desde Configuración (avisa todo y pregunta aunque haya dicho «Más tarde»)
  function check(manual, force) {
    // Samsung: el código nuevo de la app se baja solo y se usa al reiniciarla (tizen/boot.js)
    if (window.TVPLAT && TVPLAT.tizen) { checkSamsung(manual, force); return; }
    if (busy) { if (manual) App.toast('Ya se está revisando…', 2500); return; }
    if (!manual && !force && Date.now() - num('updCheckAt') < CHECK_MS) return;
    busy = true; put('updCheckAt', Date.now());
    if (manual) App.toast('Buscando actualizaciones…', 4000);
    Api.ready.then(function () { return Api.get(Api.url('/v1/lgupdate'), 10000); }).then(function (t) {
      var v = JSON.parse(t);
      if (!v.version || !newer(v.version, Settings.version)) { busy = false; if (manual) App.toast('Ya tienes la última versión', 3500); return; }
      if (!onTv) { busy = false; if (manual) App.toast('Hay una versión nueva (' + v.version + '). Se instala sola en la TV.', 5000); return; }
      if (manual) App.toast('Bajando la versión ' + v.version + '…', 5000);
      luna('luna://tv.chile.service/updDownload', { url: v.url, size: v.size, sha256: v.sha256 }, function (r) {
        // 29-12: el servicio no pudo (reporte «EPROTO»): la baja la propia app y se la entrega al servicio
        if (r.returnValue) return got(r);
        viaBrowser(v, function (r2) { got(r2.returnValue ? r2 : { returnValue: false, errorText: 'servicio: ' + r.errorText + ' | app: ' + r2.errorText }); });
      });
      function got(r) {
        busy = false;
        if (!r.returnValue) { report('bajar', r.errorText, v.version); if (manual) App.toast('No se pudo bajar. Prueba de nuevo en un rato.', 4000); return; }
        ready = v;
        if (manual) offer(); else arm();
      }
    }).catch(function () { busy = false; if (manual) App.toast('No se pudo revisar. Prueba de nuevo en un rato.', 3500); });
  }

  // Samsung: la TV no deja instalar un .wgt nuevo desde la app, pero sí cambiar el código de la app (boot.js lo guarda
  // y lo usa al reiniciar). Si la versión nueva cambió también librerías o el servicio (`pkg`), hay que reinstalar.
  // Consumo: 1 pedido chico a Pages (version.json) y, si hay versión nueva, code.json (~450 KB, ~120 KB comprimido).
  var SAMSUNG = 'https://tvchile.pages.dev/samsung/';
  function checkSamsung(manual, force) {
    if (busy) { if (manual) App.toast('Ya se está revisando…', 2500); return; }
    if (!window.TVBOOT) { if (manual) App.toast('Esta versión se actualiza reinstalándola desde el celular (tvchile.pages.dev/samsung).', 6000); return; }
    if (!manual && !force && Date.now() - num('updCheckAt') < CHECK_MS) return;
    busy = true; put('updCheckAt', Date.now());
    if (manual) App.toast('Buscando actualizaciones…', 4000);
    Api.get(SAMSUNG + 'version.json?t=' + Date.now(), 10000).then(function (t) {
      var v = JSON.parse(t);
      if (!v.version || !TVBOOT.newer(v.version, TVBOOT.version)) { busy = false; if (manual) App.toast('Ya tienes la última versión', 3500); return; }
      if (!manual && localStorage.getItem('tvcodeV') === v.version) { busy = false; ready = { version: v.version, samsung: true }; return; } // ya bajada
      if (v.pkg && v.pkg !== TVBOOT.pkg) {
        busy = false;
        if (manual) App.toast('La versión ' + v.version + ' hay que instalarla desde el celular con TV Installer (tvchile.pages.dev/samsung).', 8000);
        return;
      }
      if (manual) App.toast('Bajando la versión ' + v.version + '…', 6000);
      return Api.get(SAMSUNG + 'code.json?v=' + encodeURIComponent(v.version), 60000).then(function (t2) {
        var c = JSON.parse(t2);
        if (c.version !== v.version || c.pkg !== TVBOOT.pkg || !c.scripts || !c.body) throw new Error('código incompleto');
        TVBOOT.save(c); put('tvcodeV', c.version);
        busy = false; ready = { version: c.version, samsung: true };
        if (manual) show(); // en silencio: se usa al volver a abrir la app (o al volver a ella tras 30 min fuera)
      });
    }).catch(function (e) {
      busy = false; report('samsung', e && e.message, '');
      if (manual) App.toast('No se pudo actualizar. Prueba de nuevo en un rato.', 4000);
    });
  }

  // 15-12 (pedido del usuario: «solicitarle que actualice la app desde el panel le envía el mensaje de actualizar»): el
  // panel /familias lo pidió (llega con el aviso de estado, presence.js). Se busca ya (sin esperar las 6 h) y, si hay
  // versión nueva, se baja y sale el cuadro aunque antes se haya dicho «Más tarde». Ya al día: no se muestra nada
  // 1.11.56: en silencio (se busca ya, sin esperar las 6 h; se instala al dejar la app)
  function fromPanel() {
    if (window.TVPLAT && TVPLAT.tizen) { checkSamsung(false, true); return; }
    if (ready) { arm(); return; }
    check(false, true);
  }

  // ---- En silencio (1.11.56) ----
  // La versión nueva ya está bajada: se instala cuando la app quede atrás. Si ya falló 3 veces, no más en silencio
  function canSilent() {
    return onTv && ready && !ready.samsung && !(localStorage.getItem('updFailV') === ready.version && num('updFails') >= 3);
  }
  function arm() { if (document.hidden) left(); }
  function left() {
    if (!canSilent()) return;
    luna('luna://tv.chile.service/updLeft', { size: ready.size, sha256: ready.sha256, version: ready.version, delayMs: 90000 }, function (r) {
      if (!r.returnValue) report('armar', r.errorText, ready && ready.version);
    }, 10000);
  }
  function back() { if (onTv && ready && !ready.samsung) luna('luna://tv.chile.service/updBack', {}, function () {}, 10000); }
  // Al abrir: ¿falló la instalación en silencio la vez anterior? (lo dejó anotado el servicio)
  function lastFail() {
    if (!onTv) return;
    luna('luna://tv.chile.service/updStatus', {}, function (r) {
      var e = r && r.error;
      if (!e || !e.error) return;
      report('instalar en silencio (' + (e.why || '') + ')', e.error, e.v);
      if (localStorage.getItem('updFailV') === e.v) put('updFails', num('updFails') + 1);
      else { put('updFailV', e.v); put('updFails', 1); }
    }, 10000);
  }

  // El cuadro: nunca sobre una película o serie
  function offer() {
    clearTimeout(waitTimer);
    if (!ready) return;
    if (App.section() === 'vod' || document.hidden) { waitTimer = setTimeout(offer, 30000); return; }
    show();
  }
  function show() {
    if (!box) {
      box = document.createElement('div'); box.id = 'updBox';
      document.getElementById('stage').appendChild(box);
      box.addEventListener('click', function (e) {
        var b = e.target.closest && e.target.closest('.updBtn');
        if (b) act(+b.getAttribute('data-i'));
      });
    }
    state = 'ask'; focus = 0; paint();
    box.style.display = 'flex';
  }
  function paint() {
    var t, p, btns;
    if (state === 'ask' && ready && ready.samsung) { t = 'Versión ' + ready.version + ' lista'; p = 'Se usa al reiniciar la app.<br>Aprieta <b>OK</b> para reiniciarla ahora.'; btns = ['Reiniciar ahora', 'Más tarde']; }
    else if (state === 'ask') { t = 'Hay una versión nueva'; p = 'Mejora la app. Tarda menos de un minuto.<br>Aprieta <b>OK</b> para actualizar.'; btns = ['Actualizar ahora', 'Más tarde']; }
    else if (state === 'work') { t = 'Actualizando…'; p = 'No apagues la TV.<br>La app se cerrará sola cuando termine.<br>Después, ábrela de nuevo.'; btns = []; }
    else { t = 'No se pudo actualizar'; p = 'No pasa nada: la app sigue funcionando.<br>Se volverá a intentar más tarde.'; btns = ['Cerrar']; }
    box.innerHTML = '<div class="updCard"><div class="updTitle">' + t + '</div><div class="updText">' + p + '</div><div class="updBtns">' +
      btns.map(function (b, i) { return '<div class="updBtn' + (i === focus ? ' focus' : '') + '" data-i="' + i + '">' + b + '</div>'; }).join('') + '</div></div>';
  }
  function hide() { if (box) box.style.display = 'none'; state = 'ask'; }
  function open() { return !!box && box.style.display === 'flex'; }
  function act(i) {
    if (state === 'work') return;
    if (state === 'fail' || i === 1) {
      hide(); return;
    }
    if (ready && ready.samsung) { TVBOOT.reload(); return; }
    state = 'work'; paint();
    luna('luna://tv.chile.service/updInstall', { size: ready.size, sha256: ready.sha256 }, function (r) {
      if (r.returnValue) return; // webOS cierra la app al terminar
      report('instalar', r.errorText, ready && ready.version);
      state = 'fail'; focus = 0; paint();
    });
  }

  // Mientras el cuadro está abierto se queda con todas las teclas del control
  window.addEventListener('keydown', function (e) {
    if (!open()) return;
    e.preventDefault(); e.stopPropagation();
    var k = keyName(e);
    if (state !== 'ask') { if (k === 'ok' || k === 'back') act(0); return; }
    if (k === 'left' || k === 'up') focus = 0;
    else if (k === 'right' || k === 'down') focus = 1;
    else if (k === 'ok') return act(focus);
    else if (k === 'back') return act(1);
    paint();
  }, true);

  setTimeout(function () { lastFail(); check(false); }, FIRST_MS);
  // Samsung: con código nuevo ya guardado, al volver a la app tras 30 min o más fuera se reinicia con él (se ve como
  // abrirla de nuevo; la TV casi nunca la cierra del todo)
  var hiddenAt = 0;
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { hiddenAt = Date.now(); left(); return; }
    if (ready && ready.samsung && hiddenAt && Date.now() - hiddenAt >= 30 * 60 * 1000 && window.TVBOOT) { TVBOOT.reload(); return; }
    back(); check(false);
  });
  // demo: solo para capturas (muestra el cuadro sin bajar nada)
  function demo(st) { ready = ready || { version: '0', size: 0, sha256: '' }; show(); if (st) { state = st; paint(); } }
  return { check: check, onTv: onTv, demo: demo, fromPanel: fromPanel };
})();
