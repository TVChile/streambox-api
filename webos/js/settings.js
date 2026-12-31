// Configuración (como tv/SettingsActivity.kt, 1.9.182+): sección propia con fondo negro y el menú lateral con
// Configuración marcada. A la izquierda las categorías y a la derecha sus opciones: las que tienen varios valores se
// cambian con ← → (o OK) y muestran «‹ valor ›»; las que hacen algo dicen «… ›». Abajo, una línea que explica la opción
// enfocada. Atrás desde una opción vuelve a las categorías y desde las categorías, a En vivo. Sin indicaciones de teclas.
// Modo prueba escondido: OK 7 veces seguidas sobre «Versión instalada».
// En la LG van solo las opciones que tienen sentido en webOS (ver webos/README.md): sin «¿En qué dispositivo estás?»
// (siempre TV), modo liviano, túnel, precarga, «Al salir con Home» ni las de prueba que son de Android.
// Se guarda todo en el equipo (localStorage, mismos nombres que `player` de Android). 0 peticiones (salvo «Buscar
// actualizaciones», 1 a Pages).
var Settings = (function () {
  function $(id) { return document.getElementById(id); }
  function get(k, d) { var v = localStorage.getItem(k); return v === null ? d : v; }
  function set(k, v) { try { localStorage.setItem(k, String(v)); } catch (e) {} }
  function num(k, d) { var v = parseFloat(get(k, '')); return isNaN(v) ? d : v; }
  function bool(k, d) { var v = get(k, null); return v === null ? d : v === '1'; }
  var VERSION = '1.11.112';

  // ---------- Tamaño de letra (TextSize.kt: Normal / Grande ×1,12 / Muy grande ×1,25) ----------
  var TEXT_NAMES = ['Normal', 'Grande', 'Muy grande'], TEXT_F = [1, 1.12, 1.25];
  function textIdx() { return Math.max(0, Math.min(2, num('textSize', 0) | 0)); }
  var orig = null;
  // Agranda toda letra de las hojas de estilo (en Android todo va en sp y crece con `fontScale`). Lo que la ficha pone
  // por código usa window.TEXT_SCALE.
  function applyText() {
    var f = TEXT_F[textIdx()];
    window.TEXT_SCALE = f;
    if (!orig) {
      orig = [];
      for (var i = 0; i < document.styleSheets.length; i++) {
        var rules; try { rules = document.styleSheets[i].cssRules; } catch (e) { continue; }
        for (var j = 0; rules && j < rules.length; j++) {
          var r = rules[j]; if (!r.style || !r.style.fontSize) continue;
          var m = /^([\d.]+)px$/.exec(r.style.fontSize); if (m) orig.push([r, parseFloat(m[1])]);
        }
      }
    }
    orig.forEach(function (x) { x[0].style.fontSize = Math.round(x[1] * f * 10) / 10 + 'px'; });
  }

  // ---------- Reloj (LiveClock.kt) ----------
  var CLOCK_STYLES = ['Limpio', 'Cristal', 'Píldora celeste', 'Contorno', 'Píldora blanca', 'Noche azul', 'Isla con ícono', 'Clásico'];
  var CLOCK_SIZES = [['Chico', 22], ['Normal', 30], ['Mediano', 34], ['Grande', 38], ['Muy grande', 46]];
  var CLOCK_OPACITY = [['Nada', 1], ['Poca', 0.8], ['Media', 0.6], ['Mucha', 0.4]];
  var CLOCK_SHADOWS = ['Suave', 'Fuerte', 'Muy fuerte', 'Con fondo'];
  function clockOn() { return bool('clockOn', true); }
  function clockStyle() { return Math.max(0, Math.min(7, num('clockFace', 0) | 0)); }
  function clockSize() { var sp = num('clockSp', 30); for (var i = 0; i < CLOCK_SIZES.length; i++) if (CLOCK_SIZES[i][1] === sp) return i; return 1; }
  function clockOpacity() { return Math.max(0, Math.min(3, num('clockAlpha', 0) | 0)); }
  function clockShadow() { return Math.max(0, Math.min(3, num('clockShadow', 0) | 0)); }
  var ISLAND_ICON = '<span class="clkIco"><svg viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="8.5"/><path d="M12,7.5 V12 L15,14"/></svg></span>';

  function applyClock() {
    var v = $('liveClock'); if (!v) return;
    var st = clockStyle() - 1 /* -1 = Limpio (27-12, de fábrica); los demás, clk0…clk6 */, sp = CLOCK_SIZES[clockSize()][1], k = sp / 30;
    v.className = v.className.replace(/\bclk\S*/g, '').trim();
    v.classList.add(st < 0 ? 'clkL' : 'clk' + st);
    v.classList.toggle('clkHide', !clockOn());
    v.style.setProperty('--clkA', CLOCK_OPACITY[clockOpacity()][1]);
    v.style.setProperty('--k', k);
    // 10-12: lo mismo sin var(--…), para las TV viejas (Samsung 2017)
    v.style.opacity = CLOCK_OPACITY[clockOpacity()][1];
    var pd = st < 0 ? [0, 0, 0, 0] : st === 0 ? [5, 13, 5, 13] : st === 5 ? [4, 15, 4, 5] : [4, 15, 4, 15];
    v.style.padding = pd.map(function (x) { return (x * k) + 'px'; }).join(' ');
    v.style.borderRadius = ((st === 0 ? 10 : 100) * k) + 'px';
    // La hora la escribe live.js en el <span> de texto; el ícono de la isla va antes
    var ico = v.querySelector('.clkIco');
    if (st === 5 && !ico) v.insertAdjacentHTML('afterbegin', ISLAND_ICON);
    ico = v.querySelector('.clkIco');
    if (ico) { ico.style.width = ico.style.height = (31 * k) + 'px'; ico.style.marginRight = (10 * k) + 'px'; }
    if (st !== 5 && ico) ico.parentNode.removeChild(ico);
    if (st < 0) {
      v.style.fontSize = sp * 0.95 + 'px';
      v.style.textShadow = '';
    } else if (st === 6) {
      v.style.fontSize = sp + 'px';
      var sh = clockShadow();
      v.style.textShadow = ['0 2px 8px rgba(0,0,0,.6)', '0 2px 12px rgba(0,0,0,.9)', '0 3px 18px #000', '0 1px 6px rgba(0,0,0,.6)'][sh];
      v.classList.toggle('clkBox', sh === 3);
    } else {
      v.style.fontSize = sp * (st === 0 ? 0.93 : st === 5 ? 0.87 : 0.9) + 'px';
      v.style.textShadow = '';
    }
  }

  // ---------- Imagen de películas y series (PlayerOptions.kt: de fábrica Estirada) ----------
  var FITS = ['Completa', 'Estirada', 'Recortada'];
  function fitIdx() { return Math.max(0, Math.min(2, num('fit', 1) | 0)); }
  function applyFit() { var v = $('vodVideo'); if (v) v.style.objectFit = ['contain', 'fill', 'cover'][fitIdx()]; }

  function testMode() { return bool('testMode', false); }

  // ---------- Opciones ----------
  function yesNo(key, def) {
    return { values: function () { return ['No', 'Sí']; }, current: function () { return bool(key, def) ? 1 : 0; }, choose: function (i) { set(key, i === 1 ? '1' : '0'); } };
  }
  function opt(label, help, o) { o.label = label; o.help = help; return o; }

  function famOptions() {
    var fam = Fam.familyName();
    if (!fam) return [
      opt('Familia', 'Con una familia, «Continuar viendo», «Mi lista» y las recomendaciones de cada persona la siguen en la TV y en el celular.', { value: function () { return 'Sin familia ›'; }, action: function () { FamUI.open('family'); } }),
      opt('Unirme a una familia', 'Esta TV muestra un código y alguien de tu familia lo aprueba desde su celular.', { value: function () { return '›'; }, action: function () { FamUI.open('join'); } })
    ];
    return [
      opt('Perfil', 'Quién está viendo en esta TV. Cada perfil tiene su «Continuar viendo», su «Mi lista» y sus recomendaciones.', { value: function () { var a = Fam.active(); return (a ? a.name : 'Elegir') + ' ›'; }, action: function () { FamUI.open('who'); } }),
      opt('Administrar perfiles', 'Crear perfiles, cambiar el nombre, la imagen o el PIN.', { value: function () { return '›'; }, action: function () { FamUI.open('manage'); } }),
      opt('Familia', 'Aprobar otro equipo, recibir una visita o salir de la familia.', { value: function () { return Fam.familyName() + ' ›'; }, action: function () { FamUI.open('family'); } })
    ];
  }
  // La familia cambió: las opciones de «Familia y perfiles» son otras
  Fam.listen(function () { var n = cats[catIdx] && cats[catIdx].name; cats = buildCategories(); catIdx = indexOfCat(n); if (optIdx >= cats[catIdx].options.length) optIdx = 0; if (root) rebuildView(); });

  function buildCategories() {
    var cats = [
      { name: 'Dispositivo', options: [
        // 13-12 (el usuario: «la app en TV es muy invasiva» y «por defecto debe ser donde se dejó»), como Android
        opt('Al abrir la app', 'Donde lo dejé: abre en la última sección que viste (Catálogo o En vivo). Catálogo o En vivo: abre siempre ahí y Atrás desde las demás secciones vuelve ahí. Se aplica al volver a abrir la app.', {
          values: function () { return ['Donde lo dejé', 'Catálogo', 'En vivo']; },
          current: function () { var v = localStorage.getItem('startAt') || (bool('liveHome', false) ? 'live' : 'last'); return v === 'catalog' ? 1 : v === 'live' ? 2 : 0; },
          choose: function (i) { set('startAt', ['last', 'catalog', 'live'][i]); try { localStorage.removeItem('liveHome'); } catch (e) {} } }),
        opt('Tamaño de letra', 'Agranda las letras de toda la app. Se ve al instante.', {
          values: function () { return TEXT_NAMES; }, current: textIdx,
          choose: function (i) { set('textSize', i); applyText(); rebuildView(); } })
      ] },
      // 14-12 (pedido del usuario): familias y perfiles como Netflix (famui.js)
      { name: 'Familia y perfiles', options: famOptions() },
      { name: 'Imagen y reproductor', options: [
        opt('Canal detrás de la guía', 'Con la guía abierta, el canal que suena se asoma borroso arriba a la derecha. Apagado, la guía va sobre fondo negro (y la TV trabaja menos).',
          yesNo('guideChannel', false))
      ] },
      { name: 'Películas y series', options: [
        opt('Imagen', 'Completa: se ve todo el cuadro (con franjas negras si la pantalla tiene otra forma). Estirada: llena la pantalla sin recortar. Recortada: llena la pantalla cortando los bordes.', {
          values: function () { return FITS; }, current: fitIdx, choose: function (i) { set('fit', i); applyFit(); } })
      ] },
      { name: 'Reloj', options: [
        opt('Mostrar el reloj', 'La hora arriba a la derecha en En vivo.', {
          values: function () { return ['Sí', 'No']; }, current: function () { return clockOn() ? 0 : 1; },
          choose: function (i) { set('clockOn', i === 0 ? '1' : '0'); applyClock(); } }),
        opt('Estilo', 'Cómo se ve la hora en En vivo. «Limpio» va sin caja, con la letra de la guía.', {
          values: function () { return CLOCK_STYLES; }, current: clockStyle, choose: function (i) { set('clockFace', i); applyClock(); } }),
        opt('Tamaño', 'Qué tan grande se ve la hora.', {
          values: function () { return CLOCK_SIZES.map(function (s) { return s[0]; }); }, current: clockSize,
          choose: function (i) { set('clockSp', CLOCK_SIZES[i][1]); applyClock(); } }),
        opt('Transparencia', 'Más transparente, la hora tapa menos la imagen del canal.', {
          values: function () { return CLOCK_OPACITY.map(function (s) { return s[0]; }); }, current: clockOpacity,
          choose: function (i) { set('clockAlpha', i); applyClock(); } }),
        opt('Sombra', 'Solo para el estilo «Clásico»: más sombra hace que la hora se lea mejor sobre imágenes claras. «Con fondo» le pone un recuadro oscuro detrás.', {
          values: function () { return CLOCK_SHADOWS; }, current: clockShadow, choose: function (i) { set('clockShadow', i); applyClock(); } })
      ] }
    ];
    if (testMode()) cats.push({ name: 'Modo prueba', options: [
      opt('Probar VidRift primero', 'Solo en este equipo: las películas y series se piden primero a VidRift (audio latino + inglés).', yesNo('vrFirst', false)),
      opt('Mostrar fuentes y servidores', 'Al reproducir películas y series, muestra de qué fuente sale el video. Apagado, la pantalla de carga queda limpia.', yesNo('showSources', false)),
      opt('Elegir fuente en el reproductor', 'Muestra el botón «Fuente» en los controles de películas y series para cambiar a otra fuente en el mismo minuto.', yesNo('pickSource', false))
    ] });
    cats.push({ name: 'Actualizaciones', options: [
      opt('Versión instalada', 'La versión de la app que tienes en esta TV.', {
        value: function () { return VERSION + (testMode() ? '  ·  modo prueba' : ''); }, action: versionTapped }),
      opt('Buscar actualizaciones', (window.TVPLAT && TVPLAT.tizen) ? 'OK revisa ahora. Si hay una versión nueva, la baja y pregunta si reiniciar la app para usarla.' : 'La app se actualiza sola: cuando hay una versión nueva, la baja y pregunta si instalarla. OK revisa ahora.', {
        value: function () { return 'Buscar ahora ›'; }, action: checkUpdate }),
      // Solo en la LG: la app instalada en modo desarrollador se borra si se acaba su sesión. Se renueva sola y en
      // silencio 1 vez al día (devmode.js); aquí se ve cuánto queda y se puede renovar a mano, también en silencio.
      (window.TVPLAT && TVPLAT.tizen) ? null : opt('Modo desarrollador', 'La TV mantiene la app instalada mientras dure el modo desarrollador. Se renueva sola cada día sin mostrar nada; OK lo renueva ahora.', {
        value: function () { var t = window.DevMode ? DevMode.remainText() : ''; return (t ? t + '  ·  ' : '') + 'Renovar ›'; },
        action: renewDev })
    ].filter(Boolean) });
    return cats;
  }

  // Modo prueba: OK 7 veces seguidas (con menos de 1,5 s entre una y otra) sobre «Versión instalada»
  var taps = 0, lastTap = 0;
  function versionTapped() {
    var now = Date.now();
    taps = now - lastTap < 1500 ? taps + 1 : 1; lastTap = now;
    if (taps < 7) return;
    taps = 0;
    var on = !testMode(); set('testMode', on ? '1' : '0');
    App.toast(on ? 'Modo prueba activado' : 'Modo prueba desactivado', 3500);
    cats = buildCategories();
    catIdx = indexOfCat('Actualizaciones'); zone = 'opts'; optIdx = 0;
    rebuildView();
  }

  function renewDev() {
    if (!window.DevMode || !DevMode.onTv) return App.toast('Solo funciona en la TV LG', 2500);
    App.toast('Renovando…', 4000);
    DevMode.renew(function (r) {
      App.toast(r.ok ? 'Listo: ' + (DevMode.remainText() || 'renovado') : 'No se pudo renovar ahora. Prueba más tarde.', 3500);
      if (root && App.section() === 'settings') paint();
    });
  }

  // Buscar actualizaciones: la versión aprobada en /lg (updater.js), se baja y se instala desde la TV.
  // 1.9.0: revisa, baja y ofrece instalar (updater.js)
  function checkUpdate() { Updater.check(true); }

  // ---------- Pantalla ----------
  var root, catBox, optBox, help, cats = buildCategories(), catIdx = 0, optIdx = 0, zone = 'cats';
  function indexOfCat(n) { for (var i = 0; i < cats.length; i++) if (cats[i].name === n) return i; return 0; }

  function build() {
    root = document.createElement('div'); root.id = 'settings'; root.className = 'screen hidden';
    root.innerHTML = '<div id="setCol"><div id="setTitle">Configuración</div><div id="setBody"><div id="setCats"></div><div id="setOpts"></div></div><div id="setHelp"></div></div>';
    $('stage').insertBefore(root, $('sidebar')); // debajo del menú lateral, como la Búsqueda
    catBox = $('setCats'); optBox = $('setOpts'); help = $('setHelp');
  }

  function valueText(o) {
    if (o.values) { var vs = o.values(); return '‹  ' + vs[Math.max(0, Math.min(vs.length - 1, o.current()))] + '  ›'; }
    return o.value ? o.value() : '';
  }

  function rebuildView() {
    if (!root) return;
    catBox.innerHTML = '';
    cats.forEach(function (c, i) {
      var el = document.createElement('div'); el.className = 'setCat'; el.textContent = c.name;
      el.onclick = function () { if (zone === 'cats' && catIdx === i) toOpts(); else { catIdx = i; zone = 'cats'; showOpts(); paint(); } };
      catBox.appendChild(el);
    });
    showOpts(); paint();
  }

  function showOpts() {
    optBox.innerHTML = '';
    cats[catIdx].options.forEach(function (o, j) {
      var row = document.createElement('div'); row.className = 'setOpt';
      row.innerHTML = '<span class="soL"></span><span class="soV"></span>';
      row.firstChild.textContent = o.label; row.lastChild.textContent = valueText(o);
      row.onclick = function (e) {
        zone = 'opts'; optIdx = j;
        if (o.action) o.action();
        else { var v = row.lastChild, r = v.getBoundingClientRect(); step(o, e.clientX < r.left + r.width / 2 ? -1 : 1); }
        paint();
      };
      optBox.appendChild(row);
    });
  }

  function paint() {
    var cs = catBox.children, os = optBox.children;
    for (var i = 0; i < cs.length; i++) {
      cs[i].classList.toggle('focus', zone === 'cats' && i === catIdx);
      cs[i].classList.toggle('sel', i === catIdx);
    }
    for (var j = 0; j < os.length; j++) {
      os[j].classList.toggle('focus', zone === 'opts' && j === optIdx);
      os[j].lastChild.textContent = valueText(cats[catIdx].options[j]);
    }
    help.textContent = zone === 'opts' && cats[catIdx].options[optIdx] ? cats[catIdx].options[optIdx].help : '';
  }

  function step(o, d) {
    if (!o.values) return;
    var n = o.values().length;
    o.choose((o.current() + d + n) % n);
  }
  function toOpts() { zone = 'opts'; optIdx = 0; paint(); }

  function key(e) {
    var k = keyName(e);
    if (zone === 'side') {
      var r = Sidebar.key(k);
      if (r === 'leave' && App.section() === 'settings') { zone = 'cats'; paint(); }
      return true;
    }
    if (zone === 'cats') {
      if (k === 'up') { if (catIdx > 0) { catIdx--; showOpts(); } }
      else if (k === 'down') { if (catIdx < cats.length - 1) { catIdx++; showOpts(); } }
      else if (k === 'right' || k === 'ok') { toOpts(); return true; }
      else if (k === 'left') { zone = 'side'; paint(); Sidebar.enter(); return true; }
      else if (k === 'back') { App.backHome(); return true; }
      else return false;
      paint(); return true;
    }
    var o = cats[catIdx].options[optIdx];
    if (k === 'up') { if (optIdx > 0) optIdx--; }
    else if (k === 'down') { if (optIdx < cats[catIdx].options.length - 1) optIdx++; }
    else if (k === 'right') step(o, 1); // nunca se va a otro lado por la derecha
    else if (k === 'left') { if (o.values) step(o, -1); else zone = 'cats'; }
    else if (k === 'ok') { if (o.action) o.action(); else step(o, 1); }
    else if (k === 'back') zone = 'cats';
    else return false;
    if (root && App.section() === 'settings') paint();
    return true;
  }

  App.register('settings', {
    enter: function () {
      if (!root) build();
      cats = buildCategories(); catIdx = 0; optIdx = 0; zone = 'cats';
      rebuildView();
      root.classList.remove('hidden');
      Sidebar.setActive('settings'); Sidebar.show(true); Sidebar.leave();
    },
    leave: function () { root && root.classList.add('hidden'); Sidebar.leave(); },
    home: function () { Sidebar.leave(); zone = 'cats'; paint(); },
    sideBack: function () { zone = 'cats'; paint(); },
    key: key
  });

  // Al abrir la app: lo guardado ya se aplica
  applyText(); applyClock(); applyFit();
  return { version: VERSION, applyClock: applyClock, vrFirst: function () { return bool('vrFirst', false); }, showSources: function () { return bool('showSources', false); }, pickSource: function () { return bool('pickSource', false) && testMode(); } };
})();
