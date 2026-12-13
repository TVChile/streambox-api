// Secciones de la app (como las pantallas de Android TV): En vivo (live.js), Catálogo (catalog.js), Búsqueda (search.js)
// la ficha (detail.js), el reproductor (vod.js) y Configuración (settings.js). En vivo es la base: las demás se ponen encima (fondo negro entero) y el canal queda en pausa
// (como LiveActivity.onStop); al volver, si pasó más de 1 min, el canal se vuelve a abrir al vivo (1.9.160).
// - El menú lateral es uno solo para todas (TvSidebar.kt): Búsqueda, En vivo, Catálogo y Configuración. En el Catálogo y
//   la Búsqueda se ve siempre (cerrado, solo íconos); la ficha va sin menú (1.9.221); En vivo, solo con la guía abierta.
// - Tocar la sección en la que ya se está vuelve a su comienzo (Catálogo: la 1.ª fila; Búsqueda: la «A»; 1.9.316).
// - El botón GUÍA del control abre la guía de En vivo desde cualquier sección (04-12).
// - Atrás: ficha → de donde se abrió; Catálogo → 1.ª fila y después la base; Búsqueda → la base.
// - La base (13-12, como TvSidebar.startAt de Android; pedidos del usuario: «es demasiado invasivo» abrir siempre En vivo y
//   «por defecto debe ser donde se dejó»): Configuración → «Al abrir la app»: «Donde lo dejé» (de fábrica: la última
//   sección principal que se vio, Catálogo o En vivo), «Catálogo» o «En vivo». La sección en que se está (Catálogo o En
//   vivo) es la base: Atrás desde las demás vuelve a ella y desde ella pide confirmar para salir; con «Donde lo dejé»,
//   pasar de una a la otra cambia la base. En vivo se apaga al dejarlo si no es la base.
var App = (function () {
  function pref(k) { try { return localStorage.getItem(k); } catch (e) { return null; } }
  function startAt() { return pref('startAt') || (pref('liveHome') === '1' ? 'live' : 'last'); }
  function opensLive() { var s = startAt(); return s === 'live' || (s === 'last' && pref('lastSection') === 'live'); }
  var base = opensLive() ? 'live' : 'catalog';
  function home() { return base; }
  function noteSection(name) {
    if (name !== 'live' && name !== 'catalog') return;
    try { if (localStorage.getItem('lastSection') !== name) localStorage.setItem('lastSection', name); } catch (e) {}
  }
  var section = base, screens = {}, stack = [];

  function toast(t, ms) {
    var el = document.getElementById('toast'); el.textContent = t; el.classList.remove('hidden');
    clearTimeout(el._t); el._t = setTimeout(function () { el.classList.add('hidden'); }, ms || 2000);
  }

  function register(name, s) { screens[name] = s; }

  // Cambia de sección. opts.guide: al volver a En vivo, con la guía abierta
  function go(name, opts) {
    opts = opts || {};
    if (name === section && name !== 'detail') { screens[name] && screens[name].home && screens[name].home(); return; }
    var from = section;
    // «Donde lo dejé»: pasar a la otra sección principal la hace la base (antes de leave: En vivo se apaga al dejarlo)
    if ((name === 'live' || name === 'catalog') && startAt() === 'last') base = name;
    noteSection(name);
    if (name === 'detail' || name === 'vod') stack.push(from);
    else stack = [];
    if (screens[from] && screens[from].leave) screens[from].leave(name);
    section = name;
    document.body.setAttribute('data-section', name);
    if (screens[name] && screens[name].enter) screens[name].enter(opts, from);
  }

  // Cerrar la ficha: vuelve a donde se abrió (otra ficha, el Catálogo o la Búsqueda).
  // Cerrar el reproductor: vuelve a la ficha (from = 'vod')
  function back() {
    var from = section, to = stack.pop() || 'catalog';
    if (screens[from] && screens[from].leave) screens[from].leave(to);
    section = to;
    noteSection(to);
    document.body.setAttribute('data-section', to);
    if (screens[to] && screens[to].resume) screens[to].resume(from);
  }

  // El menú lateral es de todas las secciones
  Sidebar.onAction(function (id) {
    if (id === section) { screens[id] && screens[id].home ? screens[id].home() : (screens[id] && screens[id].sideBack && screens[id].sideBack()); return; }
    go(id, { fromMenu: true });
  });

  // Atrás desde lo más arriba de una sección: a la base; en la base, «Presiona Atrás otra vez para salir»
  var exitAt = 0;
  function backHome() {
    var h = home();
    if (section !== h) { go(h); return; }
    if (Date.now() - exitAt < 2000) { exitApp(); return; }
    exitAt = Date.now(); toast('Presiona Atrás otra vez para salir');
  }
  function exitApp() {
    try { LivePlayer.stop(); } catch (e) {}
    try { if (window.webOS && webOS.platformBack) { webOS.platformBack(); return; } } catch (e) {}
    if (window.TVPLAT && TVPLAT.exit) { TVPLAT.exit(); return; } // Samsung
    window.close();
  }

  var K = { GUIDE: 458, RED: 403 };
  document.addEventListener('keydown', function (e) {
    if (section === 'live') return; // live.js tiene sus propias teclas
    var k = e.keyCode;
    if ((k === K.GUIDE || k === K.RED) && section !== 'vod') { e.preventDefault(); go('live', { guide: true }); return; }
    var s = screens[section];
    if (s && s.key && s.key(e)) e.preventDefault();
  });

  document.body.setAttribute('data-section', section);
  // Con el Catálogo de base, se abre al terminar de cargar todas las secciones
  document.addEventListener('DOMContentLoaded', function () {
    noteSection(section);
    if (section !== 'live' && screens[section] && screens[section].enter) screens[section].enter({}, '');
  });
  return { go: go, back: back, backHome: backHome, home: home, register: register, toast: toast, section: function () { return section; } };
})();

// Teclas del control, nombradas (las mismas en todas las secciones)
var KEY = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, OK: 13, BACK: 461, ESC: 27 };
function keyName(e) {
  var k = e.keyCode;
  if (k === KEY.LEFT) return 'left'; if (k === KEY.RIGHT) return 'right'; if (k === KEY.UP) return 'up'; if (k === KEY.DOWN) return 'down';
  if (k === KEY.OK) return 'ok'; if (k === KEY.BACK || k === KEY.ESC) return 'back';
  return '';
}
