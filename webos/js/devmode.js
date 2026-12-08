// Mantener vivo el modo desarrollador de la TV, TODO EN SEGUNDO PLANO (1.4.1, pedido del usuario 08-12: «abrir la app
// Developer Mode es muy invasivo, lo van a ocupar adultos mayores»). Las apps instaladas en modo desarrollador se
// borran cuando se acaba su sesión (hasta 1000 h). Antes (1.1.1) se abría la app Developer Mode en pantalla: ya no.
// Ahora el servicio de la app (`devRenew`) le pide la renovación a LG por dentro, sin mostrar nada; se intenta como
// mucho 1 vez al día, 20 s después de abrir la app. Nunca sale un aviso solo: lo que quede se ve en Configuración →
// Actualizaciones → «Modo desarrollador» (ahí también se puede renovar a mano).
// Sin probar en una LG de verdad. Consumo: 0 Worker/D1; 1–2 pedidos a developer.lge.com al día como mucho.
var DevMode = (function () {
  var DAY_MS = 24 * 3600 * 1000, WAIT_MS = 20000, busy = false;
  function get(k) { return parseInt(localStorage.getItem(k) || '0', 10); }
  function set(k, v) { try { localStorage.setItem(k, String(v)); } catch (e) {} }
  var onTv = typeof PalmServiceBridge !== 'undefined';
  function luna(uri, params, cb) {
    try {
      var b = new PalmServiceBridge(), done = false;
      b.onservicecallback = function (msg) { if (done) return; done = true; var r = {}; try { r = JSON.parse(msg); } catch (e) {} cb(r); };
      b.call(uri, JSON.stringify(params || {}));
      setTimeout(function () { if (!done) { done = true; cb({ returnValue: false, errorText: 'sin respuesta' }); } }, 40000);
    } catch (e) { cb({ returnValue: false, errorText: String(e && e.message) }); }
  }
  function keep(r) { if (r && r.remainMin >= 0) { set('devRemainMin', r.remainMin); set('devRemainAt', Date.now()); } }

  // Renueva en silencio. cb({ ok, remainMin, errorText })
  function renew(cb) {
    if (!onTv) { cb && cb({ ok: false, errorText: 'Solo funciona en la TV LG' }); return; }
    if (busy) return; busy = true;
    set('devExtendTry', Date.now());
    luna('luna://tv.chile.service/devRenew', {}, function (r) {
      busy = false;
      keep(r);
      if (r && r.returnValue) set('devExtendAt', Date.now()); else set('devExtendErr', (r && r.errorText) || 'error');
      cb && cb({ ok: !!(r && r.returnValue), remainMin: r && r.remainMin, errorText: r && r.errorText });
    });
  }

  // Lo que queda, como texto: «Quedan 41 días» (lo último que se supo, menos lo que pasó desde entonces)
  function remainText() {
    var m = get('devRemainMin'), at = get('devRemainAt');
    if (!at || m <= 0) return '';
    var left = m - Math.floor((Date.now() - at) / 60000);
    if (left <= 0) return 'Vencido';
    var d = Math.floor(left / 1440);
    return d >= 1 ? 'Quedan ' + d + (d === 1 ? ' día' : ' días') : 'Quedan ' + Math.max(1, Math.floor(left / 60)) + ' h';
  }

  // Al abrir la app: como mucho 1 intento al día, sin avisos
  function auto() { if (!document.hidden && Date.now() - get('devExtendTry') > DAY_MS) renew(null); }
  if (onTv) setTimeout(auto, WAIT_MS);
  return { renew: renew, remainText: remainText, onTv: onTv };
})();
