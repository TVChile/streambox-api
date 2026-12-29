// Subtítulos de películas y series (LG 1.5.0, 08-12), como los de PlayerActivity.kt.
// El reproductor de la TV no recibe los subtítulos de la lista (el servicio los quita: con ellos algunas TV no parten),
// así que la app los lee aparte y los dibuja ella encima del video:
// - Pistas: las que vienen DENTRO del archivo (MKV/MP4: `kind: 'emb'`, las saca el servicio, LG 1.10.0), las de la lista principal HLS (`#EXT-X-MEDIA:TYPE=SUBTITLES`, p. ej. NetMirror trae ~30) y las que traiga
//   el play (`subtitles` de los addons: VTT o SRT por dirección).
// - Una pista se baja UNA vez al elegirla (su lista de trozos VTT, de a 4 a la vez, o el archivo entero) y queda en
//   memoria mientras se ve el título. Se dibuja cada 0,1 s buscando la frase del momento (búsqueda binaria).
// - Empiezan DESACTIVADOS (pedido del usuario 28-10). Los últimos elegidos a mano se recuerdan en el equipo con las
//   mismas claves que Android (`subs` on/off, `subsLang`, `subsName`) y, en una serie, solo para esa serie
//   (`trackshow:<id>.subs`…, como el idioma por serie de la 1.9.231). Al activar sin elegir: los recordados o en español
//   (latino primero, castellano después).
// - Estilo de los subtítulos del sistema de Android por defecto: letra blanca sobre fondo negro, 5,33 % del alto.
// Consumo (REGLA 1): 0 API; a la fuente, los trozos de la pista elegida, una vez.
var Subs = (function () {
  var cache = {};       // dirección → Promise<cues>
  var cues = null, at = -1, timer = 0, box = null, video = null, active = null, my = 0;

  // ---------- pistas ----------
  function abs(base, u) { try { return new URL(u, base).toString(); } catch (e) { return u; } }
  function attr(line, k) { return (new RegExp(k + '="([^"]*)"').exec(line) || [])[1] || ''; }
  // tracks = [{ name, lang, url, headers, kind: 'hls'|'file' }]
  function list(master, masterUrl, headers, extra) {
    var out = [], seen = {}, re = /#EXT-X-MEDIA:[^\n]*TYPE=SUBTITLES[^\n]*/g, m;
    while ((m = re.exec(master || ''))) {
      var uri = attr(m[0], 'URI'); if (!uri) continue;
      var u = abs(masterUrl, uri); if (seen[u]) continue; seen[u] = 1;
      if (/FORCED=YES/i.test(m[0])) continue; // los «forzados» (solo carteles) no son una opción, como isForced
      out.push({ name: attr(m[0], 'NAME'), lang: attr(m[0], 'LANGUAGE'), url: u, headers: headers || null, kind: 'hls' });
    }
    (extra || []).forEach(function (s) {
      if (!s || !s.url || seen[s.url]) return; seen[s.url] = 1;
      out.push({ name: s.label || s.name || '', lang: s.lang || '', url: s.url, headers: headers || null, kind: 'file' });
    });
    return out;
  }

  // 3 latino, 2 español sin más datos, 1 castellano (España), 0 otro idioma (spanishScore de Android)
  function spanishScore(t) {
    var lang = String(t.lang || '').toLowerCase(), label = String(t.name || '').replace(/\[[^\]]*\]/g, ' ').toLowerCase();
    if (lang === 'und') lang = '';
    var spanish = lang ? /^(es|spa)/.test(lang) : /spanish|español|espanol|latino|castellano/.test(label);
    if (!spanish) return 0;
    if (/castilian|castellano|españa|spain|european|es-es/.test(lang + ' ' + label)) return 1;
    if (/latin|es-419|es-mx|es-la|latam/.test(lang + ' ' + label)) return 3;
    return 2;
  }
  function pref(show, k) {
    try {
      if (show) { var v = localStorage.getItem('trackshow:' + show + '.' + k); if (v != null) return v; }
      return localStorage.getItem(k);
    } catch (e) { return null; }
  }
  function savePref(show, kv) {
    try { for (var k in kv) localStorage.setItem((show ? 'trackshow:' + show + '.' : '') + k, kv[k]); } catch (e) {}
  }
  function savedScore(t, show) {
    var lang = pref(show, 'subsLang'), name = pref(show, 'subsName') || '';
    if (lang == null) return 0;
    var fl = String(t.lang || '');
    if (name && t.name === name) return 3;
    if (lang && fl.toLowerCase() === lang.toLowerCase()) return 2;
    if (lang && fl.split('-')[0].toLowerCase() === lang.split('-')[0].toLowerCase()) return 1;
    return 0;
  }
  // La que conviene: recordada > en español. any = aunque no sea en español (al activar a mano)
  function best(tracks, show, any) {
    var b = null, bs = any ? -1 : 0;
    tracks.forEach(function (t) { var s = savedScore(t, show) * 10 + spanishScore(t); if (s > bs) { bs = s; b = t; } });
    return b;
  }
  // Al abrir: solo si se dejaron activados la última vez
  function auto(tracks, show) { return pref(show, 'subs') === 'on' ? best(tracks, show, false) : null; }
  function remember(t, show) {
    if (!t) savePref(show, { subs: 'off' });
    else savePref(show, { subs: 'on', subsLang: t.lang || '', subsName: t.name || '' });
  }

  // El idioma que se dejó activado: «es», «en» o null (any: aunque estén apagados)
  function wanted(show, any) {
    if (!any && pref(show, 'subs') !== 'on') return null;
    var l = String(pref(show, 'subsLang') || '').toLowerCase();
    return /^(es|spa)/.test(l) ? 'es' : /^en/.test(l) ? 'en' : null;
  }

  // ---------- bajar y leer ----------
  function get(url, headers) {
    return Local.text(url, headers || {}, { timeout: 12000 }).then(function (r) {
      if (r.status !== 200) throw new Error('HTTP ' + r.status);
      return r;
    });
  }
  function load(t) {
    if (cache[t.url]) return cache[t.url];
    var p = get(t.url, t.headers).then(function (r) {
      if (r.text.indexOf('#EXTM3U') !== 0) return parse(r.text);
      // Lista de trozos VTT: se bajan de a 4 (hasta 800) y se juntan
      var segs = r.text.split('\n').map(function (l) { return l.trim(); }).filter(function (l) { return l && l[0] !== '#'; })
        .slice(0, 800).map(function (u) { return abs(r.url || t.url, u); });
      var out = new Array(segs.length), i = 0;
      function worker() {
        if (i >= segs.length) return Promise.resolve();
        var n = i++;
        return get(segs[n], t.headers).then(function (s) { out[n] = parse(s.text); }, function () { out[n] = []; }).then(worker);
      }
      var w = []; for (var k = 0; k < Math.min(4, segs.length); k++) w.push(worker());
      return Promise.all(w).then(function () {
        var all = []; out.forEach(function (c) { all = all.concat(c || []); });
        all.sort(function (a, b) { return a.s - b.s; });
        // Los trozos se repiten a veces en el borde: sin frases dobles
        return all.filter(function (c, j) { var p = all[j - 1]; return !p || p.s !== c.s || p.t !== c.t; });
      });
    });
    p.catch(function () { delete cache[t.url]; });
    return (cache[t.url] = p);
  }
  function secs(ts) {
    var m = /(?:(\d+):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})/.exec(ts); if (!m) return null;
    return (parseInt(m[1] || '0', 10) * 3600) + parseInt(m[2], 10) * 60 + parseInt(m[3], 10) + parseInt((m[4] + '00').slice(0, 3), 10) / 1000;
  }
  // VTT y SRT: bloques separados por una línea vacía, con «inicio --> fin»
  function parse(text) {
    var out = [], blocks = String(text || '').replace(/\r/g, '').replace(/^﻿/, '').split(/\n{2,}/);
    blocks.forEach(function (b) {
      var lines = b.split('\n'), i = 0;
      while (i < lines.length && lines[i].indexOf('-->') < 0) i++;
      if (i >= lines.length) return;
      var parts = lines[i].split('-->'), s = secs(parts[0]), e = secs(parts[1] || '');
      if (s == null || e == null) return;
      var txt = lines.slice(i + 1).join('\n').trim(); if (!txt) return;
      out.push({ s: s, e: e, t: txt });
    });
    return out;
  }
  function esc(t) { return String(t).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  // Solo cursiva y negrita; las demás marcas (<c.x>, <v>, {\an8}…) se quitan
  function html(t) {
    return esc(t.replace(/\{\\[^}]*\}/g, '').replace(/<(?!\/?[ib]>)[^>]*>/g, ''))
      .replace(/&lt;(\/?[ib])&gt;/g, '<$1>').replace(/&amp;(amp|lt|gt|nbsp);/g, function (x, k) { return k === 'nbsp' ? ' ' : '&' + k + ';'; })
      .replace(/\n/g, '<br>');
  }

  // ---------- dibujar ----------
  function find(t) {
    var lo = 0, hi = cues.length - 1, hit = [];
    while (lo <= hi) { var mid = (lo + hi) >> 1; if (cues[mid].s <= t) lo = mid + 1; else hi = mid - 1; }
    // Las que empezaron antes y siguen (puede haber dos a la vez)
    for (var i = hi; i >= 0 && i > hi - 6; i--) if (cues[i].e > t) hit.unshift(i);
    return hit;
  }
  function tick() {
    if (!cues || !video) return;
    var hit = find(video.currentTime), key;
    hit = hit.filter(function (i) { return cues[i].t; }); key = hit.join(','); // sin texto: su traducción aún no llega
    if (key === at) return; at = key;
    box.innerHTML = hit.length ? '<span>' + hit.map(function (i) { return html(cues[i].t); }).join('<br>') + '</span>' : '';
  }

  // Muestra la pista t (null = desactivados) sobre `video` en `holder`. cb(ok) al quedar lista
  function show(t, v, holder, cb) {
    my++; var me = my;
    active = t; video = v; cues = null; at = -1;
    clearInterval(timer);
    if (!box) { box = document.createElement('div'); box.id = 'vSubs'; }
    if (holder && box.parentNode !== holder) holder.appendChild(box);
    box.innerHTML = '';
    if (!t) { cb && cb(true); return; }
    // Subtítulos internos del archivo: llegan a medida que se baja el video (el servicio los saca al pasar); se
    // preguntan al servicio de la TV cada 2 s (local: 0 internet) y solo cambia algo si hay frases nuevas
    if (t.kind === 'emb') {
      var ver = 0, first = true;
      var poll = function () {
        if (me !== my) return;
        Local.embSubs(t.src, t.n, ver).then(function (r) {
          if (me !== my || !r) return;
          if (!r.same && r.cues) { ver = r.v; cues = r.cues; at = -1; tick(); }
          if (first) { first = false; cb && cb(true); }
        });
      };
      cues = []; poll();
      timer = setInterval(function () { tick(); if (Date.now() - (t.last || 0) > 2000) { t.last = Date.now(); poll(); } }, 100);
      return;
    }
    // Uno de afuera ya calzado (subsync.js): sus frases vienen listas
    if (t.cues) { cues = t.cues; timer = setInterval(tick, 100); tick(); cb && cb(true); return; }
    load(t).then(function (c) {
      if (me !== my) return;
      cues = c; timer = setInterval(tick, 100); tick();
      cb && cb(c.length > 0);
    }, function () { if (me === my) { active = null; cb && cb(false); } });
  }
  function stop() { my++; clearInterval(timer); cues = null; active = null; if (box) box.innerHTML = ''; }
  function reset() { stop(); cache = {}; }
  // Con los controles a la vista, los subtítulos suben para no quedar debajo
  function lift(on) { if (box) box.classList.toggle('up', !!on); }

  return { list: list, best: best, auto: auto, wanted: wanted, remember: remember, show: show, stop: stop, reset: reset, lift: lift,
    active: function () { return active; }, parse: parse, spanishScore: spanishScore };
})();
