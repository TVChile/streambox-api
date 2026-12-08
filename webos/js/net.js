// ¿Hay internet? (NetWatch.kt 1.9.197) y aviso «Sin internet · Reconectando» (OfflineBadge.kt 1.9.354/1.9.355).
// Igual que en Android: lo dice el sistema de la TV (luna://com.palm.connectionmanager, como ConnectivityManager),
// 0 peticiones. En el PC (sin webOS) se usa navigator.onLine.
// - online(): «sin internet» solo si la TV no ve NINGUNA red conectada (prudente, como NetWatch.online).
// - onBack(fn): cada vez que vuelve una conexión (NetWatch.listen / onAvailable).
// - Aviso: sale si la falta dura 4 s seguidos; «sin internet» = ninguna red, o (si esta TV alguna vez comprobó internet:
//   seenValidated) ninguna con internet comprobado y la app no recibió nada en 20 s. Se va apenas vuelve.
var Net = (function () {
  var SHOW_DELAY_MS = 4000, RECHECK_MS = 15000, NET_GRACE_MS = 20000;
  var connected = navigator.onLine !== false, validated = null, lastResponseAt = Date.now();
  var backs = [], shown = false, pendingSince = 0, tick = null, luna = false;
  var seenValidated = localStorage.getItem('net_seenValidated') === '1';

  function now() { return Date.now(); }
  function online() { return connected; }

  function setState(conn, valid) {
    var was = connected;
    connected = conn;
    if (valid !== undefined) validated = valid;
    if (validated && !seenValidated) { seenValidated = true; try { localStorage.setItem('net_seenValidated', '1'); } catch (e) {} }
    if (conn && !was) backs.forEach(function (fn) { setTimeout(fn, 0); });
    evaluate();
  }

  // El sistema de la TV avisa cada cambio (suscripción)
  if (typeof PalmServiceBridge !== 'undefined') {
    try {
      var bridge = new PalmServiceBridge();
      bridge.onservicecallback = function (msg) {
        var r; try { r = JSON.parse(msg); } catch (e) { return; }
        if (!r || r.returnValue === false) return;
        luna = true;
        var w = r.wired || {}, f = r.wifi || {};
        var conn = r.isInternetConnectionAvailable === true || w.state === 'connected' || f.state === 'connected';
        var valid = r.isInternetConnectionAvailable === true || w.onInternet === 'yes' || f.onInternet === 'yes';
        setState(conn, valid);
      };
      bridge.call('luna://com.palm.connectionmanager/getStatus', JSON.stringify({ subscribe: true }));
      window.__netBridge = bridge; // que no lo borre el recolector
    } catch (e) {}
  }
  window.addEventListener('offline', function () { if (!luna) setState(false, false); });
  window.addEventListener('online', function () { if (!luna) setState(true, true); });

  // Con cada respuesta que llega por la red de la app: hay internet
  function gotResponse() { lastResponseAt = now(); if (shown) evaluate(); }

  function offlineNow() {
    if (!connected) return true;
    if (validated !== false || !seenValidated) return false;
    // Red conectada pero el sistema dice que no sale: solo si la app tampoco recibió nada hace rato
    return now() - lastResponseAt > NET_GRACE_MS;
  }

  function evaluate() {
    clearTimeout(tick);
    if (document.hidden) return;
    if (!offlineNow()) { pendingSince = 0; setShown(false); return; }
    if (shown) { tick = setTimeout(evaluate, RECHECK_MS); return; }
    if (!pendingSince) pendingSince = now();
    var left = SHOW_DELAY_MS - (now() - pendingSince);
    if (left <= 0) { setShown(true); tick = setTimeout(evaluate, RECHECK_MS); } else tick = setTimeout(evaluate, left);
  }
  document.addEventListener('visibilitychange', function () { if (document.hidden) { clearTimeout(tick); pendingSince = 0; } else evaluate(); });

  function setShown(v) {
    if (shown === v) return;
    shown = v;
    var b = document.getElementById('offlineBadge'); if (!b) return;
    b.classList.toggle('on', v);
  }

  setTimeout(evaluate, 0);
  return { online: online, onBack: function (fn) { backs.push(fn); }, gotResponse: gotResponse };
})();
