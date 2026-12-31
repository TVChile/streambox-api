// Catálogo de la TV (como tv/TvActivity.kt + TvRowsAdapter/TvCardsAdapter de tv/TvAdapters.kt), con el mismo diseño.
// 11-12 (como Android, TvBanner.kt; pedidos del usuario: «más tipo banner con bordes redondeados», «como DGO», «el banner
// solo recomienda contenido», «los pósters un poco más grandes»): arriba un banner redondeado con los destacados del día
// (la fila «Destacados» que ya llegó): PELÍCULA/SERIE, logo, «2026 [+13] 2 h 37 min [IMDb] 8.4 · Géneros» y
// «Reproducir»; el siguiente se asoma apagado a la derecha; puntitos. Enfocado (anillo blanco): izquierda/derecha
// deslizan la tira (12-12: las tarjetas se corren de verdad; izquierda en el primero → menú), OK reproduce, abajo a las
// filas; avanza solo cada 8 s. Pósters de 167x251
// (antes 143x214), «Continuar viendo» de 446x251, esquinas de 8. Lo de abajo (portada del título enfocado) es la historia:
// - Portada (1.9.143): el fondo del título enfocado a pantalla completa (desde los 72 dp del menú), oscurecido solo a la
//   izquierda (62 %) y abajo; encima el logo del título (380x96 como máximo; sin logo, el nombre), «2026 · 2 h 37 min ·
//   [IMDb] 6.9», «Película • Drama • Acción» y la sinopsis (cortada en un fin de frase, nunca «…»). Mientras llega la
//   ficha, el bloque de datos se apaga (120 ms) y vuelve de UNA vez ya completo (220 ms; el logo espera hasta 1,5 s).
// - Al bajar a la 2.ª fila la portada se va (sube 48 dp y se apaga en 220 ms) y las filas usan toda la pantalla
//   (1.9.237); al volver a la 1.ª fila, vuelve.
// - Filas de pósters de 143x214 con 16 dp entre tarjetas (09-12, opción «A» elegida por el usuario: la tarjeta que se
//   abría a lo ancho «no queda bien y se siente pegado»): ninguna tarjeta cambia de ancho, la enfocada crece 10 % con
//   el anillo blanco y la fila se desliza suave por debajo; «Continuar viendo» apaisada (crece 6 %). Las imágenes se
//   cargan solo cerca de lo que se ve (la fila enfocada ±2 y unas 10 tarjetas por delante). La fila y la
//   tarjeta enfocadas quedan siempre en el mismo lugar y la lista se desliza por debajo (AnchorLayoutManager); con la
//   flecha mantenida, sin animación. Cada fila recuerda dónde quedó.
// - Izquierda en la 1.ª tarjeta abre el menú (FocusWall.toSidebar); Atrás: a la 1.ª fila y después a En vivo.
var Catalog = (function () {
  var $ = function (id) { return document.getElementById(id); };
  var ROW_H = 343, TALL = 251, POSTER_W = 167, WIDE_W = 446, GAP = 16, STRIP_PAD = 22, HERO_OFFSET = 399; // 13-12: banner de 390 de alto: la 1.ª fila se asoma abajo, a ~28 del banner
  var root = $('catalog'), rowsBox = $('catRows'), rowsIn = $('catRowsIn'), hero = $('catHero');
  var rows = [], rowIdx = 0, zone = 'rows', heroAway = false, built = false, home = null;
  var sideFrom = 'rows', lastHeroAt = 0, lastStep = 0, heroTimer = null, prefetchTimer = null;
  var banner = $('catBanner'), bItems = [], bIdx = 0, bTimer = null, bTouch = 0; // un solo botón, Reproducir (1.11.98)
  var bLeftAt = 0, bLeftFrom = -1; // 13-12: último toque de izquierda en el banner y dónde estaba
  var bCards = [], bMovedAt = 0, bMs = 420; // 12-12: las 4 tarjetas de la tira (bBuild) y cuándo empezó el último paso

  // ---------- filas ----------
  // 31-12 (Android HomeHold; el usuario: «abro un título del feed, me devuelvo atrás y ya no está, o me aparece otra fila»):
  // después de la primera tecla las filas quedan fijas, también al ir y volver de una ficha o del reproductor; lo nuevo
  // espera a volver tras 30 min fuera de la app, a abrirla de nuevo o a otro perfil. «Continuar viendo» y «Mi lista» sí
  // cambian, y un nombre o póster cambiado en /mifuente se pone en su misma tarjeta
  var held = null, heldBc = null, leftAt = 0;
  function feed() {
    if (!(used && held)) { held = home ? LiveSearch.novedades.merge(home, LiveSearch.novedades.cached()) : null; heldBc = Cat.because(); }
    return held || [];
  }
  function heldRename() {
    if (!used || !held || !home) return;
    var by = {};
    home.forEach(function (r) { r.items.forEach(function (i) { by[i.type + ':' + i.id] = i; }); });
    held = held.map(function (r) {
      return Object.assign({}, r, { items: r.items.map(function (i) { var n = by[i.type + ':' + i.id]; return n ? Object.assign({}, i, { title: n.title, poster: n.poster, posterEdited: n.posterEdited }) : i; }) });
    });
  }
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { leftAt = Date.now(); return; }
    if (leftAt && Date.now() - leftAt > 30 * 60000) { used = false; if (App.section() === 'catalog') { bgRender(); load(); } else built = false; }
  });

  function render() {
    var list = [], hm = feed();
    var cw = Cat.cwCards(); if (cw.length) list.push({ title: 'Continuar viendo', cards: cw, wide: true });
    var my = Cat.myList(); if (my.length) list.push({ title: 'Mi lista', cards: my.map(Cat.card) });
    var bc = hm.some(function (r) { return /^porque~/.test(r.id); }) ? null : heldBc; if (bc) // 14-12: sin repetir el «Porque viste…» del perfil
    list.push({ title: bc.title, cards: bc.items.map(Cat.card) });
    // 1.11.31: la portada del día es el banner; no se repite como fila (Android 1.9.449)
    hm.forEach(function (r) { if (r.items.length && !Cat.isBillboard(r)) list.push(toRow(r)); });
    more.rows.forEach(function (r) { list.push(r); });
    list = uniqueRows(list, {});
    var keepTitle = rows[rowIdx] && rows[rowIdx].title, keepId = rows[rowIdx] && rows[rowIdx].cards[rows[rowIdx].idx] && rows[rowIdx].cards[rows[rowIdx].idx].id;
    var old = {}; rows.forEach(function (r) { old[r.title] = r.idx; });
    rows = list.map(function (r) { r.idx = Math.min(old[r.title] || 0, r.cards.length - 1); r.x = 0; return r; });
    rowsIn.innerHTML = '';
    rows.forEach(addRow);
    // Vuelve a la misma fila y tarjeta (rememberSpot, 1.9.283)
    var ri = keepTitle ? rows.map(function (r) { return r.title; }).indexOf(keepTitle) : -1;
    rowIdx = ri >= 0 ? ri : Math.min(rowIdx, Math.max(0, rows.length - 1));
    if (ri >= 0 && keepId) { var ci = rows[ri].cards.map(function (c) { return c.id; }).indexOf(keepId); if (ci >= 0) rows[ri].idx = ci; }
    rows.forEach(function (r, i) { placeRow(r, true); });
    bSet(bannerItems());
    built = true; shownSig = rowsSig(); pending = false;
    ciCur = null; ciDown = []; ciCard = null;
    // La 1.ª vez, sin nada guardado: tarjetas vacías que laten mientras llega el inicio
    if (!home) rowsIn.insertAdjacentHTML('beforeend', [0, 1].map(function () { return '<div class="cRow"><div class="cSk"><i></i><i></i><i></i><i></i><i></i><i></i><i></i></div></div>'; }).join(''));
    if (rows.length) focusCard(true, true);
  }

  // La fila entra vacía (su título y su alto) y sus tarjetas se arman al acercarse (fillRow, 27-12: con 30 filas más
  // por página, armar todas de una serían miles de piezas en la TV)
  function addRow(r) {
    var el = document.createElement('div'); el.className = 'cRow';
    el.innerHTML = '<div class="cRowT">' + Cat.esc(r.title) + '</div><div class="cStrip"><div class="cTrack"></div></div>';
    r.el = el; r.track = el.querySelector('.cTrack'); r.filled = false; r.loaded = 0;
    r.cards.forEach(function (c, i) { c.el = null; c.pending = true; c.w = c.wide ? WIDE_W : r.ranked ? topW(i) : POSTER_W; });
    rowsIn.appendChild(el);
  }
  function fillRow(r) {
    if (!r || r.filled) return;
    r.filled = true;
    var f = document.createDocumentFragment();
    r.cards.forEach(function (c, i) { f.appendChild(cardEl(c, r, i)); });
    r.track.appendChild(f);
  }
  // Una fila se reconoce por su nombre: si se repite, queda la primera
  function uniqueRows(list, seen) { return list.filter(function (r) { if (seen[r.title]) return false; seen[r.title] = 1; return true; }); }

  // ---------- «30 filas más» (27-12, pedidos del usuario: «después de casi llegar al final cargue unas 30 más», «tipo
  // Netflix»; Android 1.9.517, HomeMore.kt) ----------
  // Con 12 filas o menos por debajo se pide la página siguiente y sus filas se agregan al final sin tocar las que ya
  // están. Sigue hasta que la API dice que no hay más. 1 petición por cada ~30 filas, solo si se baja hasta allá
  var more = { rows: [], page: 0, done: false, busy: false, failedAt: 0, gen: 0 };
  function moreReset() { more = { rows: [], page: 0, done: false, busy: false, failedAt: 0, gen: more.gen + 1 }; }
  // 30-12: la fila «Top 10» lleva el puesto de cada título en un número grande (como Netflix)
  function toRow(r) { var top = /^top10~/.test(r.id || ''); return { title: r.title, ranked: top, cards: (top ? r.items.slice(0, 10) : r.items).map(Cat.card) }; }
  function moreNear() {
    if (!home || !built || more.done || more.busy || rows.length - 1 - rowIdx > 12 || (more.failedAt && Date.now() - more.failedAt < 4000)) return;
    var gen = more.gen; more.busy = true;
    Cat.homeMore(more.page + 1).then(function (p) {
      if (gen !== more.gen) return;
      more.busy = false; more.failedAt = 0; more.page++; more.done = !p.more;
      var seen = {}; rows.concat(more.rows).forEach(function (r) { seen[r.title] = 1; });
      var fresh = uniqueRows(p.rows.map(toRow), seen);
      more.rows = more.rows.concat(fresh);
      if (!built) return; // se rearma entero al volver (render ya las trae)
      fresh.forEach(function (r) { r.idx = 0; r.x = 0; rows.push(r); addRow(r); });
      loadNear();
      if (zone === 'rows') placeRows(false);
    }, function () { if (gen === more.gen) { more.busy = false; more.failedAt = Date.now(); } });
  }
  // Cambió un nombre o póster en /mifuente: se vuelve a pedir lo ya traído (se ve en el próximo redibujado)
  function moreRefresh() {
    var n = more.page, gen, all = [], i = 1; if (!n) return;
    more.gen++; gen = more.gen; more.busy = true;
    (function next() {
      if (gen !== more.gen) return;
      if (i > n) { more.busy = false; more.rows = uniqueRows(all, {}); if (App.section() !== 'catalog') built = false; else if (used) pending = true; else render(); return; }
      Cat.homeMore(i++).then(function (p) { all = all.concat(p.rows.map(toRow)); next(); }, function () { if (gen === more.gen) more.busy = false; });
    })();
  }

  function topW(i) { return POSTER_W + RANKS[i].w - Math.floor(RANKS[i].w * 0.17); }
  function cardEl(c, r, i) {
    var el = document.createElement('div');
    el.className = 'card' + (c.wide ? ' cw' : ' poster');
    if (c.wide) {
      el.innerHTML = '<img class="cwCover" alt=""><div class="cwScrim"></div><div class="cwPlay"><svg viewBox="0 0 24 24"><path fill="#fff" d="M8,5v14l11,-7z"/></svg></div>' +
        '<div class="cwText"><div class="cwTitle">' + Cat.esc(c.title) + '</div>' + (c.subtitle ? '<div class="cwBadge">' + Cat.esc(c.subtitle) + '</div>' : '') + '</div>' +
        '<div class="cwTrack"><div class="cwBar" style="transform:scaleX(' + Math.max(0.03, Math.min(1, c.progress || 0)) + ')"></div></div>' +
        (c.pinned ? '<div class="cwPin">' + ICON.pin + '</div>' : '');
      if (cwMoving && c.id !== cwMoving) el.className += ' dim'; // «Reordenar»: las demás tenues
      c.pending = true;
    } else if (r.ranked) {
      el.className = 'card top'; el.style.width = c.w + 'px';
      el.innerHTML = '<svg class="cRank" width="' + RANKS[i].w + '" height="186" viewBox="0 0 ' + RANKS[i].w + ' 186">' + RANKS[i].p.map(function (p) { return '<path d="' + p + '"/>'; }).join('') + '</svg>' +
        '<div class="cBox"><div class="cpName">' + Cat.esc(c.title) + '</div><img class="cpImg" alt=""></div>';
      c.pending = true;
    } else {
      el.innerHTML = '<div class="cpName">' + Cat.esc(c.title) + '</div><img class="cpImg" alt="">';
      c.pending = true; // la imagen se pide cuando la tarjeta queda cerca de lo que se ve (loadNear)
    }
    c.el = el;
    return el;
  }

  // Imagen con fundido corto; si falla, la de respaldo; sin ninguna, queda la tarjeta con el nombre
  function loadImg(img, url, alt) {
    var u = url || alt;
    if (!u) { { img.style.visibility = 'hidden'; if (img.parentNode) img.parentNode.classList.add('noImg'); } return; }
    img.style.opacity = '0';
    img.onload = function () { img.style.opacity = '1'; if (img.parentNode) img.parentNode.classList.remove('noImg'); };
    img.onerror = function () { if (u && u.indexOf('/home/p/') >= 0) Cat.mirrorBroken(); if (alt && img.src !== alt && u !== alt) { u = alt; img.src = alt; } else { img.style.visibility = 'hidden'; if (img.parentNode) img.parentNode.classList.add('noImg'); } };
    img.src = u;
  }

  function widthOf(r, c) { return c.w || (c.wide ? WIDE_W : POSTER_W); }
  // La tarjeta enfocada queda al comienzo de la fila (sin pasar del final); la fila se desliza (190 ms) o, con la
  // flecha mantenida, salta
  function placeRow(r, instant) {
    var x = 0;
    for (var j = 0; j < r.idx; j++) x += widthOf(r, r.cards[j]) + GAP;
    var total = 0; r.cards.forEach(function (c) { total += widthOf(r, c) + GAP; });
    var view = 1200 - 84 - STRIP_PAD - 28;
    x = Math.max(0, Math.min(x, total - view));
    if (r.x === x) return;
    r.x = x;
    r.track.classList.toggle('instant', !!instant);
    r.track.style.transform = 'translate3d(' + (-x) + 'px,0,0)';
  }

  function placeRows(instant) {
    // 30-12: también la última fila queda arriba (lo enfocado siempre en el mismo lugar, con sus datos debajo)
    var y = heroAway ? rowIdx * ROW_H : 0;
    rowsIn.classList.toggle('instant', !!instant);
    rowsIn.style.transform = 'translate3d(0,' + (-y) + 'px,0)';
  }

  // Imágenes solo cerca de lo que se ve: la fila enfocada y 2 por arriba y por abajo, hasta 10 tarjetas más allá de la
  // enfocada (antes se pedían los pósters de TODAS las filas al abrir el Catálogo: cientos de imágenes peleando la red
  // y el decodificador de la TV mientras se navegaba)
  function loadNear() {
    for (var i = Math.max(0, rowIdx - 2); i <= Math.min(rows.length - 1, rowIdx + 3); i++) {
      var r = rows[i], upto = Math.min(r.cards.length, r.idx + 11);
      fillRow(r);
      for (var j = r.loaded; j < upto; j++) {
        var c = r.cards[j]; if (!c.pending) continue; c.pending = false;
        loadImg(c.el.querySelector(c.wide ? '.cwCover' : '.cpImg'), c.image, c.alt);
      }
      if (upto > r.loaded) r.loaded = upto;
    }
  }

  // 1.11.67 (Android 1.9.514, el usuario: «como Netflix, que las carátulas ya estén cargadas»): con el Catálogo a la vista
  // se deja bajado de a poco (de a 2) el comienzo de TODAS las filas: al llegar salen del disco de la TV. Con otra
  // pantalla encima se detiene (no le quita internet al video). 0 peticiones a la API
  var farSeen = {}, farOn = 0, farT = null;
  function farNext() {
    if (!built || App.section() !== 'catalog' || farOn >= 2) return;
    for (var k = 0; k < rows.length; k++) {
      var i = (rowIdx + 1 + k) % rows.length, cs = rows[i].cards;
      for (var j = 0; j < Math.min(8, cs.length); j++) {
        var c = cs[j], u = c.image || c.alt;
        if (!c.pending || c.wide || !u || farSeen[u]) continue;
        farSeen[u] = 1; farOn++;
        (function (im) {
          var t = null, end = function () { if (!im) return; clearTimeout(t); im.onload = im.onerror = null; im = null; farOn--; setTimeout(farNext, 30); };
          t = setTimeout(end, 15000); im.onload = im.onerror = end;
          try { im.fetchPriority = 'low'; } catch (e) {}
          im.src = u;
        })(new Image());
        if (farOn >= 2) return;
      }
    }
  }

  // ---------- foco ----------
  function curRow() { return rows[rowIdx]; }
  function curCard() { var r = curRow(); return r && r.cards[r.idx]; }

  var focusedEl = null, liveTrack = null;
  function focusCard(first, instant) {
    var r = curRow(); if (!r) return;
    fillRow(r);
    var c = r.cards[r.idx];
    if (focusedEl) focusedEl.classList.remove('focus');
    focusedEl = null;
    // Solo la fila enfocada va en su propia capa de la tarjeta gráfica (todas juntas no caben en la memoria de una TV)
    if (liveTrack !== r.track) { if (liveTrack) liveTrack.classList.remove('live'); liveTrack = r.track; liveTrack.classList.add('live'); }
    if (!c) return;
    if (zone === 'rows') { c.el.classList.add('focus'); focusedEl = c.el; }
    placeRow(r, instant);
    if (holdOn && !atSlot(r)) hold(false); // al final de la fila ya no hay más que correr: se mueve la tarjeta enfocada
    setHeroAway(zone === 'rows', instant); // 13-12: también en la 1.ª fila (con el banner alto se veía cortada)
    placeRows(instant);
    placeFrame(r, c);
    infoFocus(r, c);
    loadNear();
    moreNear();
    clearTimeout(farT); farT = setTimeout(farNext, 1200);
    onCardFocus(c, first);
  }

  // ---------- moverse rápido (30-12, Android HoldFrame.kt; el usuario: «imagina navegar hacia abajo superrápido, seguro se
  // pegaría o se vería feo») ----------
  // Con pasos seguidos o la flecha mantenida las filas ya no saltan: corren parejo (cada paso redirige el movimiento desde
  // donde va) bajo UN marco fijo; al detenerse, la tarjeta que quedó debajo toma el anillo y crece
  var holdOn = false, holdT = null, repAt = 0, frame = $('catFrame');
  function step(e, ms) { // false: esta repetición de la tecla se salta (el control manda ~20 por segundo)
    var now = Date.now(), rapid = now - lastStep < 200;
    if (e && e.repeat && now - repAt < ms) return false;
    repAt = lastStep = now;
    if (rapid) hold(true);
    return true;
  }
  function hold(on) {
    clearTimeout(holdT);
    if (on) holdT = setTimeout(function () { hold(false); }, 230);
    if (on !== holdOn) { holdOn = on; rowsBox.classList.toggle('hold', on); frame.className = ''; }
  }
  // ¿La tarjeta enfocada queda en el lugar fijo?
  function atSlot(r) { var x = 0; for (var j = 0; j < r.idx; j++) x += widthOf(r, r.cards[j]) + GAP; return r.x === x; }
  function placeFrame(r, c) {
    if (!holdOn) return;
    var w = c.wide ? WIDE_W : POSTER_W;
    frame.style.width = w + 'px'; frame.style.left = (114 + (c.w || w) - w) + 'px';
    frame.className = 'on' + (c.wide ? ' wide' : '');
  }

  // ---------- datos del título enfocado (30-12, como Netflix; Android RowInfo.kt) ----------
  // Debajo de la fila enfocada: el nombre, «2026 [+13] 2 h 25 min [IMDb] 8.0  Acción • Aventura» y la sinopsis en 2 líneas; las
  // filas de abajo se corren (transform). Cambia cuando el foco se queda quieto un instante. 0 peticiones nuevas: usa las
  // fichas que ya se piden juntas al enfocar una fila. «Continuar viendo» ya lleva todo escrito en la tarjeta
  var ciBox = $('catInfo'), ciT = null, ciCard = null, ciFits = {}, ciCur = null, ciDown = [];
  function infoFocus(r, c) {
    var on = zone === 'rows', gap = on && !!r.ranked && !!c.id && !holdOn; // 30-12: solo en el «Top 10» (pedido del usuario)
    rowsIn.classList.toggle('nav', on);
    if (ciCur !== r.el) { if (ciCur) ciCur.classList.remove('cur'); ciCur = r.el; ciCur.classList.add('cur'); }
    var down = gap ? rows.slice(rowIdx + 1, rowIdx + 4).map(function (x) { return x.el; }) : [];
    ciDown.forEach(function (e) { if (down.indexOf(e) < 0) e.classList.remove('down'); });
    down.forEach(function (e) { e.classList.add('down'); }); ciDown = down;
    clearTimeout(ciT);
    if (gap && ciCard === c && ciBox.className === 'on full') return;
    ciBox.className = ''; ciCard = gap ? c : null;
    if (gap) ciT = setTimeout(function () { infoFill(c, false); }, 260); // con la fila ya en su lugar
    else if (on && r.ranked && holdOn) ciT = setTimeout(function () { if (curCard() === c) infoFocus(r, c); }, 260);
  }
  function infoFill(c, retry) {
    if (ciCard !== c || zone !== 'rows') return;
    var d = Cat.detailsCached(c.type, c.id);
    $('ciName').textContent = (d && d.title) || c.title;
    if (d) {
      var g = d.genres.slice(0, 3).join(' • ');
      $('ciMeta').innerHTML = Cat.badgesHtml(d) + (g ? '&emsp;<span class="g">' + Cat.esc(g) + '</span>' : '');
      if (ciFits[c.id] == null) ciFits[c.id] = infoText($('ciText'), d.overview);
      $('ciText').textContent = ciFits[c.id];
    } else {
      $('ciMeta').innerHTML = (c.year ? Cat.esc(c.year) + '<span class="sep">   ·   </span>' : '') + Cat.kind(c.type);
      $('ciText').textContent = '';
      // La ficha ya viene en camino con las de la fila: se une a ese pedido
      if (!retry) ciT = setTimeout(function () { if (ciCard === c) Cat.getDetail(c.type, c.id).then(function () { infoFill(c, true); }, function () {}); }, 220);
    }
    ciBox.className = d ? 'on full' : 'on';
  }
  // Todas las frases enteras que quepan en 2 líneas; si no cabe ninguna, un corte natural; nunca con «…» (OverviewFit.kt)
  function infoText(el, text) {
    var full = String(text || '').trim().replace(/\s+/g, ' ');
    if (!full) return '';
    el.style.maxHeight = 'none';
    var e = Cat.visibleEnd(el, full, 2);
    el.style.maxHeight = '';
    if (e >= full.length) return full;
    return cutText(full, e);
  }
  function cutText(text, e) {
    var full = String(text || '').trim().replace(/\s+/g, ' ');
    if (full.length <= e) return full;
    return Cat.cutSentence(full, e) || (/^(tras|a medida|cuando|mientras|despu[eé]s|luego|si|aunque|al|en est[ae]|con|para)\s/i.test(full) ? '' : Cat.shorten(full, e - 1)) || '';
  }

  function onCardFocus(c, first) {
    // Fichas por adelantado (1.9.285): las de esta fila (de a 10) y las 6 primeras de la de abajo
    clearTimeout(prefetchTimer);
    prefetchTimer = setTimeout(function () {
      var r = curRow(); if (!r) return;
      var list = r.cards.slice(r.idx, r.idx + 10);
      var nx = rows[rowIdx + 1]; if (nx) list = list.concat(nx.cards.slice(0, 6));
      Cat.prefetch(list.filter(function (x) { return !x.wide; }));
    }, 300);
    if (zone !== 'rows') return;
    clearTimeout(heroTimer);
    // La ficha queda lista con el foco quieto 0,5 s (CatalogUi.warm)
    if (c.id) heroTimer = setTimeout(function () { Cat.getDetail(c.type, c.id).catch(function () {}); }, 500);
  }

  // ---------- portada: el banner ----------
  function setHeroAway(away, instant) {
    if (away === heroAway) return;
    heroAway = away;
    hero.classList.toggle('instant', !!instant);
    hero.classList.toggle('away', away);
    rowsBox.classList.toggle('instant', !!instant);
    rowsBox.style.transform = away ? 'translateY(0)' : 'translateY(' + heroOffset() + 'px)';
    bSchedule();
  }
  function heroOffset() { return HERO_OFFSET; }

  function bannerItems() {
    var hm = feed(), r = hm.filter(function (x) { return Cat.isBillboard(x); })[0] || hm[0];
    var seen = {};
    return r ? r.items.map(Cat.card).filter(function (c) { if (!c.id || seen[c.id]) return false; seen[c.id] = 1; return true; }).slice(0, 8) : [];
  }
  // 12-12 (el usuario: «el banner no se desplaza como tal, funciona raro»): como Android (TvBanner.kt), una TIRA que se
  // desliza. 4 tarjetas fijas que se reciclan: la que se fue por la izquierda (k-1, apagada), la del lugar fijo (k0), la
  // que se asoma (k1) y la que viene (k2, fuera de la pantalla). Al pasar a la siguiente cada tarjeta corre un lugar con
  // la tarjeta gráfica (transform y opacity) y la que queda sobrando da la vuelta al otro lado ya con el título nuevo; así
  // la que entra llega con su imagen, su logo y sus datos ya cargados (se armó mientras se asomaba)
  function bBuild() {
    var track = $('catBTrack'); track.innerHTML = ''; bCards = [];
    for (var i = 0; i < 4; i++) {
      var el = document.createElement('div');
      el.innerHTML = '<img class="bBack" alt=""><div class="bScrimL"></div><div class="bScrimB"></div>' +
        '<div class="bInfo"><img class="bLogo hidden" alt=""><div class="bTitle"></div><div class="bMeta"></div><div class="bOv"></div>' +
        '<div class="bBtns"><div class="bPlay"><svg viewBox="0 0 24 24"><path fill="currentColor" d="M8,5v14l11,-7z"/></svg>Reproducir</div></div></div><div class="bDim"></div>';
      track.appendChild(el);
      bCards.push({ el: el, back: el.querySelector('.bBack'), info: el.querySelector('.bInfo'), ov: el.querySelector('.bOv'),
        logo: el.querySelector('.bLogo'), title: el.querySelector('.bTitle'), meta: el.querySelector('.bMeta'), k: i - 1, id: '', filled: false, backUrl: null, t: null });
    }
  }
  function bSet(list) {
    if (list.map(function (c) { return c.id; }).join() === bItems.map(function (c) { return c.id; }).join()) return;
    var keep = bItems[bIdx] && bItems[bIdx].id;
    bItems = list; bIdx = Math.max(0, list.map(function (c) { return c.id; }).indexOf(keep));
    if (!bCards.length) bBuild();
    banner.style.visibility = list.length ? '' : 'hidden';
    Cat.prefetch(list); // 1 pedido por todas (las ya guardadas se saltan)
    var dots = $('catDots'); dots.innerHTML = list.length > 1 ? list.map(function () { return '<i></i>'; }).join('') : '';
    bCards.forEach(function (bc, i) { bc.k = i - 1; bc.id = ''; place(bc, true); });
    bShow();
    // Las fichas de todos (1 pedido) y sus fondos después de lo que está a la vista
    list.forEach(function (c, i) {
      Cat.getDetail(c.type, c.id).then(function (d) {
        bCards.forEach(function (bc) { if (bc.id === c.id && !bc.filled) bBind(bc, c); });
        if (i > 1) { var u = Cat.backOf(d); if (u) { var im = new Image(); try { im.fetchPriority = 'low'; } catch (e) {} im.src = u; } }
      }, function () {});
    });
  }
  function itemAt(k) { var n = bItems.length; return n ? bItems[((bIdx + k) % n + n) % n] : null; }
  // Pone la tarjeta en su lugar (k); al dar la vuelta, sin animación
  function place(bc, instant) {
    var el = bc.el;
    el.className = 'bCard k' + bc.k + (instant ? ' instant' : '') + (bItems.length < 2 && bc.k !== 0 ? ' solo' : '') +
      (bMs >= 700 ? ' slow' : bMs <= 280 ? ' held' : '');
    if (instant) { void el.offsetWidth; el.classList.remove('instant'); }
  }
  function bMove(step, ms) {
    if (bItems.length < 2) return;
    bMs = ms || 420; bMovedAt = Date.now();
    bIdx = (bIdx + step + bItems.length) % bItems.length;
    bCards.forEach(function (bc) {
      bc.k -= step;
      if (bc.k < -1) { bc.k = 2; place(bc, true); bBind(bc, itemAt(2)); }
      else if (bc.k > 2) { bc.k = -1; place(bc, true); bBind(bc, itemAt(-1)); }
      else place(bc, false);
    });
    bShow();
  }
  function bShow() {
    if (!bItems.length) return;
    Array.prototype.forEach.call($('catDots').children, function (d, i) { d.className = i === bIdx ? 'on' : ''; });
    bCards.forEach(function (bc) { var c = itemAt(bc.k); if (c && bc.id !== c.id) bBind(bc, c); });
    bSchedule(); bPrep();
  }
  // Arma una tarjeta: datos (sin un nombre suelto que después cambia por el logo: se ven recién con el logo o a 1,5 s),
  // el fondo elegido (el mismo de la ficha) y el logo
  function bBind(bc, c) {
    if (!c) return;
    var same = bc.id === c.id;
    bc.id = c.id;
    var d = Cat.detailsCached(c.type, c.id);
    if (!same) { bc.info.classList.remove('ready'); bc.filled = false; bc.title.textContent = c.title; bc.meta.innerHTML = Cat.metaHtml(c.type, c.year, null); bc.ov.textContent = ''; bc.logo.classList.add('hidden'); bc.title.classList.add('hidden'); }
    if (!d) {
      clearTimeout(bc.t); bc.t = setTimeout(function () { if (bc.id === c.id && !bc.filled) bc.info.classList.add('ready'); /* 15-12: sin el nombre escrito mientras carga */ }, 1500);
      Cat.getDetail(c.type, c.id).then(function (dd) { if (bc.id === c.id && !bc.filled) bBind(bc, c); }, function () {});
      return;
    }
    if (same && bc.filled) return;
    bc.filled = true;
    bc.meta.innerHTML = Cat.badgesHtml(d);
    bOverview(bc.ov, d.overview);
    bc.title.textContent = d.title || c.title;
    bBack(bc, Cat.backOf(d), d.backdrop);
    var urls = [d.logo, Cat.logoOf(c.id)].filter(Boolean), logo = bc.logo, title = bc.title;
    function ready() { if (bc.id === c.id) { clearTimeout(bc.t); bc.info.classList.add('ready'); } }
    if (!urls.length) { logo.classList.add('hidden'); title.classList.remove('hidden'); return ready(); }
    logo.classList.remove('hidden'); logo.style.visibility = 'hidden'; title.classList.add('hidden');
    clearTimeout(bc.t);
    bc.t = setTimeout(function () { if (bc.id === c.id && logo.style.visibility === 'hidden') { title.classList.remove('hidden'); logo.classList.add('hidden'); } ready(); }, 1500);
    (function tryLogo(i) {
      if (i >= urls.length) { if (bc.id === c.id) { title.classList.remove('hidden'); logo.classList.add('hidden'); ready(); } return; }
      logo.onload = function () { if (bc.id !== c.id) return; logo.style.visibility = ''; title.classList.add('hidden'); ready(); };
      logo.onerror = function () { if (bc.id === c.id) tryLogo(i + 1); };
      try { logo.fetchPriority = bc.k === 0 ? 'high' : 'auto'; } catch (e) {}
      logo.src = urls[i];
    })(0);
  }
  // La sinopsis hasta un fin de frase (o un corte natural) que quepa en 4 líneas; nunca con «…». Sin corte bueno, no va
  // (tampoco si la frase empieza con «Tras…», «Cuando…»: cortada queda sin sentido)
  function bOverview(el, text) {
    var full = String(text || '').trim().replace(/\s+/g, ' ');
    function fits(t) { el.textContent = t; return el.scrollHeight <= 99; }
    if (!full) { el.textContent = ''; return; }
    var ends = Cat.sentenceEnds(full).filter(function (e) { return e >= 12; });
    if (ends.length && fits(full.slice(0, ends[0] + 1))) return;
    if (!ends.length && fits(full)) return;
    if (!/^(tras|a medida|cuando|mientras|despu[eé]s|luego|si|aunque|al|en est[ae]|con|para)\s/i.test(full)) for (var n = 230; n > 60; n -= 6) { var c = Cat.shorten(full, n); if (c && fits(c)) return; }
    el.textContent = '';
  }
  // Fondo de la tarjeta (aparece suave al llegar); si falla, el de la ficha
  function bBack(bc, url, fallback) {
    if (!url || url === bc.backUrl) return;
    bc.backUrl = url;
    var img = bc.back;
    img.classList.remove('on');
    img.onload = function () { if (bc.backUrl === url) img.classList.add('on'); };
    img.onerror = function () { if (bc.backUrl === url && fallback && Cat.sized(fallback) !== url) { bc.backUrl = null; bBack(bc, Cat.sized(fallback), null); } };
    try { img.fetchPriority = bc.k === 0 ? 'high' : 'auto'; } catch (e) {}
    img.src = url;
  }
  function bSchedule() {
    clearTimeout(bTimer);
    if (heroAway || bItems.length < 2 || App.section() !== 'catalog') return;
    bTimer = setTimeout(function () {
      if (heroAway || App.section() !== 'catalog') return;
      if (Date.now() - bTouch < 8000) return bSchedule();
      bMove(1, 700); // el paso solo, más calmado
    }, 8000);
  }
  function bPlay() { playCard(bItems[bIdx]); }
  // 31-12 (como Android 1.9.591, el usuario: «que cargue prácticamente instantáneo»): «Reproducir» del banner no preparaba nada y
  // partía siempre de cero. El título que queda quieto 1,2 s (o al apretar) deja listo su video (Prep: nunca Nuve+). Si nadie toca
  // el control hace 1 min, el banner sigue pasando sin preparar nada
  var bPrepT = null, bSeen = Date.now();
  function prepCard(c) {
    if (!c) return;
    Cat.getDetail(c.type, c.id).then(function (d) {
      var cw = Cat.cwOf(d.id), first = d.type === 'series' && d.seasons && d.seasons[0] && d.seasons[0].episodes && d.seasons[0].episodes[0];
      var at = cw && cw.pos > 30 ? Math.max(0, cw.pos - 5) : 0;
      if (d.type !== 'series') Prep.prepare(d, 0, 0, at);
      else if (cw && cw.season) Prep.prepare(d, cw.season, cw.episode, at);
      else if (first) Prep.prepare(d, first.season, first.episode, 0);
    }, function () {});
  }
  function bPrep() {
    clearTimeout(bPrepT);
    bPrepT = setTimeout(function () {
      if (heroAway || App.section() !== 'catalog' || Date.now() - Math.max(bTouch, bSeen) > 60000) return;
      prepCard(bItems[bIdx]);
    }, 1200);
  }
  function playCard(c) {
    if (!c) return;
    prepCard(c); // ya, en el mismo OK (no repite lo que esté listo o en curso)
    Cat.getDetail(c.type, c.id).then(function (d) {
      var cw = Cat.cwOf(d.id), first = d.type === 'series' && d.seasons && d.seasons[0] && d.seasons[0].episodes && d.seasons[0].episodes[0];
      if (d.type === 'series') {
        if (cw && cw.season) return App.go('vod', { d: d, season: cw.season, episode: cw.episode, start: cw.pos || 0 });
        if (first) return App.go('vod', { d: d, season: first.season, episode: first.episode, start: 0 });
        return openDetail(c);
      }
      App.go('vod', { d: d, season: 0, episode: 0, start: cw ? cw.pos || 0 : 0 });
    }, function () { openDetail(c); });
  }



  // ---------- «Continuar viendo»: mantener OK = panel desde la derecha (13-12, como Android 1.9.439, CwPanel/CwReorder) ----------
  // Un OK corto abre la ficha (al soltar, o a los 0,9 s si la TV no avisa al soltar); si llega la repetición de la tecla
  // mantenida, el panel: Mover al principio / Reordenar / Mover al final / Anclar / Quitar / Listo. «Reordenar» cierra el
  // panel y la tarjeta se mueve con ← → (las demás tenues), OK o Atrás terminan. Todo en el equipo (localStorage), 0 peticiones.
  var ICON = {
    first: '<svg viewBox="0 0 24 24"><path d="M5,5h2.2v14H5zM18.4,7.4L17,6l-6,6l6,6l1.4,-1.4L13.8,12z"/></svg>',
    last: '<svg viewBox="0 0 24 24"><path d="M16.8,5H19v14h-2.2zM5.6,16.6L7,18l6,-6L7,6L5.6,7.4L10.2,12z"/></svg>',
    reorder: '<svg viewBox="0 0 24 24"><path d="M7,7.5L2.5,12L7,16.5V13.2h10v3.3l4.5,-4.5L17,7.5v3.3H7V7.5z"/></svg>',
    pin: '<svg viewBox="0 0 24 24"><path d="M16,3v2h-1v5.2l2.6,3.3V16H13v5l-1,1l-1,-1v-5H6.4v-2.5L9,10.2V5H8V3h8z"/></svg>',
    trash: '<svg viewBox="0 0 24 24"><path d="M9,3h6l1,1h4v2H4V4h4l1,-1zM6,7h12l-1,13c-0.1,1.1 -1,2 -2,2H9c-1,0 -1.9,-0.9 -2,-2L6,7zM9.5,9.5v9h1.6v-9H9.5zM12.9,9.5v9h1.6v-9h-1.6z"/></svg>',
    play: '<svg viewBox="0 0 24 24"><path d="M8,5v14l11,-7z"/></svg>',
    add: '<svg viewBox="0 0 24 24"><path d="M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"/></svg>',
    info: '<svg viewBox="0 0 24 24"><path d="M11,17h2v-6h-2v6zM11,9h2V7h-2v2zM12,2a10,10 0 1,0 0,20a10,10 0 1,0 0,-20zM12,20a8,8 0 1,1 0,-16a8,8 0 1,1 0,16z"/></svg>',
    check: '<svg viewBox="0 0 24 24"><path d="M9,16.2L4.8,12l-1.4,1.4L9,19L21,7l-1.4,-1.4z"/></svg>'
  };
  var cwHold = null; // { c, held, timer }
  function cwPress(c, e) {
    if (e && e.repeat) { if (cwHold && !cwHold.held) { cwHold.held = true; clearTimeout(cwHold.timer); if (cwHold.c.wide) cwPanel(cwHold.c); else titlePanel(cwHold.c); } return; }
    if (cwHold) clearTimeout(cwHold.timer);
    cwHold = { c: c, held: false, timer: setTimeout(cwShort, 900) };
    if (c.id) Cat.getDetail(c.type, c.id).catch(function () {}); // la ficha ya se va pidiendo mientras se suelta la tecla
  }
  function cwShort() { var h = cwHold; cwHold = null; if (h && !h.held) { clearTimeout(h.timer); openDetail(h.c); } }
  document.addEventListener('keyup', function (e) { if (cwHold && keyName(e) === 'ok') cwShort(); });
  function cwList() { return Cat.cwLoad(); }
  function cwSave(l) { var before = cwList(), after = Cat.cwKeepPins(l); try { localStorage.setItem(Fam.k('continueWatching'), JSON.stringify(after)); } catch (x) {} Fam.cwChanged(before, after, null); }
  function cwIdx(id) { var l = Cat.cwVisible(), i = -1; l.forEach(function (o, j) { if (o.id === id) i = j; }); return [i, l.length, l[i]]; }
  function cwMove(id, to) {
    var x = cwList(), j = -1; x.forEach(function (o, n) { if (o.id === id) j = n; }); if (j < 0) return;
    // [to] es el lugar entre los que se ven: va antes del que ocupa ese lugar (lo oculto por la API se queda donde está)
    var o = x.splice(j, 1)[0], h = Cat.cwHidden(), anchor = x.filter(function (y) { return h.indexOf(y.id) < 0; })[Math.max(0, to)];
    x.splice(anchor ? x.indexOf(anchor) : x.length, 0, o); cwSave(x);
  }
  // Redibuja las filas sin perder la tarjeta (render vuelve a la misma fila y al mismo id)
  // (render recuerda la tarjeta por su id: se marca la tarjeta del título en la lista que se ve ahora, antes de rearmar)
  function cwRedraw(id) { var r = rows[rowIdx]; if (r && r.title === 'Continuar viendo') { r.cards.forEach(function (c, n) { if (c.id === id) r.idx = n; }); } render(); }

  var cwBox = null, cwRows = [], cwFocus = 0, cwCard = null;
  // 30-12: mantener OK en cualquier título (como en Netflix): Reproducir, Mi lista e Información, sin entrar a la ficha
  var cwTitle = false, cwListed = false, cwWait = false;
  function titlePanel(c) {
    var cw = Cat.cwOf(c.id);
    cwRows = [
      { ic: 'play', t: cw ? (c.type === 'series' && cw.season ? 'Continuar T' + cw.season + ':E' + cw.episode : 'Continuar') : 'Reproducir', on: yes, act: function () { cwClose(); playCard(c); } },
      { ic: function () { return Cat.inMyList(c.id) ? 'check' : 'add'; }, t: function () { return Cat.inMyList(c.id) ? 'Quitar de Mi lista' : 'Agregar a Mi lista'; }, on: yes,
        act: function () { Cat.toggleMyList({ id: c.id, type: c.type, title: c.title, year: c.year, poster: c.alt || c.image }); cwListed = true; cwPaint(); } },
      { ic: 'info', t: c.type === 'series' ? 'Episodios e información' : 'Más información', on: yes, act: function () { cwClose(); openDetail(c); } }
    ];
    cwCard = c; cwTitle = true; cwListed = false; cwFocus = 0;
    // 30-12 (como Android 1.9.586; el usuario con Frozen 2: «al principio sin descripción y otra imagen»): sin la ficha en
    // memoria, el fondo espera a la ficha (el mismo de la ficha, una sola vez) y la caja queda gris mientras tanto
    cwWait = !Cat.detailsCached(c.type, c.id);
    cwShow();
    if (cwWait) Cat.getDetail(c.type, c.id).then(function () { cwWait = false; if (cwOpen() && cwCard === c) cwPaint(); },
      function () { cwWait = false; if (cwOpen() && cwCard === c) cwPaint(); });
  }
  function yes() { return true; }
  function cwShow() {
    if (!cwBox) {
      cwBox = document.createElement('div'); cwBox.id = 'cwPanel';
      document.getElementById('stage').appendChild(cwBox);
    }
    cwPaint();
    cwBox.style.display = 'block';
    void cwBox.offsetWidth; cwBox.classList.add('open');
  }
  function cwPanel(c) {
    if (cwIdx(c.id)[0] < 0) return;
    cwCard = c; cwTitle = false;
    cwRows = [
      { ic: 'first', t: 'Mover al principio', on: function () { return cwIdx(c.id)[0] > 0; }, act: function () { cwMove(c.id, 0); cwRedraw(c.id); cwPaint(); } },
      { ic: 'reorder', t: 'Reordenar', on: function () { return cwIdx(c.id)[1] > 1; }, act: function () { cwClose(); cwReorder(c.id); } },
      { ic: 'last', t: 'Mover al final', on: function () { var k = cwIdx(c.id); return k[0] >= 0 && k[0] < k[1] - 1; }, act: function () { cwMove(c.id, 1e9); cwRedraw(c.id); cwPaint(); } },
      { ic: 'pin', t: function () { return (cwIdx(c.id)[2] || {}).pin ? 'Desanclar' : 'Anclar en este lugar'; }, on: function () { return true; },
        act: function () { var l = cwList(); l.forEach(function (o) { if (o.id === c.id) { if (o.pin) { delete o.pin; delete o.pinAt; } else o.pin = true; } }); cwSave(l); cwRedraw(c.id); cwPaint(); } },
      { sep: true },
      { ic: 'trash', t: 'Quitar de Continuar viendo', red: true, on: function () { return true; }, act: function () { cwSave(cwList().filter(function (o) { return o.id !== c.id; })); cwClose(); render(); } },
      { spacer: true },
      { ic: 'check', t: 'Listo', on: function () { return true; }, act: function () { cwClose(); } }
    ];
    cwFocus = cwRows[1].on() ? 1 : 0;
    cwShow();
  }
  function cwPaint() {
    var c = cwCard, k = cwTitle ? [-1, 0] : cwIdx(c.id), pinned = k[2] && k[2].pin, d = cwTitle && Cat.detailsCached(c.type, c.id);
    var h = cwTitle ? '<div class="cwpScrim"></div><div class="cwpBody"><div class="cwpArt">' + (cwWait ? '' : '<img src="' + Cat.esc((d && Cat.backOf(d)) || Cat.backdropOf(c.id) || c.image || '') + '" alt="">') + '</div>' +
      '<div class="cwpTitle">' + Cat.esc((d && d.title) || c.title || '') + '</div><div class="cwpMeta">' + (d ? Cat.badgesHtml(d) : Cat.metaHtml(c.type, c.year, null)) + '</div>' +
      '<div class="cwpOv">' + Cat.esc(d ? cutText(d.overview, 190) : '') + '</div>'
      : '<div class="cwpScrim"></div><div class="cwpBody">' +
      '<div class="cwpArt"><img src="' + Cat.esc(c.image || c.alt || '') + '" alt="">' + (c.progress > 0 ? '<div class="cwpTrack"><div style="width:' + Math.round(Math.min(1, c.progress) * 100) + '%"></div></div>' : '') + '</div>' +
      '<div class="cwpTitle">' + Cat.esc((c.title || '').split(' · ')[0]) + '</div>' + (c.subtitle ? '<div class="cwpSub">' + Cat.esc(c.subtitle) + '</div>' : '') +
      '<div class="cwpHead"><span>CAMBIAR DE LUGAR</span><span>' + (k[0] >= 0 ? 'Lugar ' + (k[0] + 1) + ' de ' + k[1] + (pinned ? ' · Anclado' : '') : '') + '</span></div>';
    cwRows.forEach(function (r, i) {
      if (r.sep) { h += '<div class="cwpSep"></div>'; return; }
      if (r.spacer) { h += '<div class="cwpSpacer"></div>'; return; }
      var on = r.on(), t = typeof r.t === 'function' ? r.t() : r.t;
      h += '<div class="cwpRow' + (on ? '' : ' off') + (r.red ? ' red' : '') + (i === cwFocus && on ? ' focus' : '') + '">' + ICON[typeof r.ic === 'function' ? r.ic() : r.ic] + '<span>' + t + '</span></div>';
    });
    cwBox.innerHTML = h + '</div>';
  }
  function cwClose() { if (!cwBox) return; cwBox.classList.remove('open'); cwBox.style.display = 'none'; if (cwTitle && cwListed) { cwListed = false; render(); } }
  function cwOpen() { return !!cwBox && cwBox.style.display === 'block'; }
  function cwStep(d) { var k = cwFocus + d; while (cwRows[k] && (!cwRows[k].on || !cwRows[k].on())) k += d; if (cwRows[k]) { cwFocus = k; cwPaint(); } }

  // «Reordenar»: ← → mueven la tarjeta en la fila, OK o Atrás terminan
  var cwMoving = null, cwHint = null;
  function cwReorder(id) {
    cwMoving = id; cwRedraw(id);
    if (!cwHint) { cwHint = document.createElement('div'); cwHint.id = 'cwHint'; cwHint.innerHTML = ICON.reorder + '<span>Usa ← → para moverlo  ·  OK para terminar</span>'; document.getElementById('stage').appendChild(cwHint); }
    cwHint.style.display = 'flex';
  }
  function cwReorderEnd() { var id = cwMoving; cwMoving = null; if (cwHint) cwHint.style.display = 'none'; cwRedraw(id); }

  // Con el panel o «Reordenar» activos se quedan con todas las teclas (antes que la pantalla)
  window.addEventListener('keydown', function (e) {
    if (!cwOpen() && !cwMoving) return;
    e.preventDefault(); e.stopPropagation();
    var k = keyName(e);
    if (cwMoving) {
      if (e.repeat && k === 'ok') return; // la tecla OK sigue apretada desde el panel
      if (k === 'left' || k === 'right') { var x = cwIdx(cwMoving); var to = x[0] + (k === 'left' ? -1 : 1); if (x[0] >= 0 && to >= 0 && to < x[1]) { cwMove(cwMoving, to); cwRedraw(cwMoving); } }
      else if (k === 'ok' || k === 'back') cwReorderEnd();
      return;
    }
    if (e.repeat) return; // la tecla OK que abrió el panel sigue apretada
    if (k === 'up') cwStep(-1);
    else if (k === 'down') cwStep(1);
    else if (k === 'ok') { var r = cwRows[cwFocus]; if (r && r.on()) r.act(); }
    else if (k === 'back') cwClose();
  }, true);

  // ---------- teclas ----------
  function key(e) {
    used = true; // 17-12: ya se está navegando (lo que llegue de fondo espera, bgRender)
    var k = keyName(e);
    if (zone === 'side') {
      var r0 = Sidebar.key(k);
      if (r0 === 'leave' && App.section() === 'catalog') { zone = sideFrom; focusCard(false, true); }
      return true;
    }
    if (zone === 'banner') {
      bTouch = Date.now();
      // Con la tecla mantenida: un paso a la vez (cada deslizamiento termina antes del siguiente) y más ligero
      var held = !!(e && e.repeat), busy = Date.now() - bMovedAt < bMs;
      // 13-12 (Android 1.9.439): izquierda desliza al anterior también en el primero (da la vuelta); dos toques seguidos
      // o la tecla mantenida abren el menú (y el banner vuelve a donde estaba antes del primer toque)
      if (k === 'left') {
        var now = Date.now();
        if (bItems.length < 2 || held || now - bLeftAt < 400) {
          if (bLeftFrom >= 0 && bLeftFrom !== bIdx && bItems.length > 1) bMove(bLeftFrom === (bIdx + 1) % bItems.length ? 1 : -1, 240);
          bLeftAt = 0; bLeftFrom = -1;
          zone = 'side'; sideFrom = 'banner'; Sidebar.enter();
        } else { bLeftAt = now; bLeftFrom = bIdx; bMove(-1, 420); }
      }
      else if (k === 'right') { if (!(held && busy)) bMove(1, held ? 280 : 420); }
      else if (k === 'down') { if (rows.length) { zone = 'rows'; rowIdx = 0; focusCard(); } }
      else if (k === 'up') {}
      else if (k === 'ok') bPlay();
      else if (k === 'back') App.backHome();
      else return false;
      return true;
    }
    var r = curRow();
    if (!r) { if (k === 'left') { zone = 'side'; Sidebar.enter(); } else if (k === 'back') App.backHome(); return true; }
    if (k === 'left') {
      if (r.idx === 0) { zone = 'side'; sideFrom = 'rows'; Array.prototype.forEach.call(rowsIn.querySelectorAll('.card.focus'), function (e) { e.classList.remove('focus'); }); Sidebar.enter(); }
      else if (step(e, 65)) { r.idx--; focusCard(); }
    } else if (k === 'right') { if (r.idx < r.cards.length - 1) { if (step(e, 65)) { r.idx++; focusCard(); } } else if (!e.repeat) nudge(r.track.parentNode, 'nudgeX'); }
    else if (k === 'down') { if (rowIdx < rows.length - 1) { if (step(e, 100)) { rowIdx++; focusCard(); } } else if (!e.repeat) nudge(rowsBox, 'nudgeY'); }
    else if (k === 'up') { if (rowIdx > 0) { if (step(e, 100)) { rowIdx--; focusCard(); } } else toBanner(); }
    else if (k === 'ok') {
      var c = curCard(); if (!c || !c.id) return true;
      // 13-12 (Android 1.9.439): en «Continuar viendo», mantener OK abre el cuadro para quitar o cambiar de lugar
      // 30-12: y en cualquier título, su panel (Reproducir, Mi lista, Información)
      cwPress(c, e);
    }
    else if (k === 'back') { if (rowIdx > 0 || bItems.length) { rowIdx = 0; if (bItems.length) toBanner(); else focusCard(); } else App.backHome(); }
    else return false;
    return true;
  }

  // Golpecito contra el tope: se nota que no hay más
  function nudge(el, cls) { el.classList.remove(cls); void el.offsetWidth; el.classList.add(cls); setTimeout(function () { el.classList.remove(cls); }, 320); }

  // 11-12: arriba de la 1.ª fila, el banner (la fila queda en su lugar, sin tarjeta enfocada)
  function toBanner() {
    if (!bItems.length) return focusCard(false, true);
    zone = 'banner'; rowIdx = 0; bTouch = Date.now(); hold(false);
    focusCard(false); bSchedule(); bPrep();
  }
  function openDetail(c) { App.go('detail', { type: c.type, id: c.id }); }

  // ---------- lo que llega de fondo (17-12, Android 1.9.488) ----------
  // El usuario: «el catálogo se recarga y se pierde el foco, o estoy haciendo scroll y me manda para arriba de nuevo».
  // Lo que llega de fondo (el inicio de internet, las novedades, cambios de /mifuente o de la familia) rearmaba todo el
  // Catálogo mientras se navegaba (las tarjetas se volvían a armar y los pósters a pedir). Ahora, como Netflix, no cambia
  // mientras se está usando: después de la primera tecla se guarda (desde el 31-12, tampoco cambia al ir y volver de una
  // ficha: feed); antes de tocar nada, al instante. Y si lo que llegó es igual a lo que se ve, no se toca nada
  var used = false, pending = false, shownSig = '', renamed = false;
  function rowsSig() {
    var cw = Cat.cwCards().map(function (c) { return c.id + ':' + c.subtitle + ':' + c.progress + ':' + (c.pinned ? 1 : 0); }).join(',');
    var my = Cat.myList().map(function (c) { return c.id; }).join(',');
    var hm = feed(), bc = heldBc;
    var h = hm.map(function (r) { return r.id + '=' + r.title + ':' + r.items.map(function (i) { return i.id + '/' + i.title + '/' + (i.poster || ''); }).join(','); }).join('|');
    return cw + '#' + my + '#' + (bc ? bc.id : '') + '#' + h;
  }
  function bgRender() {
    if (App.section() !== 'catalog') { built = false; return; }
    if (built && rowsSig() === shownSig) return;
    if (built && used) { pending = true; return; }
    render();
  }

  // ---------- carga ----------
  function load() {
    bSeen = Date.now(); if (zone === 'banner' && bItems.length) bPrep(); // se volvió al Catálogo: el del banner queda listo
    // 14-12: si la API ocultó o devolvió títulos, Continuar viendo se vuelve a pintar (editsCheck es de fondo y compartido)
    Cat.editsCheck().then(function (ch) { if (ch.length && home) { renamed = true; bgRender(); if (!used) moreRefresh(); } });
    // Reporte (report.js, como Android): cuánto tardó el inicio guardado y el de internet, y cuántas filas
    var t0 = Date.now(), rep = { guardado: null, internet: null }, sendRep = function () { rep.filas = rows.length; Report.add('catalogo', rep); Report.shown('catalogo'); };
    var cached = Cat.homeCached();
    if (cached && cached !== home) { home = cached; render(); rep.guardado = Date.now() - t0; }
    if (!Cat.homeFresh()) {
      Cat.home().then(function (h) { rep.internet = Date.now() - t0; if (h !== home) { home = h; if (renamed && used) { renamed = false; heldRename(); if (App.section() === 'catalog' && rowsSig() !== shownSig) render(); else if (App.section() !== 'catalog') built = false; } else bgRender(); } sendRep(); }, function (e) { rep.error = String(e && e.message || e).slice(0, 120); sendRep(); throw e; })
        .catch(function () { if (!home) { App.toast('No se pudo cargar el catálogo. Revisa tu internet.', 3500); } });
    } else if (rep.guardado != null) sendRep();
    // Novedades del día (como mucho 1 vez por hora): al llegar se repinta
    LiveSearch.novedades.refresh().then(function (rows) { if (rows && home) bgRender(); });
  }

  // 14-12 (familias): otro perfil → otro inicio; lo del mismo perfil que llegó de otro equipo → se redibuja
  var famPid = Fam.activeId();
  Fam.listen(function () {
    var p = Fam.activeId();
    if (p !== famPid) { famPid = p; home = null; held = null; built = false; used = false; moreReset(); load(); return; } // otro perfil: otro inicio entero
    bgRender();
  });

  // ---------- sección ----------
  App.register('catalog', {
    enter: function () {
      root.classList.remove('hidden');
      Sidebar.setActive('catalog'); Sidebar.show(true); Sidebar.leave();
      zone = 'banner'; rowIdx = 0; // 11-12: el Catálogo parte en el banner de destacados
      rowsBox.style.transform = 'translateY(' + (heroAway ? 0 : heroOffset()) + 'px)';
      if (!built) render(); else focusCard(true, true);
      load();
    },
    resume: function () {
      root.classList.remove('hidden');
      Sidebar.setActive('catalog'); Sidebar.show(true); Sidebar.leave();
      if (zone === 'side') zone = sideFrom;
      // «Continuar viendo» y «Mi lista» pudieron cambiar: se rearma (vuelve a la misma fila y tarjeta)
      render();
    },
    // 17-12: lo que llegó de fondo mientras se navegaba se pone al volver (resume rearma; enter, si built = false)
    leave: function (to) { if (to !== 'detail') root.classList.add('hidden'); Sidebar.leave(); if (pending) { pending = false; built = false; } }, // la ficha va encima (fondo negro entero)
    // Tocar «Catálogo» estando en él: arriba, a la 1.ª fila
    home: function () { Sidebar.leave(); rowIdx = 0; if (rows[0]) rows[0].idx = 0; if (bItems.length) toBanner(); else { zone = 'rows'; focusCard(false, true); } },
    sideBack: function () { zone = sideFrom; focusCard(false, true); },
    key: key
  });
  return { render: render };
})();
