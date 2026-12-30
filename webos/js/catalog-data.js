// Datos del Catálogo, la ficha y la búsqueda (como tv/Api.kt, tv/CatalogUi.kt, tv/MyList.kt, tv/ContinueWatching.kt,
// tv/Because.kt, tv/SearchKit.kt y phone/searchCard de Android).
// Consumo (REGLA 1), igual que la app de Android:
// - Inicio: se muestra al instante el guardado en el equipo y se vuelve a pedir solo si el de memoria tiene más de 5 min
//   (1 petición a /v1/home por apertura del Catálogo; la API responde 304 si no cambió).
// - Fichas: 30 min en memoria y guardadas en el equipo (las últimas 40); la guardada sale al instante y se renueva de
//   fondo si tiene más de 30 min. Con el foco quieto 0,3 s en una fila se piden JUNTAS las de esa fila (/v1/details?ids=,
//   1 petición por cada 10).
// - Pósters: la copia liviana de Pages (home/p/list.json, revisada cada 6 h) o la de TMDB que manda la API.
var Cat = (function () {
  var HOME_FRESH_MS = 5 * 60000, DETAIL_FRESH_MS = 30 * 60000, DETAIL_KEEP = 40;
  var homeMem = null, homeAt = 0, homeEtag = localStorage.getItem('home3_etag' + Fam.suffix()) || null;
  var homePersonal = false; // 14-12: el inicio del perfil (la API ya trae sus «Porque viste…»)
  var PERSONAL_ROW = /^(parati|porque|porquelista|saga|masde|volver)~/;
  var details = {}; // 'movie:tt…' → { d, at }
  var mineIds = {};

  // ---------- utilidades ----------
  function isImdb(id) { return /^tt\d+$/.test(id || ''); }
  function backdropOf(id) { return isImdb(id) ? 'https://images.metahub.space/background/medium/' + id + '/img' : null; }
  function logoOf(id) { return isImdb(id) ? 'https://images.metahub.space/logo/medium/' + id + '/img' : null; }
  function sized(u) { return u ? u.replace('/t/p/original/', '/t/p/w1280/') : u; }
  // 12-12 (como Android, posterFit): la tarjeta mide ~400 px de alto en la TV: w342 (~39 KB) en vez de los w500 (~65 KB)
  // que entrega la API para casi la mitad de los pósters; se ve igual y carga antes
  function posterOf(u) {
    return u ? u.replace(/\/t\/p\/(w92|w154|w185|w500|w780|original)\//, '/t/p/w342/')
      .replace('metahub.space/poster/small/', 'metahub.space/poster/medium/') : u;
  }
  // Los logos SVG de TMDB se piden como PNG (Api.pngLogo, 1.9.377)
  function pngLogo(u) { return u && /image\.tmdb\.org\/.*\.svg$/i.test(u) ? u.replace(/\.svg$/i, '.png') : u; }
  function norm(s) {
    return String(s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/ñ/g, 'n')
      .replace(/[^a-z0-9]+/g, ' ').trim();
  }
  function kind(type) { return type === 'series' ? 'Serie' : 'Película'; }
  function runtime(min) { return min >= 60 ? Math.floor(min / 60) + ' h' + (min % 60 > 0 ? ' ' + (min % 60) + ' min' : '') : min + ' min'; }
  function remaining(pos, dur) {
    if (!(dur > 0) || !(pos > 0)) return null;
    var m = Math.round((dur - pos) / 60);
    return m < 1 ? null : 'Quedan ' + runtime(m);
  }
  function esc(s) { return String(s == null ? '' : s).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
  function fixed1(n) { return (Math.round(n * 10) / 10).toFixed(1); }
  // Etiqueta amarilla «IMDb» + la nota en blanco y negrita (ImdbBadgeSpan)
  function imdbHtml(r) { return r == null ? '' : '<span class="imdb">IMDb</span><b class="imdbN">  ' + fixed1(r) + '</b>'; }

  // ---------- red ----------
  function getJson(path, ms) { return Api.ready.then(function () { return Api.get(Api.url(path), ms || 15000); }).then(JSON.parse); }

  // ---------- inicio ----------
  // 1.11.31 (como Android 1.9.449; el usuario: «que no tenga nombres como "Películas nuevas" o "Destacados", se ve muy
  // amateur, Netflix no lo hace así»): el inicio se pide con v=3 y la API lo manda armado con los nombres finales (ya no
  // se renombran aquí ni se juntan las plataformas: lo hace la API)
  var RX_ROW_SRC = /\s*\((?:[^()]*)\)\s*$/;

  function items(arr) {
    var out = [];
    (arr || []).forEach(function (o) {
      if (!o || !o.id) return;
      out.push({ id: o.id, type: o.type || 'movie', title: o.title || '', year: o.year || null, poster: posterOf(o.poster || null), posterEdited: !!o.posterEdited, rel: o.rel === 1 });
    });
    return out;
  }
  function parseHomeRaw(text) {
    var d = JSON.parse(text), rows = [];
    (d.rows || []).forEach(function (r) {
      var its = items(r.items).map(function (it) { if (!it.type && r.type) it.type = r.type; return it; });
      if (its.length) rows.push({ title: String(r.title || '').replace(RX_ROW_SRC, ''), id: r.id || '', type: r.type || '', items: its });
    });
    return rows;
  }
  // El inicio no nombra fuentes (Api.arrange). Las filas de Mi fuente solo dicen qué títulos son suyos (no se muestran);
  // la portada (destacados~, sin nombre) queda para el banner y no se dibuja como fila (isBillboard)
  function isBillboard(r) { return !!r && /^destacados~/.test(r.id || ''); }
  function arrange(rows) {
    mineIds = {};
    rows.filter(function (r) { return r.id.indexOf('mifuente~') === 0; }).forEach(function (r) {
      r.items.forEach(function (it) { mineIds[(it.type || r.type) + ':' + it.id] = true; });
    });
    return rows.filter(function (r) { return r.id.indexOf('mifuente~') !== 0 && (String(r.title || '').trim() || isBillboard(r)); });
  }
  function homeCached() {
    if (homeMem) return homeMem;
    try { var t = localStorage.getItem('home3_cache' + Fam.suffix()); if (t) { var raw = parseHomeRaw(t); homePersonal = raw.some(function (r) { return PERSONAL_ROW.test(r.id); }); homeMem = arrange(raw); } } catch (e) {}
    return homeMem;
  }
  function homeFresh() { return homeMem && Date.now() - homeAt < HOME_FRESH_MS; }
  function home() {
    editsCheck(); // 12-12: de fondo (títulos cambiados en la API)
    return Api.ready.then(function () {
      return new Promise(function (ok, fail) {
        var x = new XMLHttpRequest();
        // 14-12: con perfil, el inicio de esa persona; sin perfil, el de esta TV (p=dev: también se adapta a lo que se
        // ve aquí y cambia cada día). La API reconoce al equipo por X-Dev
        var pid = Fam.activeId(), sfx = Fam.suffix();
        x.open('GET', Api.url('/v1/home?limit=30&v=3' + (pid ? '&p=' + pid + '&t=' + encodeURIComponent(Fam.ticket(pid)) : '&p=' + Fam.DEV)), true);
        x.setRequestHeader('X-Dev', Fam.dev());
        x.timeout = 15000;
        if (homeEtag && homeMem) x.setRequestHeader('If-None-Match', homeEtag);
        x.onload = function () {
          if (x.status === 304 && homeMem) { homeAt = Date.now(); ok(homeMem); return; }
          if (x.status < 200 || x.status >= 300) { fail(new Error('HTTP ' + x.status)); return; }
          try {
            var raw = parseHomeRaw(x.responseText), rows = arrange(raw);
            if (Fam.suffix() !== sfx) { ok(rows); return; } // cambió el perfil mientras se pedía
            homePersonal = raw.some(function (r) { return PERSONAL_ROW.test(r.id); });
            homeMem = rows; homeAt = Date.now();
            homeEtag = x.getResponseHeader('ETag');
            try { localStorage.setItem('home3_cache' + sfx, x.responseText); if (homeEtag) localStorage.setItem('home3_etag' + sfx, homeEtag); } catch (e) {}
            ok(rows);
          } catch (e) { fail(e); }
        };
        x.onerror = x.ontimeout = function () { fail(new Error('red')); };
        x.send();
      });
    });
  }
  // 27-12 (Android 1.9.517, HomeMore): una página de «30 filas más», con el mismo perfil o TV que el inicio
  function homeMore(page) {
    return Api.ready.then(function () {
      return new Promise(function (ok, fail) {
        var x = new XMLHttpRequest(), pid = Fam.activeId();
        x.open('GET', Api.url('/v1/home/more?page=' + page + (pid ? '&p=' + pid + '&t=' + encodeURIComponent(Fam.ticket(pid)) : '&p=' + Fam.DEV)), true);
        x.setRequestHeader('X-Dev', Fam.dev());
        x.timeout = 25000;
        x.onload = function () {
          if (x.status !== 200) return fail(new Error('HTTP ' + x.status));
          try { ok({ rows: parseHomeRaw(x.responseText), more: !!JSON.parse(x.responseText).more }); } catch (e) { fail(e); }
        };
        x.onerror = x.ontimeout = function () { fail(new Error('red')); };
        x.send();
      });
    });
  }
  function isMine(type, id) { homeCached(); return !!mineIds[type + ':' + id]; }

  // ---------- fichas ----------
  function k(type, id) { return type + ':' + id; }
  function detailsCached(type, id) {
    var m = details[k(type, id)];
    // 12-12 (como Android 1.9.430): una ficha a medio traducir (pend) vale solo 1 min en memoria
    if (m && m.d.pend && Date.now() - m.at > 60000) { delete details[k(type, id)]; m = null; }
    if (m) return m.d;
    try {
      var t = localStorage.getItem('f:' + k(type, id));
      if (t) { var o = JSON.parse(t); details[k(type, id)] = { d: o.d, at: o.at }; return o.d; }
    } catch (e) {}
    return null;
  }
  function saveDetail(type, id, d) {
    var key = k(type, id), now = Date.now();
    details[key] = { d: d, at: now };
    // 12-12: a medio traducir (la API la traduce al latino de fondo): no se guarda en la TV y se borra la copia vieja
    if (d.pend) { try { localStorage.removeItem('f:' + key); } catch (e) {} return; }
    try {
      var idx = JSON.parse(localStorage.getItem('f_idx') || '[]').filter(function (x) { return x !== key; });
      idx.unshift(key);
      while (idx.length > DETAIL_KEEP) localStorage.removeItem('f:' + idx.pop());
      localStorage.setItem('f_idx', JSON.stringify(idx));
      localStorage.setItem('f:' + key, JSON.stringify({ at: now, d: d }));
    } catch (e) {}
  }
  function parseDetail(o) {
    var seasons = (o.seasons || []).map(function (s) {
      return { number: s.number, episodes: (s.episodes || []).map(function (e) {
        return { season: e.season != null ? e.season : s.number, episode: e.episode, title: e.title || ('Episodio ' + e.episode), overview: e.overview || null,
          thumbnail: e.thumbnail ? String(e.thumbnail).replace('/t/p/w300/', '/t/p/w780/') : null, rating: e.rating != null ? e.rating : null };
      }) };
    }).filter(function (s) { return s.episodes.length; });
    return {
      id: o.id, type: o.type || 'movie', title: o.title || '', year: o.year || null, poster: o.poster || null,
      backdrop: o.backdrop || null, logo: pngLogo(o.logo || null), logoDark: !!o.logoDark, overview: o.overview || null,
      genres: o.genres || [], rating: typeof o.rating === 'number' ? o.rating : (o.rating ? parseFloat(o.rating) : null),
      runtime: o.runtime ? parseInt(o.runtime, 10) || null : null, cast: o.cast || [], trailer: o.trailer || null,
      seasons: seasons, directors: o.directors || [], age: o.age || null, studio: o.studio || [], countries: o.countries || [],
      language: o.language || null, originalTitle: o.originalTitle || null, released: o.released || null,
      creators: o.creators || [], status: o.status || null, episodes: o.episodes || null, backPick: o.backPick || null,
      related: items(o.related && o.related.items ? o.related.items : o.related),
      soon: o.soon || null, // 29-12: el próximo capítulo («PRÓXIMAMENTE»)
      pend: !!o.pend // 12-12: la API todavía la está traduciendo (algo salió en inglés)
    };
  }
  var inflight = {};
  // 12-12: la ficha abierta salió a medio traducir: se pide de nuevo (sin lo guardado)
  function refreshPending(type, id) { delete details[k(type, id)]; return fetchDetail(type, id); }
  function fetchDetail(type, id) {
    var key = k(type, id);
    if (inflight[key]) return inflight[key];
    var p = getJson('/v1/' + (type === 'series' ? 'series' : 'movies') + '/' + encodeURIComponent(id), 15000).then(function (o) {
      var d = parseDetail(o); saveDetail(type, id, d); delete inflight[key]; return d;
    }, function (e) { delete inflight[key]; throw e; });
    inflight[key] = p;
    return p;
  }
  // ---------- títulos cambiados (12-12, como Android Api.editsCheck) ----------
  // /v1/edits trae lo cambiado en /mifuente y las series a las que la API les corrigió la numeración de capítulos
  // (Futurama: «Robots y abejas» mostraba la película de Bender). Se borra su ficha guardada (con los nombres viejos)
  // y el último enlace bueno de sus capítulos (podía ser de otro capítulo). La 1.ª vez con esta versión, de todos los de
  // la lista. Como mucho 1 vez cada 20 s (casi siempre 0 lecturas en la API). Devuelve los ids que cambiaron
  var editsAt = 0, editsP = null;
  function editsCheck() {
    if (editsP) return editsP;
    if (Date.now() - editsAt < 20000) return Promise.resolve([]);
    editsP = getJson('/v1/edits', 6000).then(function (o) {
      editsAt = Date.now();
      var now = (o && o.items) || {}, before = {}, changed = [];
      try { before = JSON.parse(localStorage.getItem('edits_items') || '{}'); } catch (e) {}
      var first = !localStorage.getItem('edits_v1');
      Object.keys(now).forEach(function (id) { if (first || before[id] !== now[id]) changed.push(id); });
      Object.keys(before).forEach(function (id) { if (!(id in now)) changed.push(id); });
      try { localStorage.setItem('edits_items', JSON.stringify(now)); localStorage.setItem('edits_v1', '1'); } catch (e) {}
      changed.forEach(function (id) {
        ['movie', 'series'].forEach(function (t) { delete details[k(t, id)]; try { localStorage.removeItem('f:' + k(t, id)); } catch (e) {} });
      });
      if (changed.length && window.Prep && Prep.forgetTitles) Prep.forgetTitles(changed);
      if (changed.length) homeAt = 0; // el inicio se vuelve a pedir (nombres y pósters)
      // 14-12 (como Android HiddenTitles): títulos sacados de la API por un rato. Continuar viendo no los muestra pero
      // los recuerda (al volver aparecen donde estaban)
      var hid = (o && o.hidden) || [], was = cwHidden();
      if (hid.join(',') !== was.join(',')) {
        try { localStorage.setItem('edits_hidden', JSON.stringify(hid)); } catch (e) {}
        hidMem = null;
        hid.concat(was).forEach(function (id) { if ((hid.indexOf(id) < 0) !== (was.indexOf(id) < 0) && changed.indexOf(id) < 0) changed.push(id); });
      }
      return changed;
    }, function () { return []; });
    editsP.then(function () { editsP = null; });
    return editsP;
  }

  // La guardada al instante; si tiene más de 30 min, se renueva de fondo
  function getDetail(type, id) {
    var c = detailsCached(type, id), m = details[k(type, id)];
    if (c) { if (!m || Date.now() - m.at > DETAIL_FRESH_MS) fetchDetail(type, id).catch(function () {}); return Promise.resolve(c); }
    // 30-12 (como Android): si la ficha ya viene en un pedido de varias (prefetch), se espera ese en vez de pedirla otra vez
    var b = batch[k(type, id)];
    if (b) return b.then(function () { return detailsCached(type, id) || fetchDetail(type, id); });
    return fetchDetail(type, id);
  }
  var batch = {}; // las que vienen en camino en un pedido de varias
  // Fichas por adelantado (Api.prefetchDetails, 1.9.285): las que faltan, de a 12 en una petición
  var asked = {};
  function prefetch(list) {
    var want = list.filter(function (it) { var kk = k(it.type, it.id); return it.id && !asked[kk] && !detailsCached(it.type, it.id); }).slice(0, 12);
    if (!want.length) return;
    want.forEach(function (it) { asked[k(it.type, it.id)] = 1; });
    var done = function () { want.forEach(function (it) { delete batch[k(it.type, it.id)]; }); };
    var pr = getJson('/v1/details?ids=' + want.map(function (it) { return (it.type === 'series' ? 'series' : 'movie') + ':' + it.id; }).join(','), 15000)
      .then(function (o) { var m = o.items || {}; Object.keys(m).forEach(function (kk) { var x = m[kk]; if (x && x.id) saveDetail(x.type || (kk.indexOf('series:') === 0 ? 'series' : 'movie'), x.id, parseDetail(x)); }); done(); })
      .catch(done);
    want.forEach(function (it) { batch[k(it.type, it.id)] = pr; });
  }
  // Fondo del título (BackPick.known): el compartido por los equipos, o el de Cinemeta, o el de la ficha
  function backOf(d) { return sized(d.backPick || backdropOf(d.id) || d.backdrop); }

  // ---------- pósters (phone/searchCard + PosterMirror) ----------
  var mirror = null;
  (function loadMirror() {
    try { var o = JSON.parse(localStorage.getItem('pmirror') || 'null'); if (o) mirror = o; } catch (e) {}
    if (mirror && Date.now() - mirror.at < 6 * 3600000) return;
    // 16-12 (como Android 1.9.483): con una marca de la hora en la dirección (Cloudflare llegó a entregar una lista vieja)
    Api.get(Api.web + '/home/p/list.json?t=' + Math.floor(Date.now() / (6 * 3600000)), 10000).then(function (t) {
      var ids = {}; (JSON.parse(t).ids || []).forEach(function (i) { ids[i] = 1; });
      mirror = { at: Date.now(), ids: ids };
      try { localStorage.setItem('pmirror', JSON.stringify(mirror)); } catch (e) {}
    }).catch(function () {});
  })();
  // 16-12 (el usuario: «los pósters demoran demasiado»): la lista decía que había copias que ya no estaban (Pages respondía
  // su página: cada póster fallaba y recién se pedía el original). Una copia que falla apaga las copias en esta apertura
  // y la lista se vuelve a pedir en la próxima (catalog.js, loadImg)
  function mirrorBroken() {
    if (!mirror) return;
    mirror = null;
    try { localStorage.removeItem('pmirror'); } catch (e) {}
  }
  function card(it) {
    var official = !it.posterEdited && isImdb(it.id) ? 'https://images.metahub.space/poster/medium/' + it.id + '/img' : null;
    var light = official && mirror && mirror.ids[it.id] ? Api.web + '/home/p/' + it.id + '.webp' : null;
    var tmdb = it.poster && it.poster.indexOf('image.tmdb.org/') >= 0 ? it.poster : null;
    var img, alt;
    if (light) { img = light; alt = tmdb || official; }
    else if (tmdb) { img = tmdb; alt = official; }
    else { img = official || it.poster; alt = official ? it.poster : null; }
    return { id: it.id, type: it.type, title: it.title, year: it.year, image: img, alt: alt, wide: false };
  }

  // ---------- Continuar viendo / Mi lista / Porque viste (en el equipo, 0 peticiones) ----------
  function cwLoad() { try { return JSON.parse(localStorage.getItem(Fam.k('continueWatching')) || '[]'); } catch (e) { return []; } }
  // 14-12: lo que se muestra (sin lo oculto por la API); cwLoad sigue con todo para guardar sin perderlo
  var hidMem = null;
  function cwHidden() { if (!hidMem) { try { hidMem = JSON.parse(localStorage.getItem('edits_hidden') || '[]'); } catch (e) { hidMem = []; } } return hidMem; }
  function cwVisible() { var h = cwHidden(); return h.length ? cwLoad().filter(function (o) { return h.indexOf(o.id) < 0; }) : cwLoad(); }
  // Hasta 30 a la vista; lo oculto no cuenta ni se borra
  function cwTrim(list) { var h = cwHidden(), n = 0; return list.filter(function (o) { return h.indexOf(o.id) >= 0 || n++ < 30; }); }
  function cwOf(id) { return cwLoad().filter(function (o) { return o.id === id; })[0] || null; }
  function cwCards() {
    return cwVisible().map(function (o) {
      var dur = o.dur || 0, pos = o.pos || 0;
      return { id: o.id, type: o.type || 'movie', title: o.title || '', image: o.backdrop || o.poster || null, alt: o.showBackdrop || backdropOf(o.id),
        wide: true, progress: dur > 0 ? pos / dur : 0, pinned: !!o.pin,
        subtitle: o.type === 'series' && o.season ? 'T' + o.season + ':E' + o.episode + (remaining(pos, dur) ? ' · ' + remaining(pos, dur) : '') : remaining(pos, dur) };
    });
  }
  // 13-12 (Android 1.9.439): lo anclado vuelve a su lugar (pinAt) cuando lo recién visto pasa adelante
  function cwPlace(list) {
    var pinned = list.filter(function (o) { return o.pin; }).sort(function (a, b) { return (a.pinAt || 0) - (b.pinAt || 0); });
    if (!pinned.length) return list;
    var out = list.filter(function (o) { return !o.pin; });
    pinned.forEach(function (o) { out.splice(Math.max(0, Math.min(o.pinAt || 0, out.length)), 0, o); });
    return out;
  }
  // Tras un cambio a mano (mover, quitar, anclar), lo anclado queda anclado donde está ahora
  function cwKeepPins(list) { list.forEach(function (o, i) { if (o.pin) o.pinAt = i; }); return list; }
  function myList() { try { return JSON.parse(localStorage.getItem(Fam.k('mylist')) || '[]'); } catch (e) { return []; } }
  function inMyList(id) { return myList().some(function (i) { return i.id === id; }); }
  function toggleMyList(it) {
    var now = myList(), has = now.some(function (i) { return i.id === it.id; });
    var next = has ? now.filter(function (i) { return i.id !== it.id; }) : [{ id: it.id, type: it.type, title: it.title, year: it.year || 0, poster: it.poster || '' }].concat(now);
    try { localStorage.setItem(Fam.k('mylist'), JSON.stringify(next.slice(0, 200))); } catch (e) {}
    var kk = Fam.keyOf(it.type, it.id); // 14-12: va al perfil (y cuenta para el algoritmo)
    if (kk) Fam.event({ t: 'list', k: kk, on: !has, item: { id: it.id, type: it.type, title: it.title, year: it.year || 0, poster: it.poster || '' } });
    return !has;
  }
  function because() {
    if (homePersonal) return null; // 14-12: el inicio del perfil ya trae sus «Porque viste…»
    var seen = cwVisible().slice(0, 4).map(function (o) { return [o.type || 'movie', o.id]; }).concat(myList().slice(0, 2).map(function (i) { return [i.type, i.id]; }));
    for (var i = 0; i < seen.length; i++) {
      if (!seen[i][1]) continue;
      var d = detailsCached(seen[i][0], seen[i][1]);
      if (!d) continue;
      var its = (d.related || []).filter(function (x) { return x.poster; });
      if (its.length >= 8) return { title: 'Porque viste ' + d.title, items: its, type: '', id: 'porque~' + d.id };
    }
    return null;
  }

  // ---------- textos de la ficha y la portada (CatalogUi) ----------
  // Portada del Catálogo: «2026   ·   2 h 37 min   ·   [IMDb] 6.9»
  function metaHtml(type, year, d) {
    var parts = [], y = (d && d.year) || year;
    if (y) parts.push(esc(y));
    if (d) {
      if (type === 'series') { var n = d.seasons.length; if (n > 0) parts.push(n === 1 ? '1 temporada' : n + ' temporadas'); }
      else if (d.runtime) parts.push(runtime(d.runtime));
      if (d.rating != null) parts.push(imdbHtml(d.rating));
    }
    return parts.join('<span class="sep">   ·   </span>');
  }
  function tagsText(type, d) { return [kind(type)].concat(d ? d.genres.slice(0, 3) : []).join('   •   '); }
  // Ficha: año  [+13]  2 h 25 min  [IMDb] 8.0 (separados por un espacio largo)
  function badgesHtml(d) {
    var p = [];
    if (d.year) p.push(esc(d.year));
    if (d.age) p.push('<span class="ageBox">' + esc(d.age) + '</span>');
    if (d.type === 'series') { var n = d.seasons.length; if (n > 0) p.push(n === 1 ? '1 temporada' : n + ' temporadas'); }
    else if (d.runtime) p.push(runtime(d.runtime));
    if (d.rating != null) p.push(imdbHtml(d.rating));
    return p.join(' ');
  }
  function factsHtml(d) {
    var s = esc(d.genres.slice(0, 3).join(' • '));
    if (d.type === 'series' && d.studio[0]) s += (s ? ' • ' : '') + '<b>' + esc(d.studio[0]) + '</b>';
    return s;
  }
  function ageText(a) { if (!a) return null; if (a === 'TE') return 'Apto para todo público'; var n = String(a).replace(/\D/g, ''); return n ? 'Para mayores de ' + n + ' años' : null; }
  function date(iso) {
    var m = /(\d{4})-(\d{2})-(\d{2})/.exec(iso || ''); if (!m) return null;
    var meses = ['enero', 'febrero', 'marzo', 'abril', 'mayo', 'junio', 'julio', 'agosto', 'septiembre', 'octubre', 'noviembre', 'diciembre'];
    return parseInt(m[3], 10) + ' de ' + meses[parseInt(m[2], 10) - 1] + ' de ' + m[1];
  }

  // ---------- cortes de sinopsis (SentenceFit / PauseScreen.shorten) ----------
  var ABBR = ['sr', 'sra', 'srta', 'sres', 'sras', 'dr', 'dra', 'dres', 'lic', 'ing', 'prof', 'profa', 'gral', 'cap', 'cnel', 'tte', 'sgto', 'sto', 'sta', 'st',
    'mr', 'mrs', 'ms', 'jr', 'vs', 'nro', 'num', 'pag', 'aprox', 'av', 'avda', 'dpto', 'depto', 'uu', 'ee', 'fig', 'vol', 'cia', 'hnos', 'ud', 'uds', 'vd', 'vds', 'dna', 'mons', 'pbro'];
  var WEAK_END = ['de', 'del', 'a', 'al', 'la', 'el', 'los', 'las', 'lo', 'un', 'una', 'unos', 'unas', 'en', 'por', 'con', 'sin', 'para', 'que', 'y', 'e', 'o', 'u', 'ni',
    'se', 'su', 'sus', 'mi', 'tu', 'le', 'les', 'como', 'muy', 'más', 'entre', 'sobre', 'hacia', 'desde'];
  function sentenceEnds(full) {
    var re = /[.!?…](?=\s|$)/g, m, out = [];
    while ((m = re.exec(full))) {
      var i = m.index;
      if (m[0] === '…' || (i > 0 && full[i - 1] === '.') || full[i + 1] === '.') continue;
      var after = full.slice(i + 1).replace(/^\s+/, '');
      if (after) { var c = after[0]; if (!(c !== c.toLowerCase() || /[0-9¿¡«"“'(—-]/.test(c))) continue; }
      if (m[0] === '.') {
        var w = /[A-Za-zÁÉÍÓÚÑáéíóúñÜü]*$/.exec(full.slice(0, i))[0];
        if (ABBR.indexOf(norm(w)) >= 0) continue;
        if (w.length === 1 && w !== w.toLowerCase()) continue;
      }
      out.push(i);
    }
    return out;
  }
  function cutSentence(full, visibleEnd) {
    if (visibleEnd >= full.length) return null;
    var last = sentenceEnds(full).filter(function (i) { return i < visibleEnd; }).pop();
    return last != null && last + 1 >= 25 ? full.slice(0, last + 1) : null;
  }
  function shorten(s, visibleEnd) {
    var re = /,|\s(?=(?:mientras|cuando|pero|aunque|porque|donde|hasta|tras|para|con|y|e|o)\s)/gi, m, cuts = [];
    while ((m = re.exec(s))) if (m.index >= 20 && m.index < visibleEnd) cuts.push(m.index);
    for (var i = cuts.length - 1; i >= 0; i--) {
      var head = s.slice(0, cuts[i]).replace(/[ ,;:]+$/, ''), word = head.slice(head.lastIndexOf(' ') + 1), last = word.toLowerCase();
      // 21-12: no separar dos nombres unidos por «y»/«e»/«o» («…de drogas, Walt.» de «Walt y Jesse deben…»)
      var names = s.charAt(cuts[i]) === ' ' && word && word.charAt(0) !== word.charAt(0).toLowerCase() &&
        ['y', 'e', 'o'].indexOf(s.slice(cuts[i] + 1).split(' ')[0].toLowerCase()) >= 0;
      // 30-12 (como Android): no cortar dentro de un inciso («…John Nolan que, después de un incidente que cambia su vida.»)
      var cm = head.lastIndexOf(','), bef = cm < 0 ? '' : head.slice(0, cm).replace(/\s+$/, '').split(' ').pop().toLowerCase();
      if (WEAK_END.indexOf(last) < 0 && !names && ['que', 'quien', 'quienes', 'donde', 'cuando', 'pero', 'y', 'aunque'].indexOf(bef) < 0) return head + '.';
    }
    return null;
  }
  // Cuántas letras de [text] caben en [lines] líneas del elemento (medido de verdad, como el Layout de Android)
  function visibleEnd(el, text, lines) {
    var lh = parseFloat(getComputedStyle(el).lineHeight), max = lh * lines + 1;
    el.textContent = text;
    if (el.scrollHeight <= max) return text.length;
    var lo = 0, hi = text.length;
    while (lo < hi) { var mid = (lo + hi + 1) >> 1; el.textContent = text.slice(0, mid) + '…'; if (el.scrollHeight <= max) lo = mid; else hi = mid - 1; }
    return lo;
  }

  return {
    isImdb: isImdb, isBillboard: isBillboard, backdropOf: backdropOf, logoOf: logoOf, sized: sized, posterOf: posterOf, norm: norm, kind: kind, runtime: runtime,
    remaining: remaining, esc: esc, imdbHtml: imdbHtml, items: items, homeCached: homeCached, homeFresh: homeFresh, home: home, homeMore: homeMore, isMine: isMine,
    detailsCached: detailsCached, getDetail: getDetail, editsCheck: editsCheck, fetchDetail: fetchDetail, refreshPending: refreshPending, prefetch: prefetch, backOf: backOf, card: card, mirrorBroken: mirrorBroken,
    profileChanged: function () { homeMem = null; homeAt = 0; homeEtag = localStorage.getItem('home3_etag' + Fam.suffix()) || null; homePersonal = false; },
    cwLoad: cwLoad, cwVisible: cwVisible, cwHidden: cwHidden, cwTrim: cwTrim, cwOf: cwOf, cwCards: cwCards, cwPlace: cwPlace, cwKeepPins: cwKeepPins, myList: myList, inMyList: inMyList, toggleMyList: toggleMyList, because: because,
    metaHtml: metaHtml, tagsText: tagsText, badgesHtml: badgesHtml, factsHtml: factsHtml, ageText: ageText, date: date,
    cutSentence: cutSentence, sentenceEnds: sentenceEnds, shorten: shorten, visibleEnd: visibleEnd, getJson: getJson
  };
})();
