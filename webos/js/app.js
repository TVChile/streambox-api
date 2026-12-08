// Secciones de la app (como las pantallas de Android TV): En vivo (live.js), Catálogo (catalog.js), Búsqueda (search.js)
// y la ficha (detail.js). En vivo es la base: las demás se ponen encima (fondo negro entero) y el canal queda en pausa
// (como LiveActivity.onStop); al volver, si pasó más de 1 min, el canal se vuelve a abrir al vivo (1.9.160).
// - El menú lateral es uno solo para todas (TvSidebar.kt): Búsqueda, En vivo, Catálogo y Configuración. En el Catálogo y
//   la Búsqueda se ve siempre (cerrado, solo íconos); la ficha va sin menú (1.9.221); En vivo, solo con la guía abierta.
// - Tocar la sección en la que ya se está vuelve a su comienzo (Catálogo: la 1.ª fila; Búsqueda: la «A»; 1.9.316).
// - El botón GUÍA del control abre la guía de En vivo desde cualquier sección (04-12).
// - Atrás: ficha → de donde se abrió; Catálogo → 1.ª fila y después En vivo; Búsqueda → En vivo.
var App = (function () {
  var section = 'live', screens = {}, stack = [];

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
    document.body.setAttribute('data-section', to);
    if (screens[to] && screens[to].resume) screens[to].resume(from);
  }

  // El menú lateral es de todas las secciones
  Sidebar.onAction(function (id) {
    if (id === 'settings') { toast('Configuración llega en la próxima versión para LG', 2500); screens[section] && screens[section].sideBack && screens[section].sideBack(); return; }
    if (id === section) { screens[id] && screens[id].home ? screens[id].home() : (screens[id] && screens[id].sideBack && screens[id].sideBack()); return; }
    go(id, { fromMenu: true });
  });

  var K = { GUIDE: 458, RED: 403 };
  document.addEventListener('keydown', function (e) {
    if (section === 'live') return; // live.js tiene sus propias teclas
    var k = e.keyCode;
    if ((k === K.GUIDE || k === K.RED) && section !== 'vod') { e.preventDefault(); go('live', { guide: true }); return; }
    var s = screens[section];
    if (s && s.key && s.key(e)) e.preventDefault();
  });

  document.body.setAttribute('data-section', 'live');
  return { go: go, back: back, register: register, toast: toast, section: function () { return section; } };
})();

// Teclas del control, nombradas (las mismas en todas las secciones)
var KEY = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, OK: 13, BACK: 461, ESC: 27 };
function keyName(e) {
  var k = e.keyCode;
  if (k === KEY.LEFT) return 'left'; if (k === KEY.RIGHT) return 'right'; if (k === KEY.UP) return 'up'; if (k === KEY.DOWN) return 'down';
  if (k === KEY.OK) return 'ok'; if (k === KEY.BACK || k === KEY.ESC) return 'back';
  return '';
}
