// En vivo de la TV (como tv/LiveActivity.kt), con el mismo diseño y el mismo control:
// - Abre SIEMPRE en el último canal visto, a pantalla completa, con la franja abajo (1.9.141).
// - Pantalla completa: arriba/abajo y CH+/CH− cambian de canal (abajo = siguiente, 1.9.171); izquierda/derecha no hacen
//   nada (1.9.301); números van directo a un canal; OK abre los recientes; GUÍA (o el botón rojo) abre la guía;
//   Atrás cierra la franja y, si no hay nada, pide confirmar para salir (1.9.86/1.9.187).
// - Guía: categorías en píldoras, canal elegido siempre al centro (salvo los extremos, 1.9.161), da la vuelta arriba/
//   abajo (1.9.51/1.9.57), izquierda abre el menú lateral, GUÍA lleva a las categorías y vuelve (1.9.57), OK reproduce.
(function () {
  var $ = function (id) { return document.getElementById(id); };
  var all = [], shown = [], cat = 'Todos', selected = 0, playing = null;
  var mode = 'full';          // full | guide | overlay
  var zone = 'list';          // en la guía: list | chips | side
  var chipFocus = 0, cats = ['Todos'];
  var zapTimer = null, hideZapTimer = null, overlayTimer = null, typed = '', typedTimer = null, exitAt = 0;
  var recentList = [], recSel = 0, zapPending = false, firstShown = false;
  var COLORS = ['#2563EB', '#16A34A', '#E11D48', '#DB2777', '#F97316', '#7C3AED', '#0EA5E9'];

  // ---------- utilidades ----------
  function colorFor(ch) { return COLORS[Math.max(0, ch.id) % COLORS.length]; }
  function initials(name) { return name.split(/\s+/).filter(Boolean).map(function (w) { return w[0]; }).slice(0, 2).join('').toUpperCase(); }
  function h12(h) { h = ((h % 24) + 24) % 24; return h % 12 === 0 ? 12 : h % 12; }
  function ampm(h) { return (((h % 24) + 24) % 24) < 12 ? 'a. m.' : 'p. m.'; }
  function hm(s) { var i = s.indexOf(':'); return [parseInt(s.slice(0, i), 10) || 0, parseInt(s.slice(i + 1), 10) || 0]; }
  function two(n) { return n < 10 ? '0' + n : '' + n; }
  function fmtRange(a, b) {
    var x = hm(a), y = hm(b), s = h12(x[0]) + ':' + two(x[1]);
    if (ampm(x[0]) !== ampm(y[0])) s += ' ' + ampm(x[0]);
    return s + ' – ' + h12(y[0]) + ':' + two(y[1]) + ' ' + ampm(y[0]);
  }
  function slotHour(h) {
    return ampm(h) === ampm(h + 1) ? h12(h) + ':00 – ' + h12(h + 1) + ':00 ' + ampm(h) : h12(h) + ':00 ' + ampm(h) + ' – ' + h12(h + 1) + ':00 ' + ampm(h + 1);
  }
  function numOf(ch) { for (var i = 0; i < all.length; i++) if (all[i].id === ch.id) return i + 1; return 0; }
  function store(k, v) { try { localStorage.setItem(k, v); } catch (e) {} }
  function toast(t, ms) { var el = $('toast'); el.textContent = t; el.classList.remove('hidden'); clearTimeout(el._t); el._t = setTimeout(function () { el.classList.add('hidden'); }, ms || 2000); }
  function logoImg(img, src) { img.style.visibility = 'hidden'; img.onload = function () { img.style.visibility = ''; }; img.onerror = function () { img.style.visibility = 'hidden'; }; img.src = src; }

  // Corta la descripción en el último punto que cabe (como SentenceFit.kt); si no hay, queda el «…»
  // Descripción: si cabe entera con 72 % del ancho, se usa ese ancho; si no, todo el ancho (08-12, como Android)
  function heroDescFit(el, text) {
    el.classList.add('narrow'); el.textContent = text;
    if (el.scrollHeight > el.clientHeight + 1) el.classList.remove('narrow');
    sentenceFit(el, text);
  }
  function sentenceFit(el, text) {
    el.textContent = text;
    if (el.scrollHeight <= el.clientHeight + 1) return;
    var re = /[.!?](?=\s+[A-ZÁÉÍÓÚÑ¿¡«"(0-9])/g, ends = [], m;
    while ((m = re.exec(text))) ends.push(m.index + 1);
    for (var i = ends.length - 1; i >= 0; i--) {
      if (ends[i] < 25) break;
      el.textContent = text.slice(0, ends[i]);
      if (el.scrollHeight <= el.clientHeight + 1) return;
    }
    el.textContent = text;
  }

  // ---------- reloj (12 h, estilo Cristal) ----------
  function clock() {
    var d = new Date();
    $('liveClock').textContent = h12(d.getHours()) + ':' + two(d.getMinutes()) + ' ' + ampm(d.getHours());
  }
  clock(); setInterval(clock, 5000);

  // ---------- canales ----------
  function setChannels(list) {
    var same = all.length === list.length && all.every(function (c, i) { return c.id === list[i].id && c.url === list[i].url && c.name === list[i].name; });
    all = list;
    if (playing) { var p = list.filter(function (c) { return c.id === playing.id; })[0]; if (p) playing = p; }
    cats = ['Todos']; all.forEach(function (c) { if (cats.indexOf(c.category) < 0) cats.push(c.category); });
    if (cats.indexOf(cat) < 0) cat = 'Todos';
    if (!same) { filter(); renderChips(); renderList(); }
    if (!all.length) { $('empty').textContent = 'No hay canales.'; $('empty').classList.remove('hidden'); } else $('empty').classList.add('hidden');
  }

  function filter() {
    shown = cat === 'Todos' ? all.slice() : all.filter(function (c) { return c.category === cat; });
    var idx = playing ? shown.map(function (c) { return c.id; }).indexOf(playing.id) : -1;
    selected = Math.max(0, idx);
  }

  // ---------- reproducir ----------
  function tune(ch) {
    if (!ch) return;
    playing = ch; firstShown = false;
    store('lastId', String(ch.id));
    var rec = []; try { rec = JSON.parse(localStorage.getItem('recent') || '[]'); } catch (e) {}
    rec = [ch.id].concat(rec.filter(function (id) { return id !== ch.id; })).slice(0, 10);
    store('recent', JSON.stringify(rec));
    showLoadCard(ch);
    zapPending = true;
    if (!LivePlayer.playable(ch)) { showDown(ch); return; }
    LivePlayer.play(ch, {
      onFirstFrame: function () { if (playing !== ch) return; firstShown = true; hideLoadCard(); if (zapPending && mode === 'full') { zapPending = false; showZap(); } },
      onDown: function () { if (playing === ch) showDown(ch); }
    });
    repaintRows();
  }

  function zapStep(d) {
    if (!all.length) return;
    var i = playing ? numOf(playing) - 1 : -1;
    tune(all[((i + d) % all.length + all.length) % all.length]);
  }

  // ---------- pantalla de carga ----------
  function showLoadCard(ch) {
    var lc = $('loadCard'); lc.classList.remove('hidden'); lc.style.opacity = '1';
    $('loadErr').classList.add('hidden'); $('loadPulse').classList.remove('hidden');
    var slot = Epg.slotFor(ch), art = (slot && slot.now && slot.now.image) || ch.image;
    var la = $('loadArt');
    la.style.backgroundImage = art ? 'url("' + art + '")' : 'none';
    la.style.backgroundColor = art ? '#000' : colorFor(ch);
    la.classList.toggle('blur', !!art);
    var logo = $('loadLogo'), nm = $('loadName'), wl = ch.whiteLogoSvg || ch.whiteLogo;
    if (wl) { logo.classList.remove('hidden'); nm.classList.add('hidden'); logo.style.height = (143 * ch.whiteLogoScale / 100) + 'px'; logoImg(logo, wl); }
    else { logo.classList.add('hidden'); nm.classList.remove('hidden'); nm.textContent = ch.name; }
    var n = numOf(ch); $('loadNum').textContent = n || ''; $('loadNum').classList.toggle('hidden', !n);
  }
  function hideLoadCard() {
    var lc = $('loadCard'); lc.style.opacity = '0';
    setTimeout(function () { if (lc.style.opacity === '0') lc.classList.add('hidden'); }, 260);
  }
  // Canal caído (1.9.180/1.9.181): mensaje claro sobre el fondo de la carga; la guía NO se abre sola
  function showDown(ch) {
    showLoadCard(ch);
    $('loadPulse').classList.add('hidden'); $('loadErr').classList.remove('hidden');
    var wl = ch.whiteLogoSvg || ch.whiteLogo, el = $('errLogo');
    if (wl) { el.classList.remove('hidden'); $('errName').classList.add('hidden'); logoImg(el, wl); }
    else { el.classList.add('hidden'); $('errName').classList.remove('hidden'); $('errName').textContent = ch.name; }
    $('errText').textContent = ch.name + ' no está funcionando en este momento. Prueba con otro canal o vuelve más tarde.';
  }

  // ---------- franja del canal ----------
  function showZap(typedNum, chArg) {
    var ch = chArg || playing; if (!ch) return;
    var z = $('zap');
    $('zapNum').textContent = typedNum || numOf(ch) || '';
    $('zapChName').textContent = typedNum ? '' : ch.name;
    var slot = typedNum ? null : Epg.slotFor(ch), d = new Date();
    var nowT = slot && slot.now ? fmtRange(slot.now.start, slot.now.stop) : slotHour(d.getHours());
    var nextT = slot && slot.next ? fmtRange(slot.next.start, slot.next.stop) : slotHour(d.getHours() + 1);
    $('zapTime').textContent = nowT; $('zapTimeBelow').textContent = nowT;
    $('zapName').textContent = typedNum ? 'Canal ' + typedNum + '…' : (slot && slot.now ? slot.now.title : 'En directo');
    $('zapNextTime').textContent = nextT; $('zapNextTimeBelow').textContent = nextT;
    $('zapNextName').textContent = slot && slot.next ? slot.next.title : 'Programación';
    var img = $('zapImage'), art = typedNum ? null : ((slot && slot.now && slot.now.image) || ch.image);
    if (art) { img.classList.remove('hidden'); img.onerror = function () { if (ch.image && img.src !== ch.image) img.src = ch.image; else img.classList.add('hidden'); }; img.src = art; }
    else img.classList.add('hidden');
    var lg = $('zapLogo'), ini = $('zapIni');
    if (!typedNum && ch.logo) { ini.textContent = ''; logoImg(lg, ch.logo); }
    else { lg.removeAttribute('src'); lg.style.visibility = 'hidden'; ini.textContent = typedNum ? '' : initials(ch.name); ini.style.color = colorFor(ch); }
    var prog = slot && slot.now ? slot.progress : d.getMinutes() / 60;
    $('zapBar').style.width = (prog * 100) + '%';
    var wasHidden = z.classList.contains('hidden');
    z.classList.remove('hidden');
    // Nombre de 1 línea: el horario baja bajo el nombre; de 2, va al lado de la etiqueta (1.9.79/1.9.80)
    var shortNow = $('zapName').scrollHeight < 40, shortNext = $('zapNextName').scrollHeight < 38;
    $('zapTimeBelow').classList.toggle('hidden', !shortNow); $('zapTime').classList.toggle('hidden', shortNow);
    $('zapNextTimeBelow').classList.toggle('hidden', !shortNext); $('zapNextTime').classList.toggle('invisible', shortNext);
    var auto = shortNow && shortNext;
    $('zapNameBox').classList.toggle('auto', auto); $('zapNextBox').classList.toggle('auto', auto);
    if (wasHidden) {
      z.classList.remove('show'); z.classList.add('enter'); void z.offsetWidth;
      z.classList.remove('enter'); z.classList.add('show');
    }
    clearTimeout(hideZapTimer);
    if (mode === 'full') hideZapTimer = setTimeout(hideZap, 8000);
  }
  function hideZap() {
    if (mode === 'overlay') return;
    var z = $('zap'); if (z.classList.contains('hidden')) return;
    z.classList.remove('show'); z.classList.add('enter');
    setTimeout(function () { if (z.classList.contains('enter')) { z.classList.add('hidden'); z.classList.remove('enter'); } }, 380);
  }
  function zapVisible() { return !$('zap').classList.contains('hidden') && !$('zap').classList.contains('enter'); }

  // ---------- recientes ----------
  var GUIDE_ICON = '<svg class="recIcon" viewBox="0 0 118 98"><path fill="#fff" d="M0,0h23v28h-23z M28,0h90v28h-90z M0,35h23v28h-23z M28,35h90v28h-90z M0,70h23v28h-23z M28,70h90v28h-90z"/></svg>';
  function openOverlay() {
    if (!all.length) return;
    var ids = []; try { ids = JSON.parse(localStorage.getItem('recent') || '[]'); } catch (e) {}
    var seen = ids.map(function (id) { return all.filter(function (c) { return c.id === id; })[0]; }).filter(function (c) { return c && (!playing || c.id !== playing.id); }).slice(0, 9);
    for (var i = 0; i < all.length && seen.length < 9; i++) if ((!playing || all[i].id !== playing.id) && seen.indexOf(all[i]) < 0) seen.push(all[i]);
    recentList = [null].concat(seen); recSel = recentList.length > 1 ? 1 : 0;
    mode = 'overlay';
    $('liveClock').classList.add('off');
    $('ovTopShade').classList.remove('hidden'); $('ovBottomShade').classList.remove('hidden');
    $('zap').classList.add('top'); $('zap').classList.add('hidden'); showZap();
    buildRecents(); $('recentsScroll').classList.remove('hidden');
    touchOverlay();
  }
  function touchOverlay() { clearTimeout(overlayTimer); overlayTimer = setTimeout(closeOverlay, 8000); }
  function closeOverlay() {
    clearTimeout(overlayTimer);
    if (mode !== 'overlay') return;
    mode = 'full';
    $('recentsScroll').classList.add('hidden'); $('ovTopShade').classList.add('hidden'); $('ovBottomShade').classList.add('hidden');
    $('zap').classList.add('hidden'); $('zap').classList.remove('top', 'show');
    $('liveClock').classList.remove('off');
  }
  function buildRecents() {
    var box = $('recents'); box.innerHTML = '';
    recentList.forEach(function (ch, i) {
      var t = document.createElement('div');
      t.className = 'rec' + (i === recSel ? ' on' : '') + (ch ? '' : ' guideTile');
      if (!ch) t.innerHTML = GUIDE_ICON + '<div class="recName">Guía de TV</div>';
      else {
        var lb = document.createElement('div'); lb.className = 'recLogo';
        if (ch.logo) { if (ch.logoFlat) lb.style.borderRadius = '0'; var im = document.createElement('img'); logoImg(im, ch.logo); lb.appendChild(im); }
        else { lb.style.background = colorFor(ch); lb.innerHTML = '<div class="ini">' + initials(ch.name) + '</div>'; }
        t.appendChild(lb);
        var nm = document.createElement('div'); nm.className = 'recName'; nm.textContent = ch.name; t.appendChild(nm);
      }
      box.appendChild(t);
    });
    scrollRec();
  }
  function moveRec(d) {
    var n = Math.max(0, Math.min(recentList.length - 1, recSel + d)); if (n === recSel) return;
    var kids = $('recents').children; kids[recSel].classList.remove('on'); kids[n].classList.add('on'); recSel = n; scrollRec(); touchOverlay();
  }
  function scrollRec() { $('recents').style.transform = 'translateX(' + (-recSel * (172 + 3.5)) + 'px)'; }
  function activateRec() {
    var ch = recentList[recSel]; closeOverlay();
    if (!ch) showGuide(true); else tune(ch);
  }

  // ---------- guía ----------
  // Ver el canal detrás de la guía: se elige en Configuración y viene APAGADO (08-12, igual que Android:
  // `player`/`guideChannel`). Apagado: fondo negro, sin copiar el cuadro del video
  function guideChannelOn() { return localStorage.getItem('guideChannel') === '1'; }
  function guideLight() {
    if (!guideChannelOn()) { $('guideScrim').style.background = 'none'; return; }
    var st = $('stage'), w = st.offsetWidth, h = st.offsetHeight, r = Math.max(w, h) * 0.4;
    $('guideScrim').style.background = 'radial-gradient(circle ' + r + 'px at 80% 20%, rgba(0,0,0,.8) 0%, rgba(0,0,0,.9) 25%, rgba(0,0,0,.95) 50%, rgba(0,0,0,.98) 75%, #000 100%)';
  }
  // «Blur falso» del canal detrás de la guía (1.9.72): una foto chica del cuadro estirada, cada 1,5 s
  var blurTimer = null;
  function captureBlur() {
    try { var c = $('guideBlur').getContext('2d'); c.drawImage(LivePlayer.video, 0, 0, 192, 108); } catch (e) {}
  }
  function showGuide(show) {
    if (show) {
      closeOverlay(); hideZapNow();
      mode = 'guide'; zone = 'list';
      $('guide').classList.remove('hidden'); Sidebar.show(true); guideLight();
      $('liveClock').classList.add('plain');
      if (playing) { filter(); renderList(); }
      paintChips(); centerList();
      clearInterval(blurTimer);
      var cv = $('guideBlur'); cv.getContext('2d').clearRect(0, 0, cv.width, cv.height);
      if (guideChannelOn()) { captureBlur(); blurTimer = setInterval(captureBlur, 1500); }
      paintHero();
    } else {
      mode = 'full';
      $('guide').classList.add('hidden'); Sidebar.show(false); clearInterval(blurTimer);
      $('liveClock').classList.remove('plain');
      if (playing && firstShown) showZap();
    }
  }
  function hideZapNow() { clearTimeout(hideZapTimer); $('zap').classList.add('hidden'); $('zap').classList.remove('show', 'enter', 'top'); }

  function renderChips() {
    var box = $('chips'); box.innerHTML = '';
    cats.forEach(function (c, i) {
      var el = document.createElement('div'); el.className = 'chip' + (c === cat ? ' on' : ''); el.textContent = c; box.appendChild(el);
    });
    paintChips();
  }
  function paintChips() {
    var kids = $('chips').children;
    for (var i = 0; i < kids.length; i++) kids[i].classList.toggle('focus', zone === 'chips' && i === chipFocus);
    var f = kids[zone === 'chips' ? chipFocus : cats.indexOf(cat)];
    var vw = $('chipsScroll').clientWidth;
    if (f && vw > 0) { var x = f.offsetLeft - $('chips').offsetLeft + f.offsetWidth - vw + 24; $('chips').style.transform = 'translateX(' + (-Math.max(0, x)) + 'px)'; }
  }

  var ROW_H = 96; // 90 + 6 de separación
  function rowHtml(ch) {
    var n = numOf(ch);
    var logo = ch.logo ? '<img src="' + ch.logo.replace(/"/g, '&quot;') + '" onerror="this.style.visibility=\'hidden\'">' : '<div class="ini">' + initials(ch.name) + '</div>';
    return '<div class="cell chanCell"><div class="num">' + n + '</div><div class="logoBox' + (ch.logoFlat ? ' flat' : '') + '"' + (ch.logo ? '' : ' style="background:' + colorFor(ch) + '"') + '>' + logo + '</div><div class="name"></div></div>' +
      '<div class="gap"></div><div class="cell nowCell"><div class="nowInfo"><div class="prog"></div><div class="timeLine"><div class="time"></div><div class="track"><div class="bar"></div></div></div></div><div class="eq hidden"><i></i><i></i><i></i></div></div>' +
      '<div class="gap"></div><div class="cell nextCell"><div class="nameNext"></div><div class="timeLine"><div class="time timeNext"></div><div class="track"></div></div></div>';
  }
  function renderList() {
    var box = $('list'); box.innerHTML = '';
    shown.forEach(function (ch) {
      var r = document.createElement('div'); r.className = 'row'; r.innerHTML = rowHtml(ch);
      r.querySelector('.name').textContent = ch.name; box.appendChild(r);
    });
    bindEpgRows(); repaintRows(); centerList();
  }
  function bindEpgRows() {
    var rows = $('list').children, d = new Date();
    for (var i = 0; i < rows.length; i++) {
      var ch = shown[i], s = Epg.slotFor(ch), r = rows[i];
      if (s && s.now) {
        r.querySelector('.prog').textContent = s.now.title; r.querySelector('.time').textContent = fmtRange(s.now.start, s.now.stop);
        r.querySelector('.nameNext').textContent = s.next ? s.next.title : 'Programación';
        r.querySelector('.timeNext').textContent = s.next ? fmtRange(s.next.start, s.next.stop) : '';
        r.querySelector('.bar').style.transform = 'scaleX(' + s.progress + ')';
      } else {
        r.querySelector('.prog').textContent = 'En directo'; r.querySelector('.time').textContent = slotHour(d.getHours());
        r.querySelector('.nameNext').textContent = 'Programación'; r.querySelector('.timeNext').textContent = slotHour(d.getHours() + 1);
        r.querySelector('.bar').style.transform = 'scaleX(' + (d.getMinutes() / 60) + ')';
      }
    }
  }
  // Siempre UN solo canal marcado (07-11); las barritas en el que suena
  function repaintRows() {
    var rows = $('list').children;
    for (var i = 0; i < rows.length; i++) {
      rows[i].classList.toggle('on', i === selected);
      rows[i].querySelector('.eq').classList.toggle('hidden', !(playing && shown[i].id === playing.id));
    }
  }
  // El elegido al centro, salvo los primeros y últimos, sin espacio vacío (1.9.161) y sin animación (1.9.153)
  function centerList() {
    var view = $('listBox').clientHeight - 8, total = shown.length * ROW_H;
    var off = selected * ROW_H - (view - 90) / 2;
    off = Math.max(0, Math.min(off, Math.max(0, total - view)));
    $('list').style.transform = 'translateY(' + (-off) + 'px)';
  }
  var heroTimer = null;
  function moveSel(d) {
    if (!shown.length) return;
    selected = ((selected + d) % shown.length + shown.length) % shown.length;
    repaintRows(); centerList();
    clearTimeout(heroTimer); heroTimer = setTimeout(paintHero, 160); // el recuadro de arriba cuando el foco se detiene (1.9.54)
  }
  function paintHero() {
    var ch = shown[selected]; if (!ch) return;
    var slot = Epg.slotFor(ch), art = (slot && slot.now && slot.now.image) || ch.image;
    var box = $('heroImgBox'), a = $('heroArt'), lg = $('heroLogo'), ini = $('heroIni');
    box.style.background = 'linear-gradient(135deg, ' + colorFor(ch) + ', #0B0D10)';
    ini.textContent = ''; lg.style.visibility = 'hidden';
    function noArt() {
      a.style.visibility = 'hidden';
      if (ch.logo) logoImg(lg, ch.logo); else ini.textContent = initials(ch.name);
    }
    if (art) { a.style.visibility = 'hidden'; a.onload = function () { a.style.visibility = ''; }; a.onerror = function () { if (ch.image && a.src !== ch.image) a.src = ch.image; else noArt(); }; a.src = art; }
    else noArt();
    $('heroLabel').textContent = playing && ch.id === playing.id ? 'ESTÁS VIENDO' : 'EN VIVO';
    var wl = $('heroWlogo'), wsrc = ch.whiteLogoSvg || ch.whiteLogo;
    if (wsrc) { wl.classList.remove('hidden'); wl.style.height = (34 * ch.whiteLogoScale / 100) + 'px'; wl.style.maxWidth = (200 * ch.whiteLogoScale / 100) + 'px'; logoImg(wl, wsrc); }
    else wl.classList.add('hidden');
    var name = slot && slot.now ? slot.now.title : ch.name;
    $('heroName').textContent = name;
    var desc = $('heroDesc');
    desc.classList.toggle('l2', $('heroName').scrollHeight > 50); // nombre en 2 líneas → descripción en 2; si no, 3 (1.9.154)
    heroDescFit(desc, slot && slot.now ? (slot.now.desc || ch.description || '') : (ch.description || 'Canal en directo · ' + ch.category + ' · ' + slotHour(new Date().getHours())));
  }

  // ---------- números del control ----------
  function digit(dg) {
    typed = (typed + dg).slice(-4);
    clearTimeout(typedTimer);
    if (mode === 'guide') {
      typedTimer = setTimeout(function () {
        var n = parseInt(typed, 10); typed = '';
        var ch = all[Math.max(1, Math.min(all.length, n || 1)) - 1]; if (!ch) return;
        if (shown.indexOf(ch) < 0) { cat = 'Todos'; filter(); renderChips(); renderList(); }
        selected = shown.indexOf(ch); zone = 'list'; paintChips(); repaintRows(); centerList(); paintHero();
      }, 1500);
      return;
    }
    closeOverlay();
    showZap(typed);
    typedTimer = setTimeout(function () {
      var n = parseInt(typed, 10); typed = '';
      // 0 → canal 1; mayor que el último → el último (1.9.152)
      tune(all[Math.max(1, Math.min(all.length, n || 1)) - 1]);
    }, 1500);
  }

  // ---------- teclas ----------
  var K = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, OK: 13, BACK: 461, BACK2: 8, ESC: 27, CHUP: 33, CHDOWN: 34, RED: 403, GUIDE: 458, INFO: 457 };
  document.addEventListener('keydown', function (e) {
    var k = e.keyCode, handled = true;
    if ((k >= 48 && k <= 57) || (k >= 96 && k <= 105)) { digit(String(k >= 96 ? k - 96 : k - 48)); e.preventDefault(); return; }
    var back = k === K.BACK || k === K.ESC || k === K.BACK2;
    var guideKey = k === K.GUIDE || k === K.RED || k === 71 /* G */;

    if (mode === 'guide') {
      if (zone === 'side') {
        var r = Sidebar.key(k === K.UP ? 'up' : k === K.DOWN ? 'down' : k === K.RIGHT ? 'right' : k === K.OK ? 'ok' : back ? 'back' : '');
        if (r === 'leave') zone = 'list';
      } else if (back) { showGuide(false); }
      else if (guideKey) { zone = zone === 'chips' ? 'list' : 'chips'; chipFocus = cats.indexOf(cat); paintChips(); }
      else if (zone === 'chips') {
        if (k === K.LEFT) { if (chipFocus === 0) { zone = 'side'; Sidebar.enter(); } else chipFocus--; paintChips(); }
        else if (k === K.RIGHT) { chipFocus = Math.min(cats.length - 1, chipFocus + 1); paintChips(); }
        else if (k === K.DOWN) { zone = 'list'; paintChips(); }
        else if (k === K.OK) { cat = cats[chipFocus]; filter(); renderChips(); renderList(); paintHero(); }
        else handled = false;
      } else {
        if (k === K.UP) moveSel(-1);
        else if (k === K.DOWN) moveSel(1);
        else if (k === K.LEFT) { zone = 'side'; Sidebar.enter(); }
        else if (k === K.CHUP) moveSel(-1);
        else if (k === K.CHDOWN) moveSel(1);
        else if (k === K.OK) {
          var ch = shown[selected];
          if (ch && (!playing || ch.id !== playing.id)) tune(ch);
          showGuide(false);
        } else handled = false;
      }
    } else if (mode === 'overlay') {
      if (k === K.LEFT) moveRec(-1);
      else if (k === K.RIGHT) moveRec(1);
      else if (k === K.OK) activateRec();
      else if (back || k === K.UP || k === K.DOWN) closeOverlay();
      else if (guideKey) { closeOverlay(); showGuide(true); }
      else handled = false;
    } else {
      if (k === K.DOWN || k === K.CHUP) zapStep(1);
      else if (k === K.UP || k === K.CHDOWN) zapStep(-1);
      else if (k === K.OK || k === K.INFO) openOverlay();
      else if (guideKey) showGuide(true);
      else if (back) {
        if (zapVisible()) hideZap();
        else if (Date.now() - exitAt < 2000) closeApp();
        else { exitAt = Date.now(); toast('Presiona Atrás otra vez para salir'); }
      }
      else if (k === K.LEFT || k === K.RIGHT) {} // no hacen nada (1.9.301)
      else handled = false;
    }
    if (handled) e.preventDefault();
  });

  Sidebar.onAction(function (id) {
    if (id === 'live') { zone = 'list'; return; } // OK en la sección en que se está: vuelve al canal (1.9.316)
    toast('Esta sección llega en la próxima versión para LG', 2500);
  });

  function closeApp() {
    LivePlayer.stop();
    try { if (window.webOS && webOS.platformBack) { webOS.platformBack(); return; } } catch (e) {}
    window.close();
  }

  // Volver a la app tras más de 1 min: el canal se vuelve a abrir al vivo (1.9.160); con la app atrás, nada suena
  var hiddenAt = 0;
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { hiddenAt = Date.now(); LivePlayer.pause(); }
    else if (playing) { if (Date.now() - hiddenAt > 60000) tune(playing); else try { LivePlayer.video.play(); } catch (e) {} }
  });

  // Cada minuto: guía nueva si toca (1 h) y textos de AHORA / A CONTINUACIÓN al día
  setInterval(function () {
    Epg.ensure(onEpg);
    if (mode === 'guide') bindEpgRows();
  }, 60000);
  function onEpg() { bindEpgRows(); if (mode === 'guide') paintHero(); }

  // ---------- arranque ----------
  function start(list) {
    setChannels(list);
    if (!playing && all.length) {
      var last = parseInt(localStorage.getItem('lastId') || '0', 10);
      var ch = all.filter(function (c) { return c.id === last; })[0] || all[0];
      filter(); tune(ch);
    }
    if (!all.length) showGuide(true);
  }
  var saved = Api.liveSaved();
  if (saved && saved.length) start(saved);
  Api.live().then(start).catch(function () {
    if (!all.length) { $('liveStatus').textContent = 'No se pudo cargar la lista de canales.'; $('liveStatus').classList.remove('hidden'); showGuide(true); }
  });
  Epg.ensure(onEpg);
  if (Epg.ready()) onEpg();
})();
