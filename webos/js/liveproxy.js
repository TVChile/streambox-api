// Proxies de respaldo para canales bloqueados por país (= tv/LiveProxy.kt, 1.9.359). Un canal de un dominio de la lista
// `hosts` (hoy dish.akamaized.net: Discovery/DGO) se arma una vez por cada proxy de la lista, y el sistema de respaldos
// de siempre prueba el 1.º y, si no parte, el siguiente (el que funcionó se recuerda 3 h, `liveAlt`). La lista vive en
// Pages (tvchile.pages.dev/proxies.json): cambiar o agregar un proxy no pide una versión nueva de la app.
// Si el canal ya viene con un proxy pegado delante (…workers.dev/https://dish…) se le saca y se le ponen los de la lista.
// Consumo: 0 Worker/D1; 1 pedido chico a Pages como mucho cada 12 h por TV (guardado en el equipo).
var LiveProxy = (function () {
  var REFRESH_MS = 12 * 3600 * 1000, PROXY_RE = /^https?:\/\/[^\/]+\/(https?:\/\/.+)$/;
  var proxies = ['https://broad-pond-27fe.kartinadaren.workers.dev/'], hosts = ['dish.akamaized.net'];

  function load(txt) {
    try {
      var o = JSON.parse(txt || ''), list = (o.proxies || []).map(function (s) { return String(s).trim(); })
        .filter(function (s) { return /^http/.test(s); });
      if (!list.length) return false;
      proxies = list;
      var h = (o.hosts || []).map(function (s) { return String(s).trim(); }).filter(Boolean);
      if (h.length) hosts = h;
      return true;
    } catch (e) { return false; }
  }
  load(localStorage.getItem('liveproxy_json'));
  if (Date.now() - (+localStorage.getItem('liveproxy_at') || 0) > REFRESH_MS) {
    setTimeout(function () {
      Api.get(Api.web + '/proxies.json', 8000).then(function (t) {
        if (load(t)) { try { localStorage.setItem('liveproxy_json', t); localStorage.setItem('liveproxy_at', String(Date.now())); } catch (e) {} }
      }).catch(function () {});
    }, 5000);
  }

  function strip(url) { var m = PROXY_RE.exec(url || ''); return m ? m[1] : url; }
  function needs(real) {
    var u = (real || '').toLowerCase();
    return hosts.some(function (h) { return h && u.indexOf(h.toLowerCase()) >= 0; });
  }
  // Una URL por proxy si el host está bloqueado; si no, la misma
  function expand(url) {
    var real = strip(url);
    if (!needs(real)) return [url];
    return proxies.map(function (p) { return p.replace(/\/+$/, '') + '/' + real; });
  }
  return { expand: expand, strip: strip, needs: needs, load: load };
})();
