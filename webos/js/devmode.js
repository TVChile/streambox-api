// Renovar solo el modo desarrollador de la TV (1.1.1, pedido del usuario 08-12: «que la app no se desinstale al pasar
// el tiempo»). Las apps instaladas en modo desarrollador se borran cuando se acaba su sesión (hoy hasta 1000 h, antes
// 50 h). Una vez cada 7 días, 20 s después de abrir la app, se pide lo mismo que el comando oficial de LG
// `ares-launch com.palmdts.devmode -p extend=true`: la app «Developer Mode» aparece unos segundos y TV Chile vuelve
// sola (lo hace el servicio, que no se pausa). Si webOS no lo permite, no pasa nada y se vuelve a probar en 1 día.
// Sin probar todavía en una LG. Consumo (REGLA 1): 0 Worker/D1; lo único es lo que haga la app de LG con su servidor.
var DevMode = (function () {
  var EVERY_MS = 7 * 24 * 3600 * 1000, RETRY_MS = 24 * 3600 * 1000, WAIT_MS = 20000;
  function get(k) { return parseInt(localStorage.getItem(k) || '0', 10); }
  function set(k, v) { try { localStorage.setItem(k, String(v)); } catch (e) {} }
  function note(t) {
    var el = document.getElementById('toast'); if (!el) return;
    el.textContent = t; el.classList.remove('hidden'); clearTimeout(el._t);
    el._t = setTimeout(function () { el.classList.add('hidden'); }, 4000);
  }
  function luna(uri, params, cb) {
    try {
      var b = new PalmServiceBridge(), done = false;
      b.onservicecallback = function (msg) { if (done) return; done = true; var r = {}; try { r = JSON.parse(msg); } catch (e) {} cb(r); };
      b.call(uri, JSON.stringify(params || {}));
      setTimeout(function () { if (!done) { done = true; cb({ returnValue: false, errorText: 'sin respuesta' }); } }, 10000);
    } catch (e) { cb({ returnValue: false, errorText: String(e && e.message) }); }
  }
  function due() {
    var last = get('devExtendAt'), tried = get('devExtendTry'), now = Date.now();
    return now - last > EVERY_MS && now - tried > RETRY_MS;
  }
  // force: desde Configuración → «Renovar modo desarrollador» (al momento)
  function run(force) {
    if (document.hidden || (!force && !due())) return;
    if (force && typeof PalmServiceBridge === 'undefined') { note('Solo funciona en la TV LG'); return; }
    set('devExtendTry', Date.now());
    var ok = function (r) {
      if (r && r.returnValue) { set('devExtendAt', Date.now()); set('devExtendNote', 1); }
      else set('devExtendErr', (r && r.errorText) || 'error');
    };
    // Primero por el servicio (vuelve a abrir TV Chile solo); si no está, directo desde la página
    luna('luna://tv.chile.service/extendDev', {}, function (r) {
      if (r && r.returnValue) return ok(r);
      luna('luna://com.webos.applicationManager/launch', { id: 'com.palmdts.devmode', params: { extend: true } }, ok);
    });
  }
  // Al volver a TV Chile después de renovar: aviso corto
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden && get('devExtendNote')) { set('devExtendNote', 0); note('Se renovó el modo desarrollador de la TV'); }
  });
  if (typeof PalmServiceBridge !== 'undefined') setTimeout(run, WAIT_MS);
  return { run: run };
})();
