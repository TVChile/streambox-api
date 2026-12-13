// Reportes de la app de TV (como TimingReport.kt, StallReport.kt y CrashLog.kt de Android). Pedido del usuario 13-12:
// «haz que LG entregue los mismos reportes» (la LG casi no mandaba nada: no se sabía qué fuentes funcionan ahí).
//
// - Report.add(k, ev): tiempos (`reproducir`, `ficha`, `busqueda`, `canal`, `catalogo`, `arranque`; y los que salen al
//   momento: `caido`, `actualizar`, un `reproducir` fallido). Se juntan y se mandan en paquetes a
//   POST /v1/diag?src=tiempos (como mucho 1 envío cada 3 min, o al juntar 25, o al dejar la app). Se leen en
//   /v1/diag?list=1 → tiempos y resumen (con `ui: "lg"`).
// - Report.stall(ev): trabadas viendo una película o serie → POST /v1/diag?src=pegada (como mucho 1 envío por minuto).
// - Errores de la app (window.onerror / promesas sin atender) → POST /v1/diag?src=cierre (como mucho 3 distintos por
//   apertura): en la LG no hay «cierres» como en Android, pero un error suelto puede dejar una pantalla sin responder.
//
// Consumo: lo mismo que Android: 1 petición al Worker + 1 lectura y 1 escritura de D1 por envío; sin usar la app, nada.
var Report = (function () {
  var MIN_GAP_MS = 3 * 60000, BATCH = 25, MAX_QUEUE = 60, STALL_GAP_MS = 60000;
  var queue = [], stalls = [], lastSent = 0, lastStall = 0, errors = {}, errorCount = 0;
  var bootAt = Date.now();

  function ui() { return (window.TVPLAT && TVPLAT.ui) || 'lg'; }
  function version() { return 'lg-' + ((window.Settings && Settings.version) || '?'); }
  function device() { return ((window.TVPLAT && TVPLAT.name) || 'LG webOS') + ' · ' + String(navigator.userAgent || '').slice(0, 80); }
  function url(src, extra) { return Api.url('/v1/diag?src=' + src + '&v=' + encodeURIComponent(version()) + (extra || '')); }

  function post(u, body, beacon) {
    try {
      var txt = JSON.stringify(body);
      // Al dejar la app el pedido normal se puede cortar: sendBeacon lo manda igual (la API lee el texto)
      if (beacon && navigator.sendBeacon && navigator.sendBeacon(u, txt)) return;
      var x = new XMLHttpRequest();
      x.open('POST', u, true);
      x.setRequestHeader('Content-Type', 'application/json');
      x.timeout = 8000;
      x.send(txt);
    } catch (e) {}
  }

  /** Un tiempo o un aviso. now: mandarlo ya (canal caído, actualizar, reproducir fallido). */
  function add(k, ev, now) {
    ev = ev || {};
    ev.k = k; ev.t = Date.now(); ev.ui = ui();
    if (!ev.red) ev.red = (window.Net && !Net.online()) ? 'sin red' : 'lg';
    if (window.Settings && Settings.version) ev.app = Settings.version;
    queue.push(ev);
    while (queue.length > MAX_QUEUE) queue.shift();
    if (now || queue.length >= BATCH || Date.now() - lastSent >= MIN_GAP_MS) flush();
  }

  function flush(beacon) {
    if (queue.length) {
      var items = queue; queue = []; lastSent = Date.now();
      post(url('tiempos'), { events: items, device: device() }, beacon);
    }
    if (stalls.length) sendStalls(beacon);
  }

  // ---------- trabadas ----------
  function summary(items) {
    var last = items[items.length - 1] || {};
    return items.length + ' trabada(s) · ' + (last.fuente || '?') + ' · ' + (last.host || '?') + (last.ms != null ? ' · ' + Math.round(last.ms / 1000) + ' s' : '');
  }
  function sendStalls(beacon) {
    var items = stalls; stalls = []; lastStall = Date.now();
    post(url('pegada', '&msg=' + encodeURIComponent(summary(items).slice(0, 280))), { events: items, device: device(), ui: ui() }, beacon);
  }
  function stall(ev) {
    ev.t = Date.now(); ev.ui = ui();
    stalls.push(ev);
    while (stalls.length > 30) stalls.shift();
    if (Date.now() - lastStall >= STALL_GAP_MS) sendStalls(false);
  }

  // ---------- errores de la app ----------
  function crash(msg, stack) {
    msg = String(msg || 'error').slice(0, 400);
    if (errors[msg] || errorCount >= 3) return;
    errors[msg] = 1; errorCount++;
    post(url('cierre'), {
      error: '[' + ui() + '] ' + msg, traza: String(stack || '').slice(0, 4000), version: version(), equipo: device(),
      pantalla: (window.App && App.section && App.section()) || null, minutos: Math.round((Date.now() - bootAt) / 60000),
    }, false);
  }
  window.addEventListener('error', function (e) {
    // Imágenes que no cargan y similares no son errores de la app (llegan sin mensaje)
    if (!e || !e.message) return;
    crash(e.message + (e.filename ? ' · ' + String(e.filename).split('/').pop() + ':' + e.lineno : ''), e.error && e.error.stack);
  });
  window.addEventListener('unhandledrejection', function (e) {
    var r = e && e.reason;
    // Fallas de red que alguien no atendió: no son errores de la app
    if (!r || /HTTP \d|timeout|tiempo|network|red|abort/i.test(String(r.message || r))) return;
    crash('promesa sin atender: ' + String(r.message || r), r.stack);
  });

  // ---------- arranque (StartupReport.kt): cuánto tardó la app en mostrar la primera pantalla, una vez por apertura ----------
  var shownOnce = false;
  function shown(pantalla) {
    if (shownOnce) return;
    shownOnce = true;
    var nav = 0;
    try { nav = (performance.timing && performance.timing.navigationStart) || 0; } catch (e) {}
    add('arranque', { primerCuadro: Date.now() - (nav || bootAt), pantalla: pantalla, frio: true });
  }

  // Al dejar la app (Home, cambiar de entrada) se manda lo juntado
  document.addEventListener('visibilitychange', function () { if (document.hidden) flush(true); });
  window.addEventListener('pagehide', function () { flush(true); });

  return { add: add, flush: flush, stall: stall, crash: crash, shown: shown, bootAt: bootAt };
})();
