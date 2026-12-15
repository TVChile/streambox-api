// Pantallas de familias y perfiles en la TV LG / Samsung (14-12; Android: family/FamilyActivity.kt, el mismo diseño de la
// demo aprobada). Una capa (#fam) encima de todo, con sus propias teclas: flechas (el más cercano en esa dirección), OK,
// Atrás y los números del control (PIN y códigos). Abrir: FamUI.open('who' | 'manage' | 'pin' | 'family' | 'join').
var FamUI = (function () {
  var root = null, stack = [], cur = null, keys = null, waitT = null, gate = false, focusEl = null;

  function el(tag, cls, text) { var e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }
  function ff(e, onOk) { e.classList.add('ff'); e._ok = onOk; e.onclick = function () { focus(e); onOk(); }; return e; }
  function toast(t) { App.toast(t, 3500); }

  function ensure() {
    if (root) return;
    root = el('div'); root.id = 'fam'; root.className = 'hidden';
    document.getElementById('stage').appendChild(root);
    document.addEventListener('keydown', onKey, true);
  }

  function open(mode, opts) {
    ensure();
    gate = !!(opts && opts.gate);
    stack = []; cur = null;
    root.classList.remove('hidden');
    if (mode === 'pin') { var a = Fam.active(); if (a) showPin(a); else showWho(false); }
    else if (mode === 'manage') showWho(true);
    else if (mode === 'join') showQr(false);
    else if (mode === 'family') showHub();
    else if (Fam.inFamily()) showWho(false); else showHub();
  }
  function close() { clearTimeout(waitT); waitT = null; keys = null; if (root) { root.classList.add('hidden'); root.innerHTML = ''; } stack = []; cur = null; gate = false; }
  function isOpen() { return root && !root.classList.contains('hidden'); }

  // ---------- navegación ----------
  function go(screen) { if (cur) stack.push(cur); screen(); }
  function back() {
    if (stack.length) { stack.pop()(); return; }
    if (gate) { try { if (window.webOS && webOS.platformBack) { webOS.platformBack(); return; } } catch (e) {} if (window.TVPLAT && TVPLAT.exit) { TVPLAT.exit(); return; } window.close(); return; }
    close();
  }
  function set(screen, node, keyFn) {
    clearTimeout(waitT); waitT = null; keys = keyFn || null;
    cur = screen; root.innerHTML = ''; root.appendChild(node);
    var first = root.querySelector('.ff.first') || root.querySelector('.ff');
    focus(first);
  }
  function focus(e) {
    if (focusEl) focusEl.classList.remove('focus');
    focusEl = e; if (e) { e.classList.add('focus'); if (e.scrollIntoView) e.scrollIntoView({ block: 'nearest' }); }
  }
  // El más cercano en esa dirección (por la posición en pantalla)
  function move(dir) {
    if (!focusEl) return focus(root.querySelector('.ff'));
    var a = focusEl.getBoundingClientRect(), ax = a.left + a.width / 2, ay = a.top + a.height / 2, best = null, bd = 1e9;
    var all = root.querySelectorAll('.ff');
    for (var i = 0; i < all.length; i++) {
      var e = all[i]; if (e === focusEl || e.offsetParent === null) continue;
      var b = e.getBoundingClientRect(), bx = b.left + b.width / 2, by = b.top + b.height / 2, dx = bx - ax, dy = by - ay;
      var ok = dir === 'left' ? dx < -4 : dir === 'right' ? dx > 4 : dir === 'up' ? dy < -4 : dy > 4;
      if (!ok) continue;
      var main = dir === 'left' || dir === 'right' ? Math.abs(dx) : Math.abs(dy), side = dir === 'left' || dir === 'right' ? Math.abs(dy) : Math.abs(dx);
      var d = main + side * 3;
      if (d < bd) { bd = d; best = e; }
    }
    if (best) focus(best);
  }
  function onKey(e) {
    if (!isOpen()) return;
    var ae = document.activeElement;
    if (ae && ae.tagName === 'INPUT') { // escribiendo un nombre (teclado de la TV)
      if (e.keyCode === 13 || keyName(e) === 'back' || e.keyCode === 40 || e.keyCode === 38) { ae.blur(); e.preventDefault(); e.stopImmediatePropagation(); }
      return;
    }
    e.preventDefault(); e.stopImmediatePropagation();
    var kc = e.keyCode, digit = kc >= 48 && kc <= 57 ? kc - 48 : kc >= 96 && kc <= 105 ? kc - 96 : -1;
    if (digit >= 0 && keys) { keys(digit); return; }
    if (kc === 8 && keys) { keys(-1); return; }
    var k = keyName(e);
    if (k === 'back') back();
    else if (k === 'ok') { if (focusEl && focusEl._ok) focusEl._ok(); }
    else if (k) move(k);
  }

  // ---------- piezas ----------
  var PALETTE = ['#1E88E5', '#2E7D5B', '#8E3B8F', '#C25A1C', '#C2185B', '#00897B', '#5E35B1', '#6D4C41'];
  function avatar(name, av, size) {
    var at = -1; Fam.profiles().forEach(function (p, i) { if (at < 0 && p.name === name) at = i; });
    var h = 0; for (var i = 0; i < name.length; i++) h = (h * 31 + name.charCodeAt(i)) | 0;
    var box = el('div', 'famAv'); box.style.width = box.style.height = size + 'px';
    box.style.background = PALETTE[(at >= 0 ? at : Math.abs(h)) % PALETTE.length];
    // Sin nombre todavía: una persona blanca, nunca un «?» (15-12, como la app de Android)
    var ini = el('div', 'famIni' + (name && name.trim() ? '' : ' famNobody'), (name || '').trim().charAt(0).toUpperCase()); ini.style.fontSize = Math.round(size * 0.42) + 'px';
    box.appendChild(ini);
    var u = Fam.avatarUrl(av);
    if (u) { var img = el('img'); img.src = u; img.onerror = function () { img.remove(); }; box.appendChild(img); }
    return box;
  }
  function button(label, primary, onOk) { var b = ff(el('div', 'famBtn' + (primary ? ' pri first' : ''), label), onOk); return b; }
  function row(label, help, value, onOk, danger) {
    var r = ff(el('div', 'famRow' + (danger ? ' danger' : '')), onOk);
    var t = el('div', 'famRowT'); t.appendChild(el('div', 'famRowL', label)); if (help) t.appendChild(el('div', 'famRowH', help));
    r.appendChild(t); r.appendChild(el('div', 'famRowV', value == null ? '›' : value));
    return r;
  }
  function page(title) { var p = el('div', 'famPage'); if (title) p.appendChild(el('div', 'famTitle', title)); return p; }
  function run(p) { return p.catch(function (e) { if (!(e && e.silent)) toast(e && e.message || 'No se pudo'); throw e; }); }
  // 14-12 (el usuario: tocar «Guardar» varias veces creó varios perfiles iguales): mientras una acción va a la API, los
  // toques repetidos no hacen nada (guardar, crear familia, aprobar, unirse, PIN…)
  var busy = false;
  function act(action, body) {
    if (busy) return Promise.reject({ silent: true });
    busy = true;
    return Fam.call(action, body).then(function (r) { busy = false; return r; }, function (e) { busy = false; throw e; });
  }
  function hour(ms) { var d = new Date(ms); return (d.getHours() < 10 ? '0' : '') + d.getHours() + ':' + (d.getMinutes() < 10 ? '0' : '') + d.getMinutes(); }

  // ---------- ¿Quién está viendo? ----------
  function showWho(manage) {
    var screen = function () { showWho(manage); };
    var p = page(manage ? 'Administrar perfiles' : '¿Quién está viendo?'); p.classList.add('famWho');
    var line = el('div', 'famTiles'), ps = Fam.profiles(), own = ps.filter(function (x) { return !x.guest; }).length;
    ps.forEach(function (pr) {
      var t = ff(el('div', 'famTile'), function () {
        if (manage) { if (!pr.guest) go(function () { showEdit(pr); }); }
        else if (pr.pin) go(function () { showPin(pr); });
        else { Fam.select(pr.id); done(); }
      });
      var box = el('div', 'famTileBox'); box.appendChild(avatar(pr.name, pr.avatar, 141));
      if (manage && !pr.guest) box.appendChild(el('div', 'famPencil'));
      t.appendChild(box);
      var n = el('div', 'famName', pr.name); if (pr.pin) n.appendChild(el('span', 'famLock'));
      t.appendChild(n);
      if (pr.guest) t.appendChild(el('div', 'famGuest', 'Visita'));
      if (pr.id === Fam.activeId()) t.classList.add('first');
      line.appendChild(t);
    });
    if (Fam.inFamily() && own > 0 && own < 5) {
      var a = ff(el('div', 'famTile famAdd'), function () { go(function () { showEdit(null); }); });
      a.appendChild(el('div', 'famTileBox')).appendChild(el('div', 'famPlus', '+'));
      a.appendChild(el('div', 'famName', 'Agregar perfil'));
      line.appendChild(a);
    }
    p.appendChild(line);
    if (!ps.length) p.appendChild(el('div', 'famSub', 'Este equipo no está en una familia.'));
    var b = button(manage ? 'Listo' : 'Administrar perfiles', false, function () { if (manage) showWho(false); else go(function () { showWho(true); }); });
    b.classList.add('upper'); p.appendChild(b);
    set(screen, p);
  }
  function done() { close(); }

  // ---------- PIN ----------
  function digitBoxes(n, secret) {
    var line = el('div', 'famDigits' + (n === 6 ? ' six' : '')), cells = [];
    for (var i = 0; i < n; i++) { var c = el('div', 'famDigit'); cells.push(c); line.appendChild(c); }
    function paint(s) { cells.forEach(function (c, i) { c.textContent = i < s.length ? (secret ? '●' : s.charAt(i)) : ''; c.classList.toggle('cur', i === s.length); }); }
    paint('');
    return { node: line, paint: paint };
  }
  function keypad(input) {
    var pad = el('div', 'famPad');
    [1, 2, 3, 4, 5, 6, 7, 8, 9, 0, -1].forEach(function (v) {
      var k = ff(el('div', 'famKey' + (v === 1 ? ' first' : ''), v < 0 ? '⌫' : String(v)), function () { input(v); });
      pad.appendChild(k);
    });
    pad.style.display = Fam.keypad() ? '' : 'none';
    return pad;
  }
  function padToggle(screen) {
    var l = ff(el('div', 'famLink'), function () { Fam.setKeypad(!Fam.keypad()); screen(); });
    l.textContent = Fam.keypad() ? 'Ocultar números' : 'Números en pantalla';
    if (!Fam.keypad()) l.classList.add('first');
    return l;
  }
  function showPin(pr, verify) {
    var screen = function () { showPin(pr, verify); };
    var p = page(null); p.classList.add('famCenter');
    p.appendChild(avatar(pr.name, pr.avatar, 79));
    p.appendChild(el('div', 'famSub', 'El bloqueo de perfil está activado.'));
    p.appendChild(el('div', 'famBig', verify ? 'Escribe el PIN actual de ' + pr.name + '.' : 'Escribe tu PIN para entrar a tu perfil.'));
    var entry = '', boxes = digitBoxes(4, true); p.appendChild(boxes.node);
    function input(d) {
      entry = d < 0 ? entry.slice(0, -1) : entry.length < 4 ? entry + d : entry;
      boxes.paint(entry);
      if (entry.length < 4) return;
      var pin = entry; entry = '';
      if (verify) { stack.pop(); verify(pin); return; }
      run(act('pin', { profile: pr.id, pin: pin })).then(function (o) { Fam.select(pr.id, o.ticket || ''); Fam.markUnlocked(pr.id); done(); }, function () { boxes.paint(''); });
    }
    p.appendChild(keypad(input));
    var links = el('div', 'famLinks');
    links.appendChild(padToggle(screen));
    links.appendChild(ff(el('div', 'famLink', '¿Olvidaste tu PIN?'), function () { toast('Pídele al administrador que le quite el PIN a «' + pr.name + '» desde su panel.'); }));
    if (!verify) links.appendChild(ff(el('div', 'famLink', 'Cambiar de perfil'), function () { go(function () { showWho(false); }); }));
    p.appendChild(links);
    set(screen, p, input);
  }

  // ---------- Crear o editar un perfil ----------
  function showEdit(pr, st) {
    st = st || { name: pr ? pr.name : '', avatar: pr ? pr.avatar : null, pin: !!(pr && pr.pin), newPin: null, cur: null };
    var screen = function () { showEdit(pr, st); };
    var house = !!(pr && pr.house);
    var p = page(pr ? 'Editar perfil' : 'Nuevo perfil'); p.classList.add('famCenter');
    var body = el('div', 'famEdit');
    var av = ff(el('div', 'famEditAv'), function () { go(function () { showAvatars(pr, st); }); });
    // Como Netflix: la imagen con un lápiz chico en la esquina (sin la fila «Cambiar imagen») y un perfil nuevo parte con
    // una imagen al azar de las que subió el administrador (si no hay, la inicial del nombre mientras se escribe)
    function paintAv() { av.innerHTML = ''; av.appendChild(avatar(st.name || '', st.avatar, 188)); av.appendChild(el('div', 'famPencilSmall')); }
    paintAv();
    body.appendChild(av);
    if (!pr && st.avatar == null && !st.picked && !st.tried) {
      st.tried = true;
      Api.get(Api.url('/v1/fam/avatars'), 15000).then(function (t) {
        var ids = []; (JSON.parse(t).groups || []).forEach(function (g) { (g.items || []).forEach(function (i) { ids.push(i.id); }); });
        var taken = {}; Fam.profiles().forEach(function (q) { if (q.avatar != null) taken[q.avatar] = 1; });
        var free = ids.filter(function (i) { return !taken[i]; }); if (!free.length) free = ids;
        if (!free.length || st.avatar != null || st.picked) return;
        st.avatar = free[Math.floor(Math.random() * free.length)];
        if (cur === screen) paintAv();
      }, function () {});
    }
    var form = el('div', 'famForm');
    form.appendChild(el('div', 'famLabel', 'Nombre'));
    var name = el('input', 'famInput'); name.value = house ? 'Casa' : st.name; name.maxLength = 20; name.disabled = house; name.setAttribute('autocapitalize', 'words');
    name.oninput = function () { var was = (st.name || '').trim().charAt(0).toUpperCase(); st.name = name.value; if (st.avatar == null && st.name.trim().charAt(0).toUpperCase() !== was) paintAv(); };
    var wrap = ff(el('div', 'famInputWrap' + (pr ? '' : ' first')), function () { if (!house) name.focus(); });
    wrap.appendChild(name); form.appendChild(wrap);
    if (!house) {
      form.appendChild(row('Bloquear con PIN', st.pin ? 'Se pide al entrar a este perfil.' : 'Cualquiera de la familia puede entrar.', st.pin ? 'Sí ›' : 'No ›', function () {
        if (st.pin) { st.pin = false; st.newPin = ''; screen(); } else go(function () { showNewPin(pr, st, null); });
      }));
      if (st.pin && pr && pr.pin) form.appendChild(row('Cambiar el PIN', null, null, function () { go(function () { showNewPin(pr, st, null); }); }));
    }
    body.appendChild(form); p.appendChild(body);
    var btns = el('div', 'famBtns');
    var save = button('Guardar', true, function () { saveProfile(pr, st); }); save.classList.add('upper'); if (pr) save.classList.remove('first');
    btns.appendChild(save);
    var cancel = button('Cancelar', false, back); cancel.classList.add('upper'); btns.appendChild(cancel);
    if (pr && !house) {
      var del = button('Borrar perfil', false, function () {
        withPin(pr, st, function (cur) {
          run(act('profileDelete', { id: pr.id, cur: cur })).then(function () { stack = []; showWho(false); }, function () {});
        });
      });
      del.classList.add('upper'); btns.appendChild(del);
    }
    p.appendChild(btns);
    set(screen, p);
  }
  function withPin(pr, st, then) {
    if (!pr || !pr.pin || st.cur != null) { then(st.cur); return; }
    go(function () { showPin(pr, function (pin) { st.cur = pin; cur = null; showEdit(pr, st); then(pin); }); });
  }
  function saveProfile(pr, st) {
    var name = (st.name || '').trim();
    if (!name && !(pr && pr.house)) { toast('Escribe un nombre'); return; }
    withPin(pr, st, function (curPin) {
      var body = { name: name || 'Casa', avatar: st.avatar || null };
      if (pr) body.id = pr.id;
      if (curPin != null) body.cur = curPin;
      if (st.newPin != null) body.pin = st.newPin;
      run(act('profileSave', body)).then(function () { stack = []; showWho(!!pr); }, function (e) { if (e && e.code === 403) st.cur = null; });
    });
  }
  function showNewPin(pr, st, first) {
    var screen = function () { showNewPin(pr, st, first); };
    var p = page(null); p.classList.add('famCenter');
    p.appendChild(el('div', 'famBig', first == null ? 'Elige un PIN de 4 números' : 'Escríbelo otra vez'));
    p.appendChild(el('div', 'famSub', 'Se pedirá al entrar a este perfil.'));
    var entry = '', boxes = digitBoxes(4, true); p.appendChild(boxes.node);
    function input(d) {
      entry = d < 0 ? entry.slice(0, -1) : entry.length < 4 ? entry + d : entry;
      boxes.paint(entry);
      if (entry.length < 4) return;
      var pin = entry;
      if (first == null) { cur = null; showNewPin(pr, st, pin); }
      else if (first === pin) { st.pin = true; st.newPin = pin; stack.pop(); var apply = function () { cur = null; showEdit(pr, st); }; if (pr && pr.pin && st.cur == null) withPin(pr, st, apply); else apply(); }
      else { toast('Los PIN no coinciden. Prueba otra vez.'); cur = null; showNewPin(pr, st, null); }
    }
    p.appendChild(keypad(input));
    var links = el('div', 'famLinks'); links.appendChild(padToggle(screen)); p.appendChild(links);
    set(screen, p, input);
  }
  function showAvatars(pr, st) {
    var screen = function () { showAvatars(pr, st); };
    var p = page('Seleccionar imagen'); p.classList.add('famAvatars');
    var loading = el('div', 'famSub', 'Cargando…'); p.appendChild(loading);
    set(screen, p);
    Api.get(Api.url('/v1/fam/avatars'), 15000).then(function (t) {
      if (cur !== screen) return;
      var o = JSON.parse(t); loading.remove();
      function group(name, ids) {
        p.appendChild(el('div', 'famGroup', name));
        var g = el('div', 'famGrid');
        ids.forEach(function (id) {
          var a = ff(el('div', 'famPick' + (id === st.avatar ? ' first' : '')), function () { st.avatar = id; st.picked = true; stack.pop(); cur = null; showEdit(pr, st); });
          a.appendChild(avatar(st.name || '', id, 113)); g.appendChild(a);
        });
        p.appendChild(g);
      }
      // Sin «Sin imagen» (15-12, como Netflix): si no se elige ninguna, el perfil queda con su inicial
      (o.groups || []).forEach(function (g) { group(g.name || 'Imágenes', (g.items || []).map(function (i) { return i.id; })); });
      if (!(o.groups || []).length) p.appendChild(el('div', 'famSub', 'Todavía no hay imágenes. El administrador puede subirlas en su panel.'));
      focus(root.querySelector('.ff.first') || root.querySelector('.ff'));
    }, function () { loading.textContent = 'No se pudo cargar. Revisa tu internet.'; });
  }

  // ---------- Familia ----------
  function showHub() {
    var screen = showHub;
    var fam = Fam.familyName(), p = page('Familia'); p.classList.add('famHub');
    var card = el('div', 'famCard');
    if (!fam) {
      card.appendChild(el('div', 'famCardT', 'Este equipo no está en una familia'));
      card.appendChild(el('div', 'famCardB', 'La app funciona igual. Con una familia, tu «Continuar viendo», «Mi lista» y tus recomendaciones te siguen en la TV y en el celular.'));
      p.appendChild(card);
      var c = button('Crear una familia', true, function () { go(showCreate); }); p.appendChild(c);
      p.appendChild(row('Unirme a una familia', 'Esta TV muestra un código y alguien de tu familia lo aprueba.', null, function () { go(function () { showQr(false); }); }));
      p.appendChild(row('Tengo un código de invitación', 'El que te dio el administrador (6 números).', null, function () { go(function () { showCode(true); }); }));
    } else {
      var a = Fam.active();
      card.appendChild(el('div', 'famCardT', fam));
      card.appendChild(el('div', 'famCardB', 'Perfil: ' + (a ? a.name : '—') + '. Cada perfil tiene su «Continuar viendo», su «Mi lista» y sus recomendaciones.'));
      p.appendChild(card);
      var r1 = row('Cambiar de perfil', null, null, function () { go(function () { showWho(false); }); }); r1.classList.add('first'); p.appendChild(r1);
      p.appendChild(row('Administrar perfiles', 'Crear, cambiar el nombre, la imagen o el PIN.', null, function () { go(function () { showWho(true); }); }));
      p.appendChild(row('Escribir el código de un equipo', 'Los 6 números que muestra el otro equipo.', null, function () { go(function () { showCode(false); }); }));
      p.appendChild(row('Recibir una visita', 'Otra familia ve con sus perfiles en esta TV por unas horas.', null, function () { go(function () { showQr(true); }); }));
      var s = Fam.snapshot() || {};
      (s.guests || []).forEach(function (g) {
        if (!g.family) return;
        p.appendChild(row('Terminar la visita de ' + g.family.name, 'Hasta las ' + hour(g.until) + '.', 'Terminar', function () { run(act('visitEnd', { family: g.family.id })).then(screen, function () {}); }));
      });
      p.appendChild(row('Salir de la familia', 'Este equipo vuelve a funcionar sin perfiles. Para volver, alguien de la familia lo tiene que aprobar otra vez.', '', function () {
        go(function () { confirmLeave(fam); });
      }, true));
    }
    set(screen, p);
  }
  function confirmLeave(fam) {
    var p = page('¿Salir de «' + fam + '»?'); p.classList.add('famCenter');
    p.appendChild(el('div', 'famSub', 'Esta TV deja de ver los perfiles de la familia.'));
    var btns = el('div', 'famBtns');
    btns.appendChild(button('Cancelar', true, back));
    btns.appendChild(button('Salir', false, function () { run(busy ? Promise.reject({ silent: true }) : Fam.leave()).then(function () { stack = []; showHub(); }, function () {}); }));
    p.appendChild(btns);
    set(function () { confirmLeave(fam); }, p);
  }
  function showCreate() {
    var p = page('Crear una familia'); p.classList.add('famHub');
    p.appendChild(el('div', 'famSub', 'Ponle un nombre. Esta TV queda como el primer equipo de la familia, con el perfil «Casa».'));
    var input = el('input', 'famInput'); input.placeholder = 'Por ejemplo: Familia Soto'; input.maxLength = 40; input.setAttribute('autocapitalize', 'words');
    var wrap = ff(el('div', 'famInputWrap first'), function () { input.focus(); }); wrap.appendChild(input); p.appendChild(wrap);
    var b = button('Crear', false, function () {
      var n = input.value.trim(); if (!n) { toast('Escribe un nombre para la familia'); return; }
      run(act('create', { name: n })).then(function () {
        var c = Fam.profiles().filter(function (x) { return x.house; })[0]; if (c) Fam.select(c.id);
        stack = []; showWho(false);
      }, function () {});
    });
    b.classList.add('pri'); p.appendChild(b);
    set(showCreate, p);
  }

  // Esta TV muestra QR + código y espera la aprobación (unirse o recibir una visita)
  function showQr(visit, tries) {
    tries = tries || 0;
    var screen = function () { showQr(visit, tries); };
    var p = el('div', 'famQrPage');
    var qrBox = el('div', 'famQrBox'), qr = el('div', 'famQr'), code = el('div', 'famCode', '··· ···');
    qrBox.appendChild(qr); qrBox.appendChild(code); p.appendChild(qrBox);
    var info = el('div', 'famQrInfo');
    info.appendChild(el('div', 'famTitle left', visit ? 'Recibir una visita' : 'Unirme a una familia'));
    var steps = visit
      ? ['Tu visita abre la app en su celular (de su familia).', 'Toca Configuración › Familia › Escanear el QR de un equipo.', 'Apunta a este código, o escribe los 6 números, y elige cuánto tiempo.']
      : ['Abre la app en un celular que ya esté en tu familia.', 'Toca Configuración › Familia › Escanear el QR de un equipo.', 'Apunta a este código (o escribe los 6 números) y toca Aprobar.'];
    var ol = el('div', 'famSteps'); steps.forEach(function (s, i) { ol.appendChild(el('div', '', (i + 1) + '. ' + s)); }); info.appendChild(ol);
    var status = el('div', 'famStatus', 'Esperando la aprobación…'); info.appendChild(status);
    if (!visit) {
      info.appendChild(el('div', 'famSep'));
      info.appendChild(el('div', 'famSub left', '¿Te mandaron un código de invitación?'));
      info.appendChild(button('Escribir el código de 6 números', true, function () { go(function () { showCode(true); }); }));
    } else info.appendChild(button('Listo', true, back));
    p.appendChild(info);
    set(screen, p);
    run(Fam.call('pairStart', visit ? { kind: 'visit' } : {})).then(function (o) {
      if (cur !== screen) return;
      code.textContent = o.code.slice(0, 3) + ' ' + o.code.slice(3);
      qr.innerHTML = qrSvg(o.qr);
      (function wait() {
        if (cur !== screen) return;
        var t0 = Date.now();
        Fam.call('pairWait', { nonce: o.nonce }).then(function (w) {
          if (cur !== screen) return;
          if (w.state === 'done') {
            if (visit) toast('Listo: la visita ya puede elegir su perfil');
            else { var c = Fam.profiles().filter(function (x) { return x.house && !x.guest; })[0]; if (c) Fam.select(c.id); }
            stack = []; showWho(false); return;
          }
          if (w.state === 'expired') { if (tries < 3) { cur = null; showQr(visit, tries + 1); } else status.textContent = 'El código venció. Vuelve a entrar para generar otro.'; return; }
          waitT = setTimeout(wait, Math.max(0, 5000 - (Date.now() - t0))); // nunca pedidos seguidos (REGLA 1)
        }, function () { if (cur === screen) { status.textContent = 'Sin conexión. Reintentando…'; waitT = setTimeout(wait, 5000); } });
      })();
    }, function (e) { status.textContent = (e && e.message) || 'No se pudo'; });
  }
  function qrSvg(text) {
    var q = qrcode(0, 'M'); q.addData(text); q.make();
    var n = q.getModuleCount(), d = '';
    for (var r = 0; r < n; r++) for (var c = 0; c < n; c++) if (q.isDark(r, c)) d += 'M' + c + ' ' + r + 'h1v1h-1z';
    return '<svg viewBox="0 0 ' + n + ' ' + n + '" shape-rendering="crispEdges"><path d="' + d + '" fill="#000"/></svg>';
  }

  // 6 números: código de invitación (esta TV entra) o el de otro equipo (lo apruebo)
  function showCode(invite) {
    var screen = function () { showCode(invite); };
    var p = page(null); p.classList.add('famCenter');
    p.appendChild(el('div', 'famBig', invite ? 'Código de invitación' : 'Código del otro equipo'));
    p.appendChild(el('div', 'famSub', invite ? 'Escribe los 6 números que te dio el administrador.' : 'Escribe los 6 números que aparecen en la pantalla del otro equipo.'));
    var entry = '', boxes = digitBoxes(6, false); p.appendChild(boxes.node);
    function input(d) {
      entry = d < 0 ? entry.slice(0, -1) : entry.length < 6 ? entry + d : entry;
      boxes.paint(entry);
      if (entry.length < 6) return;
      var c = entry; entry = ''; boxes.paint('');
      if (invite) run(act('join', { code: c })).then(function () {
        var h = Fam.profiles().filter(function (x) { return x.house && !x.guest; })[0]; if (h) Fam.select(h.id);
        toast('Listo: esta TV ya está en «' + (Fam.familyName() || 'tu familia') + '»'); stack = []; showWho(false);
      }, function () {});
      else approve(c);
    }
    p.appendChild(keypad(input));
    var links = el('div', 'famLinks'); links.appendChild(padToggle(screen)); p.appendChild(links);
    set(screen, p, input);
  }
  function approve(code) {
    run(act('peek', { code: code })).then(function (pk) {
      var dv = pk.device || {}, name = [dv.name, dv.city].filter(Boolean).join(' · ') || 'el equipo', fam = Fam.familyName() || 'tu familia';
      var p = page(pk.kind === 'visit' ? '¿Ver con tu familia en ' + name + '?' : '¿Agregar ' + name + ' a «' + fam + '»?'); p.classList.add('famCenter');
      p.appendChild(el('div', 'famSub', pk.kind === 'visit' ? 'Los perfiles de «' + fam + '» aparecen en esa TV por el tiempo que elijas.' : 'Ese equipo verá los perfiles de tu familia.'));
      var btns = el('div', 'famBtns');
      function ok(hours) {
        run(act('approve', hours ? { code: code, hours: hours } : { code: code })).then(function () { toast(pk.kind === 'visit' ? 'Listo: tu familia está de visita en ' + name : 'Listo: ' + name + ' ya está en tu familia'); stack = []; showHub(); }, function () {});
      }
      if (pk.kind === 'visit') [['4 horas', 4], ['1 día', 24], ['3 días', 72]].forEach(function (h, i) { btns.appendChild(button(h[0], i === 1, function () { ok(h[1]); })); });
      else btns.appendChild(button('Aprobar', true, function () { ok(null); }));
      btns.appendChild(button('Cancelar', false, back));
      p.appendChild(btns);
      go(function () { set(function () {}, p); });
    }, function () {});
  }

  // ---------- Al abrir la app: el PIN del perfil, si tiene ----------
  function gateIfNeeded() { if (Fam.needsPin() && !isOpen()) open('pin', { gate: true }); }

  // Al abrir: se saluda a la API (de fondo) y, si el perfil tiene PIN, se pide
  document.addEventListener('DOMContentLoaded', function () { Fam.onOpen(); gateIfNeeded(); });

  return { open: open, close: close, isOpen: isOpen, gateIfNeeded: gateIfNeeded };
})();
