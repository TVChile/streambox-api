// Arranque más rápido de películas y series (LG 1.5.0, 08-12), como Prep.kt de la app de Android:
// 1) PREPARADO AL ABRIR LA FICHA (1.9.175): se pide de fondo el play del botón principal (Continuar o el comienzo) y
//    se sacan todas sus opciones A LA VEZ (lo mismo que hace el reproductor), y de la mejor se lee ya la lista
//    principal. Al tocar Reproducir, el reproductor parte con eso sin esperar a la API ni a las fuentes. Vale 10 min;
//    solo la ficha más nueva (lo de una ficha anterior se tira). Nunca con Nuve+ (REGLA 4: solo al tocar Reproducir).
// 2) ÚLTIMO ENLACE BUENO (1.9.189): el enlace que se vio bien se guarda 3 h por título/episodio; salir y volver a entrar
//    parte al instante con él (si es una lista HLS se comprueba con 1 pedido chico, que además deja la lista lista).
//    Si falla, se olvida y se pregunta a la API como siempre. REGLA 5: en un título de Mi fuente no se usa lo guardado
//    de otra fuente.
// Consumo (REGLA 1): 1 play a la API por ficha abierta (como mucho 1 por título cada 10 min; el mismo que se haría al
// tocar Reproducir, antes) + a las fuentes, lo mismo que al reproducir. Al volver a ver algo en 3 h, 0 a la API.

// La carrera entre fuentes (25-12), la misma regla para el reproductor (vod.js) y la preparación: dado el estado de las
// opciones en orden ({ o, v, settled, done, at }), dice cuál gana, si queda alguna por llegar y cuáles se pasaron de tiempo.
// Fuentes que en ESTA TV no dieron el video de un título (29-12; reportes de «Miraculous»: en cada capítulo la LG esperaba 4–22 s
// a un StreamWish que su reproductor no puede ver, y recién después usaba la que siempre anda). La próxima vez, en ese título
// (todos sus capítulos), van al final: no se pierden, solo dejan de hacer esperar. 7 días o hasta que una funcione. 0 peticiones
var SrcBad = (function () {
  var KEEP = 7 * 86400000;
  function all() { try { return JSON.parse(localStorage.getItem('srcbad') || '{}'); } catch (e) { return {}; } }
  function save(m) {
    var ks = Object.keys(m); if (ks.length > 150) ks.sort(function (a, b) { return m[a] - m[b]; }).slice(0, ks.length - 150).forEach(function (k) { delete m[k]; });
    try { localStorage.setItem('srcbad', JSON.stringify(m)); } catch (e) {}
  }
  function note(id, src) { if (!id || !src || src === 'mifuente') return; var m = all(); m[id + '|' + src] = Date.now(); save(m); }
  function ok(id, src) { var m = all(); if (m[id + '|' + src]) { delete m[id + '|' + src]; save(m); } }
  // Orden de la carrera: el de la API, con esas al final
  function sort(id, opts) {
    var m = all(), now = Date.now();
    function bad(x) { var t = m[id + '|' + (x.o.sourceId || '')]; return t && now - t < KEEP ? 1 : 0; }
    return opts.sort(function (x, y) { return bad(x) - bad(y) || x.a - y.a; });
  }
  return { note: note, ok: ok, sort: sort };
})();

var Race = (function () {
  var GRACE = 2500, MAX = 20000;
  // Cuánto frena a las de abajo una opción que todavía se está sacando (como Android: las de prioridad alta, más)
  function hold(o) {
    if (o.telegram || o.sourceId === 'mifuente') return 25000; // REGLA 5: Mi fuente primero
    if (o.netmirror) return 8000;
    if (o.gnula) return o.gnula.found ? MAX : 6000; // buscando en su sitio: 6 s; con el título encontrado, hasta su tope
    if (o.cinecalidad) return 6000;
    return GRACE;
  }
  function lazy(o) { return !!(o.nuve || o.lamovie || o.peerflix); }
  function step(opts, now) {
    var r = { win: null, ready: false, waiting: false, expired: [] }, blocked = false;
    for (var i = 0; i < opts.length; i++) {
      var x = opts[i]; if (x.done) continue;
      if (x.settled) {
        if (!x.v) continue;
        r.ready = true;
        if (!blocked && !r.win) r.win = x;
        continue;
      }
      if (lazy(x.o) && !x.watched) continue; // Nuve+ y torrents sin empezar no frenan a nadie
      var age = now - (x.at || now);
      if (!lazy(x.o) && !x.o.telegram && age > MAX) { r.expired.push(x); continue; }
      r.waiting = true;
      if (!lazy(x.o) && age < hold(x.o)) blocked = true;
    }
    return r;
  }
  return { step: step, hold: hold };
})();

var Prep = (function () {
  var PREP_MS = 10 * 60000, GOOD_MS = 3 * 3600000, GOOD_MAX = 30;
  var ready = null; // { key, at, total, tried, opts, unsure }

  function itemKey(d, s, e) { return d.type + ':' + d.id + (d.type === 'series' && s ? ':' + s + ':' + e : ''); }
  function playPath(d) { return '/v1/' + (d.type === 'series' ? 'series' : 'movies') + '/' + d.id; }
  function epPath(d, s, e) { return d.type === 'series' && s ? '/' + s + '/' + e : ''; }
  function query(attempt) {
    return '?attempt=' + attempt + '&maxq=' + (screen.height >= 2000 ? 2160 : 1080) + '&codecs=h264,h265&nm=1&gn=1&vr=1&cc=1&va=1&md=1&hs=2&tg=2' +
      (window.Settings && Settings.vrFirst() ? '&vrfirst=1' : '');
  }
  function isHls(l) { return /mpegurl/i.test(l.contentType || '') || /\.m3u8(\?|$)/i.test(l.url || '') || !!l.master; }

  // Una vuelta del play: { total, tried, opts: [{a, o, p}], unsure }. Las opciones ya empiezan a sacarse
  // 31-12 (como Android): la API por partes (prep=1&stream=1): cada fuente se empieza a sacar apenas la API la sabe (~0,4 s), sin
  // esperar la respuesta entera (~1,2–1,7 s). El orden y quién gana no cambian. Solo lo que no pide nada con cuenta
  function earlyKey(o) {
    if (o.sourceId === 'mifuente') return o.url && !o.telegram ? 'mifuente:' + String(o.url).split('?')[0] : null;
    if (o.netmirror || o.gnula || o.vidrift) return o.sourceId || null;
    return o.hoster ? o.hoster.host + ':' + o.hoster.code : null;
  }
  function round(d, s, e, attempt, into) {
    var st = into || { total: 0, tried: {}, opts: [], unsure: false }, early = {};
    function run(x) {
      x.p = Src.resolve(x.o).then(function (v) { x.v = v; x.settled = true; return v; }, function (err) { x.err = err; x.settled = true; return null; });
      return x;
    }
    // Mi fuente va siempre primera (REGLA 5): apenas la API la adelanta, con eso basta. Si fallara, el reproductor pide la opción 1
    // en adelante (total = 2: queda algo por pedir)
    var mineOk, mine = new Promise(function (ok) { mineOk = ok; });
    var all = Api.lines(Api.url(playPath(d) + '/play' + epPath(d, s, e) + query(attempt) + '&prep=1&stream=1'), 30000, function (l) {
      if (!l.early) return;
      var o = l.early, k = earlyKey(o);
      if (k && !early[k] && Src.supported(o)) early[k] = run({ a: -1, o: o, p: null, at: Date.now() });
      if (k && o.mine && early[k] && attempt === 0 && !st.opts.length) { early[k].a = 0; st.tried[0] = 1; st.total = 2; st.unsure = true; st.opts.push(early[k]); mineOk(st); }
    }).then(function (r) {
      if (st.opts.length && st.opts[0].o.mine) return st; // ya se entregó con lo adelantado
      if (!r || r.error) throw new Error('HTTP 503');
      st.total = Math.max(st.total, (r.attempt != null ? r.attempt : attempt) + (r.remaining || 0) + 1);
      [r].concat(r.race || []).forEach(function (o) {
        var a = o.attempt != null ? o.attempt : attempt; if (st.tried[a]) return; st.tried[a] = 1;
        if (o.nuve || o.lamovie || o.peerflix) { st.unsure = true; return; } // Nuve+ (REGLA 4) y torrents nunca al preparar: solo al tocar Reproducir
        if (Src.supported(o)) {
          var k = earlyKey(o), x = k && early[k];
          if (x) { delete early[k]; x.a = a; for (var n in o) if (x.o[n] == null) x.o[n] = o[n]; }
          else x = run({ a: a, o: o, p: null, at: Date.now() });
          st.opts.push(x);
        } else st.unsure = true; // Nuve+, torrents, Telegram: la LG no los abre (no se sabe si lo tiene)
      });
      SrcBad.sort(d.id, st.opts);
      return st;
    });
    return Promise.race([all, mine]);
  }

  // De la mejor que salga, la lista principal ya leída (un viaje menos al tocar Reproducir) y su comienzo guardado
  // en el servicio (VideoStart.kt, LG 1.10.0): ~10 s desde donde se va a empezar
  function pickAudio(tracks, latino) {
    var i; if (!tracks.length) return null;
    if (latino) for (i = 0; i < tracks.length; i++) if (tracks[i].name === latino) return latino;
    for (i = 0; i < tracks.length; i++) if (/latin|es-419|es-mx|es-la/i.test(tracks[i].name + ' ' + tracks[i].lang)) return tracks[i].name;
    for (i = 0; i < tracks.length; i++) if (/^(spa|es)/i.test(tracks[i].lang) && !/españa|castil|european|spain/i.test(tracks[i].name)) return tracks[i].name;
    return tracks[0].name;
  }
  function warmMaster(st) {
    // 25-12: la misma carrera del reproductor (antes se esperaba en fila: una fuente colgada dejaba todo sin preparar)
    (function next() {
      if (ready !== st) return;
      var r = Race.step(st.opts, Date.now()), x = r.win;
      if (!x) { if (r.waiting || r.ready) setTimeout(next, 150); return; }
      x.p.then(function (v) {
        if (ready !== st) return;
        var hls = isHls(v);
        var startNow = function () {
          if (ready !== st) return;
          var tracks = hls && v.master ? Src.audios(v.master) : [];
          v.pre = true; // el reproductor la abre por el servicio (ahí está el comienzo)
          Local.pre(v.url, v.headers, hls, st.start || 0, tracks.length > 1 ? pickAudio(tracks, v.latino) : null);
        };
        if (hls && !v.master && Local.available()) {
          Local.text(v.url, v.headers || {}, { timeout: 10000 }).then(function (r) {
            if (r.status === 200 && r.text.indexOf('#EXTM3U') === 0) { v.master = r.text; v.masterUrl = r.url; }
            startNow();
          }, function () {});
        } else startNow();
      });
    })();
  }

  // Al abrir la ficha: lo que hará el botón principal
  function prepare(d, s, e, start) {
    if (!d || !Local.available()) return;
    var key = itemKey(d, s, e);
    if (ready && ready.key === key && Date.now() - ready.at < PREP_MS) return;
    var g = good(d, s, e);
    if (g) return prepareGood(key, g, start || 0); // ya hay un enlace bueno guardado: no se pregunta a la API ni a las fuentes
    var me = ready = { key: key, start: start || 0, at: Date.now(), total: 0, tried: {}, opts: [], unsure: false, pending: true };
    me.promise = round(d, s, e, 0, me).then(function () { me.pending = false; if (ready === me) warmMaster(me); return me; },
      function () { me.pending = false; me.failed = true; if (ready === me) ready = null; return me; });
  }
  // Lo preparado para este título/episodio (una sola vez: al usarlo se suelta). Si sigue pidiéndose, el reproductor
  // espera esa misma respuesta (`promise`) en vez de pedir otra
  function take(d, s, e) {
    var key = itemKey(d, s, e), r = ready;
    if (!r || r.key !== key || Date.now() - r.at > PREP_MS) return null;
    ready = null;
    return r;
  }

  // ---------- último enlace bueno ----------
  function goods() { try { return JSON.parse(localStorage.getItem('lastgood') || '{}'); } catch (e) { return {}; } }
  function good(d, s, e) {
    var g = goods()[itemKey(d, s, e)];
    if (!g || Date.now() - g.at > GOOD_MS) return null;
    if (window.Cat && Cat.isMine(d.type, d.id) && g.sourceId !== 'mifuente') return null; // REGLA 5
    return g;
  }
  function remember(d, s, e, l) {
    if (!l || !l.url) return;
    var all = goods(), key = itemKey(d, s, e);
    all[key] = { url: l.url, headers: l.headers || null, latino: l.latino || null, contentType: l.contentType || null,
      sourceId: l.sourceId || null, source: l.source || null, subsExtra: l.subsExtra || null, at: Date.now() };
    var keys = Object.keys(all).sort(function (a, b) { return all[b].at - all[a].at; });
    keys.slice(GOOD_MAX).forEach(function (k) { delete all[k]; });
    try { localStorage.setItem('lastgood', JSON.stringify(all)); } catch (x) {}
  }
  function forget(d, s, e) {
    var all = goods(), key = itemKey(d, s, e); if (!all[key]) return;
    delete all[key]; try { localStorage.setItem('lastgood', JSON.stringify(all)); } catch (x) {}
  }
  // 12-12: la API avisó que estos títulos cambiaron (/v1/edits; p. ej. una serie con la numeración de capítulos
  // corregida): lo guardado para reproducirlos podía ser de otro capítulo. Se olvida (la próxima vez se pregunta a la API)
  function forgetTitles(ids) {
    function ofTitle(key) {
      return ids.some(function (id) { return key === 'movie:' + id || key === 'series:' + id || key.indexOf('series:' + id + ':') === 0; });
    }
    if (ready && ofTitle(ready.key)) ready = null;
    var all = goods(), any = false;
    Object.keys(all).forEach(function (key) { if (ofTitle(key)) { delete all[key]; any = true; } });
    if (any) try { localStorage.setItem('lastgood', JSON.stringify(all)); } catch (x) {}
  }
  // 31-12 (como Android 1.9.278): el enlace bueno guardado también se deja listo al abrir la ficha: comprobado y con su comienzo
  // bajado en el servicio (antes no se hacía nada y todo empezaba al tocar Reproducir). 0 pedidos a la API
  var goodReady = null; // { key, url, at, l }
  function prepareGood(key, g, start) {
    if (goodReady && goodReady.key === key && goodReady.url === g.url && Date.now() - goodReady.at < PREP_MS) return;
    var me = goodReady = { key: key, url: g.url, at: Date.now(), l: null };
    me.p = verify(g).then(function (l) {
      if (!l || goodReady !== me) return l;
      var tracks = l.master ? Src.audios(l.master) : [];
      l.pre = true; me.l = l;
      Local.pre(l.url, l.headers, isHls(g), start, tracks.length > 1 ? pickAudio(tracks, l.latino) : null);
      return l;
    });
  }
  // Comprobar el guardado antes de usarlo: una lista HLS con 1 pedido (y queda leída); un archivo, tal cual
  function check(g) {
    var r = goodReady;
    if (r && r.url === g.url && Date.now() - r.at < PREP_MS) { goodReady = null; return r.p; } // ya comprobado (o comprobándose) en la ficha
    return verify(g);
  }
  function verify(g) {
    if (!isHls(g)) { var c = {}; for (var j in g) c[j] = g[j]; return Promise.resolve(c); }
    return Local.text(g.url, g.headers || {}, { timeout: 5000 }).then(function (r) {
      if (r.status !== 200 || r.text.indexOf('#EXTM3U') !== 0) return null;
      var l = {}; for (var k in g) l[k] = g[k]; l.master = r.text; l.masterUrl = r.url; return l;
    }, function () { return null; });
  }

  return { round: round, prepare: prepare, take: take, good: good, remember: remember, forget: forget, check: check, itemKey: itemKey, forgetTitles: forgetTitles };
})();
