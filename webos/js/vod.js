// Reproductor de películas y series (etapa 3, 08-12), copia de PlayerActivity.kt de la app de Android TV con el diseño
// «A2» de la TV (player_controls_tv.xml). Todo se dibuja en una caja de 960x540 (los dp de la TV en Android a 1080p)
// escalada al escenario, así las medidas son las mismas que en Android.
// - Pide el video a la API (play) avisando lo que la LG sabe sacar (nm, gn, vr, cc, va, md, hs) y prueba la elegida y
//   las de la carrera A LA VEZ (las sacadas desde la TV: Sources/NetMirror); gana la de más arriba que esté lista.
//   Si fallan todas, pide la siguiente opción a la API (attempt). Nuve+, torrents y Telegram no están en la LG.
// - Carga: el fondo del título al 60 % y su logo tenue que se llena de izquierda a derecha con el avance real (1.9.363).
// - Controles A2, ±10 s (toques seguidos se juntan), pausa con «pantalla de pausa» a los 5 s, audio (todas las pistas
//   de la lista: elegir otra vuelve a abrir la lista con esa, en el mismo punto), velocidad, episodios por temporada,
//   tarjeta «Siguiente episodio» en los créditos (se llena en los últimos 15 s) y «¿Sigues viendo?» tras 3 seguidos.
// - Subtítulos (LG 1.5.0, subs.js): los de la lista y los del play, dibujados por la app; empiezan desactivados.
// - Arranque más rápido (LG 1.5.0, prep.js): último enlace bueno (3 h) y lo preparado al abrir la ficha.
// - Continuar viendo en el equipo (localStorage `continueWatching`, mismo formato que la app de Android).
// - Error como Netflix (ErrorScreen.kt): nunca nombra fuentes.
// Consumo (REGLA 1): 1 play a la API por título (más 1 por cada vuelta si fallan todas), 1 aviso /seen por título visto
// y /dead solo si TODAS dijeron que no lo tienen. A las fuentes, lo mismo que la app de Android.
var Vod = (function () {
  var SKIP = 10, HIDE_MS = 4000, TAP_JOIN = 400, NEXT_SHOW = 20, NEXT_FILL = 15, MIN_EP = 300, PAUSE_SCREEN_MS = 5000;
  // 19-12 (como Android 1.9.492, el usuario: «tarda demasiado en pasar a la otra fuente»): un enlace que en 9 s no
  // mostró imagen y no mandó nada en 7 s, o que a los 30 s no partió, se deja (antes 20 s / 10 s / 45 s)
  var START_QUIET = 9000, START_QUIET_GAP = 7000, START_MAX = 30000, DEAD_MS = 30000;
  // 11-12 (como Android 1.9.428, el usuario: «Amenaza explosiva se demora harto… la idea que ninguno tarde tanto»): si a
  // los 12 s el enlace no partió y OTRA opción de la carrera ya está sacada, se pasa a esa (antes se esperaba hasta 45 s).
  // El lento no se pierde: si todo lo demás falla, se vuelve a él (slowBack). 0 peticiones
  var RESCUE_MS = 12000, slowBack = null;
  // 17-12 (como Android: «Your Honor» partió bien y a los 14 s el servidor dejó de mandar video sin error; quedó cargando
  // para siempre): a mitad del video (también tras un salto), sin llegar nada en 8 s se REABRE EL MISMO enlace en el mismo
  // punto (lo mismo que salir y volver a entrar); tras reabrir o saltar, 12 s (pedido nuevo a un servidor lejano). 2 veces
  // y, si sigue sin llegar nada, otra fuente en el mismo punto (antes: 30 s y directo a otra fuente). 0 peticiones
  var STALL_SILENT = 8000, STALL_SILENT_AFTER = 12000, STALL_REOPENS = 2;
  var reo = { n: 0, url: null, at: 0, pos: 0 };
  var SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 2];
  var ICON = {
    play: '<path d="M8,5v14l11,-7z"/>',
    pause: '<path d="M6,19h4V5H6v14zM14,5v14h4V5h-4z"/>',
    rew: '<path d="M11.99,5V1l-5,5 5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6h-2c0,4.42 3.58,8 8,8s8,-3.58 8,-8 -3.58,-8 -8,-8zM10.89,16h-0.85v-3.26l-1.01,0.31v-0.69l1.77,-0.63h0.09L10.89,16zM15.17,14.24c0,0.32 -0.03,0.6 -0.1,0.82s-0.17,0.42 -0.29,0.57 -0.28,0.26 -0.45,0.33 -0.37,0.1 -0.59,0.1 -0.41,-0.03 -0.59,-0.1 -0.33,-0.18 -0.46,-0.33 -0.23,-0.34 -0.3,-0.57 -0.11,-0.5 -0.11,-0.82v-0.74c0,-0.32 0.03,-0.6 0.1,-0.82s0.17,-0.42 0.29,-0.57 0.28,-0.26 0.45,-0.33 0.37,-0.1 0.59,-0.1 0.41,0.03 0.59,0.1 0.33,0.18 0.46,0.33 0.23,0.34 0.3,0.57 0.11,0.5 0.11,0.82v0.74zM14.32,13.38c0,-0.19 -0.01,-0.35 -0.04,-0.48s-0.07,-0.23 -0.12,-0.31 -0.11,-0.14 -0.19,-0.17 -0.16,-0.05 -0.25,-0.05 -0.18,0.02 -0.25,0.05 -0.14,0.09 -0.19,0.17 -0.09,0.18 -0.12,0.31 -0.04,0.29 -0.04,0.48v0.97c0,0.19 0.01,0.35 0.04,0.48s0.07,0.24 0.12,0.32 0.11,0.14 0.19,0.17 0.16,0.05 0.25,0.05 0.18,-0.02 0.25,-0.05 0.14,-0.09 0.19,-0.17 0.09,-0.19 0.11,-0.32 0.04,-0.29 0.04,-0.48v-0.97z"/>',
    fwd: '<path d="M18,13c0,3.31 -2.69,6 -6,6s-6,-2.69 -6,-6 2.69,-6 6,-6v4l5,-5 -5,-5v4c-4.42,0 -8,3.58 -8,8s3.58,8 8,8 8,-3.58 8,-8h-2zM10.86,15.94v-4.27h-0.09L9,12.3v0.69l1.01,-0.31v3.26h0.85zM12.25,13.44v0.74c0,1.9 1.31,1.82 1.44,1.82 0.14,0 1.44,0.09 1.44,-1.82v-0.74c0,-1.9 -1.31,-1.82 -1.44,-1.82 -0.14,0 -1.44,-0.09 -1.44,1.82zM14.29,13.32v0.97c0,0.77 -0.21,1.03 -0.59,1.03s-0.6,-0.26 -0.6,-1.03v-0.97c0,-0.75 0.22,-1.01 0.59,-1.01 0.38,-0.01 0.6,0.26 0.6,1.01z"/>',
    eps: '<path fill="none" stroke="currentColor" stroke-width="1.8" d="M4.5,7h12.5a1.5,1.5 0,0 1,1.5 1.5v10a1.5,1.5 0,0 1,-1.5 1.5h-12.5a1.5,1.5 0,0 1,-1.5 -1.5v-10a1.5,1.5 0,0 1,1.5 -1.5z"/><path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" d="M7,4h13.5v12"/>',
    next: '<path d="M5,5v14l10,-7z"/><path d="M16.5,5h2.6v14h-2.6z"/>',
    subs: '<path d="M20,4H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V6c0,-1.1 -0.9,-2 -2,-2zM4,12h4v2H4v-2zM14,18H4v-2h10v2zM20,18h-4v-2h4v2zM20,14H10v-2h10v2z"/>',
    speed: '<path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" d="M4.5,17a8.5,8.5 0,1 1,15 0"/><path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" d="M12,13l4,-4"/><circle cx="12" cy="13" r="1.4"/>',
    source: '<path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" d="M12,3l9,4.5 -9,4.5 -9,-4.5z"/><path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" d="M3,12l9,4.5 9,-4.5M3,16.5l9,4.5 9,-4.5"/>',
    check: '<path d="M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z"/>',
    retry: '<path fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" d="M20,12a8,8 0,1 1,-2.3,-5.7M20,4v5h-5"/>',
    back: '<path fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" d="M15,5l-7,7 7,7"/>'
  };
  function svg(name, cls) { return '<svg class="' + (cls || 'vIc') + '" viewBox="0 0 24 24" fill="currentColor">' + ICON[name] + '</svg>'; }
  function $(id) { return document.getElementById(id); }
  function esc(t) { return Cat.esc(t == null ? '' : String(t)); }

  var root, ui, video, req, d, eps = [], my = 0;
  var opts = [], tried = {}, total = 0, failures = [], unsure = false, cur = null, seenSent = null;
  var loaded = false, failed = false, started = false, fill = 0, fillShown = 0, startAt = 0, lastNet = 0, lastTime = -1, lastMove = 0;
  var zone = 'hidden', bIdx = 0, buttons = [], hideTimer = 0, tapTarget = null, tapTimer = 0, seekTarget = null;
  var nextPrepped = false, pauseTimer = 0, pauseShown = false, speed = 1, autoEpisodes = 0, nextDismissed = false, nextShown = false;
  var panel = null; // { kind: 'tracks'|'speed'|'eps', ... }
  // Reportes (report.js, 13-12, como PlayerActivity de Android): cuánto tardó en verse y cada trabada
  var tm = null, stallAt = 0, stallSnap = null, lastSeek = 0, stallTimes = [];

  // ---------- armar la pantalla (una vez) ----------
  function build() {
    root = $('vod');
    video = $('vodVideo');
    root.innerHTML =
      '<div id="vUi">' +
        '<img id="vArt" alt="">' +
        '<div id="vLoad"><div id="vLogoBox"><img id="vLogoBack" alt=""><img id="vLogoFill" alt=""></div><div id="vSpinner"></div></div>' +
        '<div id="vSeekHint" class="hidden"></div>' +
        // 15-12 (como Netflix, igual que PlayerActivity.sideLayer): al adelantar/atrasar se aclara una franja del costado
        '<div id="vSide" class="hidden"><svg viewBox="0 0 100 100" preserveAspectRatio="none"><path id="vSidePath" fill="rgba(255,255,255,.28)"/></svg>' +
        '<div id="vSideCol"><div id="vSideIco"></div><div id="vSideTxt"></div></div></div>' +
        '<div id="vPause" class="hidden"></div>' +
        '<div id="vCtl" class="hidden">' +
          '<div class="vScrim"></div>' +
          '<div class="vCol">' +
            '<div class="vHead"><img id="vCtlLogo" alt=""><div id="vTitle"></div><div id="vEp"></div></div>' +
            '<div class="vBarRow"><div id="vElapsed" class="vTime"></div><div id="vSeek"><div class="vTrack"><div id="vBuf"></div><div id="vProg"></div></div><div id="vThumb"></div></div><div id="vLeft" class="vTime"></div></div>' +
            '<div class="vBtns" id="vBtns"></div>' +
          '</div>' +
        '</div>' +
        '<div id="vSubsHolder"></div>' +
        '<div id="vSkip" class="hidden"></div>' +
        '<div id="vNext" class="hidden">' +
          '<div class="vNextThumb"><img id="vNextImg" alt=""></div>' +
          '<div id="vNextLabel">SIGUIENTE EPISODIO</div><div id="vNextTitle"></div>' +
          '<div class="vNextBtns"><div id="vNextPlay"><div id="vNextFill"></div><span>' + svg('play', 'vNextIc') + '<b id="vNextText">Siguiente episodio</b></span></div><div id="vNextCredits">Ver créditos</div></div>' +
        '</div>' +
        '<div id="vPill" class="hidden"><span></span><div><i></i></div></div>' +
        '<div id="vPanel" class="hidden"></div>' +
        '<div id="vErr" class="hidden"></div>' +
      '</div>';
    ui = $('vUi');
    video.addEventListener('playing', onPlaying);
    video.addEventListener('timeupdate', onTime);
    video.addEventListener('progress', onProgress);
    video.addEventListener('loadedmetadata', onMeta);
    video.addEventListener('waiting', function () { if (loaded && !failed) { showLoad(true); stallBegin(); } });
    video.addEventListener('seeking', function () { lastSeek = Date.now(); seekBegin(); });
    video.addEventListener('seeked', seekDone);
    video.addEventListener('ended', onEnded);
    video.addEventListener('error', function () { onVideoError(); });
    video.addEventListener('pause', function () { armPause(); paintPlayBtn(); });
    video.addEventListener('play', function () { hidePause(); paintPlayBtn(); });
  }

  // ---------- reporte de saltos (15-12, REGLA 8; como PlayerActivity.seekReport): cuánto tarda cada salto fuera de lo
  // cargado hasta volver a verse, juntado por título; va en el paquete de reportes de siempre (`saltos`). 0 peticiones nuevas
  var sk = { n: 0, mem: 0, ms: [], far: [], t0: 0, dist: 0, pos: null };
  function inBuffer(t) { try { var b = video.buffered; for (var i = 0; i < b.length; i++) if (b.start(i) <= t && b.end(i) >= t + 0.5) return true; } catch (e) {} return false; }
  function seekBegin() {
    if (!loaded || !cur) return;
    var t = video.currentTime;
    if (inBuffer(t)) { sk.mem++; sk.t0 = 0; return; }
    sk.t0 = Date.now(); sk.dist = t - (sk.pos != null ? sk.pos : t);
  }
  function seekDone() {
    if (!sk.t0) return;
    var ms = Date.now() - sk.t0; sk.t0 = 0;
    if (ms > 120000) return;
    sk.ms.push(ms); if (Math.abs(sk.dist) > 60) sk.far.push(ms);
  }
  function seekReport() {
    if (!sk.ms.length && !sk.mem) return;
    var med = function (a) { if (!a.length) return null; var x = a.slice().sort(function (p, q) { return p - q; }); return x[x.length >> 1]; };
    var s = sk.ms.slice().sort(function (p, q) { return p - q; });
    try {
      Report.add('saltos', {
        n: s.length, memoria: sk.mem, red: s.length, mediana: med(s), p90: s.length ? s[Math.min(s.length - 1, Math.floor(s.length * 0.9))] : null,
        max: s.length ? s[s.length - 1] : null, lejos: sk.far.length, lejosMediana: med(sk.far),
        fuente: cur ? (cur.source || cur.sourceId || null) : null, host: cur ? hostOf(cur.url) : null, tipo: kindOf(cur),
        titulo: d ? String((d.name || d.title) || '').slice(0, 80) : null,
      });
    } catch (e) {}
    sk = { n: 0, mem: 0, ms: [], far: [], t0: 0, dist: 0, pos: null };
  }

  // ---------- abrir ----------
  // o = { d (ficha), season, episode, start (s) }
  function open(o) {
    if (!root) build();
    // El canal en vivo suelta el video: muchas TV tienen un solo decodificador (al volver a En vivo se abre de nuevo)
    try { LivePlayer.stop(); } catch (e) {}
    my++;
    d = o.d; req = o;
    eps = []; (d.seasons || []).forEach(function (s) { s.episodes.forEach(function (e) { eps.push(e); }); });
    speed = 1; nextDismissed = false; nextShown = false; seenSent = null; nextPrepped = false; autoRetried = false;
    root.classList.remove('hidden');
    fitUi();
    resetSession();
    showArt();
    setControls(false); hidePanel(); hideErr(); hideNext(); hidePause();
    begin();
  }

  // Arranque (Prep.kt): el último enlace bueno de este título (3 h) → lo preparado al abrir la ficha → la API
  function begin() {
    var me = my, g = Prep.good(d, req.season, req.episode);
    if (!g) return fromPrep(me);
    if (tm) tm.via = 'guardado';
    Prep.check(g).then(function (l) {
      if (me !== my) return;
      if (!l) { Prep.forget(d, req.season, req.episode); return fromPrep(me); }
      l.good = true; stage(0.35); SideSubs.put(l.url, l.subsExtra);
      play(l, req.start || 0);
    });
  }
  function fromPrep(me) {
    var r = Prep.take(d, req.season, req.episode);
    if (!r) return loadPlay(0);
    if (tm && tm.via === 'api') tm.via = 'preparado';
    (r.pending ? r.promise : Promise.resolve(r)).then(function (r) {
      if (me !== my) return;
      if (r.failed || (!r.opts.length && !r.total)) return loadPlay(0);
      total = r.total; tried = r.tried; opts = r.opts; unsure = r.unsure;
      stage(0.15); pickNext(me);
    });
  }
  // El enlace guardado no sirvió: se olvida y se pregunta a la API desde cero (no cuenta como falla de una fuente)
  function goodFailed() {
    Prep.forget(d, req.season, req.episode);
    var at = loaded ? video.currentTime : (req.start || 0);
    cur = null; stopVideo(); loaded = false; showLoad(true); art(true);
    req.start = at; loadPlay(0);
  }

  // La caja de 540 de alto (los dp de la TV en Android) al alto del escenario
  function fitUi() {
    var st = $('stage'), W = parseFloat(st.style.width) || 1200, H = parseFloat(st.style.height) || 675, sc = H / 540;
    ui.style.width = (W / sc) + 'px'; ui.style.transform = 'scale(' + sc + ')';
  }

  function isSeries() { return d.type === 'series' && req.season; }
  function showKey() { return d.type === 'series' ? d.id : null; } // subtítulos recordados por serie (1.9.231)
  function itemKey() { return d.type + ':' + d.id + (isSeries() ? ':' + req.season + ':' + req.episode : ''); }
  function curEp() { for (var i = 0; i < eps.length; i++) if (eps[i].season === req.season && eps[i].episode === req.episode) return eps[i]; return null; }
  function nextEp() { for (var i = 0; i < eps.length; i++) if (eps[i].season === req.season && eps[i].episode === req.episode) return eps[i + 1] || null; return null; }
  function playPath() { return '/v1/' + (d.type === 'series' ? 'series' : 'movies') + '/' + d.id; }
  function epPath() { return isSeries() ? '/' + req.season + '/' + req.episode : ''; }

  function resetSession() {
    // Lo de antes que no alcanzó a verse (otro episodio, Reintentar) se cuenta como dejado
    if (tm && !started) timing(false, 'salió antes de empezar');
    seekReport(); // 15-12: los saltos del título o capítulo anterior
    stallEnd(true);
    tm = { t0: Date.now(), via: 'api', enlaces: 0, sent: false, continuar: !!(req && req.start) };
    stopVideo();
    try { Subs.stop(); } catch (e) {}
    raceEnd();
    opts = []; tried = {}; total = 0; failures = []; unsure = false; cur = null; slowBack = null;
    skipInfo = null; skipAsked = false; hideSkip();
    loaded = false; failed = false; started = false; fill = 0; fillShown = 0; lastNet = Date.now(); lastTime = -1; lastMove = 0;
    startAt = Date.now(); alt = altBack = altAsked = null; altOn = false; extStop();
    clearTimeout(watchTimer); watchTimer = setTimeout(watch, 2500);
  }

  // ---------- pantalla de carga ----------
  function showArt() {
    var art = $('vArt'), ep = isSeries() ? curEp() : null;
    var main = (ep && ep.thumbnail ? ep.thumbnail.replace('/t/p/w300/', '/t/p/w780/') : null) || Cat.backOf(d), alt = Cat.sized(d.backdrop || d.poster);
    art.onerror = function () { if (alt && art.src !== alt) art.src = alt; else art.style.visibility = 'hidden'; };
    art.style.visibility = ''; if (main) art.src = main;
    // El logo: el de la ficha o el de Cinemeta; sin logo, la ruedita
    var urls = [d.logo, Cat.logoOf(d.id)].filter(Boolean), back = $('vLogoBack'), front = $('vLogoFill');
    $('vLogoBox').classList.add('hidden'); $('vSpinner').classList.add('hidden');
    var tryLogo = function (i) {
      if (i >= urls.length) { $('vSpinner').classList.remove('hidden'); return; }
      back.onload = function () { logoSize(back, front); front.src = back.src; $('vLogoBox').classList.remove('hidden'); setFill(fillShown); };
      back.onerror = function () { tryLogo(i + 1); };
      back.src = urls[i];
    };
    tryLogo(0);
    var cl = $('vCtlLogo'); cl.onerror = function () { cl.classList.add('hidden'); $('vTitle').classList.remove('hidden'); };
    cl.onload = function () { cl.classList.remove('hidden'); $('vTitle').classList.add('hidden'); };
    $('vTitle').textContent = d.title; $('vTitle').classList.remove('hidden'); cl.classList.add('hidden');
    if (urls[0]) cl.src = urls[0];
    showLoad(true);
  }
  // 14-12 (como Android): todos los logos con más o menos la misma superficie (la de uno ancho de 240x80); un logo
  // cuadrado ya no ocupa 240 de alto. Nunca más de 150 de alto ni 240 de ancho
  function logoSize(back, front) {
    var nw = back.naturalWidth, nh = back.naturalHeight;
    if (!nw || !nh) return;
    var r = nw / nh, w = Math.min(240, Math.sqrt(240 * 80 * r));
    if (w / r > 150) w = 150 * r;
    [back, front].forEach(function (el) { el.style.width = Math.round(w) + 'px'; el.style.height = Math.round(w / r) + 'px'; });
  }
  function showLoad(on) {
    $('vLoad').classList.toggle('hidden', !on);
    art(!loaded && on);
    if (on && loaded) { fill = 0; fillShown = 0; setFill(0); } // trabada a mitad: se llena con lo que falta para seguir
  }
  function art(on) { $('vArt').classList.toggle('on', on); }
  // El logo se pinta de izquierda a derecha con el avance real; nunca retrocede al abrir
  function stage(f) { if (f > fill) { fill = f; setFill(f); } }
  function setFill(f) {
    fillShown = Math.max(fillShown, Math.min(1, f));
    $('vLogoFill').style.clip = '';
    var w = $('vLogoBack').offsetWidth || 0, h = $('vLogoBack').offsetHeight || 0;
    $('vLogoFill').style.clip = 'rect(0px,' + Math.round(w * fillShown) + 'px,' + h + 'px,0px)';
  }

  // ---------- pedir el video a la API ----------
  function apiQuery(attempt) {
    return '?attempt=' + attempt + '&maxq=' + (screen.height >= 2000 ? 2160 : 1080) + '&codecs=h264,h265&nm=1&gn=1&vr=1&cc=1&va=1&md=1&hs=3&nv=1&tg=2' + (window.Settings && Settings.vrFirst() ? '&vrfirst=1' : '');
  }
  function loadPlay(attempt) {
    var me = my;
    Api.get(Api.url(playPath() + '/play' + epPath() + apiQuery(attempt)), 30000).then(function (t) {
      if (me !== my) return;
      var r = JSON.parse(t); stage(0.15);
      if (tm && tm.api == null) tm.api = Date.now() - tm.t0;
      // 12-12: una fuente no alcanzó a responder a tiempo (API, capWait): si nada reproduce, no se sabe si lo tiene (nunca /dead)
      if (r.late && r.late.length) unsure = true;
      total = Math.max(total, (r.attempt != null ? r.attempt : attempt) + (r.remaining || 0) + 1);
      // standby: los datos de Nuve+ que siguen (sin pedirle nada a Nuve+: se usan solo si se llega a ellos)
      var list = [r].concat(r.race || [], r.standby || []);
      if (!played || played.item !== itemKey()) played = { item: itemKey(), all: list };
      list.forEach(function (o) {
        var a = o.attempt != null ? o.attempt : attempt; if (tried[a]) return; tried[a] = 1;
        if (Src.supported(o)) opts.push({ a: a, o: o, p: null });
        // Una opción que la LG no sabe abrir: no se sabe si lo tiene (nunca /dead)
        else unsure = true;
      });
      SrcBad.sort(d.id, opts);
      // Todas a la vez (como la carrera de Android); gana la de más arriba que esté lista
      // Nuve+ NO (REGLA 4) ni los torrents: solo cuando les toca (pickNext), así si otra fuente lo tiene no se les pide nada
      pickNext(me);
    }, function (e) {
      if (me !== my) return;
      if (!Net.online()) return showErr('offline');
      if (/HTTP 503/.test(e.message) && !opts.length) { unsure = true; return showErr('generic'); }
      unsure = true; nextRound(me);
    });
  }
  // La siguiente opción que la API todavía no entregó (attempt=N); sin más, el aviso de error
  function nextRound(me) {
    for (var a = 0; a < total && a < 60; a++) if (!tried[a]) return loadPlay(a);
    allFailed();
  }
  // 25-12 (el usuario: «busca la forma que las películas/series reproduzcan lo más rápido posible»; reportes: «Miraculous»
  // tardaba 20–23 s en partir en la LG): las opciones se sacaban a la vez, pero se ESPERABAN EN FILA y sin tope: una fuente
  // de arriba que no contestaba frenaba a otra que ya estaba lista. Ahora es una carrera de verdad, como runRace de Android:
  // gana la de más arriba que esté lista; la que todavía se está sacando frena a las de abajo solo su ventaja (Race.hold:
  // 2,5 s; las de prioridad alta, más) y a los 20 s se da por fallida. Nuve+ (REGLA 4) y los torrents, solo si a esa altura
  // no hay ninguna lista. 0 peticiones nuevas
  var raceTimer = null, raceOn = false, raceAt = 0;
  function lazy(o) { return !!(o.nuve || o.lamovie || o.peerflix); }
  function startOpt(x) {
    if (x.watched) return;
    x.watched = true; if (!x.at) x.at = Date.now();
    if (!x.p) x.p = Src.resolve(x.o).then(function (v) { return v; }, function (e) { x.err = e; return null; });
    var me = my;
    x.p.then(function (v) { x.v = v; x.settled = true; if (raceOn && me === my) raceStep(me); });
  }
  function pickNext(me) {
    if (me !== my) return;
    raceOn = true; raceAt = Date.now();
    opts.forEach(function (x) { if (!x.done && !lazy(x.o)) startOpt(x); });
    clearInterval(raceTimer);
    raceTimer = setInterval(function () { if (me !== my || !raceOn) { clearInterval(raceTimer); return; } raceStep(me); }, 100);
    raceStep(me);
  }
  function raceEnd() { raceOn = false; clearInterval(raceTimer); }
  function raceStep(me) {
    if (me !== my || !raceOn) return;
    opts.forEach(function (x) {
      if (x.done || !x.settled || x.v) return;
      x.done = true;
      failures.push({ src: x.o.sourceId || x.o.source, nf: !!(x.err && x.err.notFound), why: x.err ? String(x.err.message || x.err) : 'sin enlace' });
      if (x.err && !x.err.notFound) unsure = true;
      // REGLA 4: si Nuve+ no lo tiene, no se le pregunta a la cuenta de respaldo (es el mismo catálogo)
      if (x.o.nuve && x.err && x.err.notFound) opts.forEach(function (y) { if (y.o.nuve && !y.watched) y.done = true; });
    });
    var r = Race.step(opts, Date.now());
    r.expired.forEach(function (x) { x.done = true; unsure = true; failures.push({ src: x.o.sourceId || x.o.source, nf: false, why: 'no respondió a tiempo' }); });
    if (r.win) {
      var x = r.win, v = x.v;
      raceEnd(); x.done = true;
      stage(0.35);
      return play({ url: v.url, headers: v.headers || null, latino: v.latino || null, master: v.master || null, masterUrl: v.masterUrl || null, contentType: v.contentType || x.o.contentType || null,
        sourceId: x.o.sourceId || null, source: x.o.source || null, nuve: v.nuve || null, pre: !!v.pre, torrent: !!v.torrent, x: x }, req.start || 0);
    }
    if (r.ready) return; // hay una lista: solo falta que se cumpla la ventaja de las de más arriba
    // Ninguna lista: Nuve+ (a los 1,5 s) y los torrents (cuando ya no queda otra), de a uno y en su orden
    for (var i = 0; i < opts.length; i++) {
      var y = opts[i]; if (y.done || !lazy(y.o)) continue;
      if (!y.watched && (!r.waiting || (y.o.nuve && Date.now() - raceAt > 1500))) startOpt(y);
      if (y.watched || y.o.nuve) return;
    }
    if (!r.waiting) { raceEnd(); nextRound(me); }
  }

  // 11-12 (el usuario: «en la LG no reproduce el capítulo 1 y 2 de La casa de la pradera, la de Mi fuente»): la LG no
  // avisaba por qué fallaba un título. Ahora, cuando nada reproduce, manda 1 reporte (/v1/diag?src=tiempos, k «reproducir»,
  // ok false, ui «lg») con cada opción probada y su error. Se lee en /v1/diag?list=1 → tiempos. 1 petición por falla.
  function reportFail(motivo) {
    timing(false, motivo || 'nada reprodujo', failures.slice(0, 12).map(function (f) { return String(f.src || '?') + ': ' + String(f.why || '').slice(0, 220); }));
  }
  function hostOf(u) { var m = /^https?:\/\/([^\/:?#]+)/i.exec(String(u || '')); return m ? m[1] : null; }
  function kindOf(l) { return !l ? null : l.torrent ? 'torrent' : l.nuve ? 'nuve' : l.telegram ? 'telegram' : isHls(l) ? 'hls' : 'archivo'; }
  // Una vez por título/episodio: cuánto tardó en verse desde Reproducir (o por qué no), con cada paso (TimingReport.kt)
  function timing(ok, motivo, fallas) {
    if (!tm || tm.sent || !d) return;
    tm.sent = true;
    var now = Date.now();
    Report.add('reproducir', {
      ok: ok, motivo: motivo || null, ms: now - tm.t0, api: tm.api != null ? tm.api : null, enlace: tm.enlace != null ? tm.enlace : null,
      imagen: ok && tm.linkAt ? now - tm.linkAt : null, via: tm.via, enlaces: tm.enlaces, continuar: tm.continuar,
      fuente: cur ? (cur.source || cur.sourceId || (cur.good ? 'guardado' : null)) : null, host: cur ? hostOf(cur.url) : null, tipo: kindOf(cur),
      titulo: String((d.name || d.title) || '').slice(0, 80), id: playPath().replace('/v1', '') + (isSeries() ? ':' + req.season + ':' + req.episode : ''),
      servicio: !!(window.Local && Local.available()), fallas: fallas || undefined,
    }, !ok);
  }

  // ---------- trabadas (StallReport.kt): video ya empezado que se queda sin datos (no al abrir ni justo tras un salto) ----------
  function aheadMs() {
    try { var b = video.buffered, t = video.currentTime; for (var i = 0; i < b.length; i++) if (b.start(i) <= t + 0.3 && b.end(i) >= t) return Math.round((b.end(i) - t) * 1000); } catch (e) {}
    return 0;
  }
  function stallBegin() {
    if (stallAt || !started || !cur || Date.now() - lastSeek < 3000) return;
    stallAt = Date.now();
    stallTimes = stallTimes.filter(function (x) { return stallAt - x < 90000; }); stallTimes.push(stallAt);
    stallSnap = {
      titulo: String((d && (d.name || d.title)) || '').slice(0, 80), id: itemKey(), fuente: cur.source || cur.sourceId || null, host: hostOf(cur.url),
      tipo: kindOf(cur), minuto: Math.round(video.currentTime / 60), cargado: aheadMs(), calidad: video.videoHeight || null,
      trabadas90: stallTimes.length, red: (window.Net && !Net.online()) ? 'sin red' : 'lg',
    };
  }
  function stallEnd(exited) {
    if (!stallAt) return;
    var ev = stallSnap || {}; ev.ms = Date.now() - stallAt; if (exited) ev.salio = true;
    stallAt = 0; stallSnap = null;
    Report.stall(ev);
  }

  function allFailed() {
    if (!Net.online()) return showErr('offline');
    // 11-12: la que arrancaba lenta funcionaba: mejor lenta que nada
    if (slowBack) { var sb = slowBack; slowBack = null; sb.l.slowBack = true; return play(sb.l, sb.at); }
    var sure = failures.length > 0 && !unsure && failures.every(function (f) { return f.nf; });
    // 17-12 (Android 1.9.487, el usuario: «One Piece me dio error, puse Reintentar y funcionó: no debe marcar error si
    // funciona»): si no es definitivo (alguna falla no fue «no lo tengo», o ya se estaba viendo), antes del error se hace
    // UNA vez, sin preguntar, lo mismo que Reintentar (desde cero: enlace guardado, preparado o la API), en el mismo
    // minuto si ya se veía. El reporte «reproducir» de este intento va con motivo «reintento solo»
    var auto = !sure && !autoRetried;
    reportFail(auto ? 'reintento solo' : null);
    if (auto) { autoRetried = true; var at = req.start || 0; my++; resetSession(); req.start = at; showArt(); begin(); return; }
    // Ningún enlace reprodujo y TODAS dijeron que no lo tienen: la API lo oculta al instante (REGLA 2)
    if (sure) Api.get(Api.url(playPath() + '/dead' + epPath()), 10000).catch(function () {});
    showErr('generic');
  }

  // ---------- reproducir un enlace ----------
  var torOn = false;
  function isHls(l) { return /mpegurl/i.test(l.contentType || '') || /\.m3u8(\?|$)/i.test(l.url) || !!l.master; }
  function play(l, at) {
    var me = my;
    // Al pasar de un torrent a otra opción, el torrent se suelta (se borra lo bajado y se desconecta)
    if (l.torrent) torOn = true; else if (torOn) { torOn = false; Local.torStop(); }
    cur = l; loaded = false; started = false; lastNet = Date.now(); startAt = Date.now();
    if (tm) { tm.enlaces++; if (tm.enlace == null) tm.enlace = Date.now() - tm.t0; tm.linkAt = Date.now(); }
    var hls = isHls(l);
    var go = function () {
      if (me !== my) return;
      var tracks = hls ? Src.audios(l.master) : [];
      cur.tracks = tracks;
      // Subtítulos: los de la lista y los del play; al abrir, solo si se dejaron activados (empiezan desactivados)
      if (!cur.subsPicked) {
        cur.subsPicked = true;
        cur.subs = Subs.list(hls ? l.master : '', l.masterUrl || l.url, l.headers, SideSubs.of(l.url)); // 28-12: también los que la fuente entrega aparte
        extStop();
        Subs.show(Subs.auto(cur.subs, showKey()), video, $('vSubsHolder'));
        extAuto(me);
      }
      if (!cur.audio) cur.audio = pickAudio(tracks, l.latino);
      if (!cur.latinoName) cur.latinoName = cur.audio;
      // HLS por el servicio también para el adelanto (~90 s por delante), si el servicio ya mostró que anda en esta TV
      // Archivos (MKV/MP4) también por el servicio: así se sacan sus subtítulos internos (si falla, se abre directo)
      var needProxy = !l.direct && !!((!hls && Local.available()) || l.headers || l.pre || (hls && tracks.length > 1) || /^http:/.test(l.url) || (hls && Local.available() && Local.proven()));
      // Nuve+: sin adelanto (una sola conexión, como un reproductor normal: REGLA 4)
      var src = needProxy ? Local.media(l.url, l.headers, null, hls && tracks.length > 1 ? cur.audio : null, true, hls && !l.nuve) : l.url;
      if (!src) { cur.x && (cur.x.err = new Error('sin servicio')); unsure = true; return pickNext(me); }
      video.playbackRate = speed;
      video.src = src;
      cur.startAt = at || 0;
      try { video.load(); } catch (e) {}
      var p = video.play(); if (p && p.catch) p.catch(function () {});
    };
    // La lista principal (una vez): sus pistas de audio, para empezar en latino y para el menú de audio
    if (hls && !l.master && (l.headers || Local.available())) {
      Local.text(l.url, l.headers || {}, { timeout: 10000 }).then(function (r) {
        if (r.status === 200 && r.text.indexOf('#EXTM3U') === 0) { l.master = r.text; l.masterUrl = r.url; }
        stage(0.45); go();
      }, go);
    } else go();
  }
  // ---------- audio elegido a mano (09-12, como PlayerActivity 1.9.418) ----------
  // Se recuerda con las mismas claves que Android (`audioLang`/`audioName`) y, en una serie, solo para esa serie
  // (`trackshow:<id>.audioLang`…). Si lo elegido NO es español (p. ej. Dexter en inglés), manda también en los
  // capítulos siguientes sobre la latina que señala la fuente; si es español, sigue mandando la latina señalada.
  function audioPref(k) {
    try {
      var sk = showKey();
      if (sk) { var v = localStorage.getItem('trackshow:' + sk + '.' + k); if (v != null) return v; }
      return localStorage.getItem(k);
    } catch (e) { return null; }
  }
  function saveAudioPref(lang, name) {
    try { localStorage.setItem((showKey() ? 'trackshow:' + showKey() + '.' : '') + 'audioAlt', '0'); } catch (e) {}
    try {
      var sk = showKey(), pre = sk ? 'trackshow:' + sk + '.' : '';
      localStorage.setItem(pre + 'audioLang', lang || ''); localStorage.setItem(pre + 'audioName', name || '');
    } catch (e) {}
  }
  function isSpanish(lang, name) {
    lang = String(lang || '').toLowerCase();
    if (lang && lang !== 'und') return /^(es|spa)/.test(lang);
    return /espa|spanish|latin|castell/i.test(name || '');
  }
  // Puntaje de parecido con lo recordado (3 mismo nombre, 2 mismo idioma, 1 mismo idioma de otra región), solo si lo
  // recordado no es español
  function savedOther(lang, label) {
    var sl = audioPref('audioLang'), sn = audioPref('audioName') || '';
    if (sl == null || isSpanish(sl, sn)) return 0;
    var fl = String(lang || '').toLowerCase(); sl = sl.toLowerCase();
    var clean = function (x) { return String(x || '').replace(/^\d+\.\s*/, '').toLowerCase(); };
    if (sn && clean(label) === clean(sn)) return 3;
    if (sl && fl === sl) return 2;
    if (sl && fl.split('-')[0] === sl.split('-')[0]) return 1;
    if (!sl && sn && clean(label).indexOf(clean(sn)) >= 0) return 1;
    return 0;
  }
  // Audio por defecto: lo elegido a mano si no es español; si no, el latino que dijo la fuente; si no, uno que se
  // llame latino; si no, español que no sea de España
  function pickAudio(tracks, latino) {
    if (!tracks.length) return null;
    var i, bi = -1, bs = 0;
    for (i = 0; i < tracks.length; i++) { var sc = savedOther(tracks[i].lang, tracks[i].name); if (sc > bs) { bs = sc; bi = i; } }
    if (bi >= 0) return tracks[bi].name;
    if (latino) for (i = 0; i < tracks.length; i++) if (tracks[i].name === latino) return latino;
    for (i = 0; i < tracks.length; i++) if (/latin|es-419|es-mx|es-la/i.test(tracks[i].name + ' ' + tracks[i].lang)) return tracks[i].name;
    for (i = 0; i < tracks.length; i++) if (/^(spa|es)/i.test(tracks[i].lang) && !/españa|castil|european|spain/i.test(tracks[i].name)) return tracks[i].name;
    return tracks[0].name;
  }
  function stopVideo() {
    try { video.pause(); } catch (e) {}
    try { video.removeAttribute('src'); video.load(); } catch (e) {}
  }

  function onMeta() {
    stage(0.45);
    // Archivo con varios audios (MKV dual de LaMovie, Mi fuente): el español latino si la TV deja elegir (audioTracks)
    if (cur && !isHls(cur) && video.audioTracks && video.audioTracks.length > 1) {
      var at = video.audioTracks, best = -1, bs = 0;
      for (var i = 0; i < at.length; i++) {
        var t = at[i], txt = (t.language || '') + ' ' + (t.label || ''), sc = /latin|es-419|es-mx|lat\b/i.test(txt) ? 3 : /^(es|spa)/i.test(t.language || '') || /español|spanish/i.test(txt) ? (/españa|castell|spain|es-es/i.test(txt) ? 1 : 2) : 0;
        var so = savedOther(t.language, t.label); if (so) sc = 10 + so; // lo elegido a mano (no español) manda
        if (sc > bs) { bs = sc; best = i; }
      }
      if (best >= 0) for (var j = 0; j < at.length; j++) at[j].enabled = j === best;
    }
    if (cur && cur.startAt > 1 && video.duration && cur.startAt < video.duration - 5) { try { video.currentTime = cur.startAt; } catch (e) {} }
    if (cur) cur.startAt = 0;
  }
  function onProgress() {
    lastNet = Date.now();
    if (loaded && !video.paused && video.readyState >= 3) return;
    // Lo cargado frente a lo que se necesita para partir (~6 s), de 45 % a 78 %. 19-12 (el usuario: «el logo carga
    // hasta casi al final y se queda completando el último cachito por muchos segundos»): ya no pasa del 78 %; el
    // último cuarto se llena de una vez cuando el video parte (onPlaying)
    var b = video.buffered, t = video.currentTime, ahead = 0;
    for (var i = 0; i < b.length; i++) if (b.start(i) <= t + 0.5 && b.end(i) > t) ahead = b.end(i) - t;
    var f = (loaded ? 0 : 0.45) + Math.min(1, ahead / 6) * (loaded ? 0.78 : 0.33);
    if (loaded) setFill(f); else stage(f);
  }
  function onPlaying() {
    if (!cur) return;
    if (!loaded) {
      stallEnd(false); // volvió tras reabrir el mismo enlace (si no había trabada, no hace nada)
      loaded = true; started = true;
      setFill(1);
      timing(true, null, failures.length ? failures.slice(0, 6).map(function (f) { return String(f.src || '?') + ': ' + String(f.why || '').slice(0, 120); }) : null);
      SrcBad.ok(d.id, cur.sourceId);
      setTimeout(function () { showLoad(false); art(false); }, 120);
      if (!cur.alt) reportSeen(); // el inglés de otra fuente no reemplaza a la fuente del título
      autoEn(my);
      cur.subsExtra = SideSubs.of(cur.url); // los subtítulos aparte van con el enlace guardado
      if (!isHls(cur) && !cur.direct) embTracks(cur, my);
      if (cur.nuve) Src.nuveRecovered(cur.nuve); // reprodujo: el próximo límite vuelve a empezar en 2 h
      else if (!cur.alt) Prep.remember(d, req.season, req.episode, cur); // salir y volver a entrar parte al instante (3 h; nunca Nuve+)
      // Modo prueba → «Mostrar fuentes y servidores»: de qué fuente sale el video
      if (window.Settings && Settings.showSources() && cur.source) App.toast('Fuente: ' + cur.source, 3500);
      setControls(false);
    } else { showLoad(false); stallEnd(false); }
  }
  function onTime() {
    if (!cur) return;
    var t = video.currentTime;
    if (t !== lastTime) { lastTime = t; lastMove = Date.now(); lastNet = Date.now(); }
    if (reo.n && loaded && t - reo.pos > 30) reo.n = 0; // 30 s de video bien: las reaperturas se olvidan
    if (!video.seeking) sk.pos = t; // 15-12: desde dónde parte el próximo salto (reporte de saltos)
    if (loaded) { showLoad(false); }
    updateProgress();
    checkSkip();
    checkNext();
    lookEarly(t);
    if (Date.now() - (saveAt || 0) > 20000 || cwKey !== cwKeyNow()) saveProgress(false);
  }

  // Vigilante de arranque (1.9.362): sin imagen a los 20 s y nada llegó en 10 s, o a los 45 s: ese enlace no sirve.
  // Ya visto: 30 s sin avanzar nada (muerto) → siguiente opción en el mismo punto
  var watchTimer = 0;
  function watch() {
    clearTimeout(watchTimer);
    var now = Date.now();
    // A mitad: ya se veía, o se está reabriendo el mismo enlace (vigilancia cada 1 s; al abrir, cada 2,5 s)
    var mid = !!cur && (loaded || (reo.url === cur.url && reo.at > 0 && now - reo.at < 120000));
    watchTimer = setTimeout(watch, mid ? 1000 : 2500);
    if (!cur || failed || document.hidden || App.section() !== 'vod') return;
    if (!mid) {
      if (now - startAt > RESCUE_MS && !cur.slowBack && !cur.good && readyAlt()) return rescue();
      var mine = cur.sourceId === 'mifuente'; // 27-12 (Android 1.9.519): al video propio se le espera más
      if ((now - startAt > START_QUIET && now - lastNet > (mine ? 25000 : START_QUIET_GAP)) || now - startAt > (mine ? 90000 : START_MAX)) linkDead();
      return;
    }
    if (loaded && video.paused) return; // en pausa no cuenta
    if (loaded && video.readyState >= 3 && !video.seeking) return; // andando
    if (!Net.online()) return; // sin internet no es la fuente (al volver, el aviso de siempre)
    if (reo.url !== cur.url) reo = { n: 0, url: cur.url, at: 0, pos: 0 };
    var quiet = now - Math.max(lastMove, lastNet, lastSeek, reo.at);
    var lim = (reo.at && now - reo.at < 120000) || now - lastSeek < 15000 ? STALL_SILENT_AFTER : STALL_SILENT;
    if (quiet < lim) return;
    if (reo.n < (cur.sourceId === 'mifuente' ? 3 : STALL_REOPENS)) reopenStalled(); else linkDead();
  }
  // El mismo enlace en el mismo punto, como salir y volver a entrar (la conexión colgada se corta al soltar el video)
  function reopenStalled() {
    var l = cur, at = loaded ? video.currentTime : (reo.pos || req.start || 0);
    reo.n++; reo.at = Date.now(); reo.pos = at; req.start = at;
    if (stallSnap) stallSnap.reabre = reo.n;
    failures.push({ src: l.sourceId, nf: false, why: 'sin datos a mitad, se reabre (' + reo.n + ')' });
    stopVideo(); showLoad(true);
    play(l, at);
  }
  // Otra opción ya sacada en la carrera (sin pedirle nada a nadie), que todavía no se probó
  function readyAlt() {
    for (var i = 0; i < opts.length; i++) if (!opts[i].done && opts[i].v && cur && opts[i].v.url !== cur.url) return opts[i];
    return null;
  }
  function rescue() {
    if (cur) SrcBad.note(d.id, cur.sourceId);
    var x = readyAlt(), s = Math.round((Date.now() - startAt) / 1000);
    unsure = true; failures.push({ src: cur && cur.sourceId, nf: false, why: 'lenta al partir (' + s + ' s), se pasó a otra ya lista' });
    if (!slowBack) slowBack = { l: cur, at: req.start || 0 };
    cur = null; stopVideo(); loaded = false; showLoad(true); art(true);
    x.done = true;
    var v = x.v;
    play({ url: v.url, headers: v.headers || null, latino: v.latino || null, master: v.master || null, masterUrl: v.masterUrl || null, contentType: v.contentType || x.o.contentType || null,
      sourceId: x.o.sourceId || null, source: x.o.source || null, nuve: v.nuve || null, pre: !!v.pre, torrent: !!v.torrent, x: x }, req.start || 0);
  }
  // 13-12 (como Android: Futurama con Nuve+ que en el minuto 8 empezó a responder 403): el enlace de Nuve+ venció a mitad.
  // Se pide de nuevo UNA vez a la misma cuenta (REGLA 4: «si ese enlace vence, se pide de nuevo una vez») y se sigue en el
  // mismo punto; si vuelve a pasar, la siguiente opción como siempre. 2 pedidos a Nuve+ como mucho
  function nuveRenew() {
    if (!loaded || !cur || !cur.nuve || !cur.x || cur.x.renewed) return false;
    var x = cur.x, at = video.currentTime, me = my;
    x.renewed = true;
    Src.nuveForget(); stopVideo(); showLoad(true);
    Src.resolve(x.o).then(function (v) {
      if (me !== my) return;
      if (!v) throw new Error('sin enlace');
      play({ url: v.url, headers: v.headers || null, contentType: v.contentType || null, sourceId: x.o.sourceId || null, source: x.o.source || null, nuve: v.nuve || null, x: x }, at);
    }).catch(function (e) {
      if (me !== my) return;
      unsure = true; failures.push({ src: x.o.sourceId, nf: false, why: 'nuve: el enlace venció y no salió otro (' + String(e && e.message || e).slice(0, 80) + ')' });
      cur = null; loaded = false; art(true); req.start = at; pickNext(me);
    });
    return true;
  }
  function linkDead() {
    if (!Net.online()) return showErr('offline');
    if (nuveRenew()) return;
    if (cur && cur.good) return goodFailed();
    if (!loaded && cur) SrcBad.note(d.id, cur.sourceId);
    var at = loaded ? video.currentTime : (req.start || 0);
    unsure = true; failures.push({ src: cur && cur.sourceId, nf: false, why: (loaded ? 'se cortó' : 'no partió') + ' (' + Math.round((Date.now() - startAt) / 1000) + ' s sin video)' + (cur && cur.telegram ? ' · telegram' : '') });
    cur = null; stopVideo(); loaded = false; showLoad(true); art(true);
    req.start = at;
    pickNext(my);
  }
  // Por qué el reproductor de la TV no pudo con el video (código de MediaError + host + si iba por el servicio)
  function videoWhy() {
    var er = video.error, m = /^https?:\/\/([^\/:?#]+)/i.exec((cur && cur.url) || '');
    return 'video: ' + (er ? 'error ' + er.code + (er.message ? ' ' + String(er.message).slice(0, 80) : '') : 'error') +
      ' · ' + (m ? m[1] : String((cur && cur.url) || '').slice(0, 30)) + (cur && cur.contentType ? ' · ' + cur.contentType : '');
  }
  function onVideoError() {
    if (!cur || App.section() !== 'vod') return;
    if (!Net.online()) return showErr('offline');
    if (cur.good && !loaded) return goodFailed();
    // Un archivo que pasaba por el servicio solo por los subtítulos: se abre directo una vez antes de dejarlo
    if (!loaded && !cur.direct && !cur.headers && !isHls(cur) && /^https:/.test(cur.url)) { var dl = cur; dl.direct = true; stopVideo(); play(dl, req.start || 0); return; }
    // Nuve+ con un enlace que esta TV no sabe mostrar (formato): otro de la MISMA lista (Nuve.alternative)
    if (!loaded && cur.nuve && cur.x && !cur.x.altTried) {
      var nx = cur.x, mm = my; nx.altTried = true; stopVideo();
      Src.nuveAlternative(nx.o.nuve).then(function (v) {
        if (mm !== my) return;
        if (!v) { unsure = true; failures.push({ src: nx.o.sourceId, nf: false, why: 'nuve: sin otra versión' }); cur = null; return pickNext(mm); }
        play({ url: v.url, headers: v.headers, contentType: v.contentType, sourceId: nx.o.sourceId, source: nx.o.source, nuve: v.nuve, x: nx }, req.start || 0);
      });
      return;
    }
    // Un enlace que el reproductor de la TV no puede abrir: la siguiente opción (no es «no lo tiene»: no cuenta para /dead)
    if (!loaded) { SrcBad.note(d.id, cur.sourceId); unsure = true; failures.push({ src: cur.sourceId, nf: false, why: videoWhy() }); cur = null; stopVideo(); return pickNext(my); }
    // A mitad: Nuve+ pide su enlace de nuevo (venció); lo demás se vuelve a abrir una vez en el mismo punto; si vuelve a
    // fallar, la siguiente opción
    if (nuveRenew()) return;
    if (!cur.retried) { cur.retried = true; var at = video.currentTime, l = cur; l.retried = true; play(l, at); return; }
    linkDead();
  }

  // Las pistas de subtítulos que trae el archivo (las lee el servicio de su cabecera): se suman al panel
  function embTracks(l, me, n) {
    n = n || 0;
    Local.embSubs(l.url).then(function (r) {
      if (me !== my || l !== cur) return;
      if (!r || !r.ready) { if (n < 8) setTimeout(function () { embTracks(l, me, n + 1); }, 1500); return; }
      var add = (r.tracks || []).map(function (t) { return { name: t.name || '', lang: t.lang || '', url: 'emb:' + t.n + ':' + l.url, src: l.url, n: t.n, kind: 'emb' }; });
      if (!add.length) return;
      l.subs = add.concat(l.subs || []);
      if (!Subs.active()) { var a = Subs.auto(l.subs, showKey()); if (a) Subs.show(a, video, $('vSubsHolder')); }
    });
  }
  function reportSeen() {
    var k = itemKey(); if (!cur || !cur.sourceId || seenSent === k) return;
    seenSent = k;
    var miss = failures.filter(function (f) { return f.nf && f.src && f.src !== cur.sourceId; }).map(function (f) { return f.src; });
    Api.get(Api.url(playPath() + '/seen' + epPath() + '?won=' + encodeURIComponent(cur.sourceId) + (miss.length ? '&miss=' + encodeURIComponent(miss.join(',')) : '')), 10000).catch(function () {});
  }

  // ---------- «Continuar viendo» (ContinueWatching.save) ----------
  // 20-12 (Android 1.9.496, el usuario: «en Continuar viendo se queda atrasado, debería guardar de inmediato lo que se
  // está viendo, aunque se vea poco»): apenas el video se ve (y al pasar a otro capítulo) queda en la fila y se manda al
  // perfil; mientras suena se guarda cada 20 s solo en la TV; al salir o terminar, también al perfil. Sin mínimo de 30 s
  // (lo que nunca llegó a verse no se guarda: `loaded`). Antes se mandaba al perfil cada 30 s
  var saveAt = 0, cwKey = null;
  function cwKeyNow() { return d ? d.id + ':' + (req.season || 0) + ':' + (req.episode || 0) : ''; }
  function saveProgress(final) {
    if (!cur || !loaded || !video.duration || !isFinite(video.duration)) return;
    saveAt = Date.now();
    var push = final !== false || cwKey !== cwKeyNow();
    cwKey = cwKeyNow();
    var pos = video.currentTime, dur = video.duration, id = d.id;
    var all = Cat.cwLoad(), before = all.filter(function (o) { return o.id === id; })[0];
    var list = all.filter(function (o) { return o.id !== id; });
    var done = dur > 0 && pos / dur > 0.93;
    var entry = function (s, e, epTitle, p, du) {
      var o = { id: id, type: d.type === 'series' ? 'series' : 'movie', title: d.title, poster: d.poster || '', backdrop: Cat.backOf(d) || '', pos: p, dur: du, at: Date.now() };
      if (o.type === 'series') { o.season = s; o.episode = e; o.epTitle = epTitle; }
      if (before && before.pin) { o.pin = true; o.pinAt = before.pinAt || 0; } // anclado: sigue en su lugar
      return o;
    };
    if (isSeries()) {
      var ep = curEp(), title = d.title + ' · T' + req.season + ':E' + req.episode + (ep && ep.title ? ' ' + ep.title : '');
      if (done) { var n = nextEp(); if (n) list.unshift(entry(n.season, n.episode, d.title + ' · T' + n.season + ':E' + n.episode + (n.title ? ' ' + n.title : ''), 0, 0)); }
      else list.unshift(entry(req.season, req.episode, title, pos, dur));
    } else if (!done) list.unshift(entry(0, 0, '', pos, dur));
    var out = Cat.cwTrim(Cat.cwPlace(list)); // 14-12: lo oculto por la API no cuenta ni se borra
    try { localStorage.setItem(Fam.k('continueWatching'), JSON.stringify(out)); } catch (e) {}
    // 14-12 (familias): lo visto va al perfil (Continuar viendo y el historial que usa el algoritmo)
    var kk = Fam.keyOf(isSeries() ? 'series' : 'movie', id);
    if (kk && push) Fam.cwChanged(all, out, { k: kk, id: id, pos: pos, dur: dur, done: done, title: d.title, poster: d.poster || '', year: d.year || 0, ep: isSeries() ? req.season + ':' + req.episode : undefined });
  }

  // ---------- controles ----------
  function clock(s) {
    s = Math.max(0, Math.floor(s)); var h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
    return (h ? h + ':' + (m < 10 ? '0' : '') : '') + m + ':' + (x < 10 ? '0' : '') + x;
  }
  function buildButtons() {
    var box = $('vBtns'); box.innerHTML = ''; buttons = [];
    function add(name, icon, fn, right) {
      var el = document.createElement('div'); el.className = 'vBtn' + (right ? ' right' : ''); el.innerHTML = svg(icon);
      if (right && !box.querySelector('.vSpacer')) { var sp = document.createElement('div'); sp.className = 'vSpacer'; box.appendChild(sp); }
      box.appendChild(el); buttons.push({ name: name, el: el, fn: fn });
    }
    add('play', 'pause', togglePlay);
    add('rew', 'rew', function () { skip(-SKIP); });
    add('fwd', 'fwd', function () { skip(SKIP); });
    if (isSeries()) add('eps', 'eps', openEpisodes, true);
    if (isSeries() && nextEp()) add('next', 'next', function () { playEpisode(nextEp(), true); }, true);
    add('tracks', 'subs', openTracks, true);
    add('speed', 'speed', openSpeed, true);
    if (window.Settings && Settings.pickSource()) add('source', 'source', openSources, true);
    paintPlayBtn();
  }
  function paintPlayBtn() {
    var b = buttons[0]; if (!b) return;
    b.el.innerHTML = svg(video.paused ? 'play' : 'pause');
  }
  function showTitle() {
    var ep = isSeries() ? curEp() : null;
    var t = ep ? 'T' + req.season + ':E' + req.episode + (ep.title ? ' · ' + ep.title : '') : '';
    $('vEp').textContent = t; $('vEp').classList.toggle('hidden', !t);
  }
  function setControls(show) {
    clearTimeout(hideTimer);
    if (show && (!loaded || failed)) return;
    var c = $('vCtl');
    if (show) {
      // (al cerrar un panel los controles quedan sin «hidden» pero apagados: también hay que volver a mostrarlos)
      if (c.classList.contains('hidden') || !c.classList.contains('on')) {
        buildButtons(); showTitle();
        c.classList.remove('hidden'); zone = 'btns'; bIdx = 0;
        void c.offsetWidth; c.classList.add('on');
      }
      Subs.lift(true); $('vSkip').classList.add('up');
      updateProgress(); paint(); scheduleHide();
    } else if (!c.classList.contains('hidden')) {
      c.classList.remove('on'); zone = 'hidden'; Subs.lift(false); $('vSkip').classList.remove('up');
      setTimeout(function () { if (zone === 'hidden') c.classList.add('hidden'); }, 200);
    }
  }
  function scheduleHide() { clearTimeout(hideTimer); hideTimer = setTimeout(function () { if (!video.paused && !panel) setControls(false); }, HIDE_MS); }
  function paint() {
    buttons.forEach(function (b, i) { b.el.classList.toggle('focus', zone === 'btns' && i === bIdx); });
    $('vSeek').classList.toggle('focus', zone === 'seek');
  }
  function updateProgress() {
    var dur = video.duration; if (!dur || !isFinite(dur)) return;
    var t = seekTarget != null ? seekTarget : (tapTarget != null ? tapTarget : video.currentTime);
    var w = $('vSeek').clientWidth, f = Math.max(0, Math.min(1, t / dur));
    $('vProg').style.width = (f * 100) + '%'; $('vThumb').style.left = (f * w) + 'px';
    var b = video.buffered, end = 0; for (var i = 0; i < b.length; i++) if (b.start(i) <= video.currentTime + 1) end = Math.max(end, b.end(i));
    $('vBuf').style.width = (Math.min(1, end / dur) * 100) + '%';
    $('vElapsed').textContent = clock(t); $('vLeft').textContent = clock(dur - t);
  }

  function togglePlay() {
    if (!loaded) return;
    if (video.paused) { var p = video.play(); if (p && p.catch) p.catch(function () {}); } else video.pause();
    paintPlayBtn(); setControls(true);
  }
  // ±10 s: los toques seguidos se juntan en un solo salto (0,4 s, TAP_JOIN_MS); fuera de lo cargado
  function skip(delta) {
    if (!loaded || !video.duration) return;
    var base = tapTarget != null ? tapTarget : video.currentTime;
    tapTarget = Math.max(0, Math.min(video.duration - 1, base + delta));
    side(delta > 0, Math.abs(delta));
    updateProgress();
    clearTimeout(tapTimer); tapTimer = setTimeout(function () { var t = tapTarget; tapTarget = null; if (t != null) video.currentTime = t; updateProgress(); }, TAP_JOIN);
    if (zone !== 'hidden') scheduleHide();
  }
  // Capa al costado (15-12, como Netflix y la app de Android): la franja del lado del salto, la flecha que gira y cuánto
  // se salta (los toques seguidos se suman). Se va a los 0,8 s
  var sideSum = 0, sideFwd = true, sideTimer = null;
  function side(fwd, step) {
    var b = $('vSide'), shown = !b.classList.contains('hidden') && fwd === sideFwd;
    sideSum = (shown ? sideSum : 0) + step; sideFwd = fwd;
    $('vSidePath').setAttribute('d', fwd ? 'M100 0 L84 0 Q72 50 84 100 L100 100 Z' : 'M0 0 L16 0 Q28 50 16 100 L0 100 Z');
    var col = $('vSideCol'); col.className = fwd ? 'r' : 'l';
    $('vSideIco').innerHTML = svg(fwd ? 'fwd' : 'rew');
    var secs = Math.round(sideSum);
    $('vSideTxt').textContent = secs < 60 ? secs + ' segundos' : (secs % 60 ? Math.floor(secs / 60) + ' min ' + (secs % 60) + ' s' : (secs / 60) + ' min');
    var ico = $('vSideIco'); ico.className = ''; void ico.offsetWidth; ico.className = fwd ? 'spinR' : 'spinL';
    $('vSeekHint').classList.add('hidden');
    b.classList.remove('hidden');
    clearTimeout(sideTimer); sideTimer = setTimeout(function () { b.classList.add('hidden'); sideSum = 0; }, 800);
  }
  function hint(t) {
    var h = $('vSeekHint'); h.textContent = t; h.classList.remove('hidden');
    clearTimeout(h._t); h._t = setTimeout(function () { h.classList.add('hidden'); }, 900);
  }

  // ---------- pantalla de pausa (PauseScreen.kt): a los 5 s en pausa sin tocar nada ----------
  function armPause() {
    clearTimeout(pauseTimer);
    if (!loaded || failed) return;
    pauseTimer = setTimeout(function () { if (video.paused && loaded && !panel && !failed) showPause(); }, PAUSE_SCREEN_MS);
  }
  function showPause() {
    // 21-12 (diseño «A» elegido por el usuario, como PauseScreen.kt): logo por superficie, «TEMPORADA · EPISODIO» y el
    // nombre del capítulo, año [edad] duración [IMDb] nota, la descripción en 3 líneas (cortada en un fin de frase o una
    // coma, nunca «…» ni se pierde por larga) y la barra de avance con «Quedan 1 h 36 min». Medidas de Android ×1,25.
    setControls(false);
    var p = $('vPause'), ep = isSeries() ? curEp() : null, logo = $('vCtlLogo');
    var html = '<div class="vpVeil"></div><div class="vpShade"></div><div class="vpCol">';
    var hasLogo = !logo.classList.contains('hidden') && logo.src;
    if (hasLogo) {
      // Siempre más o menos la misma superficie: uno cuadrado no se ve gigante ni uno ancho, chico
      var nw = logo.naturalWidth || 0, nh = logo.naturalHeight || 0, st = '';
      if (nw > 0 && nh > 0) {
        var r = nw / nh, w = Math.sqrt(46875 * r), h = w / r;
        if (h > 162) { h = 162; w = h * r; }
        if (w > 475) { w = 475; h = w / r; }
        st = ' style="width:' + Math.round(w) + 'px;height:' + Math.round(h) + 'px"';
      }
      html += '<img class="vpLogo" src="' + esc(logo.src) + '" alt=""' + st + '>';
    } else html += '<div class="vpName">' + esc(d.title) + '</div>';
    if (ep) html += '<div class="vpEpNum">TEMPORADA ' + ep.season + ' · EPISODIO ' + ep.episode + '</div>' + (ep.title ? '<div class="vpEpName">' + esc(ep.title) + '</div>' : '');
    var dur = video.duration || 0, left = dur - video.currentTime;
    var minutes = dur > 0 && isFinite(dur) ? Math.floor(dur / 60) : (d.runtime || 0);
    var rating = ep && ep.rating != null ? ep.rating : d.rating, b = [];
    if (d.year) b.push(esc(d.year));
    if (d.age) b.push('<span class="ageBox">' + esc(d.age) + '</span>');
    if (minutes > 0) b.push(Cat.runtime(minutes));
    if (rating) b.push(Cat.imdbHtml(rating));
    if (b.length) html += '<div class="vpMeta">' + b.join('\u2003') + '</div>';
    var full = String((ep ? ep.overview : d.overview) || '').trim().replace(/\s+/g, ' ');
    if (full) html += '<div class="vpOv"></div>';
    var hasDur = dur > 0 && isFinite(dur), leftMin = hasDur ? Math.floor(left / 60) : -1;
    if (hasDur) html += '<div class="vpProg"><div class="vpBar"><i style="width:' + Math.max(1, Math.min(100, video.currentTime / dur * 100)).toFixed(1) + '%"></i></div>' +
      (leftMin >= 1 ? '<span>Quedan ' + Cat.runtime(leftMin) + '</span>' : '') + '</div>';
    html += '</div>';
    p.innerHTML = html; p.classList.remove('hidden');
    var ov = p.querySelector('.vpOv');
    if (ov) {
      var end = Cat.visibleEnd(ov, full, 3);
      if (end < full.length) { var c = Cat.cutSentence(full, end) || Cat.shorten(full, end); if (c) ov.textContent = c; else ov.parentNode.removeChild(ov); }
      else ov.textContent = full;
    }
    // Con letra grande, si no cabe en el alto, el bloque entero se achica (nunca se corta)
    var col = p.querySelector('.vpCol'), room = p.clientHeight - 32;
    if (col && room > 0 && col.offsetHeight > room) col.style.transform = 'translateY(-50%) scale(' + (room / col.offsetHeight).toFixed(3) + ')';
    void p.offsetWidth; p.classList.add('on'); pauseShown = true;
  }
  function hidePause() { clearTimeout(pauseTimer); if (!pauseShown) return; pauseShown = false; var p = $('vPause'); p.classList.remove('on'); p.classList.add('hidden'); }

  // ---------- «Omitir intro» / «Omitir resumen» (SkipIntro.kt) ----------
  // Los tiempos de /v1/skip (bases públicas y lo aprendido por las apps de Android). La huella del sonido no se puede
  // sacar en la LG: solo los tiempos de la API. Nunca salta solo: OK lo aprieta. 1 consulta por capítulo.
  var skipInfo = null, skipAsked = false, skipTarget = null, skipShown = false;
  function span(o) {
    if (!o || typeof o.s !== 'number' || o.s < 0) return null;
    var e = typeof o.e === 'number' && o.e > o.s ? o.e : null;
    return { s: o.s, e: e };
  }
  function askSkip() {
    skipAsked = true;
    // 30-12: también películas («Omitir créditos» con escena después de los créditos; la intro si una base la conoce)
    if (!/^tt\d+$/.test(d.id || '')) return;
    var me = my, dur = Math.round(video.duration || 0);
    var q = isSeries() ? '&s=' + req.season + '&e=' + req.episode : '&m=1';
    Api.ready.then(function () {
      return Api.get(Api.url('/v1/skip?id=' + d.id + q + '&dur=' + dur), 12000);
    }).then(JSON.parse).then(function (o) {
      if (me !== my) return;
      setSkip(o);
      // 30-12: theintrodb le niega a la API; desde la TV responde. Si la API lo pide (`ask`), se le pregunta aquí y se
      // le manda la respuesta (queda guardada para todos y vuelve recalculada)
      if (!/^https:\/\/api\.theintrodb\.org\//.test(o.ask || '')) return;
      Api.get(o.ask, 8000).then(function (txt) {
        if (me !== my || !txt || txt.length > 60000) return;
        var body = { id: d.id, dur: dur, tidb: JSON.parse(txt) };
        if (isSeries()) { body.s = req.season; body.e = req.episode; } else body.m = 1;
        var x = new XMLHttpRequest();
        x.open('POST', Api.url('/v1/skip'), true); x.timeout = 12000;
        x.setRequestHeader('Content-Type', 'application/json');
        x.onload = function () { try { var o2 = JSON.parse(x.responseText); if (me === my && o2 && o2.v) setSkip(o2); } catch (e) {} };
        x.send(JSON.stringify(body));
      }).catch(function () {});
    }).catch(function () {});
  }
  function setSkip(o) {
    var sc = [];
    (o.scenes || []).forEach(function (x) { var v = span(x); if (v && v.e != null) sc.push(v); });
    skipInfo = { intro: span(o.intro), recap: span(o.recap), credits: span(o.credits), scenes: sc };
  }
  function checkSkip() {
    if (!loaded || !cur) return;
    if (!skipAsked && video.duration && isFinite(video.duration)) askSkip();
    var ms = video.currentTime * 1000, i = skipInfo && skipInfo.intro, r = skipInfo && skipInfo.recap, label = null, end = null;
    if (i && i.e != null && ms >= i.s - 300 && ms < i.e - 1500) { label = 'Omitir intro'; end = i.e; }
    else if (r && r.e != null && ms >= r.s - 300 && ms < r.e - 1500) { label = 'Omitir resumen'; end = r.e; }
    else {
      var sc = (skipInfo && skipInfo.scenes) || [];
      for (var k = 0; k < sc.length; k++) if (ms >= sc[k].s - 300 && ms < sc[k].e - 1500) { label = 'Omitir créditos'; end = sc[k].e; break; }
    }
    if (!label || panel || pauseShown || failed) { hideSkip(); return; }
    skipTarget = end;
    var b = $('vSkip'); if (b.textContent !== label) b.textContent = label;
    if (!skipShown) { skipShown = true; b.classList.remove('hidden'); void b.offsetWidth; b.classList.add('on'); }
    b.classList.toggle('up', zone !== 'hidden');
  }
  function hideSkip() {
    skipTarget = null; if (!skipShown) return; skipShown = false;
    var b = $('vSkip'); if (b) { b.classList.remove('on'); b.classList.add('hidden'); }
  }
  function pressSkip() {
    var t = skipTarget; if (t == null) return;
    hideSkip();
    try { video.currentTime = Math.min(t / 1000, (video.duration || t / 1000) - 1); } catch (e) {}
    updateProgress();
  }
  // Dónde empiezan los créditos (para adelantar «Siguiente episodio»), si se sabe y es creíble
  function creditsStart() {
    var c = skipInfo && skipInfo.credits, dur = video.duration; if (!c || !dur) return null;
    if (skipInfo.scenes && skipInfo.scenes.length) return null; // con escena después de los créditos, la tarjeta no se adelanta
    var s = c.s / 1000;
    // 02-01-2027: solo en el tramo final (últimos 6 min y nunca antes del 80 %), como CREDITS_WINDOW_MS de Android
    return s >= dur - Math.min(360, dur / 5) && s < dur - 5 ? s : null;
  }

  // ---------- siguiente episodio (NextCard.kt) ----------
  function checkNext() {
    if (!isSeries() || !loaded) return;
    var dur = video.duration, n = nextEp(); if (!n || !dur || dur < MIN_EP) return;
    var left = dur - video.currentTime;
    // A 4 min del final se deja listo el siguiente (Prep, como NEXT_PREP_MS de Android)
    if (left <= 240 && !nextPrepped) { nextPrepped = true; Prep.prepare(d, n.season, n.episode); }
    var ca = creditsStart(), near = left <= NEXT_SHOW || (ca != null && video.currentTime >= ca);
    // 30-12: mientras falte una escena después de los créditos, la tarjeta espera (no tapa «Omitir créditos»)
    var scs = (skipInfo && skipInfo.scenes) || [];
    for (var q2 = 0; q2 < scs.length; q2++) if (video.currentTime * 1000 < scs[q2].e) near = false;
    if (near && !nextDismissed && !panel) {
      if (!nextShown) showNext(n);
      var f = Math.max(0, Math.min(1, (NEXT_FILL - left) / NEXT_FILL));
      if (autoEpisodes < 2) $('vNextFill').style.width = (f * 100) + '%';
    } else if (nextShown && !near && left > NEXT_SHOW + 2) hideNext();
  }
  function showNext(n) {
    nextShown = true; nextFocus = 0;
    var img = $('vNextImg'), fb = Cat.sized(d.backdrop);
    img.onerror = function () { if (fb && img.src !== fb) img.src = fb; };
    img.src = n.thumbnail || fb || '';
    $('vNextTitle').textContent = 'E' + n.episode + (n.title ? ' · ' + n.title : '');
    var still = autoEpisodes >= 2;
    $('vNextLabel').textContent = still ? '¿SIGUES VIENDO?' : 'SIGUIENTE EPISODIO';
    $('vNextText').textContent = still ? 'Seguir viendo' : 'Siguiente episodio';
    $('vNextFill').style.width = '0%';
    var c = $('vNext'); c.classList.remove('hidden'); void c.offsetWidth; c.classList.add('on');
    paintNext();
  }
  var nextFocus = 0;
  function paintNext() { $('vNextPlay').classList.toggle('focus', nextFocus === 0); $('vNextCredits').classList.toggle('focus', nextFocus === 1); }
  function hideNext() { nextShown = false; var c = $('vNext'); c.classList.remove('on'); c.classList.add('hidden'); }
  function onEnded() {
    saveProgress();
    var n = isSeries() ? nextEp() : null;
    // Tras 3 seguidos sin tocar nada no sigue solo (REGLA 4: no reproducir para nadie)
    if (n && autoEpisodes < 2) { autoEpisodes++; playEpisode(n, false); return; }
    if (n && nextShown) return; // «¿Sigues viendo?» queda a la vista
    App.back();
  }
  function playEpisode(e, byUser) {
    if (!e) return;
    if (byUser) autoEpisodes = 0;
    saveProgress();
    hideNext(); hidePanel(); setControls(false);
    req = { d: d, season: e.season, episode: e.episode, start: 0 };
    nextDismissed = false; seenSent = null; nextPrepped = false; autoRetried = false;
    resetSession(); showArt(); begin();
  }

  // ---------- paneles: audio y subtítulos, velocidad, episodios ----------
  // ---------- Subtítulos de afuera e inglés de otra fuente (28-12, como PlayerActivity.kt) ----------
  // Español e inglés para los videos que no los traen, calzados solos (subsync.js), y audio en inglés para los que no lo
  // tienen. En pantalla van solo los idiomas: nunca se dice de dónde salen (pedido del usuario).
  var ext = null, extN = 0, alt = null, altBack = null, altOn = false, altAsked = null, pillT = 0, played = null, panelReady = null;
  function extKey() { return d && window.SubSync ? SubSync.keyOf(d.type, d.id, req.season, req.episode) : null; }
  function extStop() { extN++; ext = null; pill(null); }
  function hasSub(l) { return ((cur && cur.subs) || []).some(function (t) { return subName(t).indexOf(l === 'es' ? 'Español' : 'Inglés') === 0; }); }
  // Sin español, el inglés traducido si la API lo puede entregar hoy; lo que ya no sirvió en esta copia no se ofrece más (29-12)
  var extNo = {};
  function extId(l) { return [extKey(), cur && (cur.sourceId || cur.url), l].join('|'); }
  function extLangs() { var k = extKey(), can = k ? SubSync.langs(k) : []; return !cur ? [] : [['es', 'Español'], ['en', 'Inglés']].filter(function (x) { return can.indexOf(x[0]) >= 0 && !hasSub(x[0]) && !extNo[extId(x[0])]; }); }
  function askTr(k) { return SubSync.askTr(k, video.duration, function (t) { return subtr(t ? { check: true, texts: t } : { check: true }).then(function (r) { return r.on === true; }); }); }
  function subtr(b) {
    return new Promise(function (ok, no) {
      var x = new XMLHttpRequest(); x.open('POST', Api.url('/v1/subtr'), true); x.timeout = 45000;
      x.onload = function () { try { ok(JSON.parse(x.responseText)); } catch (e) { no(e); } }; x.onerror = x.ontimeout = function () { no(new Error('red')); };
      x.send(JSON.stringify(b));
    });
  }
  function pill(t, pct, ms) {
    var p = $('vPill'); clearTimeout(pillT); p.classList.toggle('hidden', !t); if (!t) return;
    p.firstChild.textContent = t; p.lastChild.style.display = pct == null ? 'none' : 'block'; p.lastChild.firstChild.style.width = Math.max(4, pct || 0) + '%';
    if (ms) pillT = setTimeout(function () { p.classList.add('hidden'); }, ms);
  }
  function xbytes(l) {
    return function (u) {
      return new Promise(function (ok, no) {
        var x = new XMLHttpRequest(); x.open('GET', Local.media(u, l.headers) || u, true); x.responseType = 'arraybuffer'; x.timeout = 40000;
        x.onload = function () { if (x.status === 200 || x.status === 206) ok(x.response); else no(new Error('HTTP ' + x.status)); }; x.onerror = x.ontimeout = function () { no(new Error('red')); }; x.send();
      });
    };
  }
  function extOn(lang, silent) {
    var n = ++extN, me = my, l = cur, t0 = Date.now(), name = lang === 'es' ? 'Español' : 'Inglés';
    if (!silent) Subs.remember({ lang: lang, name: name }, showKey());
    Subs.show(null, video, $('vSubsHolder')); ext = { lang: lang, n: n };
    var ok = false; // sin aviso mientras llegan (pedido del usuario, 29-12)
    function show(r) { // null: resultó que no calza
      if (!alive()) return;
      if (!r) { ext = null; Subs.show(null, video, $('vSubsHolder')); return; }
      pill(null); Subs.show({ lang: lang, name: name, cues: r.cues, url: 'ext:' + lang + ':' + r.offset + ':' + r.rate }, video, $('vSubsHolder'));
      if (!ok) { ok = true; try { Report.add('subtitulos', { ok: true, lang: lang, ms: Date.now() - t0, solos: !!silent, fuente: l.source || l.sourceId || null, titulo: String(d.name || d.title || '').slice(0, 80) }); } catch (e) {} }
    }
    function alive() { return n === extN && me === my && l === cur; }
    // Con menos de 12 s guardados, el video que se ve va primero (3 s si el sonido va en lista aparte: pesa poquito). Nuve+: nada (REGLA 4)
    function calm() { try { var b = video.buffered, t = video.currentTime; for (var i = 0; i < b.length; i++) if (b.start(i) <= t + 1 && b.end(i) > t) return b.end(i) - t > (/TYPE=AUDIO[^\n]*URI=/.test(l.master || '') ? 3 : 12) || b.end(i) > video.duration - 2; } catch (e) {} return false; }
    // Nuve+ (REGLA 4), torrents y archivos: no se baja nada para escuchar; queda el que calza según los demás subtítulos
    var hearIt = !l.nuve && !l.torrent && isHls(l);
    SubSync.find({ key: extKey(), lang: lang, url: hearIt ? l.masterUrl || l.url : null, master: l.master, audio: l.audio, duration: video.duration, copy: l.sourceId || hostOf(l.url),
      text: function (u) { return Local.text(u, l.headers || {}, { timeout: 12000 }).then(function (r) { if (r.status !== 200) throw new Error('HTTP ' + r.status); return r.text; }); },
      shared: function (k) { return Api.get(Api.url('/v1/subfit?v=3&k=' + encodeURIComponent(k)), 4000).then(function (t) { return JSON.parse(t).fits; }); },
      share: function (b) { var x = new XMLHttpRequest(); x.open('POST', Api.url('/v1/subfit?v=3'), true); x.send(JSON.stringify(b)); },
      pos: function () { return video.currentTime; },
      translate: function (t) { return subtr({ title: String(d.name || d.title || ''), texts: t }); },
      bytes: xbytes(l), allow: calm, alive: alive, show: show }).catch(function () { return null; }).then(function () {
      if (!alive() || ok) return;
      try { Report.add('subtitulos', { ok: false, lang: lang, ms: Date.now() - t0, solos: !!silent, fuente: l.source || l.sourceId || null, titulo: String(d.name || d.title || '').slice(0, 80) }); } catch (e) {}
      ext = null; extNo[extId(lang)] = 1; repaint(itemKey()); if (silent) pill(null); else pill('Subtítulos no disponibles para este video', null, 5000);
    });
  }
  // Quedaron activados en un idioma que este video no trae: el de afuera, solo
  function extAuto(me) {
    var p = Subs.wanted(showKey()); if (!p || hasSub(p)) return;
    if (extKey()) SubSync.warm(extKey()); // listos para cuando parta la imagen
    var l = cur; (function go(n) { if (me !== my || l !== cur || n > 200) return; if (!loaded || !(video.duration > 0)) return setTimeout(function () { go(n + 1); }, 300); if (!ext) extOn(p, true); })(0);
  }
  function hasEn() { return !cur || cur.spoken === 'en' || (cur.tracks || []).some(function (t) { return langName(t) === 'Inglés'; }); }
  function repaint(item) { if (panel && panel.kind === 'tracks' && item === itemKey()) { var c = panel.c, i = panel.i; openTracks(true); panel.c = c; panel.i = Math.min(i, panel.cols[c].length - 1); paintPanel(); } }
  // Con el video andando, los idiomas de afuera se buscan solos: al abrir el panel ya están (solo listas, nada de video)
  function lookEarly(t) { if (loaded && !video.paused && !video.seeking && t - (req.start || 0) > 15 && panelReady !== itemKey()) { panelReady = itemKey(); lookOutside(true); } }
  function lookOutside(early) {
    var item = itemKey(), k = extKey();
    if (k) { SubSync.list(k).then(function () { repaint(item); return askTr(k); }).then(function (on) { if (on) repaint(item); }); if (!early) SubSync.warm(k); }
    findEn().then(function (ok) { if (ok) repaint(item); });
  }
  function findEn() {
    var item = itemKey(); if (altOn || altAsked === item || !cur || !isHls(cur) || !(cur.tracks || []).length && !cur.master || hasEn()) return Promise.resolve(false);
    altAsked = item; var now = cur.sourceId, t0 = Date.now(), EN = /TYPE=AUDIO[^\n]*LANGUAGE="en/i, from = cur, dur = video.duration;
    // 31-12 (Hora de aventura): NetMirror junta dos capítulos en un video; con otro largo es otro capítulo y los subtítulos no calzan
    function same(l) {
      if (!l || !(dur > 0) || !l.master) return l;
      var a = (Src.audios(l.master).filter(function (t) { return /^en/i.test(t.lang) || /english/i.test(t.name); })[0] || {}).name, u = SubSync.pick(l.master, l.masterUrl || l.url, a);
      return (u ? Local.text(u, l.headers || {}, { timeout: 10000 }).then(function (r) { return r.text; }) : Promise.resolve(l.master)).then(function (t) { var s = SubSync.segments(t, l.url), e = s[s.length - 1], n = e ? e.t + e.d : 0; return n > dur * 0.8 && n < dur * 1.25 ? l : null; });
    }
    // 29-12: primero con lo que la API ya entregó al reproducir (0 peticiones), las dos fuentes a la vez; se le pregunta de nuevo solo si ahí no estaba
    var tried = {};
    function search(all) {
      var gn = all.filter(function (o) { return o.gnula; })[0];
      function one(id, f) { var o = all.filter(function (x) { return x.sourceId === id && id !== now && (id === 'vercine' || !tried[id]); })[0]; if (o) tried[id] = 1; return !o ? Promise.resolve(null) : Promise.resolve().then(function () { return f(o); }).then(same).then(function (l) { if (!l) return null; l.source = o.source; l.sourceId = id; return l; }, function () { return null; }); }
      var a = one('netmirror', function (o) { return o.netmirror && NetMirror.video(o.netmirror).then(function (l) { return EN.test(l.master || '') ? l : null; }); }),
        b = one('vercine', function (o) { return o.url && Local.text(o.url, {}, { timeout: 10000 }).then(function (r) { return EN.test(r.text) ? { url: o.url, headers: null, master: r.text, masterUrl: r.url } : null; }); });
      // VidRock (como VidRock.kt): el original en inglés por IMDb, con la numeración de TMDB
      function rock() {
        var v = all.filter(function (o) { return o.vidrift; })[0], ep = v && v.vidrift.season ? '/' + v.vidrift.season + '/' + v.vidrift.episode : '', id = (/tt\d+/.exec(d.id) || [])[0];
        if (!id || !gn || gn.gnula.lang !== 'en' || req.season != null && !ep) return null;
        var u = 'https://vedge.cursed.st/' + (ep ? 'tv/' + id + ep : 'movie/' + id) + '/master.m3u8', h = { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36' };
        return Local.text(u, h, { timeout: 10000 }).then(function (r) { return r.status === 200 && /#EXT-X-STREAM-INF/.test(r.text) ? same({ url: u, headers: h, master: r.text, masterUrl: r.url || u, spoken: 'en', source: 'VidRock', sourceId: 'vidrock' }) : null; }).catch(function () { return null; });
      }
      return new Promise(function (ok) { var n = 0; [a, b].forEach(function (p) { p.then(function (l) { if (l) ok(l); else if (++n === 2) ok(null); }); }); })
        .then(function (l) { return l || rock(); }).then(function (l) { return l || one('vidrift', function (o) { return o.vidrift && Src.vidriftEn(o.vidrift, gn && gn.gnula.lang); }); });
    }
    return (played && played.item === item ? search(played.all) : Promise.resolve(null)).then(function (l) {
      return l || Api.get(Api.url(playPath() + '/play' + epPath() + '?attempt=0&nm=1&np=1&vr=1&gn=1&va=1&md=1&hs=3'), 15000).then(function (t) { var j = JSON.parse(t); return search([j].concat(j.race || [])); });
    }).catch(function () { return null; }).then(function (l) {
      try { Report.add('ingles', { ok: !!l, de: l ? l.sourceId : null, fuente: now, ms: Date.now() - t0, titulo: String(d.name || d.title || '').slice(0, 80) }); } catch (e) {}
      if (!l || item !== itemKey()) return false;
      var k = extKey(); if (k) SubSync.list(k).then(function () { SubSync.add(k, SideSubs.of(from.url) || [], function (u) { return Local.text(u, from.headers || {}, { timeout: 12000 }).then(function (r) { if (r.status !== 200) throw new Error('HTTP ' + r.status); return r.text; }); }); repaint(item); });
      alt = { item: item, l: l }; return true;
    });
  }
  function switchLang(en) {
    var to = en ? alt : altBack; if (!to || to.item !== itemKey() || !cur) return;
    saveAudioPref(en ? 'en' : 'es-419', en ? 'Inglés' : 'Español (Latinoamérica)'); try { localStorage.setItem((showKey() ? 'trackshow:' + showKey() + '.' : '') + 'audioAlt', en ? '1' : '0'); } catch (e) {}
    if (en) altBack = { item: itemKey(), l: cur };
    var at = video.currentTime, l = to.l; altOn = en; l.alt = en; l.audio = null; l.subsPicked = false; l.retried = false;
    if (en) l.latinoName = l.latino || (Src.audios(l.master).filter(function (t) { return /^(es|spa)/i.test(t.lang) && !/european|castil|españa/i.test(t.name); })[0] || {}).name || '-';
    if (en) l.audio = (Src.audios(l.master).filter(function (t) { return /^en/i.test(t.lang) || /english/i.test(t.name); })[0] || {}).name || null;
    loaded = false; showLoad(true); play(l, at);
  }
  function autoEn(me) {
    var k = showKey(), on; try { on = localStorage.getItem((k ? 'trackshow:' + k + '.' : '') + 'audioAlt') === '1'; } catch (e) {}
    if (!on || altOn || altAsked === itemKey() || !/^en/i.test(audioPref('audioLang') || '')) return;
    findEn().then(function (ok) { if (ok && me === my && video.currentTime - (req.start || 0) < 60) switchLang(true); });
  }

  // Nombre de cada pista: la latina «Español (Latinoamérica)», otra en español «Español (España)», las demás por idioma
  var LANGS = { en: 'Inglés', eng: 'Inglés', pt: 'Portugués', por: 'Portugués', ja: 'Japonés', jpn: 'Japonés', fr: 'Francés', fre: 'Francés', fra: 'Francés',
    it: 'Italiano', ita: 'Italiano', de: 'Alemán', ger: 'Alemán', deu: 'Alemán', ko: 'Coreano', kor: 'Coreano', hi: 'Hindi', hin: 'Hindi', tr: 'Turco', tur: 'Turco' };
  function langName(t) {
    var n = t.name || '', l = (t.lang || '').toLowerCase().split('-')[0];
    if (cur && n === cur.latinoName) return 'Español (Latinoamérica)';
    if (/^(spa|es)$/.test(l) || /spanish|español|espanol|latino|castellano/i.test(n)) return /latin/i.test(n) ? 'Español (Latinoamérica)' : 'Español (España)';
    if (/english|ingl/i.test(n)) return 'Inglés';
    return LANGS[l] || n.replace(/^\d+\.\s*/, '') || 'Idioma original';
  }
  function fileAudio(at) {
    var out = [], seen = {}, i;
    function row(j) {
      var t = at[j], n = langName({ name: t.label || '', lang: t.language || '' });
      seen[n] = (seen[n] || 0) + 1; if (seen[n] > 1) n += ' ' + seen[n];
      out.push({ label: n, sel: !!t.enabled, fn: function () { saveAudioPref(t.language, t.label); for (var k = 0; k < at.length; k++) at[k].enabled = k === j; } });
    }
    for (i = 0; i < at.length; i++) row(i);
    return out;
  }
  function openTracks(again) {
    clearTimeout(hideTimer);
    if (again !== true) lookOutside();
    var tracks = (cur && cur.tracks) || [];
    // 28-12: un archivo (MKV/MP4) con varios audios también los muestra, si la TV deja elegirlos
    var at = !tracks.length && video.audioTracks && video.audioTracks.length > 1 ? video.audioTracks : null;
    var audio = at ? fileAudio(at) : tracks.length ? tracks.filter(function (t) { return !altOn || t.name === cur.audio || /^(Inglés|Español)/.test(langName(t)); }).map(function (t) { return { label: langName(t), sel: t.name === cur.audio, fn: function () { saveAudioPref(t.lang, t.name); switchAudio(t.name); } }; })
      : [{ label: cur && cur.spoken === 'en' ? 'Inglés' : 'Español (Latinoamérica)', sel: true, fn: function () {} }];
    if (altOn && altBack && !(cur.tracks || []).some(function (t) { return /^Español/.test(langName(t)); })) audio.push({ label: 'Español (Latinoamérica)', sel: false, fn: function () { switchLang(false); } });
    else if (!altOn && alt && alt.item === itemKey() && !hasEn()) audio.push({ label: 'Inglés', sel: false, fn: function () { switchLang(true); } });
    var p = $('vPanel');
    p.className = 'vTracks';
    p.innerHTML = '<div class="vtCol"><div class="vtHead">Audio</div><div class="vtView"><div class="vtList" id="vtA"></div></div></div>' +
      '<div class="vtCol"><div class="vtHead">Subtítulos</div><div class="vtView"><div class="vtList" id="vtS"></div></div></div>';
    var on = Subs.active(), list = (cur && cur.subs) || [], names = list.map(subName), subs = [{ label: 'Desactivados', sel: !on && !ext, fn: function () { pickSubs(null); } }];
    extLangs().forEach(function (x) { subs.push({ label: x[1], sel: !!ext && ext.lang === x[0], fn: function () { extOn(x[0]); } }); });
    // Primero español (latino, España), después inglés y el resto por orden alfabético (como TrackNames.kt)
    list.map(function (t, i) { return i; }).sort(function (a, b) {
      return subOrder(names[a]) - subOrder(names[b]) || plain(names[a]).localeCompare(plain(names[b])) || a - b;
    }).forEach(function (i) {
      var t = list[i], label = names[i], twice = names.filter(function (n) { return n === label; }).length > 1;
      if (twice && t.name && t.name !== label) label += ' (' + t.name.replace(/^\d+\.\s*/, '') + ')';
      subs.push({ label: label, sel: !!on && on.url === t.url, fn: function () { pickSubs(t); } });
    });
    panel = { kind: 'tracks', cols: [rows($('vtA'), audio), rows($('vtS'), subs)], c: 0, i: 0 };
    panel.cols.forEach(function (col, ci) { col.forEach(function (r, ri) { if (r.sel && ci === 0) panel.i = ri; }); });
    showPanel();
  }
  function plain(n) { return String(n).toLowerCase().replace(/[áàâ]/g, 'a').replace(/[éè]/g, 'e').replace(/í/g, 'i').replace(/ó/g, 'o').replace(/ú/g, 'u'); }
  function subOrder(n) { return /^Español \(Lat/.test(n) ? 0 : /^Español \(Esp/.test(n) ? 2 : /^Español/.test(n) ? 1 : /^Inglés/.test(n) ? 3 : 4; }
  var SUB_LANGS = { ar: 'Árabe', ca: 'Catalán', cs: 'Checo', da: 'Danés', el: 'Griego', eu: 'Vasco', fi: 'Finés', fil: 'Filipino', gl: 'Gallego', he: 'Hebreo',
    hr: 'Croata', hu: 'Húngaro', id: 'Indonesio', is: 'Islandés', ms: 'Malayo', nb: 'Noruego', no: 'Noruego', nl: 'Neerlandés', pl: 'Polaco', ro: 'Rumano',
    ru: 'Ruso', sv: 'Sueco', ta: 'Tamil', te: 'Telugu', th: 'Tailandés', uk: 'Ucraniano', vi: 'Vietnamita', bg: 'Búlgaro', sr: 'Serbio', sk: 'Eslovaco', sl: 'Esloveno' };
  // Nombre de una pista de subtítulos (28-12: el «Spanish» a secas es el latino si además viene uno de España, como NetMirror)
  function subName(t) {
    var sc = Subs.spanishScore(t), n = String(t.name || ''), lang = String(t.lang || '').toLowerCase().split('.[')[0];
    if (sc === 3) return 'Español (Latinoamérica)';
    if (sc === 1) return 'Español (España)';
    if (sc === 2) return ((cur && cur.subs) || []).some(function (o) { return Subs.spanishScore(o) === 1; }) ? 'Español (Latinoamérica)' : 'Español';
    var cc = /\b(cc|sdh)\b/i.test(n) ? ' · CC' : '', l = lang.split('-')[0];
    if (l === 'en' || l === 'eng' || /english|ingl/i.test(n)) return 'Inglés' + (lang === 'en-gb' || /british/i.test(n) ? ' (Reino Unido)' : '') + cc;
    if (l === 'pt') return 'Portugués' + (lang === 'pt-br' ? ' (Brasil)' : '') + cc;
    if (l === 'zh') return 'Chino' + (/hant|traditional/i.test(lang + n) ? ' (tradicional)' : /hans|simplified/i.test(lang + n) ? ' (simplificado)' : '') + cc;
    var name = SUB_LANGS[l] || LANGS[l];
    return name ? name + cc : n.replace(/^\d+\.\s*/, '') || (t.lang ? t.lang.toUpperCase() : 'Subtítulos');
  }
  // Elegir a mano (t = null: desactivar): se recuerda (en una serie, solo para esa serie)
  function pickSubs(t) {
    extStop();
    Subs.remember(t, showKey());
    Subs.show(t, video, $('vSubsHolder'), function (ok) { if (t && !ok) hint('No se pudieron cargar los subtítulos'); });
  }
  // Tecla de subtítulos del control (CC, como toggleSubs): activa los recordados o en español, o los quita
  function toggleSubs() {
    if (!loaded) return;
    if (Subs.active() || ext) { pickSubs(null); hint('Subtítulos: no'); return; }
    var t = Subs.best((cur && cur.subs) || [], showKey(), true);
    if (!t && isHls(cur) && !cur.torrent && extKey()) { extOn(Subs.wanted(showKey(), true) || 'es'); return; }
    if (!t) { hint('Sin subtítulos'); return; }
    pickSubs(t); hint('Subtítulos: ' + subName(t));
  }
  function rows(box, list) {
    return list.map(function (r) {
      var el = document.createElement('div'); el.className = 'vRow' + (r.sel ? ' sel' : '');
      el.innerHTML = '<span class="vRowCheck">' + (r.sel ? svg('check') : '') + '</span><span class="vRowText">' + esc(r.label) + '</span>';
      box.appendChild(el); r.el = el; return r;
    });
  }
  function switchAudio(name) {
    if (!cur || name === cur.audio) return;
    var at = video.currentTime, l = cur, wasPaused = video.paused;
    l.audio = name; loaded = false; showLoad(true);
    play(l, at);
    if (wasPaused) video.addEventListener('playing', function once() { video.removeEventListener('playing', once); video.pause(); });
  }
  function openSpeed() {
    clearTimeout(hideTimer);
    // 1.11.68 (Android 1.9.515, demo «5A»; las tarjetas de la 1.11.66 no le gustaron): el número grande; izquierda/derecha
    // cambian al momento; OK o Atrás cierran
    var p = $('vPanel'); p.className = 'vSpeed';
    panel = { kind: 'rate', cols: [[]], c: 0, i: Math.max(0, SPEEDS.indexOf(speed)) };
    paintSpeed(); showPanel();
  }
  function paintSpeed() {
    var i = panel.i, t = function (s) { return s == null ? '&nbsp;' : String(s).replace('.', ','); };
    $('vPanel').innerHTML = '<div class="vsBox"><div class="vsTitle">Velocidad</div><div><span class="vsPrev">' + (i > 0 ? t(SPEEDS[i - 1]) + 'x' : '&nbsp;') + '</span><span class="vsNow">' + t(SPEEDS[i]) +
      '<small>x</small></span><span class="vsNext">' + (i < SPEEDS.length - 1 ? t(SPEEDS[i + 1]) + 'x' : '&nbsp;') + '</span></div><div class="vsMarks">' +
      SPEEDS.map(function (s, n) { return '<i' + (n <= i ? ' class="on"' : '') + '></i>'; }).join('') + '</div></div>';
  }
  // «Fuente» (modo prueba, como el botón de PlayerActivity 1.9.233): las fuentes que trajo el play de este título,
  // marcada la que suena; elegir otra la abre en el mismo minuto (la LG ya las está sacando todas a la vez: 0 pedidos
  // nuevos a la API). Si esa no salió, avisa y sigue la de antes.
  function openSources() {
    clearTimeout(hideTimer);
    var p = $('vPanel'); p.className = 'vDialog';
    p.innerHTML = '<div class="vdCard"><div class="vdTitle">Fuente</div><div id="vdList"></div><div class="vdClose" id="vdClose">Cerrar</div></div>';
    var seen = {}, list = [], sel = 0;
    opts.forEach(function (x) {
      var name = x.o.source || x.o.sourceId || 'Opción ' + (x.a + 1);
      if (seen[name]) return; seen[name] = 1;
      var isCur = !!(cur && cur.x === x);
      if (isCur) sel = list.length;
      list.push({ label: name + (isCur ? '  ·  sonando' : ''), sel: isCur, fn: function () { if (!isCur) switchSource(x); } });
    });
    if (!list.length) list.push({ label: 'Solo hay una fuente', sel: true, fn: function () {} });
    list.forEach(function (r) { var el = document.createElement('div'); el.className = 'vdOpt' + (r.sel ? ' sel' : ''); el.textContent = r.label; $('vdList').appendChild(el); r.el = el; });
    list.push({ el: $('vdClose'), fn: function () {}, close: true });
    panel = { kind: 'speed', cols: [list], c: 0, i: sel };
    showPanel();
  }
  function switchSource(x) {
    var me = my, at = loaded ? video.currentTime : (req.start || 0), name = x.o.source || x.o.sourceId || '';
    App.toast('Cambiando a ' + name + '…', 2500);
    x.p.then(function (v) {
      if (me !== my) return;
      if (!v) { App.toast(name + ' no tiene este título', 3500); return; }
      showLoad(true);
      play({ url: v.url, headers: v.headers || null, latino: v.latino || null, master: v.master || null, masterUrl: v.masterUrl || null, contentType: v.contentType || x.o.contentType || null,
        sourceId: x.o.sourceId || null, source: x.o.source || null, x: x }, at);
    });
  }
  function openEpisodes() {
    clearTimeout(hideTimer);
    var p = $('vPanel'); p.className = 'vEps';
    var seasons = (d.seasons || []).map(function (s) { return s.number; });
    // 15-12 (como Netflix, igual que la app de Android): toda la pantalla oscura, arriba las temporadas y los capítulos en
    // tarjetas que se recorren con izquierda/derecha (imagen, «1. Nombre» y el resumen; el que suena con borde y su avance)
    p.innerHTML = '<div class="veFull">' + (seasons.length > 1 ? '<div class="veChips" id="veChips"></div>' : '<div class="veOne" id="veOne"></div>') +
      '<div class="veStrip"><div id="veList"></div></div></div>';
    panel = { kind: 'eps', season: req.season, chips: [], list: [], c: 1, i: 0 };
    if (seasons.length > 1) seasons.forEach(function (n) {
      var el = document.createElement('div'); el.className = 'veChip'; el.textContent = n === 0 ? 'Especiales' : 'Temporada ' + n;
      $('veChips').appendChild(el); panel.chips.push({ n: n, el: el });
    });
    fillEps(true);
    showPanel();
  }
  function fillEps(focusCur) {
    var box = $('veList'); box.innerHTML = ''; panel.list = []; box.style.transform = '';
    if ($('veOne')) $('veOne').textContent = panel.season === 0 ? 'Especiales' : 'Temporada ' + panel.season;
    var fb = Cat.sized(d.backdrop);
    (d.seasons || []).filter(function (s) { return s.number === panel.season; }).forEach(function (s) {
      s.episodes.forEach(function (e) {
        var isCur = e.season === req.season && e.episode === req.episode;
        var el = document.createElement('div'); el.className = 'veCard' + (isCur ? ' cur' : '');
        var th = (e.thumbnail || fb || '');
        var prog = isCur && video.duration ? Math.max(2, Math.min(100, video.currentTime / video.duration * 100)) : 0;
        el.innerHTML = '<div class="veImg">' + (th ? '<img alt="" src="' + esc(th) + '">' : '') + (isCur ? '<div class="veBar"><div style="width:' + prog + '%"></div></div>' : '<div class="vePlay">' + svg('play') + '</div>') + '</div>' +
          '<div class="veName">' + esc(e.episode + '. ' + (e.title || 'Episodio ' + e.episode)) + '</div>' +
          (e.overview ? '<div class="veSub">' + esc(e.overview) + '</div>' : '');
        box.appendChild(el);
        panel.list.push({ e: e, el: el, fn: function () { hidePanel(); if (!isCur) { autoEpisodes = 0; playEpisode(e, true); } else setControls(true); } });
      });
    });
    panel.chips.forEach(function (c) { c.el.classList.toggle('sel', c.n === panel.season); });
    var at = 0; panel.list.forEach(function (r, i) { if (r.e.season === req.season && r.e.episode === req.episode) at = i; });
    panel.i = focusCur ? at : 0;
    panel.cols = [panel.chips.map(function (c) { return { el: c.el, fn: function () { panel.season = c.n; fillEps(false); paintPanel(); } }; }), panel.list];
  }
  function showPanel() {
    setControls(false); zone = 'panel';
    var p = $('vPanel'); p.classList.remove('hidden');
    paintPanel();
  }
  function hidePanel() { if (!panel) return; panel = null; $('vPanel').classList.add('hidden'); $('vPanel').innerHTML = ''; }
  function paintPanel() {
    if (!panel) return;
    panel.cols.forEach(function (col, ci) { col.forEach(function (r, ri) { r.el && r.el.classList.toggle('focus', ci === panel.c && ri === panel.i); }); });
    var f = panel.cols[panel.c] && panel.cols[panel.c][panel.i];
    // Audio y subtítulos: la columna se desliza para que la fila enfocada (o la elegida, al abrir) quede a la vista
    if (panel.kind === 'tracks') panel.cols.forEach(function (col, ci) {
      var r = ci === panel.c ? col[panel.i] : panel.placed ? null : col.filter(function (x) { return x.sel; })[0];
      if (!r || !r.el) return;
      var box = r.el.parentNode, vh = box.parentNode.clientHeight, y = r.el.offsetTop, h = r.el.offsetHeight, at = box._y || 0;
      if (y < at) at = y; else if (y + h > at + vh) at = y + h - vh;
      box._y = at; box.style.transform = 'translateY(' + (-at) + 'px)';
    });
    if (panel.kind === 'tracks') panel.placed = true;
    // La tira de capítulos se corre para que la tarjeta enfocada quede a la vista (como Netflix: las anteriores salen por la izquierda)
    if (panel.kind === 'eps' && panel.c === 1 && f && f.el) {
      var strip = $('veList'), view = strip.parentNode.clientWidth, x = f.el.offsetLeft, w = f.el.offsetWidth;
      var cur = -(parseFloat((strip.style.transform || '').replace(/[^-\d.]/g, '')) || 0);
      if (x < cur) cur = x; else if (x + w > cur + view) cur = x + w - view;
      strip.style.transform = 'translateX(' + (-cur) + 'px)';
    }
  }
  function panelKey(k) {
    var col = panel.cols[panel.c] || [];
    if (k === 'back') { hidePanel(); setControls(true); return; }
    if (panel.kind === 'eps') {
      if (panel.c === 0) {
        if (k === 'left') panel.i = Math.max(0, panel.i - 1);
        else if (k === 'right') panel.i = Math.min(col.length - 1, panel.i + 1);
        else if (k === 'down' && panel.list.length) { panel.c = 1; panel.i = 0; }
        else if (k === 'ok' && col[panel.i]) { col[panel.i].fn(); var si = panel.i; panel.c = 0; panel.i = si; }
      } else {
        if (k === 'up') { if (panel.chips.length) { panel.c = 0; panel.i = Math.max(0, panel.chips.map(function (c) { return c.n; }).indexOf(panel.season)); } }
        else if (k === 'left') panel.i = Math.max(0, panel.i - 1);
        else if (k === 'right') panel.i = Math.min(col.length - 1, panel.i + 1);
        else if (k === 'ok' && col[panel.i]) { col[panel.i].fn(); return; }
      }
      return paintPanel();
    }
    if (panel.kind === 'rate') {
      if (k === 'ok') { hidePanel(); setControls(true); return; }
      var to = panel.i + (k === 'left' ? -1 : k === 'right' ? 1 : 0);
      if (to !== panel.i && to >= 0 && to < SPEEDS.length) { panel.i = to; speed = SPEEDS[to]; video.playbackRate = speed; paintSpeed(); }
      return;
    }
    if (panel.kind === 'speed') {
      if (k === 'up') panel.i = Math.max(0, panel.i - 1);
      else if (k === 'down') panel.i = Math.min(col.length - 1, panel.i + 1);
      else if (k === 'ok') { var r = col[panel.i]; r.fn(); hidePanel(); setControls(true); return; }
      return paintPanel();
    }
    // Audio y subtítulos: dos columnas
    if (k === 'up') panel.i = Math.max(0, panel.i - 1);
    else if (k === 'down') panel.i = Math.min(col.length - 1, panel.i + 1);
    else if (k === 'left' && panel.c > 0) { panel.c--; panel.i = 0; }
    else if (k === 'right' && panel.c < panel.cols.length - 1) { panel.c++; panel.i = 0; }
    else if (k === 'ok' && col[panel.i]) { col[panel.i].fn(); hidePanel(); setControls(true); return; }
    paintPanel();
  }

  // ---------- error (ErrorScreen.kt) ----------
  var errIdx = 0;
  var autoRetried = false; // 17-12: ya se hizo el «Reintentar» solo en este título/episodio
  function showErr(kind) {
    failed = true; stopVideo(); setControls(false); hidePanel(); hideNext(); hidePause();
    $('vLoad').classList.add('hidden');
    var K = { generic: ['No pudimos reproducir este título', 'Puede ser un problema momentáneo. Vuelve a intentarlo en un rato o elige otro título.', 'R-01'],
      offline: ['Sin conexión a internet', 'Revisa tu conexión y vuelve a intentarlo.', 'R-02'] }[kind] || null;
    var logo = $('vCtlLogo');
    var e = $('vErr');
    // 30-12 (demo «B» elegida por el usuario): todo centrado sobre la imagen desenfocada y oscura, logo por superficie
    e.innerHTML = '<img class="veBg" alt="" src="' + esc($('vArt').src || '') + '"><div class="veShade"></div><div class="veCol">' +
      (!logo.classList.contains('hidden') && logo.src ? '<img class="veLogo" id="veLogo" alt="" src="' + esc(logo.src) + '">' : '') +
      '<div class="veT">' + K[0] + '</div><div class="veX">' + K[1] + '</div>' +
      '<div class="veBtns"><div class="veBtn" id="veRetry">' + svg('retry', 'veIc') + 'Reintentar</div><div class="veBtn" id="veBack">' + svg('back', 'veIc') + 'Volver</div></div>' +
      '<div class="veCode">Código de error: ' + K[2] + '</div></div>';
    var lg = $('veLogo');
    if (lg) {
      var fit = function () {
        var w0 = lg.naturalWidth, h0 = lg.naturalHeight; if (!w0 || !h0) return;
        var ratio = w0 / h0, h = Math.sqrt(26000 / ratio), w = h * ratio;
        if (w > 400) { w = 400; h = w / ratio; } if (h > 120) { h = 120; w = h * ratio; }
        lg.style.width = Math.round(w) + 'px'; lg.style.height = Math.round(h) + 'px';
      };
      if (lg.complete) fit(); else lg.onload = fit;
    }
    e.classList.remove('hidden'); void e.offsetWidth; e.classList.add('on');
    errIdx = 0; paintErr(); zone = 'err';
  }
  function paintErr() { $('veRetry').classList.toggle('focus', errIdx === 0); $('veBack').classList.toggle('focus', errIdx === 1); }
  function hideErr() { failed = false; var e = $('vErr'); e.classList.remove('on'); e.classList.add('hidden'); }
  // Reintentar de la persona: sin otro reintento solo detrás (si vuelve a fallar, el error sale a la primera)
  function retry() { autoRetried = true; hideErr(); resetSession(); showArt(); loadPlay(0); }

  // ---------- teclas ----------
  var K = { PLAY: 415, PAUSE: 19, PLAYPAUSE: 10252, STOP: 413, RW: 412, FF: 417, SPACE: 32, SUBS: 460 };
  function key(e) {
    var k = keyName(e), c = e.keyCode;
    autoEpisodes = 0;
    if (zone === 'err') {
      if (k === 'left' || k === 'right') { errIdx = errIdx ? 0 : 1; paintErr(); }
      else if (k === 'ok') { if (errIdx === 0) retry(); else exit(); }
      else if (k === 'back') exit();
      return true;
    }
    if (panel) { if (k) panelKey(k); return true; }
    if (pauseShown) {
      hidePause();
      if (c === K.PLAY || c === K.PLAYPAUSE || k === 'ok' || c === K.SPACE) { var p = video.play(); if (p && p.catch) p.catch(function () {}); setControls(true); }
      else { setControls(true); armPause(); }
      return true;
    }
    if (video.paused && loaded) armPause();
    if (c === K.PLAY) { if (loaded) { var pp = video.play(); if (pp && pp.catch) pp.catch(function () {}); setControls(true); } return true; }
    if (c === K.PAUSE) { if (loaded) { video.pause(); setControls(true); } return true; }
    if (c === K.PLAYPAUSE || c === K.SPACE) { togglePlay(); return true; }
    if (c === K.FF) { skip(SKIP); return true; }
    if (c === K.RW) { skip(-SKIP); return true; }
    if (c === K.STOP) { exit(); return true; }
    if (c === K.SUBS) { toggleSubs(); return true; }
    if (k === 'back') {
      // 02-01-2027 (el usuario: «no se puede ocultar»): Atrás con la tarjeta del siguiente capítulo la cierra (antes salía del video)
      if (nextShown && zone === 'hidden') { nextDismissed = true; hideNext(); return true; }
      if (zone !== 'hidden' && loaded && !failed) { setControls(false); return true; }
      exit(); return true;
    }
    if (zone === 'hidden') {
      if (k === 'left' || k === 'right') {
        if (nextShown) { nextFocus = k === 'right' ? 1 : 0; paintNext(); return true; }
        skip(k === 'right' ? SKIP : -SKIP); return true;
      }
      if (k === 'ok') {
        if (skipShown && !nextShown) { pressSkip(); return true; }
        if (nextShown) { if (nextFocus === 1) { nextDismissed = true; hideNext(); } else playEpisode(nextEp(), true); return true; }
        togglePlay(); return true;
      }
      if (k === 'down' && nextShown) { nextDismissed = true; hideNext(); return true; } // 02-01-2027: abajo la cierra
      if (k === 'up' || k === 'down' || c === 457) { setControls(true); return true; }
      return true;
    }
    scheduleHide();
    if (zone === 'seek') {
      if (k === 'left' || k === 'right') { skip(k === 'right' ? SKIP : -SKIP); return true; }
      if (k === 'down') { zone = 'btns'; paint(); return true; }
      if (k === 'ok') { togglePlay(); return true; }
      return true;
    }
    // botones
    if (k === 'left') { bIdx = Math.max(0, bIdx - 1); paint(); }
    else if (k === 'right') { bIdx = Math.min(buttons.length - 1, bIdx + 1); paint(); }
    else if (k === 'up') { zone = 'seek'; paint(); }
    else if (k === 'ok' && buttons[bIdx]) buttons[bIdx].fn();
    return true;
  }

  function exit() { App.back(); }
  function leave() {
    saveProgress();
    if (!started) timing(false, 'salió antes de empezar');
    seekReport(); // 15-12
    stallEnd(true); Report.flush();
    my++; clearTimeout(watchTimer); clearTimeout(hideTimer); clearTimeout(pauseTimer); clearTimeout(tapTimer);
    stopVideo(); cur = null; Subs.reset(); hideSkip();
    Local.torStop(); // se borra lo bajado de un torrent y se desconecta de todos
    hidePanel(); hideNext(); hidePause(); hideErr(); setControls(false);
    if (root) root.classList.add('hidden');
  }

  // Con la app atrás (Home): se guarda dónde quedó y se pausa
  document.addEventListener('visibilitychange', function () {
    if (App.section() !== 'vod') return;
    if (document.hidden) { saveProgress(); try { video.pause(); } catch (e) {} }
  });

  App.register('vod', {
    enter: function (o) { open(o); },
    leave: function () { leave(); },
    key: key
  });
  // 15-12: lo que se está viendo, para el panel /familias (presence.js). Solo con el video andando (no en pausa ni cargando)
  function watching() {
    if (!root || root.classList.contains('hidden') || !d || !loaded || !video || video.paused || video.ended) return null;
    var ep = '';
    if (isSeries()) { var e = curEp(); ep = 'T' + req.season + ':E' + req.episode + (e && e.title ? ' · ' + e.title : ''); }
    return { t: 'v', k: (d.type === 'series' ? 'series' : 'movie') + ':' + d.id, n: d.title || d.name || '', ep: ep };
  }
  return { open: open, watching: watching };
})();
