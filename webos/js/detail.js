// Ficha de la TV (como tv/DetailActivity.kt), con el mismo diseño, estilo Disney+ (1.9.213 → 1.9.226):
// - Sin menú lateral, a pantalla completa (1.9.221). El fondo empieza al 28 % del ancho (a la izquierda, negro) y el
//   degradado de la izquierda es una curva suave hasta el 95 % (SoftScrim, 1.9.226); abajo, otro degradado.
// - Nivel 1 (portada): el bloque (logo → botones) centrado de arriba a abajo sobre las pestañas, a ~9,4 % del borde:
//   logo, [año] [edad] [duración/temporadas] [IMDb], géneros (series: + canal en negrita), la sinopsis (2 o 3 líneas,
//   cortada en un fin de frase, nunca «…»), lo que queda («1 h 33 min restantes»), los botones en MAYÚSCULAS (el enfocado
//   blanco; sin foco en ellos, el principal) y abajo las pestañas EPISODIOS · SUGERENCIAS · DETALLES con una raya fina.
//   Bajo las pestañas se asoma lo de la pestaña marcada.
// - Nivel 2 (abajo u OK en una pestaña): la portada se va y quedan las temporadas y los episodios, las sugerencias o los
//   detalles, centrados en el alto. Arriba o Atrás vuelven a la portada.
// - Medidas de las fotos de Disney+ escaladas al alto (u = alto/600, «un 25 % más grande», disneySizes).
// Consumo: la ficha (1 petición; 0 si ya estaba guardada); las sugerencias vienen dentro de la ficha (0).
var Detail = (function () {
  var $ = function (id) { return document.getElementById(id); };
  var root = $('detail'), page1 = $('dPage1'), page2 = $('dPage2'), actions = $('dActions'), strip = $('dStrip');
  var d = null, level = 0, tab = 'EPISODES', tabs = [], season = null, cur = null, token = 0;
  var zone = 'actions', aIdx = 0, tIdx = 0, cIdx = 0, sIdx = 0; // zona del foco: actions | tabs | chips | strip | panel
  var H = 675, W = 1200, LEFT = 113;
  function u(px) { return px * H / 600; }
  function sp(px, min) { return Math.max(u(px), min) * (window.TEXT_SCALE || 1); } // crece con «Tamaño de letra»
  var TAB_LABEL = { EPISODES: 'EPISODIOS', MORE: 'SUGERENCIAS', DETAILS: 'DETALLES' };
  var ICON = {
    play: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M8,5v14l11,-7z"/></svg>',
    trailer: '<svg viewBox="0 0 24 24"><path fill="currentColor" fill-rule="evenodd" d="M3.5,5h17a1.5,1.5 0,0 1,1.5 1.5v11a1.5,1.5 0,0 1,-1.5 1.5h-17a1.5,1.5 0,0 1,-1.5 -1.5v-11a1.5,1.5 0,0 1,1.5 -1.5z M3.4,6.6h1.2v2h-1.2z M3.4,9.6h1.2v2h-1.2z M3.4,12.4h1.2v2h-1.2z M3.4,15.4h1.2v2h-1.2z M19.4,6.6h1.2v2h-1.2z M19.4,9.6h1.2v2h-1.2z M19.4,12.4h1.2v2h-1.2z M19.4,15.4h1.2v2h-1.2z M10,8.4v7.2l5.8,-3.6z"/></svg>',
    add: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M10.8,4h2.4v6.8H20v2.4h-6.8V20h-2.4v-6.8H4v-2.4h6.8z"/></svg>',
    check: '<svg viewBox="0 0 24 24"><path fill="currentColor" d="M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z"/></svg>'
  };

  // Degradado de la izquierda sin corte visible (SoftScrim: coseno, k = 1,3, 32 pasos).
  // Como Android 1.9.450 (pedido del usuario: «que haya poco negro»): el negro llega como mucho al 68 %, desde el borde
  (function softScrim() {
    var stops = [];
    for (var i = 0; i <= 32; i++) { var t = i / 32, a = 0.68 * 0.5 * (1 + Math.cos(Math.PI * Math.pow(t, 1.3))); stops.push('rgba(0,0,0,' + a.toFixed(4) + ') ' + (t * 100).toFixed(2) + '%'); }
    $('dScrimL').style.background = 'linear-gradient(to right, ' + stops.join(', ') + ')';
  })();

  function measure() {
    var st = document.getElementById('stage');
    H = parseFloat(st.style.height) || 675; W = parseFloat(st.style.width) || 1200; LEFT = Math.round(W * 0.094);
    // La imagen va de borde a borde (Android 1.9.450; antes empezaba al 28 % y a la izquierda era negro)
    $('dBd').style.left = '0px';
    $('dBd').style.width = W + 'px';
    $('dScrimL').style.left = '0px'; $('dScrimL').style.width = Math.round(0.95 * W) + 'px';
  }

  // ---------- profundidad al abrir (como Android DetailDepth.kt + backDepth/pageDepth, 1.9.451–452) ----------
  // El fondo (con sus degradados) entra al 108 % y se asienta en 1,8 s; el logo, los datos y los botones aparecen
  // subiendo 26 en 0,7 s. Cada ficha abierta seguida tiene la mitad de movimiento (1, ½, ¼…; bajo 0,1 solo aparece) y
  // cada 30 s sin abrir fichas se recupera un paso. Solo transform y opacity: lo mueve la tarjeta gráfica, 0 peticiones.
  var DEPTH_MIN = 0.1, DEPTH_ZOOM = 1.08, DEPTH_BACK_MS = 1800, DEPTH_PAGE_MS = 700, DEPTH_PAGE_DELAY_MS = 120, DEPTH_RISE = 26;
  var DEPTH_EASE = 'cubic-bezier(.22,1,.36,1)', depthLast = 0, depthSteps = 0, depth = 1, backEntered = false, pageEntered = false;
  function depthStrength(now) {
    if (depthLast > 0) depthSteps = Math.max(0, depthSteps - (now - depthLast) / 30000);
    depthLast = now;
    var k = Math.pow(0.5, depthSteps);
    depthSteps += 1;
    return k;
  }
  function setTr(el, tr, tf) {
    el.style.webkitTransition = tr.replace(/transform/g, '-webkit-transform'); el.style.transition = tr;
    el.style.webkitTransform = tf; el.style.transform = tf;
  }
  function backDepth() {
    if (backEntered) return;
    backEntered = true;
    if (depth < DEPTH_MIN) return;
    var zoom = 1 + (DEPTH_ZOOM - 1) * depth, ms = Math.round(DEPTH_BACK_MS * (0.5 + 0.5 * depth));
    ['dBd', 'dScrimL', 'dScrimB'].forEach(function (k) {
      var el = $(k);
      setTr(el, k === 'dBd' ? 'opacity .18s' : 'none', 'scale(' + zoom + ')');
      void el.offsetWidth;
      setTr(el, (k === 'dBd' ? 'opacity .18s, ' : '') + 'transform ' + ms + 'ms ' + DEPTH_EASE, 'scale(1)');
    });
  }
  function resetBack() {
    ['dBd', 'dScrimL', 'dScrimB'].forEach(function (k) {
      var el = $(k); el.style.webkitTransition = ''; el.style.transition = ''; el.style.webkitTransform = ''; el.style.transform = '';
    });
  }
  function pageDepth() {
    if (pageEntered) return;
    pageEntered = true;
    var k = depth < DEPTH_MIN ? 0 : depth;
    setTr(page1, 'none', 'translateY(' + Math.round(DEPTH_RISE * k) + 'px)');
    page1.style.opacity = '0';
    void page1.offsetWidth;
    var ms = Math.round(DEPTH_PAGE_MS * (0.4 + 0.6 * k)), dl = Math.round(DEPTH_PAGE_DELAY_MS * k);
    setTr(page1, 'transform ' + ms + 'ms ' + DEPTH_EASE + ' ' + dl + 'ms, opacity ' + ms + 'ms ' + DEPTH_EASE + ' ' + dl + 'ms', 'translateY(0)');
    page1.style.opacity = '1';
  }
  function clearPageTr() { page1.style.webkitTransition = ''; page1.style.transition = ''; }

  // ---------- abrir ----------
  function open(type, id) {
    var my = ++token;
    depth = depthStrength(Date.now()); backEntered = false; pageEntered = false; resetBack(); clearPageTr();
    d = null; level = 0; zone = 'actions'; aIdx = 0;
    page1.style.visibility = 'hidden'; page2.style.visibility = 'hidden';
    page1.style.transform = ''; page1.style.opacity = ''; $('dDim').style.opacity = '0';
    $('dBd').classList.remove('on'); $('dBd').removeAttribute('src');
    var c = Cat.detailsCached(type, id);
    // Reporte (report.js, como Android): cuánto tardan los datos y el fondo de la ficha
    ft = { t0: Date.now(), id: type + ':' + id, origen: c ? 'guardada' : 'internet', datos: null, fondo: null, sent: false };
    setTimeout(function () { fichaReport(); }, 10000);
    if (c) { d = c; bind(); }
    Cat.getDetail(type, id).then(function (x) { if (my !== token) return; if (!d) { d = x; bind(); } }, function () {
      if (my !== token || d) return;
      App.toast(navigator.onLine === false ? 'No se pudo abrir. Revisa tu internet.' : 'No se pudo abrir este título. Prueba de nuevo en un momento.', 3500); App.back();
    });
    // 12-12: si el título cambió en la API (capítulos renumerados, cambios de /mifuente), se abre de nuevo con la ficha
    // nueva (editsCheck ya borró la guardada)
    Cat.editsCheck().then(function (ch) { if (my === token && c && ch.indexOf(id) >= 0) open(type, id); });
  }

  var ft = null;
  function fichaReport() {
    if (!ft || ft.sent || ft.datos == null) return;
    ft.sent = true;
    Report.add('ficha', { id: ft.id, origen: ft.origen, datos: ft.datos, fondo: ft.fondo });
  }
  function bind() {
    if (ft && ft.datos == null) ft.datos = Date.now() - ft.t0;
    measure();
    page1.style.visibility = '';
    pageDepth();
    // Un solo fondo, ya el definitivo (BackPick.known); si falla, el de la ficha
    var bd = $('dBd'), url = Cat.backOf(d);
    var mine = ft;
    bd.onload = function () { bd.classList.add('on'); backDepth(); if (mine && mine === ft && mine.fondo == null) { mine.fondo = Date.now() - mine.t0; fichaReport(); } };
    bd.onerror = function () { var f = Cat.sized(d.backdrop || d.poster); if (f && bd.src !== f) bd.src = f; };
    if (url) { try { bd.fetchPriority = 'high'; } catch (e) {} bd.src = url; } // 09-12: el fondo antes que las carátulas
    // 09-12 (como Android 1.9.417): las fichas de las primeras sugerencias se piden juntas (1 pedido): abren al instante
    Cat.prefetch((d.related || []).slice(0, 12));
    // El logo (el de la ficha, en latino, o el de Cinemeta); si hay logo, mientras llega no se muestra el nombre
    var logo = $('dLogo'), title = $('dTitle'), urls = [d.logo, Cat.logoOf(d.id)].filter(Boolean);
    title.textContent = d.title;
    if (urls.length) { title.classList.add('hidden'); logo.classList.remove('hidden'); logo.style.visibility = 'hidden'; }
    else { title.classList.remove('hidden'); logo.classList.add('hidden'); }
    (function tryLogo(i) {
      if (i >= urls.length) { title.classList.remove('hidden'); logo.classList.add('hidden'); return; }
      logo.onload = function () { logo.style.visibility = ''; };
      logo.onerror = function () { tryLogo(i + 1); };
      logo.src = urls[i];
    })(0);
    $('dMeta').innerHTML = Cat.badgesHtml(d);
    $('dTags').innerHTML = Cat.factsHtml(d);
    var sn = soonNow(); $('dSoon').textContent = sn ? sn.line : ''; $('dSoon').classList.toggle('hidden', !sn);
    sizes();
    fitOverview(d.overview || '');
    buildButtons();
    buildTabs();
    if (isSeries()) buildSeasons();
    fillTab(tab);
    showPage2();
    paint();
    // 12-12 (como Android 1.9.430): la API la estaba traduciendo al latino (algo salió en inglés): a los 6 s se pide de
    // nuevo (1 pedido, solo en estas fichas) y se cambian el nombre y la sinopsis, sin rearmar la pantalla
    if (d.pend) {
      var my = token, was = d;
      setTimeout(function () {
        if (my !== token || d !== was) return;
        Cat.refreshPending(was.type, was.id).then(function (nd) {
          if (my !== token || d !== was || (nd.overview === was.overview && nd.title === was.title)) return;
          d = nd;
          $('dTitle').textContent = nd.title;
          fitOverview(nd.overview || '');
        }, function () {});
      }, 6000);
    }
  }

  // 29-12 (como Apple TV): el próximo capítulo, si todavía no se estrena
  function soonNow() { return d.soon && d.soon.at > Date.now() ? d.soon : null; }
  function isSeries() { return d.type === 'series' && d.seasons.length > 0; }

  // Medidas (disneySizes)
  function sizes() {
    page1.style.padding = u(24) + 'px 48px ' + (u(18) + u(24)) + 'px ' + LEFT + 'px';
    var logo = $('dLogo'); logo.style.maxHeight = u(135) + 'px'; logo.style.maxWidth = u(300) + 'px';
    $('dTitle').style.fontSize = sp(44, 22) + 'px';
    var meta = $('dMeta'); meta.style.fontSize = sp(17, 13) + 'px'; meta.style.marginTop = u(22) + 'px';
    var tags = $('dTags'); tags.style.fontSize = sp(15, 13) + 'px'; tags.style.marginTop = u(7) + 'px';
    var so = $('dSoon'); so.style.fontSize = sp(16, 13) + 'px'; so.style.marginTop = u(12) + 'px';
    var ov = $('dOverview'); ov.style.fontSize = sp(19, 15) + 'px'; ov.style.width = Math.min(u(560), W * 0.5) + 'px'; ov.style.marginTop = u(20) + 'px';
    $('dResume').style.marginTop = u(30) + 'px'; $('dResText').style.fontSize = sp(15, 13) + 'px';
    $('dHead').style.paddingLeft = LEFT + 'px'; $('dPanel').style.paddingLeft = LEFT + 'px';
  }

  // Sinopsis (fitOverview, 1.9.219): entera en 2 → una frase entera en 2 → entera en 3 → una frase en 3 → un corte
  // natural en 3; si nada, no se muestra (está entera en DETALLES). Nunca «…»
  function fitOverview(full) {
    var el = $('dOverview');
    el.classList.toggle('hidden', !full);
    if (!full) return;
    var e2 = Cat.visibleEnd(el, full, 2), e3 = Cat.visibleEnd(el, full, 3);
    var pick = null;
    if (e2 >= full.length) pick = full;
    else if (Cat.cutSentence(full, e2)) pick = Cat.cutSentence(full, e2);
    else if (e3 >= full.length) pick = full;
    else pick = Cat.cutSentence(full, e3) || Cat.shorten(full, e3);
    if (!pick) { el.classList.add('hidden'); return; }
    el.textContent = pick;
  }

  // ---------- botones ----------
  var btns = [];
  function buildButtons() {
    btns = []; actions.innerHTML = '';
    var cw = Cat.cwOf(d.id), pos = cw ? cw.pos || 0 : 0, dur = cw ? cw.dur || 0 : 0;
    if (d.type === 'series') {
      var first = d.seasons[0] && d.seasons[0].episodes[0];
      if (cw) {
        pill('Continuar T' + cw.season + ':E' + cw.episode, 'play', function () { play(cw.season, cw.episode, pos); });
        pill('Reiniciar', null, function () { play(cw.season, cw.episode, 0); });
      } else if (first) pill('Ver ahora', 'play', function () { play(first.season, first.episode, 0); });
    } else {
      if (cw) pill('Continuar', 'play', function () { play(0, 0, pos); });
      pill(cw ? 'Reiniciar' : 'Ver ahora', cw ? null : 'play', function () { play(0, 0, 0); });
    }
    if (d.trailer) { var small = btns.length >= 2; pill(small ? '' : 'Tráiler', small ? 'trailer' : null, trailer, 'Tráiler'); }
    pill('', Cat.inMyList(d.id) ? 'check' : 'add', function () {
      var on = Cat.toggleMyList({ id: d.id, type: d.type, title: d.title, year: d.year, poster: d.poster });
      var b = btns[btns.length - 1]; b.el.querySelector('.dIcon').innerHTML = on ? ICON.check : ICON.add;
      App.toast(on ? 'Agregado a Mi lista' : 'Quitado de Mi lista');
    }, 'Mi lista');
    var on = !!(cw && dur > 0);
    $('dResume').classList.toggle('hidden', !on);
    if (on) {
      $('dResBar').style.transform = 'scaleX(' + Math.max(0.03, Math.min(1, pos / dur)) + ')';
      var rem = Cat.remaining(pos, dur); $('dResText').textContent = rem ? rem.replace(/^Quedan /, '') + ' restantes' : '';
    }
    actions.style.marginTop = u(on ? 26 : 22) + 'px';
    // El video del botón principal queda preparado de fondo (Prep.kt, 1.9.175): al tocar Reproducir parte antes
    var startAt = cw && cw.pos > 30 ? Math.max(0, cw.pos - 5) : 0; // «Continuar»: el comienzo guardado desde donde quedó
    if (d.type === 'series') { var tgt = cw || first; if (tgt) Prep.prepare(d, tgt.season, tgt.episode, cw ? startAt : 0); }
    else Prep.prepare(d, 0, 0, startAt);
  }
  function pill(text, icon, fn, desc) {
    var el = document.createElement('div'), iconOnly = !text;
    el.className = 'dBtn' + (iconOnly ? ' iconOnly' : '');
    var h = u(47);
    el.style.height = h + 'px'; el.style.marginRight = u(16) + 'px';
    if (iconOnly) { el.style.width = h + 'px'; el.innerHTML = '<span class="dIcon" style="width:' + u(24) + 'px;height:' + u(24) + 'px">' + ICON[icon] + '</span>'; }
    else {
      el.style.padding = '0 ' + u(24) + 'px 0 ' + u(22) + 'px';
      el.innerHTML = (icon ? '<span class="dIcon" style="width:' + u(31) + 'px;height:' + u(31) + 'px;margin-right:' + u(9) + 'px">' + ICON[icon] + '</span>' : '') +
        '<span class="dLabel" style="font-size:' + sp(16.5, 14) + 'px">' + Cat.esc(text.toUpperCase()) + '</span>';
    }
    actions.appendChild(el);
    btns.push({ el: el, fn: fn, iconOnly: iconOnly, desc: desc || text });
  }

  // Reproducir (etapa 3): el reproductor de películas y series (vod.js), encima de la ficha
  function play(season, episode, start) {
    if (!d) return;
    App.go('vod', { d: d, season: d.type === 'series' ? season : 0, episode: d.type === 'series' ? episode : 0, start: start || 0 });
  }

  // Tráiler: la app de YouTube de la TV (como abrir el enlace en Android)
  function trailer() {
    var m = /(?:v=|youtu\.be\/|embed\/)([\w-]{6,})/.exec(d.trailer || '');
    if (m && window.TVPLAT && TVPLAT.youtube) { TVPLAT.youtube(m[1], function () { App.toast('No hay una app para ver el tráiler.', 3000); }); return; } // Samsung
    if (typeof PalmServiceBridge === 'undefined' || !m) { App.toast('No hay una app para ver el tráiler.', 3000); return; }
    try {
      var b = new PalmServiceBridge();
      b.onservicecallback = function (msg) { var r = {}; try { r = JSON.parse(msg); } catch (e) {} if (r.returnValue === false) App.toast('No hay una app para ver el tráiler.', 3000); };
      b.call('luna://com.webos.applicationManager/launch', JSON.stringify({ id: 'youtube.leanback.v4', params: { contentTarget: 'https://www.youtube.com/tv?v=' + m[1] } }));
      window.__trailerBridge = b;
    } catch (e) { App.toast('No hay una app para ver el tráiler.', 3000); }
  }

  // ---------- pestañas ----------
  function buildTabs() {
    var box = $('dTabs'); box.innerHTML = ''; tabs = [];
    (isSeries() ? ['EPISODES'] : []).concat(['MORE', 'DETAILS']).forEach(function (t) {
      var el = document.createElement('div'); el.className = 'dTab'; el.textContent = TAB_LABEL[t];
      el.style.fontSize = sp(15, 13) + 'px'; el.style.paddingBottom = u(16) + 'px'; el.style.marginRight = u(40) + 'px';
      box.appendChild(el); tabs.push({ t: t, el: el });
    });
    tab = tabs[0].t;
  }

  // ---------- temporadas y episodios ----------
  var chips = [];
  function buildSeasons() {
    var bar = $('dSeasons'); bar.innerHTML = ''; chips = []; bar._x = 0; bar.style.transform = '';
    d.seasons.forEach(function (s) {
      var el = document.createElement('div'); el.className = 'dChip'; el.textContent = 'Temporada ' + s.number;
      bar.appendChild(el); chips.push({ s: s, el: el });
    });
    var cw = Cat.cwOf(d.id), at = cw && cw.season;
    season = d.seasons.filter(function (s) { return s.number === at; })[0] || d.seasons[0];
    cIdx = d.seasons.indexOf(season);
  }

  var items = [], itemKind = 'ep';
  function showSeason(s, reposition) {
    season = s; cIdx = d.seasons.indexOf(s);
    chips.forEach(function (c) { c.el.classList.toggle('sel', c.s === s); });
    $('dSection').textContent = d.seasons.length > 1 ? 'Episodios' : 'Episodios  ·  ' + s.episodes.length;
    var cw = Cat.cwOf(d.id), cur0 = cw && cw.season === s.number ? cw.episode : -1;
    var prog = cw && cw.season === s.number && cw.dur > 0 ? cw.pos / cw.dur : 0;
    var fb = Cat.sized(d.backPick || Cat.backdropOf(d.id) || d.backdrop);
    itemKind = 'ep'; items = [];
    strip.innerHTML = '';
    s.episodes.forEach(function (e) {
      var el = document.createElement('div'); el.className = 'dEp';
      el.innerHTML = '<div class="dEpFrame"><img alt=""><div class="dEpNum">' + e.episode + '</div>' +
        (e.episode === cur0 ? '<div class="dEpTrack"><div class="dEpBar" style="transform:scaleX(' + Math.max(0.03, Math.min(1, prog)) + ')"></div></div>' : '') + '</div>' +
        '<div class="dEpTitle">' + Cat.esc(e.title) + '</div><div class="dEpOv">' + (e.rating != null ? Cat.imdbHtml(e.rating) + '   ' : '') + Cat.esc(e.overview || '') + '</div>';
      var img = el.querySelector('img');
      img.onerror = function () { if (fb && img.src !== fb) img.src = fb; else { img.style.visibility = 'hidden'; if (img.parentNode) img.parentNode.classList.add('noImg'); } };
      strip.appendChild(el); items.push({ el: el, e: e, current: e.episode === cur0, img: img, src: e.thumbnail || fb || '' });
    });
    var sn = soonNow(), last = Math.max.apply(null, d.seasons.map(function (x) { return x.number; }));
    if (sn && s.number > 0 && s.number === last) {
      var se = document.createElement('div'); se.className = 'dEp';
      se.innerHTML = '<div class="dEpFrame"><img alt=""><div class="dEpKick">PRÓXIMAMENTE</div></div><div class="dEpTitle">' + Cat.esc(sn.title) + '</div><div class="dEpOv">' + Cat.esc(sn.day) + '</div>';
      var si = se.querySelector('img'); si.onerror = function () { si.style.visibility = 'hidden'; };
      if (fb) si.src = fb; else si.style.visibility = 'hidden';
      strip.appendChild(se); items.push({ el: se, e: null });
    }
    var at = cur0 > 0 ? s.episodes.map(function (e) { return e.episode; }).indexOf(cur0) : 0;
    if (reposition) sIdx = Math.max(0, at);
    else sIdx = Math.min(sIdx, items.length - 1);
    placeStrip(true);
  }

  // 01-01-2027: las imágenes de los episodios, recién al acercarse (antes las de toda la temporada de una: en una serie larga, cientos)
  function loadNear() {
    for (var i = Math.max(0, sIdx - 3); i < Math.min(items.length, sIdx + 8); i++) { var it = items[i]; if (it.img && it.src != null) { it.img.src = it.src; it.src = null; } }
  }
  // Pasando rápido por las temporadas se arma solo la última (la marcada cambia al tiro)
  var seasonTimer = 0;
  function pickSeason(now) {
    clearTimeout(seasonTimer);
    chips.forEach(function (c, i) { c.el.classList.toggle('sel', i === cIdx); });
    var s = chips[cIdx] && chips[cIdx].s; if (!s || s === season) return;
    if (now) { showSeason(s, true); return; }
    seasonTimer = setTimeout(function () { if (d && zone === 'chips' && chips[cIdx]) { showSeason(chips[cIdx].s, true); paint(); } }, 140);
  }

  function showMore() {
    $('dSection').textContent = 'También te puede gustar';
    itemKind = 'card'; items = []; strip.innerHTML = '';
    (d.related || []).slice(0, 18).forEach(function (it) {
      var c = Cat.card(it), el = document.createElement('div'); el.className = 'dCard';
      el.innerHTML = '<div class="cpName">' + Cat.esc(c.title) + '</div><img alt="">';
      var img = el.querySelector('img');
      img.onerror = function () { if (c.alt && img.src !== c.alt) img.src = c.alt; else { img.style.visibility = 'hidden'; if (img.parentNode) img.parentNode.classList.add('noImg'); } };
      img.src = c.image || c.alt || '';
      strip.appendChild(el); items.push({ el: el, c: c });
    });
    sIdx = 0;
    $('dStripBox').classList.toggle('hidden', !items.length);
    placeStrip(true);
  }

  function buildPanel() {
    var p = $('dPanel'), left = '', rowsH = '';
    left += '<div class="dpTitle">' + Cat.esc(d.title) + '</div>';
    if (d.overview) left += '<div class="dpOv">' + Cat.esc(d.overview) + '</div>';
    if (d.age) left += '<div class="dpAge"><span class="ageFill">' + Cat.esc(d.age) + '</span>  ' + Cat.esc(Cat.ageText(d.age) || '') + '</div>';
    var series = d.type === 'series', who = series ? d.creators : d.directors, rows = [];
    if (who.length) rows.push([series ? 'Creación' : 'Dirección', who.slice(0, 3).join(', ')]);
    if (d.cast.length) rows.push(['Reparto', d.cast.slice(0, 4).join(', ')]);
    if (d.studio.length) rows.push([series ? 'Canal' : 'Estudio', d.studio.join(', ')]);
    if (Cat.date(d.released)) rows.push(['Estreno', Cat.date(d.released)]);
    if (series) { var n = d.seasons.length; if (n > 0) rows.push(['Temporadas', String(n) + (d.episodes ? ' · ' + d.episodes + ' episodios' : '')]); }
    else if (d.runtime) rows.push(['Duración', Cat.runtime(d.runtime)]);
    if (d.status) rows.push(['Estado', d.status]);
    if (d.countries.length) rows.push(['País', d.countries.join(', ')]);
    if (d.language) rows.push(['Idioma original', d.language + (d.originalTitle && d.originalTitle !== d.title ? ' · ' + d.originalTitle : '')]);
    rows.push(['Audio', 'Español (Latinoamérica)']);
    rows.forEach(function (r) { rowsH += '<div class="dpRow"><div class="dpK">' + Cat.esc(r[0]) + '</div><div class="dpV">' + Cat.esc(r[1]) + '</div></div>'; });
    p.innerHTML = '<div class="dpLeft">' + left + '</div><div class="dpGrid">' + rowsH + '</div>';
  }

  // Pone en el nivel 2 lo de la pestaña (en la portada se asoma abajo)
  function fillTab(t) {
    tab = t;
    var seasons = $('dSeasonsBox'), panel = $('dPanel'), sb = $('dStripBox');
    if (t === 'EPISODES') {
      seasons.style.visibility = d.seasons.length > 1 ? '' : 'hidden'; sb.classList.remove('hidden'); panel.classList.add('hidden');
      showSeason(season, true);
    } else if (t === 'MORE') {
      seasons.style.visibility = 'hidden'; panel.classList.add('hidden'); sb.classList.remove('hidden');
      showMore();
    } else {
      $('dSection').textContent = 'Detalles'; seasons.style.visibility = 'hidden'; sb.classList.add('hidden');
      buildPanel(); panel.classList.remove('hidden');
    }
  }

  // La tarjeta enfocada queda al comienzo (donde empieza la línea), sin pasar del final
  function placeStrip(instant) {
    var gap = itemKind === 'ep' ? 34 : 24, w = itemKind === 'ep' ? 400 : 184, x = sIdx * (w + gap);
    var total = items.length * (w + gap) - gap, view = W - LEFT - 48;
    x = Math.max(0, Math.min(x, total - view));
    strip.classList.toggle('instant', !!instant);
    strip.style.transform = 'translateX(' + (LEFT - x) + 'px)';
    if (itemKind === 'ep') loadNear();
  }

  // ---------- niveles ----------
  function peekY() {
    var head = 44, first = tab === 'DETAILS' ? head + 14 : head + 30;
    return H - u(18) - first;
  }
  function showPage2() {
    page2.style.visibility = '';
    page2.classList.add('instant');
    page2.style.transform = 'translateY(' + peekY() + 'px)';
    $('dHead').style.opacity = '0';
    page2.classList.add('peek');
  }
  function go(to) {
    level = to;
    clearPageTr();
    page1.classList.remove('instant'); page2.classList.remove('instant');
    page1.style.transform = to === 1 ? 'translateY(' + (-H * 0.22) + 'px)' : 'translateY(0)';
    page1.style.opacity = to === 1 ? '0' : '1';
    $('dDim').style.opacity = to === 1 ? '0.78' : '0';
    page2.classList.toggle('peek', to === 0);
    $('dHead').style.opacity = to === 1 ? '1' : '0';
    var h = page2.scrollHeight;
    page2.style.transform = 'translateY(' + (to === 1 ? Math.max(24, (H - h) / 2) : peekY()) + 'px)';
    if (to === 1) { zone = tab === 'DETAILS' ? 'panel' : 'strip'; }
    else { zone = 'tabs'; }
    paint();
  }
  function openTab(t) { fillTab(t); go(1); }

  // ---------- foco ----------
  function paint() {
    btns.forEach(function (b, i) {
      // 13-12 (Android 1.9.439): con el foco en las pestañas, sugerencias o episodios ningún botón va blanco
      var white = zone === 'actions' && i === aIdx;
      b.el.classList.toggle('white', white);
    });
    tabs.forEach(function (o, i) {
      var focusedTab = zone === 'tabs';
      var on = focusedTab ? i === tIdx : o.t === tab;
      o.el.classList.toggle('on', on);
      o.el.classList.toggle('line', on && (focusedTab || level !== 0));
    });
    chips.forEach(function (c, i) { c.el.classList.toggle('focus', zone === 'chips' && i === cIdx); });
    placeChips();
    items.forEach(function (it, i) { it.el.classList.toggle('focus', zone === 'strip' && i === sIdx); });
    $('dPanel').classList.toggle('focus', zone === 'panel');
  }

  // 09-12 (el usuario: «Dexter tiene 8 temporadas pero en la TV solo se puede llegar hasta la 7»): la barra de
  // temporadas no se deslizaba; la marcada fuera del ancho quedaba escondida. Ahora se corre para que siempre se vea
  function placeChips() {
    var c = chips[cIdx]; if (!c) return;
    var box = $('dSeasonsBox'), bar = $('dSeasons'), w = box.clientWidth; if (!w) return;
    var x = bar._x || 0, l = c.el.offsetLeft, r = l + c.el.offsetWidth;
    if (r - x > w - 8) x = r - w + 8;
    if (l - x < 0) x = l;
    x = Math.max(0, x);
    if (x !== bar._x) { bar._x = x; bar.style.transform = 'translateX(' + (-x) + 'px)'; }
  }

  function key(e) {
    var k = keyName(e);
    if (!d) { if (k === 'back') App.back(); return true; }
    if (k === 'back') { if (level === 1) go(0); else App.back(); return true; }
    if (zone === 'actions') {
      if (k === 'left') { if (aIdx > 0) aIdx--; }
      else if (k === 'right') { if (aIdx < btns.length - 1) aIdx++; }
      else if (k === 'down') { zone = 'tabs'; tIdx = Math.max(0, tabs.map(function (o) { return o.t; }).indexOf(tab)); }
      else if (k === 'ok') { btns[aIdx] && btns[aIdx].fn(); }
      else if (k !== 'up') return false;
    } else if (zone === 'tabs') {
      if (k === 'left') { if (tIdx > 0) tIdx--; }
      else if (k === 'right') { if (tIdx < tabs.length - 1) tIdx++; }
      else if (k === 'up') { zone = 'actions'; aIdx = 0; }
      else if (k === 'down' || k === 'ok') { openTab(tabs[tIdx].t); return true; }
      else return false;
    } else if (zone === 'chips') {
      if (k === 'left') { if (cIdx > 0) { cIdx--; pickSeason(); } }
      else if (k === 'right') { if (cIdx < chips.length - 1) { cIdx++; pickSeason(); } }
      else if (k === 'down') { pickSeason(true); zone = 'strip'; }
      else if (k === 'up') { pickSeason(true); go(0); return true; }
      else if (k === 'ok') pickSeason(true);
      else return false;
    } else if (zone === 'strip') {
      if (k === 'left') { if (sIdx > 0) { sIdx--; placeStrip(); } }
      else if (k === 'right') { if (sIdx < items.length - 1) { sIdx++; placeStrip(); } }
      else if (k === 'up') {
        if (tab === 'EPISODES' && chips.length > 1) { zone = 'chips'; cIdx = d.seasons.indexOf(season); }
        else { go(0); return true; }
      } else if (k === 'ok') {
        var it = items[sIdx]; if (!it) return true;
        if (itemKind === 'ep') { if (it.e) play(it.e.season, it.e.episode, it.current ? (Cat.cwOf(d.id) || {}).pos || 0 : 0); }
        else App.go('detail', { type: it.c.type, id: it.c.id });
      } else if (k !== 'down') return false;
    } else if (zone === 'panel') {
      if (k === 'up') { go(0); return true; }
      if (k !== 'down') return false;
    }
    paint();
    return true;
  }

  // ---------- sección ----------
  var history = [];
  App.register('detail', {
    enter: function (opts, from) {
      if (from === 'detail' && cur) history.push(cur);
      cur = { type: opts.type, id: opts.id };
      root.classList.remove('hidden');
      Sidebar.show(false);
      measure();
      open(opts.type, opts.id);
    },
    leave: function (to) {
      if (to === 'detail' || to === 'vod') return; // otra ficha o el reproductor encima: se vuelve aquí (resume)
      history = []; cur = null;
      root.classList.add('hidden'); token++;
    },
    resume: function (from) {
      // Volver del reproductor: los botones y los episodios con dónde quedó (Continuar, la barra)
      if (from === 'vod') {
        if (d) { buildButtons(); if (isSeries() && level === 1 && tab === 'EPISODES' && season) showSeason(season, false); paint(); }
        return;
      }
      // Volver de una sugerencia a la ficha anterior
      cur = history.pop();
      if (cur) { root.classList.remove('hidden'); open(cur.type, cur.id); }
    },
    key: key
  });
  return {};
})();
