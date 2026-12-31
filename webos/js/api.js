// Cliente de la API (como tv/Api.kt): la clave y la base salen del config.js público de la web (se guardan en el
// equipo; si no hay internet se usa lo guardado o lo de abajo). La lista de canales se guarda en el equipo y se
// muestra al instante al abrir (como Api.liveSaved); la de internet la reemplaza al llegar.
// Consumo: 1 pedido a Pages (config.js) por apertura + 1 a la API (/v1/live), igual que la app de Android.
var Api = (function () {
  var WEB = 'https://tvchile.pages.dev';
  // Respaldo por si nunca se pudo leer config.js (la clave es pública: viaja en el config.js de la web)
  var base = localStorage.getItem('apiBase') || 'https://streambox-api.multi-source-api.workers.dev';
  var key = localStorage.getItem('apiKey') || 'oxO8MZ4y0oUvYy52gVITj0oqhwelBfNm';

  function get(url, ms) {
    return new Promise(function (ok, fail) {
      var x = new XMLHttpRequest();
      x.open('GET', url, true);
      x.timeout = ms || 15000;
      x.onload = function () { if (x.status >= 200 && x.status < 300) ok(x.responseText); else fail(new Error('HTTP ' + x.status)); };
      x.onerror = function () { fail(new Error('red')); };
      x.ontimeout = function () { fail(new Error('tiempo')); };
      x.send();
    });
  }

  /** Una respuesta por líneas JSON: [each] por cada una apenas llega; al final, la última. (Un JSON suelto también sirve.) */
  function lines(url, ms, each) {
    return new Promise(function (ok, fail) {
      var x = new XMLHttpRequest(), seen = 0, last = null;
      function eat(end) {
        var t = x.responseText || '', i;
        while ((i = t.indexOf('\n', seen)) >= 0 || (end && seen < t.length && (i = t.length))) {
          var l = t.slice(seen, i).trim(); seen = i + 1;
          if (!l) continue;
          try { last = JSON.parse(l); } catch (e) { continue; }
          try { each(last); } catch (e) {}
        }
      }
      x.open('GET', url, true); x.timeout = ms || 15000;
      x.onprogress = function () { if (x.status === 200) eat(false); };
      x.onload = function () { if (x.status >= 200 && x.status < 300) { eat(true); ok(last); } else fail(new Error('HTTP ' + x.status)); };
      x.onerror = function () { fail(new Error('red')); };
      x.ontimeout = function () { fail(new Error('tiempo')); };
      x.send();
    });
  }

  function url(path) {
    if (/^https?:/.test(path)) return path;
    return base.replace(/\/$/, '') + path + (key ? (path.indexOf('?') >= 0 ? '&' : '?') + 'key=' + encodeURIComponent(key) : '');
  }

  // Lee config.js de la web de fondo (no se espera: se sigue con lo guardado, como 1.9.113)
  var configDone = get(WEB + '/config.js', 8000).then(function (t) {
    var b = /API_BASE\s*=\s*"([^"]+)"/.exec(t), k = /API_KEY\s*=\s*"([^"]*)"/.exec(t);
    if (b) { base = b[1]; localStorage.setItem('apiBase', base); }
    if (k) { key = k[1]; localStorage.setItem('apiKey', key); }
  }).catch(function () {});

  function parseLive(text) {
    var d = JSON.parse(text), arr = d.channels || [], out = [];
    for (var i = 0; i < arr.length; i++) {
      var o = arr[i];
      if (!o || !o.url) continue;
      out.push({
        id: o.id, name: o.name || '', category: o.category || 'General', url: o.url,
        logo: o.logo || null,
        image: o.image ? url(o.image) : null,
        description: o.description || null,
        resolved: o.resolved || null,
        drm: o.drm || null,
        tvgId: o.tvgId || null,
        logoFlat: !!o.logoFlat,
        whiteLogo: o.whiteLogo ? url(o.whiteLogo) : null,
        whiteLogoSvg: o.whiteLogoSvg ? url(o.whiteLogoSvg) : null,
        whiteLogoScale: Math.max(25, Math.min(200, o.whiteLogoScale || 100)),
        loadBg: o.loadBg || null, // fondo de la carga sin imagen del programa (27-12): 'img', '#a,#b' o nada (gris)
        headers: o.headers || null,
        volume: Math.max(25, Math.min(300, o.volume || 100)),
        backups: o.backups && o.backups.length ? o.backups : null
      });
    }
    return out;
  }

  function liveSaved() {
    try { var t = localStorage.getItem('live_cache'); return t ? parseLive(t) : null; } catch (e) { return null; }
  }

  function live() {
    return configDone.then(function () { return get(url('/v1/live'), 12000); }).then(function (t) {
      var list = parseLive(t);
      try { localStorage.setItem('live_cache', t); } catch (e) {}
      return list;
    });
  }

  return { get: get, lines: lines, url: url, live: live, liveSaved: liveSaved, web: WEB, ready: configDone };
})();
