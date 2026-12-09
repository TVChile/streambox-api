// Catálogo de la TV (como tv/TvActivity.kt + TvRowsAdapter/TvCardsAdapter de tv/TvAdapters.kt), con el mismo diseño:
// - Portada (1.9.143): el fondo del título enfocado a pantalla completa (desde los 72 dp del menú), oscurecido solo a la
//   izquierda (62 %) y abajo; encima el logo del título (380x96 como máximo; sin logo, el nombre), «2026 · 2 h 37 min ·
//   [IMDb] 6.9», «Película • Drama • Acción» y la sinopsis (cortada en un fin de frase, nunca «…»). Mientras llega la
//   ficha, el bloque de datos se apaga (120 ms) y vuelve de UNA vez ya completo (220 ms; el logo espera hasta 1,5 s).
// - Al bajar a la 2.ª fila la portada se va (sube 48 dp y se apaga en 220 ms) y las filas usan toda la pantalla
//   (1.9.237); al volver a la 1.ª fila, vuelve.
// - Filas de pósters de 143x214 con 22 dp entre tarjetas; la enfocada se abre a lo ancho (380x214) con la imagen del
//   título y su logo abajo a la izquierda (07-12, demo «I»); «Continuar viendo» apaisada (crece 6 %). La fila y la
//   tarjeta enfocadas quedan siempre en el mismo lugar y la lista se desliza por debajo (AnchorLayoutManager); con la
//   flecha mantenida, sin animación. Cada fila recuerda dónde quedó.
// - Izquierda en la 1.ª tarjeta abre el menú (FocusWall.toSidebar); Atrás: a la 1.ª fila y después a En vivo.
var Catalog = (function () {
  var $ = function (id) { return document.getElementById(id); };
  var ROW_H = 306, HERO_PEEK = 54, TALL = 214, POSTER_W = 143, WIDE_W = 380, GAP = 22, STRIP_PAD = 22;
  var root = $('catalog'), rowsBox = $('catRows'), rowsIn = $('catRowsIn'), hero = $('catHero'), info = $('catInfo');
  var rows = [], rowIdx = 0, zone = 'rows', heroAway = false, built = false, home = null;
  var focusedId = '', lastHeroAt = 0, lastStep = 0, heroTimer = null, revealTimer = null, prefetchTimer = null;
  var front = $('catBd1'), back = $('catBd2'), curBack = null, overviewLines = 3;

  // ---------- filas ----------
  function render() {
    var list = [];
    var cw = Cat.cwCards(); if (cw.length) list.push({ title: 'Continuar viendo', cards: cw, wide: true });
    var my = Cat.myList(); if (my.length) list.push({ title: 'Mi lista', cards: my.map(Cat.card) });
    var bc = Cat.because(); if (bc) list.push({ title: bc.title, cards: bc.items.map(Cat.card) });
    LiveSearch.novedades.merge(home || [], LiveSearch.novedades.cached()).forEach(function (r) { if (r.items.length) list.push({ title: r.title, cards: r.items.map(Cat.card) }); });
    var keepTitle = rows[rowIdx] && rows[rowIdx].title, keepId = rows[rowIdx] && rows[rowIdx].cards[rows[rowIdx].idx] && rows[rowIdx].cards[rows[rowIdx].idx].id;
    var old = {}; rows.forEach(function (r) { old[r.title] = r.idx; });
    rows = list.map(function (r) { r.idx = Math.min(old[r.title] || 0, r.cards.length - 1); r.openId = ''; return r; });
    rowsIn.innerHTML = '';
    rows.forEach(function (r, i) {
      var el = document.createElement('div'); el.className = 'cRow';
      el.innerHTML = '<div class="cRowT">' + Cat.esc(r.title) + '</div><div class="cStrip"><div class="cTrack"></div></div>';
      var track = el.querySelector('.cTrack');
      r.cards.forEach(function (c, j) { track.appendChild(cardEl(c, r)); });
      r.el = el; r.track = track;
      rowsIn.appendChild(el);
    });
    // Vuelve a la misma fila y tarjeta (rememberSpot, 1.9.283)
    var ri = keepTitle ? rows.map(function (r) { return r.title; }).indexOf(keepTitle) : -1;
    rowIdx = ri >= 0 ? ri : Math.min(rowIdx, Math.max(0, rows.length - 1));
    if (ri >= 0 && keepId) { var ci = rows[ri].cards.map(function (c) { return c.id; }).indexOf(keepId); if (ci >= 0) rows[ri].idx = ci; }
    rows.forEach(function (r, i) { placeRow(r, true); });
    built = true;
    if (rows.length) focusCard(true, true);
  }

  function cardEl(c, r) {
    var el = document.createElement('div');
    el.className = 'card' + (c.wide ? ' cw' : ' poster');
    if (c.wide) {
      el.innerHTML = '<img class="cwCover" alt=""><div class="cwScrim"></div><div class="cwPlay"><svg viewBox="0 0 24 24"><path fill="#fff" d="M8,5v14l11,-7z"/></svg></div>' +
        '<div class="cwText"><div class="cwTitle">' + Cat.esc(c.title) + '</div>' + (c.subtitle ? '<div class="cwBadge">' + Cat.esc(c.subtitle) + '</div>' : '') + '</div>' +
        '<div class="cwTrack"><div class="cwBar" style="transform:scaleX(' + Math.max(0.03, Math.min(1, c.progress || 0)) + ')"></div></div>';
      loadImg(el.querySelector('.cwCover'), c.image, c.alt);
    } else {
      el.innerHTML = '<div class="cpName">' + Cat.esc(c.title) + '</div><img class="cpImg" alt="">' +
        '<div class="cpWide hidden"><img class="cpWImg" alt=""><div class="cpShade"></div><img class="cpLogo" alt=""><div class="cpWName hidden"></div></div>';
      loadImg(el.querySelector('.cpImg'), c.image, c.alt);
    }
    c.el = el;
    return el;
  }

  // Imagen con fundido corto; si falla, la de respaldo; sin ninguna, queda la tarjeta con el nombre
  function loadImg(img, url, alt) {
    var u = url || alt;
    if (!u) { img.style.visibility = 'hidden'; return; }
    img.style.opacity = '0';
    img.onload = function () { img.style.opacity = '1'; };
    img.onerror = function () { if (alt && img.src !== alt && u !== alt) { u = alt; img.src = alt; } else img.style.visibility = 'hidden'; };
    img.src = u;
  }

  // Ancho de la tarjeta j de la fila r (la abierta, 16:9)
  function widthOf(r, c) { return c.wide ? WIDE_W : (c.id && c.id === r.openId ? WIDE_W : POSTER_W); }
  // La tarjeta enfocada queda al comienzo de la fila (sin pasar del final)
  function placeRow(r, instant) {
    var x = 0;
    for (var j = 0; j < r.idx; j++) x += widthOf(r, r.cards[j]) + GAP;
    var total = 0; r.cards.forEach(function (c) { total += widthOf(r, c) + GAP; });
    var view = 1200 - 84 - STRIP_PAD - 28;
    x = Math.max(0, Math.min(x, total - view));
    r.track.classList.toggle('instant', !!instant);
    r.track.style.transform = 'translateX(' + (-x) + 'px)';
  }

  function placeRows(instant) {
    var view = 675 - 28, total = rows.length * ROW_H;
    var y = rowIdx * ROW_H;
    if (!heroAway) y = 0;
    else y = Math.max(0, Math.min(y, total - view + 20));
    rowsIn.classList.toggle('instant', !!instant);
    rowsIn.style.transform = 'translateY(' + (-y) + 'px)';
  }

  // ---------- foco ----------
  function curRow() { return rows[rowIdx]; }
  function curCard() { var r = curRow(); return r && r.cards[r.idx]; }

  function focusCard(first, instant) {
    var r = curRow(); if (!r) return;
    var now = Date.now(), rapid = !first && now - lastStep < 150; lastStep = now;
    rows.forEach(function (o, i) { if (i !== rowIdx && o.openId) closeRow(o); });
    var c = r.cards[r.idx];
    Array.prototype.forEach.call(rowsIn.querySelectorAll('.card.focus'), function (e) { e.classList.remove('focus'); });
    if (!c) return;
    if (zone === 'rows') c.el.classList.add('focus');
    if (!c.wide) openCard(r, c, rapid || instant);
    else placeRow(r, rapid || instant);
    setHeroAway(rowIdx > 0, instant);
    placeRows(rapid || instant);
    onCardFocus(c, first);
  }

  // La enfocada se abre a lo ancho y la anterior vuelve a ser póster, EN EL MISMO CUADRO (1.9.1, como Android 1.9.410:
  // «cada vez que cambio de foco hace una animación de ampliar… se ve fea»): sin animar el ancho ni correr la fila
  function openCard(r, c, rapid) {
    var prev = r.cards.filter(function (x) { return x.id === r.openId; })[0];
    if (prev && prev !== c) showWide(prev, false);
    r.openId = c.id;
    r.track.classList.add('instant');
    r.cards.forEach(function (x) { if (!x.wide) x.el.style.width = widthOf(r, x) + 'px'; });
    placeRow(r, true);
    showWide(c, true, rapid ? 220 : 0);
    clearTimeout(r.preT); r.preT = setTimeout(function () { preloadNeighbors(r); }, 300);
  }
  function closeRow(r) {
    var c = r.cards.filter(function (x) { return x.id === r.openId; })[0];
    r.openId = '';
    if (c) { showWide(c, false); c.el.style.width = POSTER_W + 'px'; }
    r.track.classList.add('instant');
    r.cards.forEach(function (x) { if (!x.wide) x.el.style.width = POSTER_W + 'px'; });
    placeRow(r, true);
  }

  // Imagen ancha (TvCardsAdapter.wideArt): el fondo elegido en tamaño de tarjeta (TMDB w780, Cinemeta «small»)
  function wideArt(c) {
    var d = Cat.detailsCached(c.type, c.id);
    var u = (d && d.backPick) || Cat.backdropOf(c.id) || (d && d.backdrop);
    return u ? u.replace('/t/p/w1280/', '/t/p/w780/').replace('/t/p/original/', '/t/p/w780/').replace('metahub.space/background/medium/', 'metahub.space/background/small/') : null;
  }
  function logoOfCard(c) { var d = Cat.detailsCached(c.type, c.id); return (d && d.logo) || Cat.logoOf(c.id); }

  // Al abrirse, el póster no se ve: queda la caja oscura hasta que la imagen ancha y el logo están, y salen JUNTOS
  // (o a los 0,7 s lo que haya)
  function showWide(c, on, delay) {
    var el = c.el, box = el.querySelector('.cpWide'), img = el.querySelector('.cpWImg'), logo = el.querySelector('.cpLogo'), nm = el.querySelector('.cpWName');
    if (!box) return;
    clearTimeout(c.wideT); clearTimeout(c.lateT);
    if (!on) { box.classList.add('hidden'); el.querySelector('.cpImg').style.visibility = ''; img.removeAttribute('src'); logo.removeAttribute('src'); return; }
    el.querySelector('.cpImg').style.visibility = 'hidden';
    box.classList.remove('hidden'); img.style.opacity = '0'; logo.style.opacity = '0'; nm.classList.add('hidden');
    c.wideT = setTimeout(function () {
      var url = wideArt(c), lu = logoOfCard(c), imgOk = !url, logoOk = !lu, shown = false;
      function reveal(fade) {
        if (shown) return; shown = true;
        img.style.transition = logo.style.transition = fade ? 'opacity .14s' : 'none';
        img.style.opacity = '1'; logo.style.opacity = '1';
      }
      function ready() { if (imgOk && logoOk) { clearTimeout(c.lateT); reveal(false); } else if (shown) { img.style.opacity = '1'; logo.style.opacity = '1'; } }
      c.lateT = setTimeout(function () { reveal(true); }, 700);
      if (!lu) { nm.textContent = c.title; nm.classList.remove('hidden'); }
      if (url) { img.onload = function () { imgOk = true; ready(); }; img.onerror = function () { imgOk = true; ready(); }; img.src = url; }
      if (lu) {
        logo.onload = function () { logoOk = true; ready(); };
        logo.onerror = function () { nm.textContent = c.title; nm.classList.remove('hidden'); logoOk = true; ready(); };
        logo.src = lu;
      }
      if (!url && !lu) ready();
    }, delay || 0);
  }
  // Con el foco quieto 0,3 s, las vecinas (−1, +1, +2) dejan su imagen ancha y su logo listos
  function preloadNeighbors(r) {
    if (App.section() !== 'catalog') return;
    [r.idx + 1, r.idx - 1, r.idx + 2].forEach(function (i) {
      var c = r.cards[i]; if (!c || c.wide) return;
      var u = wideArt(c), l = logoOfCard(c);
      if (u) new Image().src = u;
      if (l) new Image().src = l;
    });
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
    if (rowIdx > 0) {
      clearTimeout(heroTimer);
      // Con la portada fuera: la ficha queda lista con el foco quieto 0,5 s (CatalogUi.warm)
      if (c.id) heroTimer = setTimeout(function () { Cat.getDetail(c.type, c.id).catch(function () {}); }, 500);
      return;
    }
    showHero(c, first);
  }

  // ---------- portada ----------
  function setHeroAway(away, instant) {
    if (away === heroAway) return;
    heroAway = away;
    hero.classList.toggle('instant', !!instant);
    hero.classList.toggle('away', away);
    rowsBox.classList.toggle('instant', !!instant);
    rowsBox.style.transform = away ? 'translateY(0)' : 'translateY(' + heroOffset() + 'px)';
    if (!away) focusedId = '';
  }
  function heroOffset() { return 675 - (ROW_H + HERO_PEEK) - 28; }

  function showHero(c, first) {
    if (!c || !c.id || c.id === focusedId) return;
    focusedId = c.id;
    clearTimeout(heroTimer);
    var known = Cat.detailsCached(c.type, c.id);
    var now = Date.now(), rapid = now - lastHeroAt < 160; lastHeroAt = now;
    if (known && rapid) { heroTimer = setTimeout(function () { if (focusedId === c.id) fill(c, known, true); }, 160); return; }
    if (known) { fill(c, known, true); return; }
    hideInfo();
    heroTimer = setTimeout(function () {
      Cat.getDetail(c.type, c.id).then(function (d) { if (focusedId === c.id) fill(c, d, false); }, function () { if (focusedId === c.id) fillBasic(c); });
    }, first ? 0 : 450);
  }
  function hideInfo() { info.classList.add('fadeOut'); info.classList.remove('fadeIn'); }
  function showInfo(id) { if (focusedId !== id) return; clearTimeout(revealTimer); info.classList.remove('fadeOut'); info.classList.add('fadeIn'); }

  function fillBasic(c) {
    $('catLogo').classList.add('hidden'); $('catTitle').textContent = c.title; $('catTitle').classList.remove('hidden');
    $('catMeta').innerHTML = Cat.metaHtml(c.type, c.year, null); $('catTags').textContent = Cat.tagsText(c.type, null);
    setOverview('');
    showInfo(c.id);
  }

  function fill(c, d, known) {
    $('catMeta').innerHTML = Cat.metaHtml(c.type, c.year, d);
    $('catTags').textContent = Cat.tagsText(c.type, d);
    setOverview(d.overview || '');
    showBack(Cat.backOf(d), d.backdrop);
    var title = $('catTitle'), logo = $('catLogo');
    title.textContent = d.title || c.title;
    var urls = [d.logo, Cat.logoOf(c.id)].filter(Boolean);
    if (urls.length) { title.classList.add('hidden'); logo.classList.remove('hidden'); logo.style.visibility = 'hidden'; }
    else { title.classList.remove('hidden'); logo.classList.add('hidden'); }
    clearTimeout(revealTimer);
    revealTimer = setTimeout(function () {
      if (focusedId === c.id && logo.style.visibility === 'hidden') { title.classList.remove('hidden'); logo.classList.add('hidden'); }
      showInfo(c.id);
    }, 1500);
    (function tryLogo(i) {
      if (i >= urls.length) { if (focusedId === c.id) { title.classList.remove('hidden'); logo.classList.add('hidden'); showInfo(c.id); } return; }
      logo.onload = function () { if (focusedId !== c.id) return; logo.style.visibility = ''; title.classList.add('hidden'); showInfo(c.id); };
      logo.onerror = function () { if (focusedId === c.id) tryLogo(i + 1); };
      logo.src = urls[i];
    })(0);
    if (!urls.length) showInfo(c.id);
  }

  // La sinopsis: entera si cabe en 3 líneas; si no, cortada en el último fin de frase que se ve (en 2+ líneas también en
  // un corte natural); si no hay dónde, no se muestra (setOverview, 1.9.382)
  function setOverview(full) {
    var el = $('catOverview');
    el.classList.remove('hidden');
    if (!full) { el.textContent = ''; return; }
    var end = Cat.visibleEnd(el, full, overviewLines);
    if (end >= full.length) { el.textContent = full; return; }
    var cut = Cat.cutSentence(full, end) || (overviewLines >= 2 ? Cat.shorten(full, end) : null);
    if (!cut) { el.textContent = ''; el.classList.add('hidden'); } else el.textContent = cut;
  }

  // Fondo con fundido (Crossfade, 320 ms); si falla, el de la ficha
  function showBack(url, fallback) {
    if (!url || url === curBack) return;
    curBack = url;
    var img = back;
    img.onload = function () {
      if (curBack !== url) return;
      img.classList.add('on'); front.classList.remove('on');
      var t = front; front = back; back = t;
    };
    img.onerror = function () { if (curBack === url && fallback && fallback !== url) { curBack = null; showBack(Cat.sized(fallback), null); } };
    img.src = url;
  }

  // ---------- teclas ----------
  function key(e) {
    var k = keyName(e);
    if (zone === 'side') {
      var r0 = Sidebar.key(k);
      if (r0 === 'leave' && App.section() === 'catalog') { zone = 'rows'; focusCard(false, true); }
      return true;
    }
    var r = curRow();
    if (!r) { if (k === 'left') { zone = 'side'; Sidebar.enter(); } else if (k === 'back') App.go('live'); return true; }
    if (k === 'left') {
      if (r.idx === 0) { zone = 'side'; Array.prototype.forEach.call(rowsIn.querySelectorAll('.card.focus'), function (e) { e.classList.remove('focus'); }); Sidebar.enter(); }
      else { r.idx--; focusCard(); }
    } else if (k === 'right') { if (r.idx < r.cards.length - 1) { r.idx++; focusCard(); } }
    else if (k === 'down') { if (rowIdx < rows.length - 1) { rowIdx++; focusCard(); } }
    else if (k === 'up') { if (rowIdx > 0) { rowIdx--; focusCard(); } }
    else if (k === 'ok') { var c = curCard(); if (c && c.id) openDetail(c); }
    else if (k === 'back') { if (rowIdx > 0) { rowIdx = 0; focusCard(); } else App.go('live'); }
    else return false;
    return true;
  }

  function openDetail(c) { App.go('detail', { type: c.type, id: c.id }); }

  // ---------- carga ----------
  function load() {
    var cached = Cat.homeCached();
    if (cached && cached !== home) { home = cached; render(); }
    if (!Cat.homeFresh()) {
      Cat.home().then(function (h) { if (h !== home) { home = h; if (App.section() === 'catalog') render(); else built = false; } })
        .catch(function () { if (!home) { App.toast('No se pudo cargar el catálogo. Revisa tu internet.', 3500); } });
    }
    // Novedades del día (como mucho 1 vez por hora): al llegar se repinta
    LiveSearch.novedades.refresh().then(function (rows) { if (rows && home) { if (App.section() === 'catalog') render(); else built = false; } });
  }

  // ---------- sección ----------
  App.register('catalog', {
    enter: function () {
      root.classList.remove('hidden');
      Sidebar.setActive('catalog'); Sidebar.show(true); Sidebar.leave();
      zone = 'rows';
      rowsBox.style.transform = 'translateY(' + (heroAway ? 0 : heroOffset()) + 'px)';
      if (!built) render(); else focusCard(true, true);
      load();
    },
    resume: function () {
      root.classList.remove('hidden');
      Sidebar.setActive('catalog'); Sidebar.show(true); Sidebar.leave();
      zone = 'rows';
      // «Continuar viendo» y «Mi lista» pudieron cambiar: se rearma (vuelve a la misma fila y tarjeta)
      render();
    },
    leave: function (to) { if (to !== 'detail') root.classList.add('hidden'); Sidebar.leave(); }, // la ficha va encima (fondo negro entero)
    // Tocar «Catálogo» estando en él: arriba, a la 1.ª fila
    home: function () { zone = 'rows'; Sidebar.leave(); rowIdx = 0; if (rows[0]) rows[0].idx = 0; focusCard(false, true); },
    sideBack: function () { zone = 'rows'; focusCard(false, true); },
    key: key
  });
  return { render: render };
})();
