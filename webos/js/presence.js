// 15-12 (pedido del usuario: «más control de los equipos en el panel familia, como una red social: conectado /
// desconectado (última conexión), pedirle que actualice la app desde el panel y saber su historial de canales y
// películas/series»; «saber qué equipos están conectados a qué familia y a qué perfil»). Igual que Android (Presence.kt):
// - con la app a la vista, cada 5 min (y 30 s después de empezar a ver otra cosa) avisa a la API (`POST /v1/fam`
//   `presence`) que está conectada, con qué perfil y qué se ve; al quedar atrás avisa que se desconectó;
// - lo que se vio 1 minuto o más (canal, película, capítulo) va al historial del equipo (cola en la TV si no hay internet);
// - la respuesta puede traer un pedido del panel («update»): se busca la versión nueva y sale el cuadro para actualizar.
// Consumo: con la app abierta 1 petición cada 5 min (+1 al cambiar lo que se ve, +1 al cerrar); cerrada, nada.
var Presence = (function () {
  var PING_MS = 5 * 60000, SAMPLE_MS = 15000, CHANGE_MS = 30000, MIN_LOG_MS = 60000;
  var cur = null, curAt = 0, curMs = 0, last = 0, sentKey = null, fg = false;
  var tick = 0, ping = 0, changed = 0, chain = Promise.resolve();
  function key(i) { return i ? i.k + '|' + (i.ep || '') : null; }
  function done() { try { return JSON.parse(localStorage.getItem('presence_done') || '[]'); } catch (e) { return []; } }
  function putDone(a) { try { localStorage.setItem('presence_done', JSON.stringify(a.slice(-60))); } catch (e) {} }
  function watching() {
    try {
      if (window.App && App.section() === 'vod') return window.Vod && Vod.watching ? Vod.watching() : null;
      if (window.App && App.section() === 'live') return window.LivePlayer && LivePlayer.watching ? LivePlayer.watching() : null;
    } catch (e) {}
    return null;
  }
  function profName() { try { var a = Fam.active(); return a ? a.name : ''; } catch (e) { return ''; } }
  function close() {
    var c = cur; cur = null;
    if (!c || curMs < MIN_LOG_MS) return;
    var o = { t: c.t, k: c.k, n: c.n, at: curAt, m: Math.max(1, Math.round(curMs / 60000)) };
    if (c.ep) o.ep = c.ep;
    var p = profName(); if (p) o.p = p;
    var a = done(); a.push(o); putDone(a);
  }
  function sample() {
    var now = Date.now(), w = watching();
    if (w && !w.n) w = null;
    if (key(w) === key(cur)) { if (cur) curMs += now - last; }
    else {
      close();
      cur = w; curAt = now; curMs = 0;
      if (fg) { clearTimeout(changed); changed = setTimeout(function () { if (fg && sentKey !== key(cur)) { send(true); restartPing(); } }, CHANGE_MS); }
    }
    last = now;
  }
  function restartPing() { clearTimeout(ping); ping = setTimeout(function () { sample(); send(true); restartPing(); }, PING_MS); }
  function send(on) {
    var c = cur, p = profName();
    var w = c ? { t: c.t, k: c.k, n: c.n, ep: c.ep || undefined, p: p || undefined, since: curAt } : null;
    sentKey = key(c);
    var ver = (window.Settings && Settings.version) || '';
    // De a uno y en orden: el de «desconectado» nunca se pierde detrás de otro
    chain = chain.then(function () {
      var d = done();
      return Fam.call('presence', { on: on, app: ver, w: w, p: p || undefined, done: d }).then(function (r) {
        putDone(done().slice(d.length)); // lo mandado se quita (lo que llegó mientras tanto queda)
        if (r && r.cmd && r.cmd.t === 'update' && window.Updater && Updater.fromPanel) Updater.fromPanel();
      });
    }).catch(function () {});
  }
  function start() {
    if (fg) return;
    fg = true; last = Date.now();
    clearInterval(tick); tick = setInterval(sample, SAMPLE_MS);
    clearTimeout(ping); ping = setTimeout(function () { sample(); send(true); restartPing(); }, 3000);
  }
  function stop() {
    if (!fg) return;
    sample(); close();
    fg = false;
    clearInterval(tick); clearTimeout(ping); clearTimeout(changed);
    send(false);
  }
  document.addEventListener('visibilitychange', function () { if (document.hidden) stop(); else start(); });
  window.addEventListener('pagehide', stop);
  setTimeout(function () { if (!document.hidden) start(); }, 1000);
  return { sample: sample, state: function () { return { cur: cur, ms: curMs }; } };
})();
