// Búsqueda en las fuentes desde la TV (como tv/LiveSearch.kt de Android, 1.9.192+). Además de la API, se le pregunta
// en el momento a GnulaHD (su buscador JSON para el tipo + la página de resultados para la marca LAT: solo lo que tiene
// audio latino; también la otra forma de la última palabra, «robot» ↔ «robots») y a NetMirror (Netflix y Prime, solo con
// pista latina). A Cloudflare no le responden, por eso se hace desde la TV (por el servicio de la app). Lo que traen se
// identifica con la API (POST /v1/resolve: nombre, año, tipo e imagen → IMDb; cada título una vez para todos los
// equipos). Lo que no alcanza a identificarse sale igual (id «?…») y se identifica al abrirlo.
// Consumo: 1 /v1/resolve por búsqueda con resultados nuevos de las fuentes (casi siempre ya guardado en la API); a
// GnulaHD 2–4 pedidos y a NetMirror hasta 8 por búsqueda, lo mismo que una persona buscando. A Nuve+, nada.
var LiveSearch = (function () {
  var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
  var GNULA_DEFAULT = 'https://ww3.gnulahd.nu';
  var CARD = /<a class="gnrd-card(?:\s[^"]*)?" href="([^"]+)" title="([^"]+)">([\s\S]*?)<\/a>/g;
  var CARD_YEAR = /<div class="gnrd-card-metaline">[\s\S]*?<span>((?:19|20)\d\d)<\/span>/;
  var CARD_IMG = /<img[^>]+src="([^"]+)"/;
  var pending = {};

  function norm(s) { return String(s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]+/g, '').replace(/[^a-z0-9]+/g, ' ').trim(); }
  function plain(s) { return String(s || '').normalize('NFD').replace(/[̀-ͯ]+/g, ''); }
  function decode(s) {
    return String(s).replace(/&amp;/g, '&').replace(/&#0?39;|&#8217;|&rsquo;/g, "'").replace(/&quot;/g, '"').replace(/&#8211;/g, '–')
      .replace(/&#(\d+);/g, function (_, n) { return String.fromCharCode(+n); });
  }
  function gnulaBase() { return (localStorage.getItem('gnulaBase') || GNULA_DEFAULT).replace(/\/$/, ''); }

  // ¿El nombre tiene todas las palabras buscadas? («vision» está en «VisionQuest»; «Hooper» no)
  function relevant(name, q) {
    var n = norm(name), nc = n.replace(/ /g, ''), words = norm(q).split(' ').filter(Boolean);
    return words.length > 0 && words.every(function (w) { return n.indexOf(w) >= 0 || nc.indexOf(w) >= 0; });
  }
  // 0 igual, 1 empieza igual, 2 una palabra empieza igual, 3 lo tiene adentro, 4 nada
  function score(name, q) {
    var n = norm(name), qn = norm(q); if (!qn) return 4;
    if (n === qn) return 0;
    if (n.indexOf(qn) === 0 || n.replace(/ /g, '').indexOf(qn.replace(/ /g, '')) === 0) return 1;
    var first = qn.split(' ')[0];
    if (n.split(' ').some(function (w) { return w.indexOf(first) === 0; })) return 2;
    return relevant(name, q) ? 3 : 4;
  }
  // ¿El mismo título? Mismo año (±1) y un nombre contiene al otro en palabras enteras (4+ letras)
  function sameTitle(a, b) {
    if (!a.year || !b.year || Math.abs(a.year - b.year) > 1) return false;
    var x = norm(a.title), y = norm(b.title);
    if (x.length < 4 || y.length < 4) return false;
    return (' ' + x + ' ').indexOf(' ' + y + ' ') >= 0 || (' ' + y + ' ').indexOf(' ' + x + ' ') >= 0;
  }
  // La saga (películas que empiezan con lo buscado) en orden de estreno, en los lugares que ocupaban
  function sagaOrder(items, q) {
    var qn = norm(q); if (qn.length < 3) return items;
    var slots = [];
    items.forEach(function (it, i) { var n = norm(it.title); if (it.type === 'movie' && (n === qn || n.indexOf(qn + ' ') === 0)) slots.push(i); });
    if (slots.length < 2) return items;
    var sorted = slots.map(function (i) { return items[i]; }).sort(function (a, b) { return (a.year || 9999) - (b.year || 9999); });
    var out = items.slice(); slots.forEach(function (i, k) { out[i] = sorted[k]; });
    return out;
  }
  // Lo de la API en su orden; lo que solo trajeron las fuentes detrás (lo más parecido primero); sin repetir
  function merge(apiItems, srcItems, q) {
    var seen = {}, names = {};
    function fresh(it) { var nk = norm(it.title) + '|' + (it.year || 0); if (seen[it.id] || names[nk]) return false; seen[it.id] = 1; names[nk] = 1; return true; }
    var fromApi = apiItems.filter(fresh);
    var extra = srcItems.filter(function (it) {
      if (it.id.charAt(0) === '?' && apiItems.some(function (a) { return looseSame(a, it); })) return false;
      return fresh(it);
    }).map(function (it, i) { return [it, i]; })
      .sort(function (a, b) { return score(a[0].title, q) - score(b[0].title, q) || a[1] - b[1]; }).map(function (x) { return x[0]; });
    // 1.11.31 (como Netflix): los «títulos relacionados» que suma la API (rel) van después de todo lo que calza
    return dedupe(sagaOrder(fromApi.filter(function (it) { return !it.rel; }).concat(extra, fromApi.filter(function (it) { return it.rel; })), q));
  }
  // 12-12 (Android 1.9.432, el usuario con foto: «Spider-Man: Un nuevo universo» dos veces): cada título UNA vez, venga
  // de la API, de una fuente aún sin identificar («?…») o de lo guardado en el equipo. Un provisional ya identificado
  // (aunque sea tarde) pasa a su título de verdad; si no, se quita si ya hay uno con el mismo nombre. 0 peticiones
  var resolvedIds = {};
  var unresolvable = {}; // provisionales que la API no pudo identificar: fuera de las listas
  var SEQUEL = /^(\d+|[ivx]+|parte \d+|part \d+)$/;
  function looseSame(a, b) {
    var ya = a.year || null, yb = b.year || null;
    if (ya && yb && Math.abs(ya - yb) > 1) return false;
    var x = norm(a.title), y = norm(b.title);
    if (x.length < 4 || y.length < 4) return false;
    if (x === y) return true;
    if (!ya || !yb) return false;
    var sh = x.length <= y.length ? x : y, lo = x.length <= y.length ? y : x;
    if ((' ' + lo + ' ').indexOf(' ' + sh + ' ') < 0) return false;
    return !SEQUEL.test((' ' + lo + ' ').replace(' ' + sh + ' ', ' ').trim());
  }
  function dedupe(items) {
    var sw = items.map(function (it) { return it.id.charAt(0) === '?' ? (resolvedIds[it.id] || it) : it; });
    var real = sw.filter(function (it) { return it.id.charAt(0) !== '?'; });
    var ids = {}, out = [];
    sw.forEach(function (it) {
      if (unresolvable[it.id]) return;
      if (it.id.charAt(0) === '?' && (real.some(function (r) { return looseSame(r, it); }) || out.some(function (o) { return o.id.charAt(0) === '?' && looseSame(o, it); }))) return;
      if (!ids[it.id]) { ids[it.id] = 1; out.push(it); }
    });
    return out;
  }

  // ---------- GnulaHD ----------
  function variant(q) {
    var t = q.trim(), last = t.split(' ').pop();
    if (last.length < 4 || !/^[a-zñ]+$/i.test(last)) return null;
    return t.slice(0, t.length - last.length) + (/s$/i.test(last) ? last.slice(0, -1) : last + 's');
  }
  function cards(html, types, type) {
    var out = [], m; CARD.lastIndex = 0;
    while ((m = CARD.exec(html))) {
      if (m[3].indexOf('>LAT<') < 0) continue; // solo lo que tiene audio latino
      out.push({ name: decode(m[2]), year: parseInt((CARD_YEAR.exec(m[3]) || [])[1], 10) || null, type: type || (types && types[m[1]]) || null, img: (CARD_IMG.exec(m[3]) || [])[1] || null });
    }
    return out;
  }
  function gnula(q) {
    var base = gnulaBase(), H = { 'User-Agent': UA, 'Accept-Language': 'es-419,es;q=0.9' };
    var qs = [q]; var v = variant(q); if (v) qs.push(v);
    var types = {};
    var jsons = qs.map(function (qq) {
      return Local.text(base + '/wp-json/gnrd/v1/search?q=' + encodeURIComponent(qq), H, { timeout: 5000 }).then(function (r) {
        try { (JSON.parse(r.text).results || []).forEach(function (o) { if (o && o.url) types[o.url] = /^serie/i.test(o.type || '') ? 'series' : 'movie'; }); } catch (e) {}
      }, function () {});
    });
    var pages = qs.map(function (qq) { return Local.text(base + '/?s=' + encodeURIComponent(qq), H, { timeout: 6000 }).then(function (r) { return r.text || ''; }, function () { return ''; }); });
    return Promise.all(jsons).then(function () { return Promise.all(pages); }).then(function (htmls) {
      var out = [], seen = {};
      htmls.forEach(function (h) { cards(h, types).forEach(function (f) { var k = norm(f.name) + '|' + (f.year || 0); if (!seen[k]) { seen[k] = 1; out.push(f); } }); });
      return out.filter(function (f) { return relevant(f.name, q); }).slice(0, 12);
    });
  }

  // ---------- identificar con la API ----------
  function post(path, body, ms) {
    return Api.ready.then(function () {
      return new Promise(function (ok, fail) {
        var x = new XMLHttpRequest();
        x.open('POST', Api.url(path), true); x.timeout = ms || 10000;
        x.setRequestHeader('Content-Type', 'application/json');
        x.onload = function () { if (x.status >= 200 && x.status < 300) ok(x.responseText); else fail(new Error('HTTP ' + x.status)); };
        x.onerror = x.ontimeout = function () { fail(new Error('red')); };
        x.send(JSON.stringify(body));
      });
    });
  }
  // nombre/año/imagen → título de IMDb, en el mismo orden (null si ese no se pudo identificar)
  function resolveAligned(found) {
    var items = found.map(function (f) { var o = { name: f.name, year: f.year || 0, type: f.type || '', img: f.img || '' }; if (f.en) o.lang = 'en'; return o; });
    return post('/v1/resolve', { items: items }).then(function (t) {
      var res = JSON.parse(t).results || [];
      // false: la API respondió y no lo identificó (no se puede abrir); null: no se sabe (error)
      return found.map(function (f, i) { var o = res[i]; return o && o.id ? Cat.items([o])[0] || false : false; });
    });
  }
  function pendingItem(f) {
    var id = '?' + norm(f.name).replace(/ /g, '-') + '-' + (f.year || 0);
    pending[id] = f;
    return { id: id, type: f.type || 'movie', title: f.name, year: f.year || null, poster: f.img || null };
  }
  // Abrir un resultado aún sin identificar: se identifica ahora (1 pedido a la API)
  function open(it) {
    if (it.id.charAt(0) !== '?') return Promise.resolve(it);
    var f = pending[it.id]; if (!f) return Promise.resolve(null);
    return resolveAligned([f]).then(function (l) { return l[0] || null; }, function () { return null; });
  }

  // Las dos fuentes; cada una por su cuenta. `state.src` se va llenando (provisionales y después identificados);
  // `known()` da lo que la API ya trajo (eso no se identifica otra vez). Devuelve la promesa de que terminaron todas.
  function sources(q, state, known) {
    var p = plain(q.trim());
    var parts = [
      gnula(p).catch(function () { return []; }),
      (window.NetMirror && NetMirror.search ? NetMirror.search(p) : Promise.resolve([])).catch(function () { return []; })
    ];
    return Promise.all(parts.map(function (part) {
      return part.then(function (raw) {
        var seen = {}, kn = known();
        var todo = raw.filter(function (f) { var k = norm(f.name) + f.year; if (!relevant(f.name, q) || seen[k] || kn[k]) return false; seen[k] = 1; return true; });
        if (!todo.length) return;
        var prov = todo.map(pendingItem);
        prov.forEach(function (x) { state.src.push(x); });
        var chunks = []; for (var i = 0; i < todo.length; i += 12) chunks.push(todo.slice(i, i + 12));
        return Promise.all(chunks.map(function (ch) { return resolveAligned(ch).catch(function () { return ch.map(function () { return null; }); }); })).then(function (lists) {
          var ids = [].concat.apply([], lists);
          prov.forEach(function (pv, i) {
            var at = state.src.indexOf(pv);
            if (ids[i]) { resolvedIds[pv.id] = ids[i]; if (at >= 0) state.src[at] = ids[i]; }
            // 16-12 (Android, el usuario con foto: «esos títulos sin carátula no se abren»): si la API no lo pudo
            // identificar, no se muestra (al tocarlo decía «No se pudo abrir»)
            else if (ids[i] === false) { unresolvable[pv.id] = 1; if (at >= 0) state.src.splice(at, 1); }
          });
        });
      });
    }));
  }

  // ---------- Novedades del día (Novedades.kt) ----------
  // La portada de GnulaHD trae «Novedades · Películas» y «Novedades · Series» con la marca LAT. Se lee como mucho 1 vez
  // por hora desde la TV, se identifica con /v1/resolve y suma «Películas recién llegadas» y «Series recién llegadas»
  // (1.11.31; antes «Películas nuevas»: el usuario lo encontró amateur) después de la portada, el Top 10 y los estrenos,
  // completadas con lo más nuevo del mismo tipo del inicio (año en curso primero); con menos de 12 no
  // salen. Guardado en el equipo (localStorage `novedades`), sale al instante al abrir.
  // Consumo: 1 pedido a GnulaHD por hora (~70 KB) + 1–4 /v1/resolve (casi siempre ya guardados en la API).
  var NOV_FRESH = 3600000, PER_ROW = 20, MIN_ROW = 12, novMem = null, novBusy = false;
  var SECTIONS = [['Novedades · Películas', 'Películas recién llegadas', 'movie'], ['Novedades · Series', 'Series recién llegadas', 'series']];
  function novName(type) { return type === 'series' ? 'Series recién llegadas' : 'Películas recién llegadas'; } // también las guardadas con el nombre viejo
  function novSaved() {
    if (novMem) return novMem;
    try { novMem = JSON.parse(localStorage.getItem('novedades') || 'null'); } catch (e) { novMem = null; }
    return novMem;
  }
  function novCached() { var n = novSaved(); return n ? n.rows : []; }
  function novRefresh() {
    var n = novSaved();
    if (novBusy || (n && Date.now() - n.t < NOV_FRESH)) return Promise.resolve(null);
    novBusy = true;
    return Local.text(gnulaBase() + '/', { 'User-Agent': UA, 'Accept-Language': 'es-419,es;q=0.9' }, { timeout: 10000 }).then(function (r) {
      var html = r.text || '';
      return Promise.all(SECTIONS.map(function (sec) {
        var at = html.indexOf('>' + sec[0] + '<'); if (at < 0) return null;
        var end = html.indexOf('<h2', at + sec[0].length); if (end < 0) end = html.length;
        var seen = {}, found = cards(html.slice(at, end), null, sec[2]).filter(function (f) { var k = f.name + f.year; if (seen[k]) return false; seen[k] = 1; return true; }).slice(0, PER_ROW);
        var chunks = []; for (var i = 0; i < found.length; i += 12) chunks.push(found.slice(i, i + 12));
        return Promise.all(chunks.map(function (ch) { return resolveAligned(ch).catch(function () { return []; }); })).then(function (lists) {
          var ids = {}, its = [].concat.apply([], lists).filter(function (x) { if (!x || ids[x.id]) return false; ids[x.id] = 1; return true; });
          return its.length >= 3 ? { title: sec[1], items: its, type: sec[2], id: 'novedades~' + sec[2] } : null;
        });
      }));
    }).then(function (rows) {
      rows = rows.filter(Boolean); novBusy = false;
      if (!rows.length) return null;
      novMem = { t: Date.now(), rows: rows };
      try { localStorage.setItem('novedades', JSON.stringify(novMem)); } catch (e) {}
      return rows;
    }, function () { novBusy = false; return null; });
  }
  function novMerge(home, nov) {
    if (!nov || !nov.length) return home;
    var base = (home || []).filter(function (r) { return String(r.id || '').indexOf('novedades~') !== 0; });
    var year = new Date().getFullYear();
    var fresh = base.slice().sort(function (a, b) { return (String(a.id).indexOf('nuevos~') === 0 ? 0 : 1) - (String(b.id).indexOf('nuevos~') === 0 ? 0 : 1); })
      .reduce(function (acc, r) { return acc.concat(r.items); }, [])
      .filter(function (it) { return (it.year || 0) >= year - 1; })
      .map(function (it, i) { return [it, i]; }).sort(function (a, b) { return (b[0].year || 0) - (a[0].year || 0) || a[1] - b[1]; }).map(function (x) { return x[0]; });
    var full = nov.map(function (r) {
      var seen = {}; r.items.forEach(function (it) { seen[it.id] = 1; });
      var extra = fresh.filter(function (it) { if (it.type !== r.type || seen[it.id]) return false; seen[it.id] = 1; return true; });
      var items = r.items.concat(extra).slice(0, PER_ROW + 10);
      return items.length >= MIN_ROW ? { title: novName(r.type), items: items, type: r.type, id: r.id } : null;
    }).filter(Boolean);
    if (!full.length) return base;
    var at = 0;
    base.forEach(function (r, i) { if (/^(destacados|top10|nuevos)~/.test(String(r.id || ''))) at = i + 1; });
    return base.slice(0, at).concat(full, base.slice(at));
  }

  return { sources: sources, merge: merge, dedupe: dedupe, score: score, open: open, norm: norm,
    novedades: { cached: novCached, refresh: novRefresh, merge: novMerge } };
})();
