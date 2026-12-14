// Menú lateral (como tv/TvSidebar.kt): Búsqueda, En vivo, Catálogo y Configuración, con los mismos íconos.
// Cerrado mide 72 dp (solo íconos); al entrar con la izquierda se abre con los nombres y la píldora blanca en la
// sección enfocada (sin animación de la píldora, pedido del usuario 04-12). La activa va en celeste #3AA9F2.
// La sección activa la marca app.js (setActive) al cambiar de sección.
var Sidebar = (function () {
  var ICONS = {
    search: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M10.5,4 a6.5,6.5 0 1,0 0.001,0 Z"/><path d="M15.4,15.4 L20,20"/></svg>',
    live: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M12,10 a2,2 0 1,0 0.001,0 Z"/><path fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="2.2" d="M8.6,8.4 A5,5 0 0,0 8.6,15.6 M15.4,8.4 A5,5 0 0,1 15.4,15.6 M5.6,5.2 A9.4,9.4 0 0,0 5.6,18.8 M18.4,5.2 A9.4,9.4 0 0,1 18.4,18.8"/></svg>',
    catalog: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M7.5,9 V6.5 a1.8,1.8 0 0,1 1.8,-1.8 h10 a1.8,1.8 0 0,1 1.8,1.8 v6.2 a1.8,1.8 0 0,1 -1.8,1.8 h-2.6"/><path d="M4.7,9 h10.2 a1.8,1.8 0 0,1 1.8,1.8 v6.4 a1.8,1.8 0 0,1 -1.8,1.8 h-10.2 a1.8,1.8 0 0,1 -1.8,-1.8 v-6.4 a1.8,1.8 0 0,1 1.8,-1.8 Z"/></svg>',
    settings: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M19.43,12.98c0.04,-0.32 0.07,-0.64 0.07,-0.98 0,-0.34 -0.03,-0.66 -0.07,-0.98l2.11,-1.65c0.19,-0.15 0.24,-0.42 0.12,-0.64l-2,-3.46c-0.09,-0.16 -0.26,-0.25 -0.44,-0.25 -0.06,0 -0.12,0.01 -0.17,0.03l-2.49,1c-0.52,-0.4 -1.08,-0.73 -1.69,-0.98l-0.38,-2.65C14.46,2.18 14.25,2 14,2h-4c-0.25,0 -0.46,0.18 -0.49,0.42l-0.38,2.65c-0.61,0.25 -1.17,0.59 -1.69,0.98l-2.49,-1c-0.06,-0.02 -0.12,-0.03 -0.18,-0.03 -0.17,0 -0.34,0.09 -0.43,0.25l-2,3.46c-0.13,0.22 -0.07,0.49 0.12,0.64l2.11,1.65c-0.04,0.32 -0.07,0.65 -0.07,0.98 0,0.33 0.03,0.66 0.07,0.98l-2.11,1.65c-0.19,0.15 -0.24,0.42 -0.12,0.64l2,3.46c0.09,0.16 0.26,0.25 0.44,0.25 0.06,0 0.12,-0.01 0.17,-0.03l2.49,-1c0.52,0.4 1.08,0.73 1.69,0.98l0.38,2.65c0.03,0.24 0.24,0.42 0.49,0.42h4c0.25,0 0.46,-0.18 0.49,-0.42l0.38,-2.65c0.61,-0.25 1.17,-0.59 1.69,-0.98l2.49,1c0.06,0.02 0.12,0.03 0.18,0.03 0.17,0 0.34,-0.09 0.43,-0.25l2,-3.46c0.12,-0.22 0.07,-0.49 -0.12,-0.64l-2.11,-1.65zM17.45,11.27c0.04,0.31 0.05,0.52 0.05,0.73 0,0.21 -0.02,0.43 -0.05,0.73l-0.14,1.13 0.89,0.7 1.08,0.84 -0.7,1.21 -1.27,-0.51 -1.04,-0.42 -0.9,0.68c-0.43,0.32 -0.84,0.56 -1.25,0.73l-1.06,0.43 -0.16,1.13 -0.2,1.35h-1.4l-0.19,-1.35 -0.16,-1.13 -1.06,-0.43c-0.43,-0.18 -0.83,-0.41 -1.23,-0.71l-0.91,-0.7 -1.06,0.43 -1.27,0.51 -0.7,-1.21 1.08,-0.84 0.89,-0.7 -0.14,-1.13c-0.03,-0.31 -0.05,-0.54 -0.05,-0.74s0.02,-0.43 0.05,-0.73l0.14,-1.13 -0.89,-0.7 -1.08,-0.84 0.7,-1.21 1.27,0.51 1.04,0.42 0.9,-0.68c0.43,-0.32 0.84,-0.56 1.25,-0.73l1.06,-0.43 0.16,-1.13 0.2,-1.35h1.39l0.19,1.35 0.16,1.13 1.06,0.43c0.43,0.18 0.83,0.41 1.23,0.71l0.91,0.7 1.06,-0.43 1.27,-0.51 0.7,1.21 -1.07,0.85 -0.89,0.7 0.14,1.13zM12,8c-2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4 -1.79,-4 -4,-4zM12,14c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2z"/></svg>'
  };
  var ITEMS = [
    { id: 'search', label: 'Búsqueda' }, { id: 'live', label: 'En vivo' },
    { id: 'catalog', label: 'Catálogo' }, { id: 'settings', label: 'Configuración' }
  ];
  var bar = document.getElementById('sidebar'), box = document.getElementById('sideItems');
  var focusIdx = -1, active = 'live', onAction = null;

  ITEMS.forEach(function (it) {
    var el = document.createElement('div');
    el.className = 'sItem' + (it.id === active ? ' active' : '');
    el.innerHTML = '<div class="sPill"></div><div class="sContent"><div class="sIcon">' + ICONS[it.id] + '</div><div class="sLabel">' + it.label + '</div></div>';
    box.appendChild(el); it.el = el;
  });

  // 14-12 (pedido del usuario con foto): con una familia, el perfil va primero (como una sección más, 14-12): su imagen en un círculo y, al abrirse el
  // menú, su nombre; OK abre «¿Quién está viendo?». Es el primero al moverse con arriba/abajo
  var PCOLORS = ['#1E88E5', '#2E7D5B', '#8E3B8F', '#C25A1C', '#C2185B', '#00897B', '#5E35B1', '#6D4C41'];
  var prof = { id: 'profile', label: '', el: null };
  function list() { return prof.el && prof.el.style.display !== 'none' ? [prof].concat(ITEMS) : ITEMS; }
  function refreshProfile() {
    var p = window.Fam && Fam.inFamily() ? Fam.active() : null;
    if (!prof.el) {
      prof.el = document.createElement('div'); prof.el.className = 'sItem sProfile';
      prof.el.innerHTML = '<div class="sPill"></div><div class="sContent"><div class="sIcon sAvatar"><span></span><img alt=""></div><div class="sLabel"></div></div>';
      box.insertBefore(prof.el, box.firstChild); // primero del grupo centrado, como las demás secciones (14-12)
    }
    prof.el.style.display = p ? '' : 'none';
    if (!p) return;
    prof.label = 'Mi perfil'; // 14-12 (pedido del usuario): «Mi perfil» en vez del nombre
    var at = -1; Fam.profiles().forEach(function (x, i) { if (at < 0 && x.id === p.id) at = i; });
    var av = prof.el.querySelector('.sAvatar'); av.style.background = PCOLORS[Math.max(0, at) % PCOLORS.length];
    av.querySelector('span').textContent = p.name.charAt(0).toUpperCase();
    var img = av.querySelector('img'), u = Fam.avatarUrl(p.avatar);
    img.style.display = u ? '' : 'none'; if (u && img.getAttribute('src') !== u) { img.onerror = function () { img.style.display = 'none'; }; img.src = u; }
    prof.el.querySelector('.sLabel').textContent = 'Mi perfil';
    measure();
  }

  // Ancho abierto según el nombre más largo (como TvSidebar: CONTENT_START + texto + PILL_AIR + BLACK_PAST + FADE)
  function measure() {
    var c = document.createElement('canvas').getContext('2d'); c.font = '700 20px Roboto, sans-serif';
    var longest = 0; list().forEach(function (it) { longest = Math.max(longest, c.measureText(it.label).width); });
    var pillEnd = (25 + 36 + 16) + longest + 24, openW = Math.ceil(pillEnd + 14 + 60);
    bar.style.setProperty('--openW', openW + 'px');
    bar.style.setProperty('--pillRight', (openW - pillEnd) + 'px');
    // 10-12: las TV viejas (Samsung 2017, Chromium 47) no entienden var(--…): el ancho y la píldora van también directo
    openWidth = openW;
    list().forEach(function (it) { it.el.querySelector('.sPill').style.right = (openW - pillEnd) + 'px'; });
  }
  var openWidth = 300;
  refreshProfile();
  measure();
  if (window.Fam) Fam.listen(refreshProfile);

  function paint() { list().forEach(function (it, i) { it.el.classList.toggle('focus', i === focusIdx); }); }
  function enter() { focusIdx = list().map(function (i) { return i.id; }).indexOf(active); bar.classList.add('open'); bar.style.width = openWidth + 'px'; paint(); }
  function leave() { focusIdx = -1; bar.classList.remove('open'); bar.style.width = ''; paint(); }
  function has() { return focusIdx >= 0; }

  // Teclas con el foco en el menú. Devuelve 'leave' si hay que volver al contenido.
  function key(k) {
    if (k === 'up') { focusIdx = Math.max(0, focusIdx - 1); paint(); return; }
    if (k === 'down') { focusIdx = Math.min(list().length - 1, focusIdx + 1); paint(); return; } // tope abajo (1.9.224)
    if (k === 'right' || k === 'back') { leave(); return 'leave'; }
    if (k === 'ok') { var it = list()[focusIdx]; leave(); if (it.id === 'profile') { FamUI.open('who'); return 'leave'; } onAction && onAction(it.id); return 'leave'; }
  }

  function setActive(id) { active = id; ITEMS.forEach(function (it) { it.el.classList.toggle('active', it.id === id); }); }

  return { enter: enter, leave: leave, has: has, key: key, setActive: setActive, show: function (v) { bar.classList.toggle('hidden', !v); if (!v) leave(); }, onAction: function (f) { onAction = f; } };
})();
