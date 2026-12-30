// Familias y perfiles como Netflix (14-12, pedido del usuario; Android: tv/Family.kt + family/FamilyActivity.kt;
// decisiones y API en PERFILES.md). Sin familia, la app funciona igual que siempre.
//
// Lógica (igual que Android):
//  - el equipo se identifica con un id y una llave inventados al instalarse (cabecera X-Dev);
//  - hay un perfil activo; «Continuar viendo», «Mi lista» y las búsquedas recientes se guardan en el equipo POR PERFIL
//    (claves «continueWatching@<perfil>»…: Fam.k) y cada cambio va a la API como un evento (cola en el equipo, de fondo);
//  - al abrir la app o cambiar de perfil se trae lo del perfil (con huella: 304 si no cambió);
//  - el inicio se pide con el perfil (catalog-data.js): la API lo arma para esa persona.
// 14-12 (el usuario: «incluso un usuario sin familia se le debe adaptar el feed»): sin familia (o sin perfil) la TV es
// su propio perfil, «dev»: lo que se ve, Mi lista y lo buscado se manda igual (cola «fam_q:dev») y el inicio se pide con
// p=dev. Continuar viendo y Mi lista siguen solo en la TV. La primera vez se manda lo que ya tenía (seedDevice).
// Pantallas (la TV no escanea: muestra su QR y escribe códigos): ¿Quién está viendo?, PIN (números del control o en
// pantalla), crear/editar perfil, crear familia, unirse (QR + código), código de invitación, aprobar el código de otro
// equipo, recibir una visita, terminar visitas y salir. Van en una capa encima de todo (#fam), con sus propias teclas.
// Consumo: hello 1 petición al abrir (máx. 1 cada 10 min); estado 1 petición (casi siempre 304); cambios 1 por tanda;
// con un QR a la vista, 1 pedido cada ~20 s (la API espera la aprobación).
var Fam = (function () {
  var MAX_QUEUE = 200, HELLO_EVERY = 10 * 60000, DEV = 'dev';
  function get(k) { try { return localStorage.getItem(k); } catch (e) { return null; } }
  function put(k, v) { try { if (v == null) localStorage.removeItem(k); else localStorage.setItem(k, v); } catch (e) {} }
  function json(k, d) { try { var t = get(k); return t ? JSON.parse(t) : d; } catch (e) { return d; } }
  function hex(n) { var b = new Uint8Array(n); crypto.getRandomValues(b); var s = ''; for (var i = 0; i < b.length; i++) s += (b[i] < 16 ? '0' : '') + b[i].toString(16); return s; }

  // ---------- Identidad y familia ----------
  function dev() {
    var id = get('fam_devId'), key = get('fam_devKey');
    if (!id || id.length !== 32 || !key || key.length !== 64) { id = hex(16); key = hex(32); put('fam_devId', id); put('fam_devKey', key); }
    return id + '.' + key;
  }
  function snapshot() { return json('fam_snap', null); }
  function inFamily() { var s = snapshot(); return !!(s && s.family); }
  function familyName() { var s = snapshot(); return s && s.family ? s.family.name : null; }
  function profiles() {
    var s = snapshot(), out = [];
    if (!s) return out;
    if (s.family) (s.family.profiles || []).forEach(function (p) { out.push(prof(p, s.family, false, 0)); });
    (s.guests || []).forEach(function (g) { if (g.until > Date.now() && g.family) (g.profiles || []).forEach(function (p) { out.push(prof(p, g.family, true, g.until)); }); });
    return out;
  }
  function prof(p, f, guest, until) { return { id: p.id, name: p.name, avatar: p.avatar || null, pin: !!p.pin, house: !!p.house, familyId: f.id, familyName: f.name, guest: guest, until: until }; }
  function avatarUrl(av) { var s = snapshot(); return av ? Api.url('/v1/fam/avatar/' + av + '?v=' + ((s && s.avatars) || 0)) : null; }
  function saveSnapshot(o) {
    if (!o || !o.device) return;
    put('fam_snap', JSON.stringify({ device: o.device, family: o.family || null, guests: o.guests || [], visiting: o.visiting || [], avatars: o.avatars || 0 }));
    var pid = activeId();
    if (pid && !profiles().some(function (p) { return p.id === pid; })) select(null);
    fire();
  }

  // ---------- Perfil activo ----------
  function activeId() { return get('fam_pid'); }
  function active() { var id = activeId(); return profiles().filter(function (p) { return p.id === id; })[0] || null; }
  function ticket(pid) { return get('fam_t:' + pid) || ''; }
  function sendId() { return activeId() || DEV; } // a nombre de quién se manda lo que se ve y se pide el inicio
  function suffix() { var id = activeId(); return id ? '@' + id : ''; }
  function k(name) { return name + suffix(); }
  // 15-12 (pedido del usuario: «que no me pida cada vez que abro la app el PIN, que recuerde»): como Netflix, se pide al
  // entrar a un perfil con PIN; el desbloqueado queda guardado en la TV (fam_unlocked) hasta cambiar de perfil
  function needsPin() { var a = active(); return !!(a && a.pin && get('fam_unlocked') !== a.id); }

  function select(pid, t) {
    var before = activeId();
    put('fam_pid', pid || null);
    if (pid && t != null) put('fam_t:' + pid, t);
    if (pid) put('fam_unlocked', pid);
    if (before !== pid) {
      if (window.Cat && Cat.profileChanged) Cat.profileChanged();
      fire();
    }
    if (pid) sync().catch(function () {});
  }

  // 20-12: al entrar a una familia ya no se pasa nada de la TV a ningún perfil (cada perfil parte con lo suyo; lo de la
  // TV queda aparte y vuelve si sale de la familia). Antes `adopt` lo pasaba al primer perfil elegido.

  // ---------- Eventos ----------
  var KEY_RE = /^(movie|series):(tt\d+|[\w.~-]{1,80})$/;
  function keyOf(type, id) { var kk = (type === 'series' ? 'series' : 'movie') + ':' + id; return KEY_RE.test(kk) ? kk : null; }
  function event(e) { var pid = sendId(); if (!e.at) e.at = Date.now(); enqueue(pid, [e]); }
  // Sin familia: lo que la TV ya tenía (Continuar viendo, Mi lista y búsquedas) se manda una sola vez
  function seedDevice() {
    if (get('fam_devSeeded') === '1' || activeId()) return;
    put('fam_devSeeded', '1');
    var cw = json('continueWatching', []), list = json('mylist', []), recent = json('search_recent', []);
    var now = Date.now(), ev = [];
    cw.slice().reverse().forEach(function (o) {
      var kk = keyOf(o.type, o.id); if (!kk) return;
      var e = { t: 'prog', k: kk, at: o.at || now, pos: o.pos || 0, dur: o.dur || 0, title: o.title || '', poster: o.poster || '', cw: o };
      if (o.type === 'series') e.ep = (o.season || 0) + ':' + (o.episode || 0);
      ev.push(e);
    });
    list.slice().reverse().forEach(function (it, i) { var kk = keyOf(it.type, it.id); if (kk) ev.push({ t: 'list', k: kk, on: true, at: now - list.length + i, item: it }); });
    (Array.isArray(recent) ? recent : []).slice(0, 10).reverse().forEach(function (q, i) { if (typeof q === 'string') ev.push({ t: 'q', q: q, at: now - 1000 * (i + 1) }); });
    enqueue(DEV, ev);
  }
  function enqueue(pid, ev) {
    if (!ev.length) return;
    var q = json('fam_q:' + pid, []).concat(ev);
    put('fam_q:' + pid, JSON.stringify(q.slice(-MAX_QUEUE)));
    flushSoon(2000);
  }
  var flushT = null, backoff = 0;
  function flushSoon(ms) {
    if (flushT) return;
    flushT = setTimeout(function () {
      flushT = null;
      sync().then(function () { backoff = 0; }, function () {
        backoff = Math.min(backoff ? backoff * 2 : 30000, 15 * 60000);
        if (json('fam_q:' + DEV, []).length || json('fam_q:' + activeId(), []).length) flushSoon(backoff);
      });
    }, ms);
  }

  // ---------- Pedidos ----------
  function req(method, path, body, etag) {
    return Api.ready.then(function () {
      return new Promise(function (ok, fail) {
        var x = new XMLHttpRequest();
        x.open(method, Api.url(path), true);
        x.timeout = 40000;
        x.setRequestHeader('X-Dev', dev());
        if (etag) x.setRequestHeader('If-None-Match', etag);
        if (body) x.setRequestHeader('Content-Type', 'application/json');
        x.onload = function () {
          if (x.status === 304) return ok({ code: 304, body: null });
          var o = null; try { o = JSON.parse(x.responseText); } catch (e) {}
          if (x.status < 200 || x.status >= 300) {
            var m = (o && o.error && o.error.message) || ('No se pudo (error ' + x.status + '). Revisa tu internet.');
            if (x.status === 403 && /PIN/.test(m)) put('fam_t:' + activeId(), null);
            var er = new Error(m); er.code = x.status; return fail(er);
          }
          ok({ code: x.status, body: o });
        };
        x.onerror = x.ontimeout = function () { var er = new Error('No se pudo conectar. Revisa tu internet.'); er.code = 0; fail(er); };
        x.send(body ? JSON.stringify(body) : null);
      });
    });
  }

  function call(action, body) {
    body = body || {}; body.action = action;
    var first = action !== 'hello' && !get('fam_helloAt') ? hello(true) : Promise.resolve();
    return first.then(function () { return req('POST', '/v1/fam', body); }).catch(function (e) {
      if (e.code === 401 && action !== 'hello') return hello(true).then(function () { return req('POST', '/v1/fam', body); });
      throw e;
    }).then(function (r) { saveSnapshot(r.body); return r.body || {}; });
  }

  function hello(force) {
    if (!force && Date.now() - Number(get('fam_helloAt') || 0) < HELLO_EVERY) return Promise.resolve(snapshot());
    var kind = window.TVPLAT ? 'samsung' : 'lg';
    var ver = (window.Settings && Settings.version) || '';
    return req('POST', '/v1/fam', { action: 'hello', name: kind === 'lg' ? 'TV LG' : 'TV Samsung', kind: kind, app: ver }).then(function (r) {
      put('fam_helloAt', String(Date.now()));
      saveSnapshot(r.body);
      if (!activeId() && inFamily()) { var c = profiles().filter(function (p) { return p.house && !p.guest; })[0]; if (c) select(c.id); }
      return r.body;
    }, function () { return snapshot(); });
  }

  var syncing = null;
  // Lo pendiente de la TV sin perfil se manda (no se trae nada: queda en la TV)
  function sendDev() {
    var q = json('fam_q:' + DEV, []);
    if (!q.length) return Promise.resolve();
    return req('POST', '/v1/fam/state', { p: DEV, t: '', events: q }).then(function () {
      var now = json('fam_q:' + DEV, []); put('fam_q:' + DEV, JSON.stringify(now.slice(q.length)));
    });
  }
  function sync() {
    if (syncing) return syncing.then(sync);
    var pid = activeId();
    if (!pid) { syncing = sendDev().then(function () { syncing = null; }, function (e) { syncing = null; throw e; }); return syncing; }
    if (json('fam_q:' + DEV, []).length) sendDev().catch(function () {});
    var q = json('fam_q:' + pid, []), t = ticket(pid);
    var p = q.length
      ? req('POST', '/v1/fam/state', { p: pid, t: t, events: q }).then(function (r) {
        var now = json('fam_q:' + pid, []); put('fam_q:' + pid, JSON.stringify(now.slice(q.length)));
        return r.body;
      })
      : req('GET', '/v1/fam/state?p=' + pid + '&t=' + encodeURIComponent(t), null, get('fam_etag:' + pid)).then(function (r) { return r.code === 304 ? null : r.body; });
    syncing = p.then(function (s) {
      if (s && activeId() === pid && !json('fam_q:' + pid, []).length) apply(pid, s);
    }).then(function () { syncing = null; }, function (e) { syncing = null; throw e; });
    return syncing;
  }
  function apply(pid, s) {
    var cw = (s.cw || []).map(function (x) { return x.e; }).filter(function (e) { return e && e.id; });
    var list = (s.list || []).map(function (x) { return x.e; }).filter(function (e) { return e && e.id; })
      .map(function (o) { return { id: o.id, type: o.type || 'movie', title: o.title || '', year: o.year || 0, poster: o.poster || '' }; });
    // 30-12 (el usuario: «muchas veces veo títulos y no aparecen en Continuar viendo»): lo de la API ya no pisa lo de la
    // TV: gana la versión más nueva de cada título y lo que la TV tiene y la API aún no conoce se queda (salvo quitado o
    // terminado después, según cwDel de la API)
    var del = s.cwDel || {}, local = json('continueWatching@' + pid, []), sIds = {}, byId = {};
    cw.forEach(function (e) { sIds[e.id] = 1; });
    local.forEach(function (o) { if (o && o.id) byId[o.id] = o; });
    var fresh = local.filter(function (o) {
      if (!o || !o.id || sIds[o.id]) return false;
      var k = keyOf(o.type === 'series' ? 'series' : 'movie', o.id);
      return !(k && (del[k] || 0) >= (o.at || 0));
    }).sort(function (x, y) { return (y.at || 0) - (x.at || 0); });
    cw = fresh.concat(cw.map(function (e) { var l = byId[e.id]; return l && (l.at || 0) > (e.at || 0) ? l : e; }));
    if (window.Cat && Cat.cwPlace) cw = Cat.cwPlace(cw);
    var a = JSON.stringify(cw.slice(0, 30)), b = JSON.stringify(list.slice(0, 200)), changed = false;
    if (get('continueWatching@' + pid) !== a) { put('continueWatching@' + pid, a); changed = true; }
    if (get('mylist@' + pid) !== b) { put('mylist@' + pid, b); changed = true; }
    put('fam_etag:' + pid, '"fs-' + pid + '-' + (s.ver || 0) + '"');
    if (changed) fire();
  }

  // ---------- Avisos a las secciones ----------
  var listeners = [];
  function listen(f) { listeners.push(f); }
  function fire() { setTimeout(function () { listeners.forEach(function (f) { try { f(); } catch (e) {} }); }, 0); }

  function keypad() { return get('fam_keypad') === '1'; }
  function setKeypad(on) { put('fam_keypad', on ? '1' : null); }

  // ---------- Hooks que llaman las demás secciones ----------
  // Continuar viendo cambió (cw: la lista nueva). prog: el título visto ahora (vod.js)
  function cwChanged(before, after, prog) {
    var now = Date.now(), ids = {};
    after.forEach(function (o) { ids[o.id] = o; });
    if (prog) event({ t: 'prog', k: prog.k, at: now, pos: prog.pos, dur: prog.dur, done: prog.done, title: prog.title, poster: prog.poster, year: prog.year, ep: prog.ep, cw: ids[prog.id] || null });
    before.forEach(function (o) {
      var kk = keyOf(o.type, o.id); if (!kk) return;
      if (!ids[o.id] && (!prog || prog.id !== o.id)) event({ t: 'cwdel', k: kk, at: now });
      else if (ids[o.id] && !prog && !!ids[o.id].pin !== !!o.pin) event({ t: 'cwset', k: kk, cw: ids[o.id], at: now });
    });
    event({ t: 'cword', keys: after.map(function (o) { return keyOf(o.type, o.id); }).filter(Boolean), at: now });
  }

  function onOpen() {
    hello(false).then(function () {
      if (!activeId() && !inFamily()) seedDevice();
      if (activeId() || json('fam_q:' + DEV, []).length) return sync();
    }).catch(function () {});
  }

  return {
    dev: dev, snapshot: snapshot, inFamily: inFamily, familyName: familyName, profiles: profiles, avatarUrl: avatarUrl,
    activeId: activeId, active: active, ticket: ticket, sendId: sendId, DEV: DEV, suffix: suffix, k: k, needsPin: needsPin, markUnlocked: function (pid) { put('fam_unlocked', pid); },
    select: select, keyOf: keyOf, event: event, sync: sync, call: call, hello: hello, listen: listen, keypad: keypad, setKeypad: setKeypad,
    cwChanged: cwChanged, onOpen: onOpen,
    leave: function () { return call('leave').then(function () { select(null); }); }
  };
})();
