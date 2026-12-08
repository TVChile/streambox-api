// Guía de programación (como tv/Epg.kt): /epg/index.json + /epg/<id>.json de Pages (0 Worker/D1). Se baja al abrir y
// cada 1 h; el navegador de la TV la revalida con su huella (ETag → 304 sin cuerpo). Lo bajado se guarda en el equipo
// para mostrarlo al instante la próxima vez. La parrilla es SEMANAL (día 1 = lunes … 7 = domingo, hora del canal).
var Epg = (function () {
  var chans = [], loadedAt = 0, refreshing = false;
  var matchCache = {};

  function mins(s) { var i = s.indexOf(':'); return i < 0 ? 0 : (parseInt(s.slice(0, i), 10) || 0) * 60 + (parseInt(s.slice(i + 1), 10) || 0); }

  function build(id, tz, tvgIds, urlHas, grid) {
    var flat = [];
    for (var d = 1; d <= 7; d++) {
      var a = grid[String(d)] || [];
      for (var i = 0; i < a.length; i++) {
        var p = a[i]; if (!p || !p.start) continue;
        flat.push({ at: (d - 1) * 1440 + mins(p.start), p: { start: p.start, stop: p.stop || '', title: p.title || '', image: p.image || null, desc: p.desc || null } });
      }
    }
    flat.sort(function (x, y) { return x.at - y.at; });
    return { id: id, tz: tz, tvgIds: tvgIds, urlHas: urlHas, starts: flat.map(function (f) { return f.at; }), progs: flat.map(function (f) { return f.p; }) };
  }

  function fromSaved(saved) {
    var out = [], arr = (saved.index && saved.index.channels) || [];
    for (var i = 0; i < arr.length; i++) {
      var o = arr[i], f = saved.files[o.id];
      if (!f || !f.grid) continue;
      out.push(build(o.id, o.tz || 'America/Santiago', (o.tvgId || []).map(function (s) { return String(s).toLowerCase(); }), o.urlHas || [], f.grid));
    }
    return out;
  }

  // Guardada en el equipo (solo lo necesario: la parrilla de cada canal)
  try { var s = localStorage.getItem('epg_cache'); if (s) { chans = fromSaved(JSON.parse(s)); loadedAt = parseInt(localStorage.getItem('epg_at') || '0', 10); } } catch (e) { chans = []; }

  function download() {
    var b = Api.web + '/epg';
    return Api.get(b + '/index.json', 15000).then(function (t) {
      var index = JSON.parse(t), arr = index.channels || [], files = {}, i = 0;
      // De a 6 a la vez (como la app de Android)
      function worker() {
        if (i >= arr.length) return Promise.resolve();
        var o = arr[i++];
        return Api.get(b + '/' + (o.url || o.id + '.json'), 15000).then(function (txt) {
          var j = JSON.parse(txt); files[o.id] = { grid: j.grid || {} };
        }).catch(function () {}).then(worker);
      }
      var ws = []; for (var k = 0; k < 6; k++) ws.push(worker());
      return Promise.all(ws).then(function () {
        var saved = { index: { channels: arr.map(function (o) { return { id: o.id, tz: o.tz, tvgId: o.tvgId, urlHas: o.urlHas }; }) }, files: files };
        try { localStorage.setItem('epg_cache', JSON.stringify(saved)); localStorage.setItem('epg_at', String(Date.now())); } catch (e) {}
        return fromSaved(saved);
      });
    });
  }

  // onReady se llama cada vez que cambia la guía (primero la guardada, después la bajada)
  function ensure(onReady) {
    if (refreshing) return;
    if (loadedAt && Date.now() - loadedAt < 3600 * 1000 && chans.length) return;
    refreshing = true;
    download().then(function (list) {
      if (list.length) { chans = list; loadedAt = Date.now(); matchCache = {}; onReady && onReady(); }
    }).catch(function () {}).then(function () { refreshing = false; });
  }

  function matchFor(ch) {
    var tvg = ch.tvgId ? String(ch.tvgId).toLowerCase() : null;
    var k = (tvg || '') + '\u0000' + ch.url;
    if (k in matchCache) return matchCache[k];
    var found = null;
    for (var i = 0; i < chans.length && !found; i++) {
      var c = chans[i];
      if (tvg && c.tvgIds.indexOf(tvg) >= 0) found = c;
      else for (var j = 0; j < c.urlHas.length; j++) if (ch.url.indexOf(c.urlHas[j]) >= 0) { found = c; break; }
    }
    matchCache[k] = found;
    return found;
  }

  // Minuto de la semana (lunes 00:00 = 0) en la zona horaria del canal
  var fmtCache = {};
  function nowMow(tz) {
    var d = new Date();
    try {
      var f = fmtCache[tz] || (fmtCache[tz] = new Intl.DateTimeFormat('en-US', { timeZone: tz, weekday: 'short', hour: '2-digit', minute: '2-digit', hour12: false }));
      var parts = f.formatToParts ? f.formatToParts(d) : null, wd = '', h = 0, m = 0;
      if (parts) {
        for (var i = 0; i < parts.length; i++) {
          if (parts[i].type === 'weekday') wd = parts[i].value;
          if (parts[i].type === 'hour') h = parseInt(parts[i].value, 10) % 24;
          if (parts[i].type === 'minute') m = parseInt(parts[i].value, 10);
        }
        var iso = { Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6, Sun: 7 }[wd];
        if (iso) return (iso - 1) * 1440 + h * 60 + m;
      }
    } catch (e) {}
    var iso2 = ((d.getDay() + 6) % 7) + 1;
    return (iso2 - 1) * 1440 + d.getHours() * 60 + d.getMinutes();
  }

  // { now, next, progress } o null si el canal no tiene guía
  function slotFor(ch) {
    var c = matchFor(ch); if (!c) return null;
    var n = c.starts.length; if (!n) return null;
    var mow = nowMow(c.tz), lo = 0, hi = n - 1, idx = -1;
    while (lo <= hi) { var m = (lo + hi) >> 1; if (c.starts[m] <= mow) { idx = m; lo = m + 1; } else hi = m - 1; }
    if (idx === -1) idx = n - 1;
    var a = c.starts[idx], b = c.starts[(idx + 1) % n];
    var dur = (((b - a) % 10080) + 10080) % 10080, el = (((mow - a) % 10080) + 10080) % 10080;
    return { now: c.progs[idx], next: c.progs[(idx + 1) % n], progress: dur > 0 ? Math.max(0, Math.min(1, el / dur)) : 0 };
  }

  return { ensure: ensure, slotFor: slotFor, ready: function () { return chans.length > 0; } };
})();
