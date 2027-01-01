// Búsqueda de la TV (como tv/SearchActivity.kt + tv/SearchKit.kt, 1.9.242 → 1.9.333), con el mismo diseño:
// - A la izquierda lo escrito (con la rayita azul que parpadea), el teclado propio (letras con Ñ en 7 columnas, «123» /
//   «ABC», arriba Espacio, Borrar y Voz) y debajo las búsquedas recientes (con el ícono de historial) o, escribiendo, las
//   sugerencias para completar (con la lupa). Nunca el teclado del sistema; un teclado físico también escribe.
// - A la derecha, sin escribir: «Explorar por categoría» (píldoras) y «Sugerencias para ti» (del inicio guardado);
//   escribiendo, los resultados en 5 columnas, UNA sola vez y todos juntos (1.9.255).
// - «Mostrando resultados para «harry potter»» si la API corrigió lo escrito.
// Consumo: 1 búsqueda a la API por lo escrito (0,15 s después de la última letra; lo ya buscado se recuerda 10 min).
// Diferencia con Android (por ahora): no les pregunta a GnulaHD ni a NetMirror desde la TV (LiveSearch), solo a la API.
var Search = (function () {
  var $ = function (id) { return document.getElementById(id); };
  var COLS = 4, KEY = 46, GAP = 6, LIST_MAX = 5;
  var LETTERS = ['abcdefg', 'hijklmn', 'ñopqrst', 'uvwxyz'], NUMBERS = ['1234567', "890&':-", '.,!?()/', '+#@";_'];
  var CATEGORIES = [['Acción', 'acción'], ['Comedia', 'comedia'], ['Terror', 'terror'], ['Animación', 'animación'], ['Anime', 'anime'],
    ['Romance', 'romance'], ['Suspenso', 'suspenso'], ['Ciencia ficción', 'ciencia ficción'], ['Aventura', 'aventura'], ['Drama', 'drama'],
    ['Infantiles', 'infantil'], ['Documentales', 'documental'], ['Navidad', 'navidad'], ['Doramas', 'doramas'], ['Series turcas', 'series turcas'],
    ['Telenovelas', 'telenovelas'], ['Marvel', 'marvel'], ['Disney', 'disney']];
  var ICON = {
    back: '<svg viewBox="0 0 24 24"><path fill="none" stroke="currentColor" stroke-width="2" d="M8.5,5H20a1.5,1.5 0,0 1,1.5 1.5v11A1.5,1.5 0,0 1,20 19H8.5L2.5,12Z"/><path fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" d="M11.5,9l5,6M16.5,9l-5,6"/></svg>',
    mic: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M12,14.5c1.66,0 3,-1.34 3,-3V5.5c0,-1.66 -1.34,-3 -3,-3S9,3.84 9,5.5v6C9,13.16 10.34,14.5 12,14.5z"/><path fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" d="M6,11.5c0,3.31 2.69,6 6,6s6,-2.69 6,-6 M12,17.5V21 M9,21h6"/></svg>',
    history: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M13,3a9,9 0,0 0,-9,9H1l3.89,3.89 0.07,0.14L9,12H6c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zM12,8v5l4.28,2.54 0.72,-1.21 -3.5,-2.08V8H12z"/></svg>',
    search: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><path d="M10.5,4 a6.5,6.5 0 1,0 0.001,0 Z"/><path d="M15.4,15.4 L20,20"/></svg>'
  };
  var root = $('search'), q = '', numbers = false, keys = [], kr = 1, kc = 0, zone = 'keys';
  var listRows = [], li = 0, results = [], ri = 0, header = false, chipEls = [], ci = 0, tall = 188;
  var timer = null, token = 0, cache = {}, corrections = {}, lastItems = [], focusResults = false;

  // ---------- teclado ----------
  function buildKeyboard() {
    var box = $('sKeys'); box.innerHTML = ''; keys = [];
    function key(label, span, fn, opts) {
      opts = opts || {};
      var el = document.createElement('div'); el.className = 'sKey';
      el.style.width = (KEY * span + GAP * (span - 1)) + 'px';
      el.innerHTML = opts.icon ? '<span class="sKIcon">' + ICON[opts.icon] + '</span><span class="sKSmall">' + label + '</span>' :
        '<span style="font-size:' + (opts.sp || 22) + 'px">' + Cat.esc(label) + '</span>';
      return { el: el, fn: fn };
    }
    var top = [key('Espacio', 3, function () { type(' '); }, { sp: 17 }), key('Borrar', 2, backspace, { icon: 'back' }),
      key('Voz', 2, voice, { icon: 'mic' })];
    var rowsK = [top];
    (numbers ? NUMBERS : LETTERS).forEach(function (line, r, all) {
      var row = line.split('').map(function (ch) { return key(ch.toUpperCase(), 1, function () { type(ch); }); });
      if (r === all.length - 1) row.push(key(numbers ? 'ABC' : '123', 1, toggleNumbers, { sp: 16 }));
      rowsK.push(row);
    });
    rowsK.forEach(function (row) {
      var r = document.createElement('div'); r.className = 'sKRow';
      row.forEach(function (k) { r.appendChild(k.el); }); box.appendChild(r);
    });
    keys = rowsK;
  }
  // Voz: en Samsung se abre el teclado de la TV para dictar (tizen.js); en LG, lo mismo con un campo propio (lgVoice)
  function voice() {
    if (window.TVPLAT && TVPLAT.voice) {
      App.toast('Habla con el micrófono del teclado de la TV y aprieta Listo', 4000);
      TVPLAT.voice(q, function (t) { setQ(String(t || '').replace(/\s+/g, ' ').replace(/^ /, '').slice(0, 60)); });
      return;
    }
    lgVoice();
  }
  // LG (16-12, el usuario: «al apretar el micrófono abre el asistente, no deja hablarle a la app»). webOS no le da el
  // micrófono a una app web: el control solo dicta dentro de un campo de texto de verdad que esté enfocado (si no, abre
  // el asistente). Se pone un campo invisible sobre el buscador y se enfoca: sale el teclado de la TV, que trae su
  // micrófono, y el botón del micrófono del control también escribe ahí. Lo dictado pasa a la búsqueda al momento;
  // OK/Listo cierra, Atrás cierra sin cambiar nada.
  var vIn = null, vStart = '';
  function clean(t) { return String(t || '').replace(/\s+/g, ' ').replace(/^ /, '').slice(0, 60); }
  function lgVoiceDone(ok) {
    var el = vIn; if (!el) return; vIn = null;
    var t = String(el.value || '').trim();
    try { el.blur(); } catch (e) {}
    if (el.parentNode) el.parentNode.removeChild(el);
    setQ(clean(ok && t ? t : vStart));
  }
  function lgVoice() {
    if (vIn) lgVoiceDone(false);
    var el = document.createElement('input');
    // Parte vacío: lo dicho REEMPLAZA lo que había (como Android 1.9.439); si no se dice nada, queda lo de antes
    el.type = 'text'; el.value = ''; el.setAttribute('autocomplete', 'off'); el.setAttribute('autocorrect', 'off');
    el.style.cssText = 'position:absolute;left:120px;top:40px;width:600px;height:50px;font-size:26px;opacity:0.01;z-index:50;';
    el.addEventListener('input', function () { if (vIn === el && el.value.trim()) setQ(clean(el.value)); });
    el.addEventListener('blur', function () { setTimeout(function () { if (vIn === el) lgVoiceDone(true); }, 0); });
    document.body.appendChild(el);
    vIn = el; vStart = q || '';
    setTimeout(function () { try { el.focus(); } catch (e) {} }, 0);
    App.toast('Aprieta el micrófono del control (o el del teclado) y habla', 4000);
  }
  // Con el campo abierto, las teclas son del teclado de la TV, no de la app
  window.addEventListener('keydown', function (e) {
    if (!vIn || document.activeElement !== vIn) return;
    e.stopImmediatePropagation();
    if (e.keyCode === 13) { e.preventDefault(); lgVoiceDone(true); }
    else if (e.keyCode === 461 || e.keyCode === 27) { e.preventDefault(); lgVoiceDone(false); }
  }, true);
  function toggleNumbers() { numbers = !numbers; buildKeyboard(); kr = keys.length - 1; kc = keys[kr].length - 1; paint(); }

  function setQ(t) {
    q = t;
    var el = $('sQuery'); el.textContent = q || 'Buscar película o serie'; el.classList.toggle('hint', !q);
    // 1.9.1: sin la rayita azul que parpadea (como Android 1.9.399: el usuario no la quiso)
    $('sQuery').scrollLeft = 99999;
    onText();
  }
  function type(s) { if (s === ' ' && (!q || / $/.test(q))) return; if (q.length >= 60) return; setQ(q + s); }
  function backspace() { if (q) setQ(q.slice(0, -1)); }

  // ---------- lista de abajo (recientes o para completar) ----------
  function recent() { try { return JSON.parse(localStorage.getItem(Fam.k('search_recent')) || '[]'); } catch (e) { return []; } }
  function remember(t) {
    t = String(t || '').trim().replace(/\s+/g, ' '); if (t.length < 2) return;
    var kk = Cat.norm(t), list = [t].concat(recent().filter(function (x) { return Cat.norm(x) !== kk; }));
    try { localStorage.setItem(Fam.k('search_recent'), JSON.stringify(list.slice(0, 8))); } catch (e) {}
    Fam.event({ t: 'q', q: t }); // 14-12: lo buscado cuenta para el algoritmo del perfil
  }
  function fillList(title, rows, onPick, extra, icon) {
    var box = $('sList'); box.innerHTML = ''; listRows = [];
    $('sListTitle').textContent = title || ''; $('sListTitle').classList.toggle('hidden', !(title && rows.length));
    if (!rows.length) { if (zone === 'list') { zone = 'keys'; } return; }
    rows.slice(0, LIST_MAX).forEach(function (r) {
      var el = document.createElement('div'); el.className = 'sLRow';
      el.innerHTML = (icon ? '<span class="sLIcon">' + ICON[icon] + '</span>' : '') + '<span class="sLText">' + Cat.esc(r) + '</span>';
      box.appendChild(el); listRows.push({ el: el, fn: function () { onPick(r); } });
    });
    if (extra) {
      var el = document.createElement('div'); el.className = 'sLRow muted'; el.innerHTML = '<span class="sLText">' + Cat.esc(extra[0]) + '</span>';
      box.appendChild(el); listRows.push({ el: el, fn: extra[1] });
    }
    li = Math.min(li, listRows.length - 1);
  }
  function showRecent() {
    fillList('Búsquedas recientes', recent(), pick, ['Borrar búsquedas recientes', function () {
      zone = 'keys'; try { localStorage.removeItem(Fam.k('search_recent')); } catch (e) {} showRecent(); paint();
    }], 'history');
  }
  function matches(name, qq) {
    var words = Cat.norm(qq).split(' ').filter(Boolean); if (!words.length) return false;
    var n = Cat.norm(name).split(' '), joined = n.join('');
    return words.every(function (w) { return n.some(function (x) { return x.indexOf(w) === 0; }); }) || (words.length === 1 && words[0].length >= 4 && joined.indexOf(words[0]) >= 0);
  }
  function score(title, qq) { var t = Cat.norm(title), n = Cat.norm(qq); return t === n ? 0 : t.indexOf(n) === 0 ? 1 : matches(title, qq) ? 2 : 3; }
  function completions(itemsL, qq) {
    var qn = Cat.norm(qq), seen = {}, out = [];
    itemsL.slice().sort(function (a, b) { return score(a.title, qq) - score(b.title, qq) || Cat.norm(a.title).length - Cat.norm(b.title).length; })
      .forEach(function (it) {
        var n = Cat.norm(it.title);
        if (out.length >= LIST_MAX || n === qn || !n || !matches(it.title, qq) || seen[n]) return;
        seen[n] = 1; out.push(it.title);
      });
    return out;
  }
  // Escribe el texto entero (reciente, sugerencia o categoría) y el foco pasa a los resultados cuando lleguen
  function pick(t) { zone = 'keys'; focusResults = true; setQ(t); paint(); }

  // Lo que ya está en el equipo y se parece (SearchKit.local): Continuar viendo, Mi lista, el inicio guardado
  function local(qq) {
    if (Cat.norm(qq).length < 2) return [];
    var pool = {}, list = [];
    function add(it) { if (it && it.id && !pool[it.id] && it.title) { pool[it.id] = 1; list.push(it); } }
    Cat.cwVisible().forEach(function (o) { add({ id: o.id, type: o.type || 'movie', title: o.title, poster: o.poster }); });
    Cat.myList().forEach(add);
    (Cat.homeCached() || []).forEach(function (r) { r.items.forEach(add); });
    return list.filter(function (it) { return matches(it.title, qq); }).map(function (it, i) { return [it, i]; })
      .sort(function (a, b) { return score(a[0].title, qq) - score(b[0].title, qq) || a[1] - b[1]; }).map(function (x) { return x[0]; }).slice(0, 24);
  }

  // ---------- resultados ----------
  function show(cards, withHeader) {
    var box = $('sResults'); box.innerHTML = ''; results = []; chipEls = []; header = !!withHeader; scrollY = 0;
    // 09-12 (como Android 1.9.417): las fichas de los primeros resultados se piden juntas (1 pedido): abren al instante
    if (!withHeader) Cat.prefetch(cards.filter(function (c) { return c.id && c.id.charAt(0) !== '?'; }).slice(0, 12));
    if (withHeader) {
      var h = document.createElement('div'); h.className = 'sHead';
      h.innerHTML = '<div class="sHTitle">Explorar por categoría</div><div class="sChipsBox"><div class="sChips"></div></div><div class="sHTitle second">Sugerencias para ti</div>';
      var cb = h.querySelector('.sChips');
      CATEGORIES.forEach(function (c) { var el = document.createElement('div'); el.className = 'sChip'; el.textContent = c[0]; cb.appendChild(el); chipEls.push({ el: el, q: c[1] }); });
      box.appendChild(h);
    }
    var grid = document.createElement('div'); grid.className = 'sGrid';
    cards.forEach(function (c) {
      var el = document.createElement('div'); el.className = 'sCard';
      el.style.width = Math.round(tall * 2 / 3) + 'px'; el.style.height = tall + 'px';
      el.innerHTML = '<div class="cpName">' + Cat.esc(c.title) + '</div><img alt="">';
      var img = el.querySelector('img');
      img.onerror = function () { if (c.alt && img.src !== c.alt) img.src = c.alt; else { img.style.visibility = 'hidden'; if (img.parentNode) img.parentNode.classList.add('noImg'); } };
      img.src = c.image || c.alt || '';
      grid.appendChild(el); results.push({ el: el, c: c });
    });
    box.appendChild(grid);
    if (focusResults && !withHeader && cards.length) { focusResults = false; zone = 'results'; ri = 0; }
    else if (zone === 'results') { if (!results.length) zone = 'keys'; else ri = Math.min(ri, results.length - 1); }
    else if (zone === 'chips' && !header) zone = 'keys';
    scrollResults();
    paint();
  }

  // Sugerencias: de a uno por fila del inicio (se mezclan películas y series), sin repetir
  function suggest() {
    clearTimeout(timer); token++;
    $('sFix').classList.add('hidden'); $('sHint').classList.add('hidden');
    showRecent();
    // 1.11.31 (como Netflix, «Recomendaciones»): primero lo armado para el perfil, la portada del día y el Top 10
    var rank = function (r) { var id = r.id || ''; return id === 'parati~elegidos' ? 0 : Cat.isBillboard(r) ? 1 : /^top10~/.test(id) ? 2 : /^(parati|porque)~/.test(id) ? 3 : 4; };
    var home = (Cat.homeCached() || []).map(function (r, n) { return [r, n]; }).sort(function (a, b) { return rank(a[0]) - rank(b[0]) || a[1] - b[1]; }).map(function (x) { return x[0]; });
    var out = [], seen = {}, i = 0, max = COLS * 3;
    while (out.length < max && home.some(function (r) { return r.items.length > i; })) {
      for (var j = 0; j < home.length && out.length < max; j++) { var it = home[j].items[i]; if (it && it.poster && !seen[it.id]) { seen[it.id] = 1; out.push(Cat.card(it)); } }
      i++;
    }
    show(out, true);
  }

  function onText() {
    clearTimeout(timer); var my = ++token;
    var t = q.trim();
    if (t.length < 2) { suggest(); return; }
    var hint = $('sHint'); hint.classList.remove('hidden'); hint.textContent = 'Buscando «' + t + '»…';
    $('sFix').classList.add('hidden');
    var key0 = Cat.norm(t), c0 = cache[key0];
    if (!(c0 && Date.now() - c0.at < 600000)) { lastItems = []; show([]); }
    updateCompletions(t);
    timer = setTimeout(function () {
      var t0 = Date.now(), fromCache = !!(c0 && Date.now() - c0.at < 600000);
      run(t).then(function (found) {
        if (my !== token) return;
        // Reporte (report.js, como Android): cuánto tardó en mostrarse todo, cuántos y de dónde
        Report.add('busqueda', { ms: Date.now() - t0, primero: Date.now() - t0, n: found.length, origen: fromCache ? 'guardada' : 'internet' });
        var all = LiveSearch.dedupe(found.concat(local(t))); // 12-12: sin repetidos (también lo guardado en el equipo)
        lastItems = all;
        show(all.map(Cat.card));
        hint.textContent = all.length ? 'Resultados para «' + t + '»' : 'Sin resultados para «' + t + '»';
        var corr = corrections[key0];
        $('sFix').textContent = corr ? 'Mostrando resultados para «' + corr + '»' : '';
        $('sFix').classList.toggle('hidden', !(corr && all.length));
        updateCompletions(t);
      });
    }, 150);
  }
  function updateCompletions(t) { fillList('Sugerencias', completions(lastItems, t), pick, null, 'search'); paint(); }

  // La API por partes (stream=1) y, a la vez, las fuentes desde la TV (LiveSearch, como LiveSearch.kt). Se muestra todo
  // junto UNA vez: tope 2,5 s; si la API ya trajo buenos resultados (6+ y alguno que se parece), a las fuentes se les
  // espera 0,35 s más; si trajo poco, hasta 5 s más. Lo que llegue después queda guardado para la próxima vez
  var enough = {};
  var TOTAL_MS = 2500, GRACE_MS = 350, EXTRA_MS = 5000, WEAK_MIN = 6;
  function run(t) {
    var key0 = Cat.norm(t), c0 = cache[key0];
    if (c0 && Date.now() - c0.at < 600000) return Promise.resolve(c0.items);
    var t0 = Date.now(), state = { api: [], src: [], apiDone: false, srcDone: false };
    var apiP = apiRun(t).then(function (l) { state.api = l; state.apiDone = true; });
    var srcP = LiveSearch.sources(t, state, function () {
      var k = {}; state.api.forEach(function (i) { k[LiveSearch.norm(i.title) + (i.year || null)] = 1; }); return k;
    }).then(function () { state.srcDone = true; }, function () { state.srcDone = true; });
    function wait(p, ms) { return Promise.race([p, new Promise(function (ok) { setTimeout(ok, Math.max(0, ms)); })]); }
    function merged() { return LiveSearch.merge(state.api, state.src, t); }
    var all = Promise.all([apiP, srcP]);
    return wait(apiP, TOTAL_MS).then(function () {
      var m = merged();
      var good = state.apiDone && m.length >= WEAK_MIN && (enough[Cat.norm(t)] || m.some(function (i) { return LiveSearch.score(i.title, t) <= 1; }));
      if (good) return wait(all, GRACE_MS);
      return wait(all, TOTAL_MS - (Date.now() - t0)).then(function () {
        if (state.srcDone || !state.apiDone) return;
        var so = merged();
        if (so.length < WEAK_MIN || !so.some(function (i) { return LiveSearch.score(i.title, t) <= 1; })) return wait(all, EXTRA_MS);
      });
    }).then(function () {
      var list = merged();
      cache[key0] = { at: Date.now(), items: list };
      // Lo que llega tarde no se suma a lo que se ve (21-11: «unos y después otros»): queda para la próxima vez
      if (!(state.apiDone && state.srcDone)) all.then(function () { cache[key0] = { at: Date.now(), items: merged() }; });
      return list;
    });
  }
  function apiRun(t) {
    var key0 = Cat.norm(t);
    return Api.ready.then(function () {
      return new Promise(function (ok) {
        var x = new XMLHttpRequest(), items = [];
        // 1.11.31: con el perfil (o la TV) que busca, como el inicio: un tema («terror») sale en el orden de sus gustos
        var pid = Fam.activeId();
        x.open('GET', Api.url('/v1/search?q=' + encodeURIComponent(t) + '&limit=40&stream=1&wait=900' + (pid ? '&p=' + pid + '&t=' + encodeURIComponent(Fam.ticket(pid)) : '&p=' + Fam.DEV)), true);
        x.timeout = 12000;
        x.setRequestHeader('Accept', 'application/x-ndjson');
        try { x.setRequestHeader('X-Dev', Fam.dev()); } catch (e) {}
        x.onload = function () {
          (x.responseText || '').split('\n').forEach(function (line) {
            if (!line.trim()) return;
            try {
              var o = JSON.parse(line);
              if (o.corrected && o.corrected !== 'null' && Cat.norm(o.corrected) !== key0) corrections[key0] = o.corrected;
              // 1.11.106: la línea completa (`replace`) trae TODO en su orden (gustos del perfil, de qué trata): reemplaza a la 1.ª
              // (antes se sumaba detrás y mandaba el orden de la 1.ª). `enough`: la API entendió lo pedido, no hay que esperar a las fuentes
              if (o.enough) enough[key0] = true;
              if (o.results) items = o.replace && o.results.length ? Cat.items(o.results) : items.concat(Cat.items(o.results));
            } catch (e) {}
          });
          var seen = {};
          ok(items.filter(function (i) { if (seen[i.id]) return false; seen[i.id] = 1; return true; }));
        };
        x.onerror = x.ontimeout = function () { ok([]); };
        x.send();
      });
    });
  }

  // Un resultado de las fuentes aún sin identificar («?…») se identifica al abrirlo
  function openResult(c) {
    remember(q);
    if (c.id.charAt(0) !== '?') { App.go('detail', { type: c.type, id: c.id }); return; }
    LiveSearch.open(c).then(function (it) {
      if (it) App.go('detail', { type: it.type, id: it.id }); else App.toast('No se pudo abrir este título', 3000);
    });
  }

  // ---------- foco ----------
  // La cuadrícula se mueve solo lo justo para que la fila enfocada se vea entera (como el RecyclerView)
  var scrollY = 0;
  function scrollResults() {
    var box = $('sResults'), boxH = $('sResultsBox').clientHeight - 50;
    if (zone === 'chips' || (zone !== 'results' && !results.length)) scrollY = 0;
    if (zone === 'results' && results[ri]) {
      var el = results[ri].el, top = el.offsetTop - 8, bottom = el.offsetTop + el.offsetHeight + 8;
      if (top < scrollY) scrollY = Math.max(0, top);
      else if (bottom > scrollY + boxH) scrollY = bottom - boxH;
      if (header && ri < COLS) scrollY = 0;
    }
    box.style.transform = 'translateY(' + (-scrollY) + 'px)';
    var cb = box.querySelector('.sChips');
    if (cb && chipEls[ci]) {
      var view = cb.parentNode.clientWidth - 8, x = cb._x || 0, c = chipEls[ci].el;
      if (zone !== 'chips') x = 0;
      else if (c.offsetLeft < x) x = c.offsetLeft;
      else if (c.offsetLeft + c.offsetWidth > x + view) x = c.offsetLeft + c.offsetWidth - view;
      cb._x = x; cb.style.transform = 'translateX(' + (-x) + 'px)';
    }
  }
  function paint() {
    keys.forEach(function (row, r) { row.forEach(function (k, c) { k.el.classList.toggle('focus', zone === 'keys' && r === kr && c === kc); }); });
    listRows.forEach(function (o, i) { o.el.classList.toggle('focus', zone === 'list' && i === li); });
    chipEls.forEach(function (o, i) { o.el.classList.toggle('focus', zone === 'chips' && i === ci); });
    results.forEach(function (o, i) { o.el.classList.toggle('focus', zone === 'results' && i === ri); });
    scrollResults();
  }
  // Tecla más cercana en x en otra fila del teclado
  function nearestKey(row, el) {
    var x = el.offsetLeft + el.offsetWidth / 2, best = 0, bd = 1e9;
    keys[row].forEach(function (k, i) { var dx = Math.abs(k.el.offsetLeft + k.el.offsetWidth / 2 - x); if (dx < bd) { bd = dx; best = i; } });
    return best;
  }
  function toResults() {
    if (header && chipEls.length) { zone = 'chips'; ci = 0; }
    else if (results.length) { zone = 'results'; ri = 0; }
  }

  function key(e) {
    var k = keyName(e), code = e.keyCode;
    // Un teclado físico escribe directo; Borrar (8) borra
    if (zone !== 'side') {
      if (code === 8) { backspace(); return true; }
      if (e.key && e.key.length === 1 && !e.ctrlKey && !e.altKey && /[\wñÑáéíóú &':\-.,!?()\/+#@";]/i.test(e.key)) { type(e.key.toLowerCase()); return true; }
    }
    if (zone === 'side') {
      var r0 = Sidebar.key(k);
      if (r0 === 'leave' && App.section() === 'search') { zone = 'keys'; paint(); }
      return true;
    }
    if (k === 'back') { App.backHome(); return true; }
    if (zone === 'keys') {
      var row = keys[kr];
      if (k === 'left') { if (kc > 0) kc--; else if (e && e.repeat) return true; else { zone = 'side'; paint(); Sidebar.enter(); return true; } }
      else if (k === 'right') { if (kc < row.length - 1) kc++; else toResults(); }
      else if (k === 'up') { if (kr > 0) { kc = nearestKey(kr - 1, row[kc].el); kr--; } }
      else if (k === 'down') { if (kr < keys.length - 1) { kc = nearestKey(kr + 1, row[kc].el); kr++; } else if (listRows.length) { zone = 'list'; li = 0; } }
      else if (k === 'ok') row[kc].fn();
      else return false;
    } else if (zone === 'list') {
      if (k === 'up') { if (li > 0) li--; else { zone = 'keys'; kr = keys.length - 1; kc = 0; } }
      else if (k === 'down') { if (li < listRows.length - 1) li++; }
      else if (k === 'right') toResults();
      else if (k === 'left') { if (e && e.repeat) return true; zone = 'side'; paint(); Sidebar.enter(); return true; }
      else if (k === 'ok') listRows[li].fn();
      else return false;
    } else if (zone === 'chips') {
      if (k === 'left') { if (ci > 0) ci--; else zone = 'keys'; }
      else if (k === 'right') { if (ci < chipEls.length - 1) ci++; }
      else if (k === 'down') { if (results.length) { zone = 'results'; ri = 0; } }
      else if (k === 'ok') pick(chipEls[ci].q);
      else if (k !== 'up') return false;
    } else if (zone === 'results') {
      if (k === 'left') { if (ri % COLS > 0) ri--; else zone = 'keys'; }
      else if (k === 'right') { if (ri % COLS < COLS - 1 && ri < results.length - 1) ri++; }
      else if (k === 'up') { if (ri >= COLS) ri -= COLS; else if (header) zone = 'chips'; }
      else if (k === 'down') { if (ri + COLS < results.length) ri += COLS; else if (Math.floor(ri / COLS) < Math.floor((results.length - 1) / COLS)) ri = results.length - 1; }
      else if (k === 'ok') openResult(results[ri].c);
      else return false;
    }
    paint();
    return true;
  }

  // ---------- sección ----------
  var built = false;
  App.register('search', {
    enter: function () {
      root.classList.remove('hidden');
      Sidebar.setActive('search'); Sidebar.show(true); Sidebar.leave();
      if (!built) {
        built = true;
        var st = document.getElementById('stage'), W = parseFloat(st.style.width) || 1200;
        var right = W - 72 - 36 - (KEY * 7 + GAP * 7) - 28 - 4 - 28;
        tall = Math.floor((right / COLS - 14) * 3 / 2); // 16-12: como posterTall de la APK (7 de cada lado)
        buildKeyboard();
      }
      zone = 'keys'; kr = 1; kc = 0; // al abrir, el foco en la «A»
      if (!q) suggest(); else paint();
    },
    resume: function () { root.classList.remove('hidden'); Sidebar.setActive('search'); Sidebar.show(true); Sidebar.leave(); paint(); },
    leave: function (to) { if (to !== 'detail') root.classList.add('hidden'); Sidebar.leave(); },
    home: function () { Sidebar.leave(); zone = 'keys'; kr = 1; kc = 0; paint(); },
    sideBack: function () { zone = 'keys'; paint(); },
    key: key
  });
  return {};
})();
