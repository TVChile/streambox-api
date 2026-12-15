// Actualizar la app sola (1.9.0, pedidos del usuario 09-12: «que se baje automáticamente la ipk nueva y le aparezca el
// mensaje ya para actualizar», «súper simple para personas que no saben usar tecnología» y «quiero yo en el panel
// aprobar primero esa versión nueva; si no he aprobado ya 3 seguidas, que se envíe sola igual»).
// - Al abrir la app (y al volver a ella), como mucho 1 vez cada 6 h, pregunta a la API qué versión tocan
//   (`GET /v1/lgupdate`: la aprobada en /lg, o la más nueva si ya hay 3 sin aprobar).
// - Si es más nueva que esta, el servicio de la app la baja de fondo y comprueba que esté entera (`updDownload`).
// - Ya bajada, sale UN cuadro grande: «Hay una versión nueva» → «Actualizar ahora» (marcado) o «Más tarde».
//   Nunca encima de una película o serie: espera a que se cierre el reproductor. «Más tarde» vuelve a preguntar al día
//   siguiente. Al actualizar, la TV cierra la app sola (`updInstall`).
// Sin probar en una LG de verdad. Consumo: 1 petición a la API cada 6 h por TV; la .ipk (~0,7 MB) 1 vez por versión.
var Updater = (function () {
  var CHECK_MS = 6 * 3600 * 1000, LATER_MS = 20 * 3600 * 1000, FIRST_MS = 15000;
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

  // Revisa y, si hay versión nueva, la baja. manual: desde Configuración (avisa todo y pregunta aunque haya dicho «Más tarde»)
  function check(manual) {
    // Samsung (10-12): se baja el código nuevo de la app y se usa al reiniciarla (tizen/boot.js); solo desde Configuración
    if (window.TVPLAT && TVPLAT.tizen) { if (manual) checkSamsung(); return; }
    if (busy) { if (manual) App.toast('Ya se está revisando…', 2500); return; }
    if (!manual && Date.now() - num('updCheckAt') < CHECK_MS) return;
    busy = true; put('updCheckAt', Date.now());
    if (manual) App.toast('Buscando actualizaciones…', 4000);
    Api.ready.then(function () { return Api.get(Api.url('/v1/lgupdate'), 10000); }).then(function (t) {
      var v = JSON.parse(t);
      if (!v.version || !newer(v.version, Settings.version)) { busy = false; if (manual) App.toast('Ya tienes la última versión', 3500); return; }
      if (!onTv) { busy = false; if (manual) App.toast('Hay una versión nueva (' + v.version + '). Se instala sola en la TV.', 5000); return; }
      if (manual) App.toast('Bajando la versión ' + v.version + '…', 5000);
      luna('luna://tv.chile.service/updDownload', { url: v.url, size: v.size, sha256: v.sha256 }, function (r) {
        busy = false;
        if (!r.returnValue) { report('bajar', r.errorText, v.version); if (manual) App.toast('No se pudo bajar. Prueba de nuevo en un rato.', 4000); return; }
        ready = v;
        if (manual || num('updLaterAt') + LATER_MS < Date.now() || localStorage.getItem('updLaterV') !== v.version) offer();
      });
    }).catch(function () { busy = false; if (manual) App.toast('No se pudo revisar. Prueba de nuevo en un rato.', 3500); });
  }

  // Samsung: la TV no deja instalar un .wgt nuevo desde la app, pero sí cambiar el código de la app (boot.js lo guarda
  // y lo usa al reiniciar). Si la versión nueva cambió también librerías o el servicio (`pkg`), hay que reinstalar.
  // Consumo: 1 pedido chico a Pages (version.json) y, si hay versión nueva, code.json (~450 KB, ~120 KB comprimido).
  var SAMSUNG = 'https://tvchile.pages.dev/samsung/';
  function checkSamsung() {
    if (busy) { App.toast('Ya se está revisando…', 2500); return; }
    if (!window.TVBOOT) { App.toast('Esta versión se actualiza reinstalándola desde el celular (tvchile.pages.dev/samsung).', 6000); return; }
    busy = true; App.toast('Buscando actualizaciones…', 4000);
    Api.get(SAMSUNG + 'version.json?t=' + Date.now(), 10000).then(function (t) {
      var v = JSON.parse(t);
      if (!v.version || !TVBOOT.newer(v.version, Settings.version)) { busy = false; App.toast('Ya tienes la última versión', 3500); return; }
      if (v.pkg && v.pkg !== TVBOOT.pkg) {
        busy = false;
        App.toast('La versión ' + v.version + ' hay que instalarla desde el celular con TV Installer (tvchile.pages.dev/samsung).', 8000);
        return;
      }
      App.toast('Bajando la versión ' + v.version + '…', 6000);
      return Api.get(SAMSUNG + 'code.json?v=' + encodeURIComponent(v.version), 60000).then(function (t2) {
        var c = JSON.parse(t2);
        if (c.version !== v.version || c.pkg !== TVBOOT.pkg || !c.scripts || !c.body) throw new Error('código incompleto');
        TVBOOT.save(c);
        busy = false; ready = { version: c.version, samsung: true }; show();
      });
    }).catch(function (e) {
      busy = false; report('samsung', e && e.message, '');
      App.toast('No se pudo actualizar. Prueba de nuevo en un rato.', 4000);
    });
  }

  // 15-12 (pedido del usuario: «solicitarle que actualice la app desde el panel le envía el mensaje de actualizar»): el
  // panel /familias lo pidió (llega con el aviso de estado, presence.js). Se busca ya (sin esperar las 6 h) y, si hay
  // versión nueva, se baja y sale el cuadro aunque antes se haya dicho «Más tarde». Ya al día: no se muestra nada
  function fromPanel() {
    if (window.TVPLAT && TVPLAT.tizen) { if (window.TVBOOT) checkSamsung(); return; }
    if (ready) { offer(); return; }
    if (busy) return;
    busy = true; put('updCheckAt', Date.now());
    Api.ready.then(function () { return Api.get(Api.url('/v1/lgupdate'), 10000); }).then(function (t) {
      var v = JSON.parse(t);
      if (!v.version || !newer(v.version, Settings.version) || !onTv) { busy = false; return; }
      luna('luna://tv.chile.service/updDownload', { url: v.url, size: v.size, sha256: v.sha256 }, function (r) {
        busy = false;
        if (!r.returnValue) { report('bajar (pedido del panel)', r.errorText, v.version); return; }
        ready = v; offer();
      });
    }).catch(function () { busy = false; });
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
      if (state === 'ask') { put('updLaterAt', Date.now()); put('updLaterV', ready && ready.version); }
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

  setTimeout(function () { check(false); }, FIRST_MS);
  document.addEventListener('visibilitychange', function () { if (!document.hidden) { check(false); if (ready && !open()) offer(); } });
  // demo: solo para capturas (muestra el cuadro sin bajar nada)
  function demo(st) { ready = ready || { version: '0', size: 0, sha256: '' }; show(); if (st) { state = st; paint(); } }
  return { check: check, onTv: onTv, demo: demo, fromPanel: fromPanel };
})();
