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
  var zapTimer = null, hideZapTimer = null, overlayTimer = null, typed = '', typedTimer = null;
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

  // ---------- reloj (12 h; estilo, tamaño y transparencia en Configuración → Reloj) ----------
  function clock() {
    var d = new Date();
    // La hora va en su propio <span>: el estilo «Isla con ícono» pone un ícono antes (settings.js)
    var el = $('liveClock'), t = el.querySelector('.clkT');
    if (!t) { t = document.createElement('span'); t.className = 'clkT'; el.appendChild(t); }
    // 29-12: el texto solo se toca si cambió (antes cada 5 s, aunque fuera la misma hora: la página se volvía a acomodar)
    var txt = h12(d.getHours()) + ':' + two(d.getMinutes()) + ' ' + ampm(d.getHours());
    if (t.textContent !== txt) t.textContent = txt;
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
    tsReset();
    // Reporte (report.js, como Android): cuánto tardó el canal en verse y si venía precargado
    var t0 = Date.now(), pre = warmedAt[ch.id] && t0 - warmedAt[ch.id] < 60000 ? 'precarga liviana' : 'sin precarga';
    LivePlayer.play(ch, {
      onFirstFrame: function () {
        if (playing !== ch) return;
        if (!firstShown) {
          var ev = { canal: String(ch.name || '').slice(0, 60), ms: Date.now() - t0, como: pre };
          if (!tunedOnce) { tunedOnce = true; ev.desdeAbrir = Date.now() - Report.bootAt; Report.shown('envivo'); }
          Report.add('canal', ev);
        }
        firstShown = true; hideLoadCard(); if (zapPending && mode === 'full') { zapPending = false; showZap(); }
        preheat(ch);
      },
      onDown: function (why) { if (playing === ch) { tsReset(); reportDown(ch, why); showDown(ch); } },
      onOffline: function () { if (playing === ch) { tsReset(); waitOffline(ch); } }
    });
    repaintRows();
  }

  // Precarga liviana del zapping (LivePreheat.kt, de fábrica desde 1.9.185): el canal siguiente en la dirección en que
  // se viene cambiando y el anterior quedan con la conexión abierta y su lista principal lista (cada 20 s, por el servicio)
  var zapDir = 1, preheatTimer = null, warmedAt = {}, tunedOnce = false;
  function warmCh(ch, seg) { if (!ch) return; warmedAt[ch.id] = Date.now(); LivePlayer.warm(ch, seg); }
  function preheat(ch) {
    var turns = 0; // el trozo de video del siguiente (Mega y page:), solo el primer minuto
    clearTimeout(preheatTimer);
    preheatTimer = setTimeout(function run() {
      if (playing !== ch || !all.length) return;
      var i = numOf(ch) - 1, n = all.length;
      warmCh(all[((i + zapDir) % n + n) % n], turns++ < 3);
      if (n > 2) warmCh(all[((i - zapDir) % n + n) % n]);
      LivePlayer.megaKeep(all); // los enlaces de Mega, siempre al día
      preheatTimer = setTimeout(run, 20000);
    }, 800);
  }

  function zapStep(d) {
    if (!all.length) return;
    zapDir = d;
    var i = playing ? numOf(playing) - 1 : -1;
    tune(all[((i + d) % all.length + all.length) % all.length]);
  }

  // ---------- pantalla de carga ----------
  // Fondo (27-12, pedido del usuario; LiveActivity.paintLoadArt): la imagen del programa y, si no trae, lo elegido en /tv
  // para ese canal: gris (de fábrica), degradado de dos colores o la imagen de fondo del canal
  var loadArtOf = null;
  function paintLoadArt(ch) {
    var slot = Epg.slotFor(ch), own = ch.loadBg === 'img' ? ch.image : null, art = (slot && slot.now && slot.now.image) || own;
    loadArtOf = ch;
    setLoadArt(ch, art);
    if (!art) return;
    var im = new Image();
    im.onerror = function () { if (loadArtOf === ch) setLoadArt(ch, art !== own ? own : null); };
    im.src = art;
  }
  function setLoadArt(ch, art) {
    var la = $('loadArt'), g = /^(#[0-9a-f]{6}),(#[0-9a-f]{6})$/i.exec(ch.loadBg || '');
    la.style.backgroundImage = art ? 'url("' + art + '")' : g ? 'linear-gradient(rgba(0,0,0,.25), rgba(0,0,0,.25)), linear-gradient(135deg, ' + g[1] + ', ' + g[2] + ')' : 'none';
    la.style.backgroundColor = art ? '#000' : '#2B2B2F';
    la.classList.toggle('blur', !!art);
    la.classList.toggle('flat', !art);
  }
  function showLoadCard(ch) {
    stopDownSound();
    var lc = $('loadCard'); lc.classList.remove('hidden'); lc.style.opacity = '1';
    $('loadErr').classList.add('hidden'); $('loadPulse').classList.remove('hidden');
    $('liveClock').classList.add('busy'); // sin reloj mientras el canal carga (27-12, pedido del usuario)
    paintLoadArt(ch);
    var logo = $('loadLogo'), nm = $('loadName'), wl = ch.whiteLogoSvg || ch.whiteLogo;
    if (wl) { logo.classList.remove('hidden'); nm.classList.add('hidden'); logo.style.height = (143 * ch.whiteLogoScale / 100) + 'px'; logoImg(logo, wl); }
    else { logo.classList.add('hidden'); nm.classList.remove('hidden'); nm.textContent = ch.name; }
    var n = numOf(ch); $('loadNum').textContent = n || ''; $('loadNum').classList.toggle('hidden', !n);
  }
  function hideLoadCard() {
    stopDownSound(); $('liveClock').classList.remove('busy');
    var lc = $('loadCard'); lc.style.opacity = '0';
    setTimeout(function () { if (lc.style.opacity === '0') lc.classList.add('hidden'); }, 260);
  }
  // Canal caído (1.9.180/1.9.181): mensaje claro sobre el fondo de la carga; la guía NO se abre sola
  // Reporte de canal caído (como Android 1.9.409): sale al momento, 1 vez por aviso, a /v1/diag?src=tiempos (k «caido»,
  // ui «lg»); se lee en /v1/diag?list=1 → tiempos. Consumo: 1 petición por aviso de canal caído (raro)
  function reportDown(ch, why) {
    try {
      var u = String(ch.url || ''), m = /^https?:\/\/([^\/:?#]+)/i.exec(u);
      var ev = { canal: String(ch.name || '').slice(0, 60), por: String(why || 'error').slice(0, 200),
        host: m ? m[1] : u.slice(0, 40), enlaces: 1 + ((ch.backups && ch.backups.length) || 0), ui: (window.TVPLAT && TVPLAT.ui) || 'lg' };
      // 29-12: qué responde cada enlace en ese momento (reportes de una Samsung: «no se vio en 20 s» en canales de Claro,
      // sin saber si el servidor rechaza, no contesta o es la TV la que no sabe abrirlo). 1 pedido chico por enlace
      var links = [{ url: u, headers: ch.headers }].concat(ch.backups || []).filter(function (l) { return /^https?:\/\//i.test(l.url) && !/\.flv/i.test(l.url); }).slice(0, 3);
      Promise.all(links.map(function (l) {
        var t = Date.now(), h = l.url.split('/')[2];
        return Local.text(l.url, l.headers || {}, { timeout: 7000, stop: '#EXT' }).then(function (r) {
          return h + ': HTTP ' + r.status + ' en ' + (Date.now() - t) + ' ms' + (/#EXTM3U|<MPD/.test(r.text) ? '' : ' (no es una lista)');
        }, function (e) { return h + ': ' + (e && e.message) + ' en ' + (Date.now() - t) + ' ms'; });
      })).then(function (s) { ev.sonda = s.join(' | ').slice(0, 300); Report.add('caido', ev, true); });
    } catch (e) {}
  }
  function showDown(ch, offline) {
    showLoadCard(ch); $('liveClock').classList.remove('busy');
    $('errTitle').textContent = offline ? 'Sin conexión a internet' : 'Señal temporalmente caída';
    $('loadPulse').classList.add('hidden'); $('loadErr').classList.remove('hidden');
    var wl = ch.whiteLogoSvg || ch.whiteLogo, el = $('errLogo');
    if (wl) { el.classList.remove('hidden'); $('errName').classList.add('hidden'); logoImg(el, wl); }
    else { el.classList.add('hidden'); $('errName').classList.remove('hidden'); $('errName').textContent = ch.name; }
    $('errText').textContent = offline ? ch.name + ' vuelve solo apenas regrese la conexión.'
      : ch.name + ' no está funcionando en este momento.\nPrueba con otro canal o vuelve más tarde.';
    if (!offline && liveShown()) { clearTimeout(downSoundTimer); downWait = DOWN_SOUND_FIRST_MS; downSoundTimer = setTimeout(playDownSound, DOWN_SOUND_FIRST_MS); }
  }

  // ---------- canal caído y sin internet (LiveActivity: waitOffline / netBack 1.9.197, audio 1.9.295 / 1.9.307) ----------
  // Sin internet un canal no está caído: «Sin conexión a internet» y, apenas el sistema dice que volvió la conexión, el
  // canal se vuelve a abrir solo al vivo (también si quedó el aviso de canal caído o el reproductor con error).
  var waitingNet = false, downAudio = null, downSoundTimer = null;
  var DOWN_SOUND_FIRST_MS = 20000, DOWN_SOUND_MAX_MS = 300000, downWait = DOWN_SOUND_FIRST_MS;
  function waitOffline(ch) {
    if (playing !== ch) return;
    waitingNet = true;
    LivePlayer.stop();
    showDown(ch, true);
  }
  function netBack() {
    if (document.hidden || !playing || App.section() !== 'live') return;
    var base = playing;
    var stuck = waitingNet || !$('loadErr').classList.contains('hidden') || LivePlayer.failed();
    if (!stuck) return;
    waitingNet = false;
    // Un momento para que la conexión quede firme (DNS, ruta) y se abre el canal de nuevo, al vivo
    setTimeout(function () { if (!document.hidden && playing === base) tune(base); }, 1500);
  }
  Net.onBack(netBack);
  // Audio del canal caído (canal_caido.mp3, 5 s): la 1.ª vez a los 20 s y después cada vez el doble desde que termina
  // (40 s, 80 s… hasta 5 min). Sin internet no suena.
  // 11-12 (el usuario en la LG: «al estar en el catálogo sigue sonando lo de canal en mantenimiento»): el canal podía
  // terminar de fallar DESPUÉS de irse a otra sección (p. ej. a los 20 s sin verse) y el aviso volvía a armar el audio.
  // Ahora solo suena con En vivo a la vista.
  function liveShown() { return !document.hidden && (!window.App || !App.section || App.section() === 'live'); }
  function playDownSound() {
    if (!liveShown()) { stopDownSound(); return; }
    try {
      if (!downAudio) {
        downAudio = new Audio('media/canal_caido.mp3');
        downAudio.onended = function () {
          clearTimeout(downSoundTimer);
          downWait = Math.min(downWait * 2, DOWN_SOUND_MAX_MS);
          downSoundTimer = setTimeout(playDownSound, downWait);
        };
      }
      downAudio.currentTime = 0;
      var pr = downAudio.play(); if (pr && pr.catch) pr.catch(function () { stopDownSound(); });
    } catch (e) { stopDownSound(); }
  }
  function stopDownSound() {
    clearTimeout(downSoundTimer); downSoundTimer = null;
    if (downAudio) { try { downAudio.onended = null; downAudio.pause(); } catch (e) {} downAudio = null; }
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
    try { var c = $('guideBlur').getContext('2d'); c.drawImage(LivePlayer.el(), 0, 0, 192, 108); } catch (e) {}
  }
  function showGuide(show) {
    if (show) {
      closeOverlay(); hideZapNow(); tsClose();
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
  var heroTimer = null, warmTimer = null;
  // 02-01-2027: un canal de Mega o page: que queda marcado 0,4 s deja listo su comienzo (al apretar OK parte sin esperar)
  function warmSoon(ch) {
    clearTimeout(warmTimer);
    if (!ch || !/^(mega|page):/i.test(ch.url) || (playing && playing.id === ch.id)) return;
    warmTimer = setTimeout(function () { warmCh(ch, true); }, 400);
  }
  function moveSel(d) {
    if (!shown.length) return;
    selected = ((selected + d) % shown.length + shown.length) % shown.length;
    repaintRows(); centerList();
    clearTimeout(heroTimer); heroTimer = setTimeout(paintHero, 160); // el recuadro de arriba cuando el foco se detiene (1.9.54)
    warmSoon(shown[selected]);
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

  // ---------- pausar y retroceder (LiveTimeshift.kt, diseño «A · tres botones grandes») ----------
  // Se abre con Play/Pausa, Retroceder o Adelantar del control. Con la barra a la vista: izquierda/derecha entre botones,
  // OK, Atrás cierra (en la lista de capítulos vuelve a los botones), arriba/abajo cierran. Se esconde a los 10 s salvo
  // en pausa. Arriba a la izquierda, aviso «En pausa» / «Atrasado 1 minuto» mientras no se está en el vivo.
  var ts = { shown: false, sel: 0, acts: [], past: false, pasts: [] }, tsHideTimer = null, tsTick = null;
  var IC = {
    back: '<svg viewBox="0 0 24 24"><path class="ic" d="M7.2 5.7 A8.5 8.5 0 1 0 13.5 4.6" fill="none" stroke="#fff" stroke-width="2.2" stroke-linecap="round"/><path class="ic" fill="#fff" d="M13.5 1 L13.5 8.5 L8.5 4.75 Z"/><text class="ic" x="12" y="16" text-anchor="middle" font-size="7.5" font-weight="700" fill="#fff">30</text></svg>',
    pause: '<svg viewBox="0 0 24 24"><rect class="ic" x="5" y="4" width="5" height="16" rx="1" fill="#fff"/><rect class="ic" x="14" y="4" width="5" height="16" rx="1" fill="#fff"/></svg>',
    play: '<svg viewBox="0 0 24 24"><path class="ic" fill="#fff" d="M6 3.5 L20 12 L6 20.5 Z"/></svg>',
    live: '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="7.5" fill="#E53935"/></svg>',
    past: '<svg viewBox="0 0 24 24"><g class="ic" fill="#fff"><circle cx="4.5" cy="6" r="1.6"/><rect x="8.5" y="4.8" width="12.5" height="2.4" rx="1"/><circle cx="4.5" cy="12" r="1.6"/><rect x="8.5" y="10.8" width="12.5" height="2.4" rx="1"/><circle cx="4.5" cy="18" r="1.6"/><rect x="8.5" y="16.8" width="12.5" height="2.4" rx="1"/></g></svg>'
  };
  function tsHuman(ms) {
    var t = Math.floor((Math.max(0, ms) + 5000) / 10000) * 10, m = Math.floor(t / 60), sec = t % 60;
    if (m === 0) return t <= 10 ? 'unos segundos' : t + ' segundos';
    var mm = m === 1 ? '1 minuto' : m + ' minutos';
    return sec === 0 || m >= 5 ? mm : mm + ' y ' + sec + ' segundos';
  }
  function tsShort(ms) {
    var t = Math.floor((Math.max(0, ms) + 5000) / 10000) * 10, m = Math.floor(t / 60), sec = t % 60;
    return m === 0 ? Math.max(10, t) + ' S' : (sec === 0 || m >= 5 ? m + ' MIN' : m + ' MIN ' + sec + ' S');
  }
  function tsAgo(ms) { var m = Math.floor(ms / 60000); if (m < 60) return m + ' min'; var h = Math.floor(m / 60), r = m % 60; return r ? h + ' h ' + r + ' min' : h + ' h'; }
  function tsWanted(st) { var a = ['back', 'pause', 'live']; if (st.sim) a.push('past'); return a; }
  function tsLabel(x, st) {
    if (x === 'back') return ['Volver', '30 segundos atrás'];
    if (x === 'pause') return st.paused ? ['Seguir', 'Continuar viendo'] : ['Pausar', 'Detener la imagen'];
    if (x === 'live') return ['En vivo', 'Volver a lo de ahora'];
    return ['Capítulos', 'Ver los anteriores'];
  }
  function tsBuild(st) {
    ts.acts = tsWanted(st); var box = $('tsButtons'); box.innerHTML = ''; box.classList.remove('past');
    ts.acts.forEach(function (x) {
      var b = document.createElement('div'); b.className = 'tsBtn';
      b.innerHTML = '<span class="ico"></span><div class="col"><div class="t1"></div><div class="t2"></div></div>';
      box.appendChild(b);
    });
    tsLabels(st); tsStyle();
  }
  function tsLabels(st) {
    var kids = $('tsButtons').children;
    ts.acts.forEach(function (x, i) {
      var l = tsLabel(x, st), b = kids[i]; if (!b) return;
      var ic = x === 'pause' ? (st.paused ? IC.play : IC.pause) : IC[x];
      if (b._ic !== ic) { b.querySelector('.ico').innerHTML = ic; b._ic = ic; }
      b.querySelector('.t1').textContent = l[0]; b.querySelector('.t2').textContent = l[1];
    });
  }
  function tsStyle() {
    var kids = $('tsButtons').children;
    for (var i = 0; i < kids.length; i++) kids[i].classList.toggle('on', i === ts.sel);
    if (ts.past) {
      var on = kids[ts.sel], box = $('tsButtons');
      if (on) box.scrollLeft = Math.max(0, on.offsetLeft - box.offsetLeft - 40);
    }
  }
  function tsTitle() {
    var slot = playing ? Epg.slotFor(playing) : null;
    return slot && slot.now ? slot.now.title : (playing ? playing.name : '');
  }
  function tsPaint() {
    clearTimeout(tsTick);
    var st = LivePlayer.state();
    if (!st) { $('tsBadge').classList.add('hidden'); if (ts.shown) tsClose(); return; }
    var live = st.behindMs < 5000 && !st.paused;
    var badge = !ts.shown && !live && (st.paused || st.user) && mode === 'full';
    $('tsBadge').classList.toggle('hidden', !badge);
    $('tsBadge').textContent = st.paused ? 'En pausa' : 'Atrasado ' + tsHuman(st.behindMs);
    if (ts.shown) {
      $('tsTitle').textContent = tsTitle();
      var tag = $('tsTag');
      tag.textContent = st.paused ? 'EN PAUSA' : live ? 'EN VIVO' : 'ATRASADO ' + tsShort(st.behindMs);
      tag.className = live ? 'live' : 'late';
      $('tsSentence').textContent = st.paused && st.behindMs >= 5000 ? 'Pausado. Vas ' + tsHuman(st.behindMs) + ' atrasado.' :
        st.paused ? 'Pausado. Elige «Seguir» para continuar.' : live ? 'Estás viendo lo que pasa ahora.' : 'Estás viendo lo que pasó hace ' + tsHuman(st.behindMs) + '.';
      if (!ts.past) { if (tsWanted(st).join() !== ts.acts.join()) { var c = ts.acts[ts.sel]; tsBuild(st); ts.sel = Math.max(0, ts.acts.indexOf(c)); tsStyle(); } else tsLabels(st); }
    }
    if (ts.shown || st.paused || (st.user && st.behindMs > 5000)) tsTick = setTimeout(tsPaint, 500);
  }
  function tsTouch() {
    clearTimeout(tsHideTimer);
    tsHideTimer = setTimeout(function again() { var st = LivePlayer.state(); if (st && st.paused) tsHideTimer = setTimeout(again, 10000); else tsClose(); }, 10000);
  }
  function tsOpen(focusPause) {
    var st = LivePlayer.state(); if (!st || mode !== 'full') return;
    if (ts.shown) {
      if (ts.past) { ts.past = false; var c = ts.acts[ts.sel]; tsBuild(st); ts.sel = Math.max(0, ts.acts.indexOf(c)); tsStyle(); }
      tsTouch(); tsPaint(); return;
    }
    hideZapNow();
    ts.shown = true; ts.past = false; tsBuild(st);
    ts.sel = focusPause ? Math.max(0, ts.acts.indexOf('pause')) : 0; tsStyle();
    var p = $('tsPanel'); p.classList.add('off'); p.classList.remove('hidden'); void p.offsetWidth; p.classList.remove('off');
    tsTouch(); tsPaint();
  }
  function tsClose() {
    if (!ts.shown) return;
    ts.shown = false; ts.past = false; clearTimeout(tsHideTimer);
    var p = $('tsPanel'); p.classList.add('off');
    setTimeout(function () { if (!ts.shown) p.classList.add('hidden'); }, 220);
    tsPaint();
  }
  function tsReset() {
    ts.shown = false; ts.past = false; clearTimeout(tsHideTimer); clearTimeout(tsTick);
    $('tsPanel').classList.add('hidden'); $('tsBadge').classList.add('hidden');
  }
  function tsShowPasts() {
    var list = LivePlayer.pasts(); if (!list || !list.length) return;
    ts.pasts = list; ts.past = true;
    var box = $('tsButtons'); box.innerHTML = ''; box.classList.add('past');
    var now = Date.now();
    list.forEach(function (p) {
      var ago = now - p.startedAt, el = document.createElement('div'); el.className = 'tsPast';
      el.textContent = 'E' + p.item.e + ' · ' + p.item.title + '  ·  ' + (ago < 60000 ? 'ahora' : 'hace ' + tsAgo(ago));
      box.appendChild(el);
    });
    ts.sel = list.length - 1; tsStyle();
  }
  function tsBackToButtons() { ts.past = false; var st = LivePlayer.state(); if (st) tsBuild(st); ts.sel = Math.max(0, ts.acts.indexOf('past')); tsStyle(); }
  function tsActivate() {
    if (ts.past) { var p = ts.pasts[ts.sel]; if (p) LivePlayer.pickPast(p); tsBackToButtons(); tsPaint(); return; }
    var x = ts.acts[ts.sel];
    if (x === 'back') LivePlayer.back();
    else if (x === 'pause') LivePlayer.pauseToggle();
    else if (x === 'live') { LivePlayer.toLive(); tsClose(); }
    else if (x === 'past') { tsShowPasts(); return; }
    tsPaint();
  }
  function tsKey(k, back) {
    tsTouch();
    var n = $('tsButtons').children.length;
    if (k === 37) { if (ts.sel > 0) { ts.sel--; tsStyle(); } }
    else if (k === 39) { if (ts.sel < n - 1) { ts.sel++; tsStyle(); } }
    else if (k === 13) tsActivate();
    else if (back) { if (ts.past) tsBackToButtons(); else tsClose(); }
    else if (k === 38 || k === 40) tsClose();
    else return false;
    return true;
  }
  // Teclas del control: Play 415, Pausa 19, Play/Pausa 463 (y espacio en el PC), Retroceder 412, Adelantar 417
  function mediaKey(k) {
    if (k === 415 || k === 19 || k === 463 || k === 10252 || k === 32) {
      var st = LivePlayer.state(); if (!st) return true;
      if (k === 463 || k === 10252 || k === 32 || (k === 19 && !st.paused) || (k === 415 && st.paused)) LivePlayer.pauseToggle();
      tsOpen(true); return true;
    }
    if (k === 412) { if (LivePlayer.state()) { LivePlayer.back(); tsOpen(false); } return true; }
    if (k === 417) { if (LivePlayer.state()) { LivePlayer.toLive(); tsOpen(false); } return true; }
    return false;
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
    warmSoon(all[Math.max(1, Math.min(all.length, parseInt(typed, 10) || 1)) - 1]);
    typedTimer = setTimeout(function () {
      var n = parseInt(typed, 10); typed = '';
      // 0 → canal 1; mayor que el último → el último (1.9.152)
      tune(all[Math.max(1, Math.min(all.length, n || 1)) - 1]);
    }, 1500);
  }

  // ---------- teclas ----------
  var K = { LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, OK: 13, BACK: 461, BACK2: 8, ESC: 27, CHUP: 33, CHDOWN: 34, RED: 403, GUIDE: 458, INFO: 457 };
  document.addEventListener('keydown', function (e) {
    if (App.section() !== 'live') return; // las demás secciones tienen sus teclas (app.js)
    var k = e.keyCode, handled = true;
    if ((k >= 48 && k <= 57) || (k >= 96 && k <= 105)) { digit(String(k >= 96 ? k - 96 : k - 48)); e.preventDefault(); return; }
    var back = k === K.BACK || k === K.ESC || k === K.BACK2;
    var guideKey = k === K.GUIDE || k === K.RED || k === 71 /* G */;

    if (mode === 'full' && ts.shown && tsKey(k, back)) { e.preventDefault(); return; }
    if (mode !== 'guide' && [415, 19, 463, 10252, 412, 417].indexOf(k) >= 0) { closeOverlay(); if (mediaKey(k)) { e.preventDefault(); return; } }
    if (mode === 'full' && k === 32 && mediaKey(k)) { e.preventDefault(); return; }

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
        else App.backHome(); // base Catálogo: vuelve al Catálogo; base En vivo: «Presiona Atrás otra vez para salir»
      }
      else if (k === K.LEFT || k === K.RIGHT) {} // no hacen nada (1.9.301)
      else handled = false;
    }
    if (handled) e.preventDefault();
  });

  // Con En vivo de base (Configuración → «Al abrir la app: En vivo»): el Catálogo, la Búsqueda y la ficha van encima (app.js).
  // Al irse, el canal queda en pausa (como LiveActivity.onStop); al volver, si pasó más de 1 min se vuelve a abrir al vivo
  // (1.9.160) y si no, sigue. Con el Catálogo de base (de fábrica, 13-12), al irse el canal se apaga y al volver se abre de nuevo
  var leftAt = 0, stoppedOnLeave = false;
  App.register('live', {
    leave: function (to) {
      leftAt = Date.now();
      // Con el Catálogo de base (13-12), dejar En vivo lo apaga (como cerrar LiveActivity en Android); si no, en pausa
      stoppedOnLeave = App.home() !== 'live' && to !== 'vod';
      if (stoppedOnLeave) { LivePlayer.stop(); hideLoadCard(); } else LivePlayer.pause();
      stopDownSound(); clearTimeout(preheatTimer);
      if (mode === 'guide') zone = 'list';
      Sidebar.leave();
    },
    enter: function (opts) {
      Sidebar.setActive('live'); Sidebar.leave();
      zone = 'list';
      // Con el Catálogo de base, la 1.ª vez se abre el último canal visto y, si se llegó por el menú, con la guía (como Android)
      var fresh = !playing;
      if (opts && opts.fromMenu && App.home() !== 'live') opts.guide = true;
      if (fresh && all.length) tuneLast();
      if (opts && opts.guide && mode !== 'guide') showGuide(true);
      Sidebar.show(mode === 'guide');
      // Si se vio una película (el reproductor soltó el canal para dejarle el decodificador), se abre de nuevo
      if (playing && !fresh) { if (stoppedOnLeave || Date.now() - leftAt > 60000 || !LivePlayer.el().currentSrc) tune(playing); else try { LivePlayer.el().play(); } catch (e) {} }
    },
    // OK en «En vivo» estando en En vivo: vuelve al canal marcado de la guía (1.9.316)
    home: function () { zone = 'list'; },
    sideBack: function () { zone = 'list'; }
  });


  // Volver a la app tras más de 1 min: el canal se vuelve a abrir al vivo (1.9.160); con la app atrás, nada suena
  var hiddenAt = 0;
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { hiddenAt = Date.now(); LivePlayer.pause(); stopDownSound(); }
    else if (playing && App.section() === 'live') { if (Date.now() - hiddenAt > 60000) tune(playing); else try { LivePlayer.el().play(); } catch (e) {} }
  });

  // Cada minuto: guía nueva si toca (1 h) y textos de AHORA / A CONTINUACIÓN al día
  setInterval(function () {
    Epg.ensure(onEpg);
    if (mode === 'guide') bindEpgRows();
  }, 60000);
  function onEpg() { bindEpgRows(); if (loadArtOf && !$('loadCard').classList.contains('hidden')) paintLoadArt(loadArtOf); if (mode === 'guide') paintHero(); }

  // ---------- arranque ----------
  function tuneLast() {
    var last = parseInt(localStorage.getItem('lastId') || '0', 10);
    var ch = all.filter(function (c) { return c.id === last; })[0] || all[0];
    filter(); tune(ch);
  }
  function start(list) {
    setChannels(list);
    if (App.section() !== 'live') return; // 13-12: con el Catálogo de base, el canal se abre recién al entrar a En vivo
    if (!playing && all.length) tuneLast();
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
