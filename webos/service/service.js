// Servicio de la app de LG (08-12). Corre EN LA TV (Node.js que trae webOS) y hace de intermediario local para En vivo,
// porque la página de la app (como cualquier navegador) no puede poner las cabeceras «Referer», «Origin» ni
// «User-Agent», ni guardar el video ya visto para volver atrás. Es lo que en Android hacen ExoPlayer y OkHttp:
//   - /f   pedido de texto con cualquier cabecera (Mega: llave y token; `page:`: la página del canal; NetMirror).
//   - /v   video y listas (HLS) pasando por aquí, con las cabeceras del canal (24 Horas, ESPN Premium, Mega, NetMirror).
//          Las listas se reescriben para que cada trozo también pase por aquí.
//   - Retroceder (como LiveRewind.kt): los trozos ya vistos del canal que suena quedan en memoria y a cada lista se le
//     agregan delante los que el servidor ya sacó (hasta 1,5 min; en pausa, desde donde se pausó, y se siguen bajando
//     los trozos nuevos mientras tanto, hasta llenar el tope de memoria).
//   - /warm precarga (como LivePreheat.kt): deja la conexión abierta y la lista principal del canal siguiente 60 s.
//   - Lista principal de NetMirror solo con el audio latino y la mejor calidad (SimMaster.kt), para «Mundo Natural».
// Solo escucha en 127.0.0.1 (nada de afuera puede usarlo). Escrito en ES5: las TV viejas traen Node 0.12.
// Consumo (REGLA 1): 0 Worker/D1. A los servidores de video, los mismos pedidos que haría el reproductor; en pausa se
// bajan antes los trozos que se verían al seguir (una sola vez cada uno).
'use strict';
var http = require('http'), https = require('https'), urlm = require('url'), zlib = require('zlib');
var Emb = require('./embsubs.js'), Tor = require('./torrent.js'), Tg = null; // tg.js se carga solo si se usa Telegram

var PORT0 = 47811;
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';
var BACK_MS = 90000;               // retroceder 1,5 min (como Android)
var HOLD_MAX_MS = 30 * 60000;      // en pausa, como mucho 30 min
var CACHE_MAX = 120 * 1024 * 1024; // tope de memoria para los trozos guardados
var MASTER_MS = 60000;             // lista principal precargada: 60 s
var IDLE_MS = 5 * 60000;           // sin pedidos 5 min: se suelta todo

var port = 0, server = null, lastUse = Date.now();
var agentHttp = new http.Agent({ keepAlive: true, maxSockets: 8 });
var agentHttps = new https.Agent({ keepAlive: true, maxSockets: 8 });
var agentHttpsLoose = new https.Agent({ keepAlive: true, maxSockets: 8, rejectUnauthorized: false });
var loose = {}; // servidores con certificado que la TV vieja no reconoce (sus certificados raíz son antiguos)

function buf(s, enc) { return typeof Buffer.alloc === 'function' ? Buffer.from(s, enc) : new Buffer(s, enc); }
function now() { return Date.now(); }

// ---------- pedidos a internet ----------
function request(u, opts, cb, depth) {
  depth = depth || 0;
  var p = urlm.parse(u), secure = p.protocol === 'https:';
  var h = {}, k;
  for (k in (opts.headers || {})) h[k] = opts.headers[k];
  var hasUa = false; for (k in h) if (k.toLowerCase() === 'user-agent') hasUa = true;
  if (!hasUa) h['User-Agent'] = UA;
  if (opts.range) h.Range = opts.range;
  if (opts.gzip) h['Accept-Encoding'] = 'gzip, deflate';
  var body = opts.body != null ? buf(opts.body, 'utf8') : null;
  if (body) h['Content-Length'] = body.length;
  var o = {
    protocol: p.protocol, hostname: p.hostname, port: p.port, path: p.path, method: opts.method || 'GET', headers: h,
    agent: secure ? (loose[p.host] ? agentHttpsLoose : agentHttps) : agentHttp
  };
  var done = false;
  var req = (secure ? https : http).request(o, function (res) {
    var loc = res.headers.location;
    if (loc && !opts.noRedirect && [301, 302, 303, 307, 308].indexOf(res.statusCode) >= 0 && depth < 6) {
      res.resume(); done = true;
      var o2 = {}; for (k in opts) o2[k] = opts[k];
      if (res.statusCode === 303) { o2.method = 'GET'; o2.body = null; }
      return request(urlm.resolve(u, loc), o2, cb, depth + 1);
    }
    done = true; cb(null, res, u);
  });
  req.setTimeout(opts.timeout || 15000, function () { req.abort(); });
  req.on('error', function (e) {
    if (done) return;
    var code = String((e && (e.code || e.message)) || '');
    // Certificado no reconocido (TV con certificados raíz viejos): se repite una vez sin revisarlo, solo para ese servidor
    if (secure && !loose[p.host] && /CERT|SELF_SIGNED|UNABLE_TO|certificate/i.test(code)) { loose[p.host] = true; return request(u, opts, cb, depth); }
    done = true; cb(e);
  });
  if (body) req.write(body);
  req.end();
  return req;
}

function readAll(res, cb) {
  var chunks = [], n = 0, stream = res, enc = String(res.headers['content-encoding'] || '').toLowerCase();
  if (enc === 'gzip') stream = res.pipe(zlib.createGunzip());
  else if (enc === 'deflate') stream = res.pipe(zlib.createInflate());
  stream.on('data', function (c) { chunks.push(c); n += c.length; });
  stream.on('end', function () { cb(null, Buffer.concat(chunks, n)); });
  stream.on('error', function (e) { cb(e); });
}

// ---------- utilidades ----------
function q(reqUrl) { return urlm.parse(reqUrl, true).query; }
function headersOf(h) {
  if (!h) return {};
  try { return JSON.parse(buf(String(h).replace(/-/g, '+').replace(/_/g, '/'), 'base64').toString('utf8')) || {}; } catch (e) { return {}; }
}
function cors(res, extra) {
  var h = {
    'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'Range, Content-Type',
    'Access-Control-Expose-Headers': 'X-Status, X-Final-Url, Content-Length, Content-Range, Accept-Ranges', 'Cache-Control': 'no-store'
  };
  for (var k in (extra || {})) h[k] = extra[k];
  return h;
}
function enc(s) { return encodeURIComponent(s); }
function proxied(abs, hq, c, ra) {
  return 'http://127.0.0.1:' + port + '/v?u=' + enc(abs) + (hq ? '&h=' + enc(hq) : '') + (c ? '&c=' + enc(c) : '') + (ra ? '&ra=1' : '');
}

// ---------- listas HLS ----------
var URI_ATTR = /URI="([^"]*)"/g;
function rewrite(text, base, hq, c, ra) {
  return text.split(/\r?\n/).map(function (l) {
    if (!l) return l;
    if (l.charAt(0) === '#') return l.indexOf('URI="') < 0 ? l : l.replace(URI_ATTR, function (m, u) { return 'URI="' + proxied(urlm.resolve(base, u), hq, c, ra) + '"'; });
    return proxied(urlm.resolve(base, l.trim()), hq, c, ra);
  }).join('\n');
}

// Solo el audio [latino] (por su nombre) y sin subtítulos, y solo la calidad más alta (SimMaster.kt)
function onlyLatino(master, latino, allQ) {
  var out = [], kept = false;
  master.replace(/\r/g, '').split('\n').forEach(function (l) {
    if (l.indexOf('#EXT-X-MEDIA:') === 0 && l.indexOf('TYPE=SUBTITLES') >= 0) return;
    if (l.indexOf('#EXT-X-MEDIA:') === 0 && l.indexOf('TYPE=AUDIO') >= 0) {
      var m = /NAME="([^"]*)"/.exec(l), name = m ? m[1] : null;
      if (kept || !latino || name !== latino) return;
      kept = true; l = l.replace('DEFAULT=NO', 'DEFAULT=YES'); if (l.indexOf('AUTOSELECT=') < 0) l += ',AUTOSELECT=YES';
    }
    if (l.indexOf('#EXT-X-STREAM-INF:') === 0) l = l.replace(/,SUBTITLES="[^"]*"/, '');
    out.push(l);
  });
  var t = kept ? out.join('\n') : master;
  return allQ ? t : bestOnly(t);
}
function bestOnly(master) {
  var lines = master.split('\n'), best = -1, bestPx = -1, bestBw = -1, i;
  for (i = 0; i < lines.length - 1; i++) {
    var l = lines[i]; if (l.indexOf('#EXT-X-STREAM-INF:') !== 0) continue;
    var r = /RESOLUTION=(\d+)x(\d+)/.exec(l), px = r ? r[1] * r[2] : 0, b = /[^-]BANDWIDTH=(\d+)/.exec(l), bw = b ? +b[1] : 0;
    if (px > bestPx || (px === bestPx && bw > bestBw)) { best = i; bestPx = px; bestBw = bw; }
  }
  if (best < 0) return master;
  var out = [];
  for (i = 0; i < lines.length; i++) { if (lines[i].indexOf('#EXT-X-STREAM-INF:') === 0 && i !== best) { i++; continue; } out.push(lines[i]); }
  return out.join('\n');
}

// ---------- retroceder (LiveRewind.kt) ----------
var LIST_TAGS = /^#(EXTM3U|EXT-X-VERSION|EXT-X-TARGETDURATION|EXT-X-MEDIA-SEQUENCE|EXT-X-DISCONTINUITY-SEQUENCE|EXT-X-PLAYLIST-TYPE|EXT-X-INDEPENDENT-SEGMENTS|EXT-X-START|EXT-X-ALLOW-CACHE|EXT-X-SERVER-CONTROL|EXT-X-PART-INF)\b/;
function parseMedia(text, base) {
  var lines = text.split(/\r?\n/), head = [], segs = [], seq0 = 0, key = null, map = null, pend = { tags: [] }, td = 6;
  for (var i = 0; i < lines.length; i++) {
    var l = lines[i].trim(); if (!l) continue;
    if (l.indexOf('#EXT-X-ENDLIST') === 0 || l.indexOf('#EXT-X-PART:') === 0 || l.indexOf('#EXT-X-BYTERANGE') === 0) return null;
    if (l.indexOf('#EXT-X-STREAM-INF') === 0) return null; // es la principal
    if (l.indexOf('#EXT-X-MEDIA-SEQUENCE:') === 0) seq0 = parseInt(l.slice(22), 10) || 0;
    if (l.indexOf('#EXT-X-TARGETDURATION:') === 0) td = parseFloat(l.slice(22)) || 6;
    if (LIST_TAGS.test(l)) { head.push(l); continue; }
    if (l.indexOf('#EXTINF:') === 0) { pend.dur = parseFloat(l.slice(8)) || 0; pend.inf = l; continue; }
    if (l.indexOf('#EXT-X-KEY:') === 0) { key = l; continue; }
    if (l.indexOf('#EXT-X-MAP:') === 0) { map = l; continue; }
    if (l === '#EXT-X-DISCONTINUITY') { pend.disc = true; continue; }
    if (l.charAt(0) === '#') { pend.tags.push(l); continue; }
    segs.push({ seq: seq0 + segs.length, dur: pend.dur || td, inf: pend.inf || ('#EXTINF:' + td + ','), uri: urlm.resolve(base, l), key: key, map: map, disc: !!pend.disc, tags: pend.tags });
    pend = { tags: [] };
  }
  return segs.length ? { head: head, segs: segs, td: td } : null;
}

var cache = {}, cacheOrder = [], cacheBytes = 0; // trozos guardados: dirección → {b, c}
var states = {};   // canal|lista → estado
var activeChan = null;

function cachePut(u, b, c, t) {
  if (cache[u] || b.length > 20 * 1024 * 1024) return;
  cache[u] = { b: b, c: c, t: t || null }; cacheOrder.push(u); cacheBytes += b.length;
  while (cacheBytes > CACHE_MAX && cacheOrder.length) { var old = cacheOrder.shift(), e = cache[old]; if (e) { cacheBytes -= e.b.length; delete cache[old]; } }
}
function cacheClear(keepChan) {
  var keep = [];
  cacheOrder.forEach(function (u) { var e = cache[u]; if (!e) return; if (keepChan && e.c === keepChan) keep.push(u); else { cacheBytes -= e.b.length; delete cache[u]; } });
  cacheOrder = keep;
}
function useChan(c) {
  if (!c || c === activeChan) return;
  activeChan = c; cacheClear(c); raLists = {}; raWhere = {};
  for (var d in chans) if (d !== c) delete chans[d];
  for (var k in states) if (states[k].c !== c) { clearTimeout(states[k].timer); delete states[k]; }
}

// Diferido por canal: cuánto atrás se está (lo pide la app) y, si está en pausa, desde cuándo (el atraso crece solo)
var chans = {}; // canal → { base (ms), pausedAt }
function delayOf(c) { var d = chans[c]; return d ? d.base + (d.pausedAt ? now() - d.pausedAt : 0) : 0; }

function merge(st, pl) {
  st.td = pl.td; st.head = pl.head;
  // Cuándo apareció cada trozo (para entregar el canal «atrasado»): los que ya estaban en la 1.ª lista se estiman
  // hacia atrás desde ahora por su duración
  var t = now(), known = st.segs[pl.segs[pl.segs.length - 1].seq];
  for (var i = pl.segs.length - 1; i >= 0; i--) {
    var sg = pl.segs[i], old = st.segs[sg.seq];
    sg.seenAt = old ? old.seenAt : (known ? t : t - Math.round((pl.segs.length - 1 - i) * sg.dur * 1000));
    st.segs[sg.seq] = sg;
  }
  st.first = pl.segs[0].seq; st.last = pl.segs[pl.segs.length - 1].seq;
  // Se olvida lo que ya no puede usarse: más viejo que el atraso + 1,5 min + un margen
  var keep = delayOf(st.c) + BACK_MS + 60000;
  for (var k in st.segs) if (t - st.segs[k].seenAt > keep && +k < st.first) delete st.segs[k];
}

// Lista entregada: los trozos guardados anteriores (contiguos, sin cortes) + los del servidor, y si el canal va
// atrasado, sin los que aparecieron después de «ahora − atraso» (el reproductor ve el vivo de hace N segundos)
function extended(st, pl) {
  var first = pl.segs[0], out = pl.segs.slice(), delay = delayOf(st.c), t = now();
  if (!first.disc) {
    var limit = BACK_MS + 10000 + 5 * st.td * 1000 + delay, total = 0, s = first.seq - 1;
    while (st.segs[s] && cache[st.segs[s].uri] && !st.segs[s + 1].disc && !st.segs[s].disc) {
      total += st.segs[s].dur * 1000; if (total > limit) break;
      out.unshift(st.segs[s]); s--;
    }
  }
  if (delay > 0) {
    var cut = out.filter(function (sg) { return sg.seenAt <= t - delay; });
    // Más atrás de lo guardado: se parte de lo más viejo que hay (3 trozos) y la ventana avanza con el tiempo
    out = cut.length >= 3 ? cut : out.slice(0, Math.min(out.length, 3));
  }
  var lines = [], lastKey = null, lastMap = null, seqDone = false;
  pl.head.forEach(function (l) {
    if (l.indexOf('#EXT-X-MEDIA-SEQUENCE:') === 0) { lines.push('#EXT-X-MEDIA-SEQUENCE:' + out[0].seq); seqDone = true; } else lines.push(l);
  });
  if (!seqDone) lines.splice(1, 0, '#EXT-X-MEDIA-SEQUENCE:' + out[0].seq);
  out.forEach(function (sg, i) {
    if (sg.disc && i > 0) lines.push('#EXT-X-DISCONTINUITY');
    if (sg.key !== lastKey) { lines.push(sg.key || '#EXT-X-KEY:METHOD=NONE'); lastKey = sg.key; }
    if (sg.map && sg.map !== lastMap) { lines.push(sg.map); lastMap = sg.map; }
    sg.tags.forEach(function (x) { lines.push(x); });
    lines.push(sg.inf); lines.push(sg.uri);
  });
  return lines.join('\n') + '\n';
}

// En pausa o atrasado: se siguen bajando los trozos nuevos (de a uno, sin apuro), como LiveRewind.keepFetching, así al
// seguir están aunque el servidor ya los haya sacado. Hasta 30 min o hasta llenar el tope de memoria
function holding(c) { var d = chans[c]; return !!d && (d.pausedAt || d.base > 0); }
function holdTick(st) {
  clearTimeout(st.timer);
  if (!holding(st.c) || states[st.key] !== st) return;
  if (delayOf(st.c) > HOLD_MAX_MS || cacheBytes > CACHE_MAX * 0.95) return;
  request(st.url, { headers: st.h, gzip: true }, function (err, res) {
    if (err) { st.timer = setTimeout(function () { holdTick(st); }, 5000); return; }
    readAll(res, function (e, b) {
      var pl = !e && res.statusCode === 200 ? parseMedia(b.toString('utf8'), st.url) : null;
      if (pl) merge(st, pl);
      var todo = pl ? pl.segs.filter(function (x) { return !cache[x.uri]; }).map(function (x) { return x.uri; }) : [];
      (function next() {
        if (!todo.length || !holding(st.c)) { st.timer = setTimeout(function () { holdTick(st); }, Math.max(1000, st.td * 1000)); return; }
        var u = todo.shift();
        request(u, { headers: st.h }, function (er, r2) {
          if (er) return next();
          readAll(r2, function (e2, b2) { if (!e2 && r2.statusCode === 200) cachePut(u, b2, st.c); next(); });
        });
      })();
    });
  });
}
function holdAll(c) {
  for (var k in states) {
    var st = states[k]; if (st.c !== c) continue;
    clearTimeout(st.timer);
    if (holding(c)) st.timer = setTimeout(function (x) { return function () { holdTick(x); }; }(st), Math.min(3000, st.td * 1000));
  }
}

// ---------- precarga (LivePreheat.kt / LiveMaster.kt) ----------
var masters = {}; // dirección → {text, final, at}
// 02-01-2027 (como LiveHead.kt de Android 1.9.604, el usuario: «que carguen prácticamente instantáneo los canales tipo Mega 2,
// Mega Tiempo y Meganoticias»): con `c` (canales mega: y page:) queda listo en memoria lo que el reproductor pide al abrir: la
// lista principal (la de mdstrm.com sirve lo mismo que su enlace: no se vuelve a pedir en cada vuelta), la lista de la calidad
// con que parte (la primera) y, con `seg`, el trozo por el que empieza un vivo (3 trozos antes del final). Si el
// reproductor pide otra cosa, se pide afuera como siempre. 0 Worker/D1
var liveLists = {}; // dirección → {text, final, at, ttl}: la lista de un canal por abrir (se entrega una vez)
// Medido: el permiso del enlace vence a los 8–17 min, pero las direcciones de su lista principal siguen sirviendo (dicen 24 h)
var MEGA_MASTER_MS = 23 * 3600000;
function masterTtl(u) { return /^https?:\/\/mdstrm\.com\/.*access_token=/i.test(u) ? MEGA_MASTER_MS : MASTER_MS; }
function warmHead(u, text, final, h, c, seg) {
  var vars = text.replace(/\r/g, '').split('\n').filter(function (l) { return l && l.charAt(0) !== '#'; });
  if (vars.length < 2 && !/mdstrm\.com/i.test(u)) { delete masters[u]; return; } // una sola calidad: puede ser una sesión que vence sola (TeleClásica)
  if (vars[0]) warmList(urlm.resolve(final, vars[0].trim()), h, c, seg);
}
function warmList(v, h, c, seg, got) {
  function use(t, f) {
    var pl = t && t.indexOf('#EXT-X-ENDLIST') < 0 ? parseMedia(t, f) : null;
    if (!pl || !pl.segs.length) return;
    var total = 0; pl.segs.forEach(function (s) { total += s.dur; });
    var before = total - 3 * pl.td, pos = 0, i, k = 0;
    for (i = 0; i < pl.segs.length; i++) { if (pos <= Math.max(0, before) + 0.0005) k = i; pos += pl.segs[i].dur; }
    function ready() { liveLists[v] = { text: t, final: f, at: now(), ttl: Math.max(1500, Math.min(24000, before * 600)) }; }
    var s = pl.segs[k].uri;
    if (!seg || cache[s] || !preStart(s)) return ready();
    getBin(s, h, null, function (b, r) {
      if (b && b.length < 6 * 1024 * 1024) { cachePut(s, b, c, r.headers['content-type']); ready(); }
      preEnd(s);
    });
  }
  if (got) use(got.text, got.final); else getText(v, h, use);
}
function warm(u, h, c, seg) {
  var m0 = masters[u];
  if (c && m0 && masterTtl(u) > MASTER_MS && now() - m0.at < masterTtl(u)) return warmHead(u, m0.text, m0.final, h, c, seg);
  request(u, { headers: h, gzip: true, timeout: 10000 }, function (err, res, final) {
    if (err) return;
    readAll(res, function (e, b) {
      if (e || res.statusCode !== 200) return;
      var t = b.toString('utf8');
      if (t.indexOf('#EXTM3U') !== 0) return;
      if (t.indexOf('#EXT-X-STREAM-INF') >= 0) {
        masters[u] = { text: t, final: final, at: now() };
        if (c) return warmHead(u, t, final, h, c, seg);
        // La calidad más alta también (deja abierta la conexión con su servidor)
        var best = bestOnly(t).split('\n').filter(function (l) { return l && l.charAt(0) !== '#'; })[0];
        if (best) request(urlm.resolve(final, best.trim()), { headers: h, timeout: 10000 }, function (er, r2) { if (!er) r2.resume(); });
      } else if (c) warmList(u, h, c, seg, { text: t, final: final });
    });
  });
}

// ---------- servidor ----------
function serveBuffer(req, res, b, type, extra) {
  var h = cors(res, extra); h['Content-Type'] = type || 'application/octet-stream'; h['Accept-Ranges'] = 'bytes';
  var range = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '');
  if (range && (range[1] || range[2])) {
    var a = range[1] ? +range[1] : Math.max(0, b.length - +range[2]), z = range[1] && range[2] ? Math.min(+range[2], b.length - 1) : b.length - 1;
    if (a >= b.length) { h['Content-Range'] = 'bytes */' + b.length; res.writeHead(416, h); return res.end(); }
    h['Content-Range'] = 'bytes ' + a + '-' + z + '/' + b.length; h['Content-Length'] = z - a + 1;
    res.writeHead(206, h); return res.end(b.slice(a, z + 1));
  }
  h['Content-Length'] = b.length; res.writeHead(200, h); res.end(b);
}

// ---------- adelanto de películas y series (como ReadAhead.kt, versión TV LG) ----------
// Con `ra=1` (películas y series HLS sin rangos, que se pueden ver de punta a punta: #EXT-X-ENDLIST) el servicio baja
// hasta 5 trozos a la vez, cada uno por su conexión (26-12, el usuario: «siguen fuentes pegándose, que ninguna se
// pegue»: antes de a UNO, y desde Chile una conexión a Vimeos da 1–2 Mb/s y Vidara demora 3–6 s en empezar cada trozo;
// medido: ninguno castiga 6–10 a la vez; el «castigo» era la conexión HTTP/2 compartida de la app de Android), hasta ~90 s por delante de lo que pide el
// reproductor, en memoria (tope 48 MB); lo ya visto se suelta. Si el reproductor pide un trozo que se está bajando,
// espera ese en vez de pedirlo otra vez. 0 pedidos nuevos: los mismos trozos que se verían, antes.
// 15-12 (REGLA 8, «atrasar y adelantar al instante, incluso lejos»): lo recién visto queda ~30 s en memoria (atrasar un
// poco sale de aquí, antes se soltaba todo lo de atrás) y un SALTO (el reproductor pide un trozo que no es el que
// seguía) corta lo que el adelanto bajaba para el punto viejo y le deja la conexión 3 s al reproductor para partir
// en el punto nuevo (antes seguía bajando el trozo viejo, peleándole el internet); después sigue desde ahí
var RA_AHEAD_S = 90, RA_MAX = 64 * 1024 * 1024, RA_BEHIND_S = 30;
var raLists = {}, raWhere = {}, inflight = {};
var RA_CONNS = 5, raJobs = [], raHoldUntil = 0, raHoldT = null, raCool = 0, raLim = RA_CONNS, raAt = 0; // raAt: cuándo terminó (o se cortó) la última del adelanto
// 29-12 (como HostGate.kt): el servidor rechazó por demasiadas conexiones: por 3 min, una menos de las que había
function raRefused() { raLim = Math.max(1, Math.min(raLim, raJobs.length) - 1); raCool = now() + 180000; }
function cacheDel(u) {
  var e = cache[u]; if (!e) return;
  cacheBytes -= e.b.length; delete cache[u];
  var i = cacheOrder.indexOf(u); if (i >= 0) cacheOrder.splice(i, 1);
}
function raBytes() { var n = 0; for (var i = 0; i < cacheOrder.length; i++) { var e = cache[cacheOrder[i]]; if (e && e.c === 'ra') n += e.b.length; } return n; }
function raRegister(listUrl, text, final, h) {
  if (text.indexOf('#EXT-X-ENDLIST') < 0 || text.indexOf('#EXT-X-BYTERANGE') >= 0) return;
  // Otra película: se suelta lo de la anterior
  for (var k in raLists) if (now() - raLists[k].used > 30000) {
    raLists[k].segs.forEach(function (sg) { delete raWhere[sg.u]; if (cache[sg.u] && cache[sg.u].c === 'ra') cacheDel(sg.u); });
    delete raLists[k];
  }
  var segs = [], d = 0;
  text.replace(/\r/g, '').split('\n').forEach(function (l) {
    if (l.indexOf('#EXTINF:') === 0) d = parseFloat(l.slice(8)) || 0;
    else if (l && l.charAt(0) !== '#') { segs.push({ u: urlm.resolve(final, l.trim()), d: d || 6 }); d = 0; }
  });
  if (!segs.length) return;
  var L = raLists[listUrl] = { segs: segs, h: h, pos: -1, used: now() };
  segs.forEach(function (sg, i) { raWhere[sg.u] = { L: L, i: i }; });
}
function raSeen(u) {
  var w = raWhere[u]; if (!w) return;
  var L = w.L, jump = L.pos >= 0 && (w.i < L.pos - 1 || w.i > L.pos + 3);
  L.pos = w.i; L.used = now(); L.seen = (L.seen || 0) + 1;
  var i, sg, back = 0, ahead = 0;
  for (i = w.i - 1; i >= 0; i--) { sg = L.segs[i]; back += sg.d; if (back > RA_BEHIND_S && cache[sg.u] && cache[sg.u].c === 'ra') cacheDel(sg.u); }
  if (jump) {
    // Lo bajado muy adelante del punto nuevo (al atrasar lejos) se suelta: deja lugar para lo que sigue
    for (i = w.i; i < L.segs.length; i++) { sg = L.segs[i]; ahead += sg.d; if (ahead > RA_AHEAD_S * 1.5 && cache[sg.u] && cache[sg.u].c === 'ra') cacheDel(sg.u); }
    raJobs.slice().forEach(function (c) {
      var cw = raWhere[c.u];
      if (cw && cw.L === L && cw.i >= w.i && cw.i <= w.i + 3) return;
      c.aborted = true; c.tries = Math.max(0, (c.tries || 1) - 1);
      try { if (c.req) c.req.abort(); } catch (e) {}
      if (c.done) c.done(null);
    });
    raHoldUntil = now() + 3000;
  }
  setTimeout(raPump, 0);
}
function raPump() {
  if (raBytes() > RA_MAX) return;
  var hold = raHoldUntil - now();
  if (hold > 0) { clearTimeout(raHoldT); raHoldT = setTimeout(raPump, hold); return; }
  var best = null, bestAhead = 1e9, bestI = -1;
  for (var k in raLists) {
    var L = raLists[k]; if (L.pos < 0 || now() - L.used > 60000) continue;
    var ahead = 0;
    for (var i = L.pos + 1; i < L.segs.length; i++) {
      var sg = L.segs[i];
      if (cache[sg.u] || inflight[sg.u]) { ahead += sg.d; if (ahead >= RA_AHEAD_S) break; continue; }
      if ((sg.tries || 0) >= 2) { ahead += sg.d; continue; } // falló 2 veces: se deja (lo pedirá el reproductor) y se sigue con el próximo
      if (ahead < bestAhead) { best = L; bestAhead = ahead; bestI = i; }
      break;
    }
  }
  if (!best) return;
  // Al partir (o si el servidor pidió calma: 403/429/503), pocos: el internet es del trozo que el reproductor necesita ya
  if (now() >= raCool) raLim = RA_CONNS;
  if (raJobs.length >= Math.min(raLim, best.seen < 3 ? 2 : RA_CONNS)) return;
  var s = best.segs[bestI]; s.tries = (s.tries || 0) + 1;
  inflight[s.u] = []; raJobs.push(s); s.aborted = false;
  var finished = false;
  function done(b) {
    if (finished) return; finished = true;
    raJobs.splice(raJobs.indexOf(s), 1); raAt = now();
    s.done = null; s.req = null;
    if (b) cachePut(s.u, b, 'ra', s.t);
    var w = inflight[s.u]; delete inflight[s.u];
    (w || []).forEach(function (f) { f(); });
    setTimeout(raPump, b || s.aborted ? 0 : 3000);
  }
  s.done = done;
  s.req = request(s.u, { headers: best.h, timeout: 30000 }, function (err, r) {
    if (err) return done(null);
    r.on('aborted', function () { done(null); });
    // Un rechazo no gasta los intentos del trozo mientras otros sí andan: se pide de nuevo
    if (r.statusCode === 403 || r.statusCode === 429 || r.statusCode === 503) { if (raJobs.length > 1) s.tries--; raRefused(); }
    s.t = r.headers['content-type']; readAll(r, function (e, b) { done(!e && r.statusCode === 200 && b && b.length ? b : null); });
  });
  setTimeout(raPump, 0); // el siguiente, por otra conexión
}


// ---------- Comienzo guardado (VideoStart.kt; LG 1.10.0, 09-12) ----------
// Al abrir la ficha, la app (Prep) pide /pre con el enlace que dejó listo: se bajan ~10 s desde donde se va a empezar
// (o desde donde quedó) y quedan en memoria; al tocar Reproducir el reproductor los recibe al instante.
//  - HLS: la lista principal (con el audio latino y la calidad de partida PRIMERO: la más alta de ≤ 2,8 Mb/s, como
//    MasterTrim.kt), la lista de esa calidad, la del audio latino si va aparte, la clave, el inicio (#EXT-X-MAP) y los
//    trozos de esos ~10 s. Como mucho 25 MB.
//  - Archivo directo (MP4/MKV): los primeros 4 MB y los últimos 2 MB (ahí suele estar el índice: moov del MP4, Cues
//    del MKV), así el reproductor no espera ni el comienzo ni el viaje al final.
// Uno a la vez (la ficha más nueva). Consumo: 0 Worker/D1; a la fuente, lo mismo que pediría el reproductor, antes.
var PRE_MAX = 25 * 1024 * 1024, PRE_MS = 10 * 60000, PRE_SEC = 10;
var preGen = 0, preLists = {}, preFiles = {}, preMasters = {};
function preDrop() {
  cacheOrder.slice().forEach(function (u) { if (cache[u] && cache[u].c === 'pre') cacheDel(u); });
  preLists = {}; preFiles = {}; preMasters = {};
}
// 30-12 (como Android 1.9.575, el usuario: «que parta lo más rápido posible, idealmente instantánea»): lo que el comienzo
// guardado está bajando queda anotado en `inflight` (como el adelanto): si el reproductor lo pide mientras tanto, lo espera
// (máx. 8 s) y lo recibe de memoria, en vez de pedirlo otra vez por otra conexión
var preWait = {};
function preStart(u) { if (inflight[u]) return false; inflight[u] = []; preWait[u] = 1; return true; }
function preEnd(u) { delete preWait[u]; var w = inflight[u]; delete inflight[u]; (w || []).forEach(function (f) { f(); }); }
function startBw(l) { var b = /[^-]BANDWIDTH=(\d+)/.exec(l); return b ? +b[1] : 0; }
// La calidad con que va a partir, primero (el reproductor de la TV parte con la primera de la lista)
function startFirst(master) {
  if (master.indexOf('#EXT-X-STREAM-INF:') < 0) return master;
  var lines = master.replace(/\r/g, '').split('\n'), vars = [], rest = [], i;
  for (i = 0; i < lines.length; i++) {
    if (lines[i].indexOf('#EXT-X-STREAM-INF:') === 0 && i + 1 < lines.length) { vars.push([lines[i], lines[i + 1]]); i++; }
    else rest.push(lines[i]);
  }
  var pick = -1, pbw = -1, low = -1, lbw = 1e12;
  vars.forEach(function (v, j) {
    var bw = startBw(v[0]), r = /RESOLUTION=\d+x(\d+)/.exec(v[0]), hgt = r ? +r[1] : 0;
    if (bw <= 2800000 && hgt <= 1080 && bw > pbw) { pick = j; pbw = bw; }
    if (bw < lbw) { low = j; lbw = bw; }
  });
  if (pick < 0) pick = low;
  if (pick <= 0) return master;
  var first = vars.splice(pick, 1)[0]; vars.unshift(first);
  var out = [], placed = false;
  rest.forEach(function (l) {
    out.push(l);
    if (!placed && (l.indexOf('#EXTM3U') === 0 || l.indexOf('#EXT-X-VERSION') === 0 || l.indexOf('#EXT-X-INDEPENDENT') === 0)) return;
    if (!placed && l.indexOf('#EXT-X-MEDIA:') !== 0 && l.indexOf('#EXT-X-SESSION') !== 0) { placed = true; out.pop(); vars.forEach(function (v) { out.push(v[0], v[1]); }); out.push(l); }
  });
  if (!placed) vars.forEach(function (v) { out.push(v[0], v[1]); });
  return out.join('\n');
}
function getText(u, h, cb) {
  request(u, { headers: h, gzip: true, timeout: 12000 }, function (err, res, final) {
    if (err) return cb(null);
    readAll(res, function (e, b) { var t = b ? b.toString('utf8') : ''; cb(!e && res.statusCode === 200 && t.indexOf('#EXTM3U') === 0 ? t : null, final); });
  });
}
function getBin(u, h, range, cb) {
  request(u, { headers: h, range: range, timeout: 30000 }, function (err, res) {
    if (err) return cb(null);
    readAll(res, function (e, b) { cb(!e && (res.statusCode === 200 || res.statusCode === 206) && b && b.length ? b : null, res); });
  });
}
function prePlaylist(gen, u, h, at, cb) {
  var mine = preStart(u);
  getText(u, h, function (t, final) {
    if (gen !== preGen || !t) { if (mine) preEnd(u); return cb(); }
    preLists[u] = { text: t, final: final, at: now() };
    if (mine) preEnd(u);
    var lines = t.replace(/\r/g, '').split('\n'), want = [], pos = 0, d = 0, i, l;
    for (i = 0; i < lines.length; i++) {
      l = lines[i];
      var key = /^#EXT-X-(KEY|MAP):.*URI="([^"]*)"/.exec(l);
      if (key && want.indexOf(urlm.resolve(final, key[2])) < 0 && !/^(skd|data):/.test(key[2])) want.push(urlm.resolve(final, key[2]));
      if (l.indexOf('#EXTINF:') === 0) d = parseFloat(l.slice(8)) || 0;
      else if (l && l.charAt(0) !== '#') {
        if (pos + d > at && pos < at + PRE_SEC) want.push(urlm.resolve(final, l.trim()));
        pos += d; d = 0;
        if (pos >= at + PRE_SEC) break;
      }
    }
    (function next() {
      if (gen !== preGen || !want.length) return cb();
      var bytes = 0; for (var k in cache) if (cache[k].c === 'pre') bytes += cache[k].b.length;
      if (bytes > PRE_MAX) return cb();
      var s = want.shift(); if (cache[s] || inflight[s]) return next();
      preStart(s);
      getBin(s, h, null, function (b, r) { if (b && gen === preGen) cachePut(s, b, 'pre', r.headers['content-type'] || 'application/octet-stream'); preEnd(s); next(); });
    })();
  });
}
function handlePre(p, res) {
  res.writeHead(204, cors(res)); res.end();
  var gen = ++preGen, u = p.u, h = headersOf(p.h), at = Math.max(0, +p.at || 0), al = p.al;
  if (!u) return;
  preDrop();
  if (p.hls === '1') {
    var mineM = preStart(u);
    getText(u, h, function (t, final) {
      if (gen !== preGen || !t) { if (mineM) preEnd(u); return; }
      if (t.indexOf('#EXT-X-STREAM-INF:') < 0) { if (mineM) preEnd(u); return prePlaylist(gen, u, h, at, function () {}); }
      // 30-12: la lista principal también queda para el reproductor (antes la volvía a pedir: un viaje más al servidor)
      preMasters[u] = { text: t, final: final, at: now() };
      if (mineM) preEnd(u);
      var m = startFirst(al ? onlyLatino(t, al, true) : t);
      var lines = m.split('\n'), vUrl = null, aUrl = null, group = null;
      for (var i = 0; i < lines.length; i++) if (lines[i].indexOf('#EXT-X-STREAM-INF:') === 0) { vUrl = urlm.resolve(final, lines[i + 1].trim()); group = (/AUDIO="([^"]*)"/.exec(lines[i]) || [])[1]; break; }
      lines.forEach(function (l) {
        if (l.indexOf('#EXT-X-MEDIA:') !== 0 || l.indexOf('TYPE=AUDIO') < 0 || aUrl) return;
        var gid = (/GROUP-ID="([^"]*)"/.exec(l) || [])[1], uri = (/URI="([^"]*)"/.exec(l) || [])[1];
        if (uri && (!group || gid === group) && (/DEFAULT=YES/.test(l) || !al)) aUrl = urlm.resolve(final, uri);
      });
      if (!vUrl) return;
      prePlaylist(gen, vUrl, h, at, function () { if (aUrl) prePlaylist(gen, aUrl, h, at, function () {}); });
    });
    return;
  }
  // Archivo directo. 31-12 (como Android 1.9.591, el usuario: «que cargue prácticamente instantáneo»): primero 1 MB del comienzo,
  // que ya sirve para partir (antes nada servía hasta tener los 4 MB, y si se tocaba Reproducir antes se pedía todo otra vez), y
  // después, a la vez, el índice del final y el resto del comienzo. Lo que está bajando se espera (inflight), no se repite
  var mineF = preStart(u);
  getBin(u, h, 'bytes=0-1048575', function (b, r) {
    var total = b && r.statusCode === 206 ? parseInt(String(r.headers['content-range'] || '').split('/').pop(), 10) : 0, f = null;
    if (gen === preGen && total > 0) f = preFiles[u] = { head: b, total: total, type: r.headers['content-type'] || 'video/mp4', at: now(), tail: null };
    if (mineF) preEnd(u);
    if (!f || total <= b.length) return;
    var ix = indexStart(b, total), ts = ix > 0 && total - ix <= 8388608 ? ix - 65536 /* el reproductor puede leer desde un poco antes */ : total - 2097152;
    ts = Math.max(ts, b.length);
    if (ix !== -1) getBin(u, h, 'bytes=' + ts + '-', function (t2, r2) { if (gen === preGen && t2 && r2.statusCode === 206 && t2.length === total - ts) f.tail = { start: ts, b: t2 }; });
    if (at <= 1 || ix === -1) {
      var from = b.length, to = Math.min(4194303, total - 1);
      if (to >= from) getBin(u, h, 'bytes=' + from + '-' + to, function (b2, r2) { if (gen === preGen && b2 && r2.statusCode === 206 && b2.length === to - from + 1) f.head = Buffer.concat([f.head, b2]); });
    }
  });
}
// Dónde está el índice de un MP4 (moov) según su comienzo: su posición si va después del video, -1 si ya está al comienzo, null = no se sabe
function indexStart(b, total) {
  var pos = 0;
  while (pos + 16 <= b.length) {
    var size = b.readUInt32BE(pos), type = b.toString('latin1', pos + 4, pos + 8);
    if (!/^[ -~]{4}$/.test(type)) return null;
    if (size === 1) size = b.readUInt32BE(pos + 8) * 4294967296 + b.readUInt32BE(pos + 12);
    if (size === 0) size = total - pos;
    if (size < 8) return null;
    if (type === 'moov') return -1;
    if (type === 'mdat') return pos + size < total ? pos + size : null;
    pos += size;
  }
  return null;
}
// Un archivo con su comienzo/final guardados: se entrega de ahí y lo que falta se pide (desde donde termina lo guardado)
function servePreFile(req, res, u, h, f) {
  var m = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range || 'bytes=0-'); if (!m) return false;
  var hd = f.head; // el comienzo puede crecer mientras se responde
  var a = +m[1], z = m[2] ? Math.min(+m[2], f.total - 1) : f.total - 1, explicit = !!req.headers.range && req.headers.range !== 'bytes=0-';
  var base = { 'Content-Type': f.type, 'Accept-Ranges': 'bytes' };
  function send(code, slice, from, to) {
    var hh = cors(res, base); hh['Content-Length'] = to - from + 1;
    if (code === 206) hh['Content-Range'] = 'bytes ' + from + '-' + to + '/' + f.total;
    res.writeHead(code, hh); return hh;
  }
  if (f.tail && a >= f.tail.start) { send(206, null, a, z); res.end(f.tail.b.slice(a - f.tail.start, z - f.tail.start + 1)); return true; }
  if (a >= hd.length) return false;
  if (z < hd.length) { send(206, null, a, z); res.end(hd.slice(a, z + 1)); return true; }
  var preq = request(u, { headers: h, range: 'bytes=' + hd.length + '-' + z, timeout: 30000 }, function (err, up) {
    if (err || up.statusCode !== 206) { if (up) up.resume(); if (!res.headersSent) { res.writeHead(502, cors(res)); } return res.end(); }
    send(explicit ? 206 : 200, null, a, z);
    var ef = embFeed(u, h, null); // desde `a`
    if (ef) { ef = Emb.feed(u, a); ef.push(hd.slice(a)); }
    res.write(hd.slice(a));
    up.on('data', function (x) { res.write(x); if (ef) ef.push(x); });
    up.on('end', function () { res.end(); });
    up.on('error', function () { res.end(); });
  });
  res.on('close', function () { if (!res.finished) try { preq.abort(); } catch (e) {} });
  return true;
}


// Subtítulos internos (embsubs.js): un lector para este pedido de un archivo de película o serie
function embFeed(u, h, up) {
  var get = function (range, cb) {
    request(u, { headers: h, range: range, timeout: 20000 }, function (err, r) {
      if (err) return cb(err);
      readAll(r, function (e, b) { cb(e, !e && (r.statusCode === 206 || r.statusCode === 200) ? b : null); });
    });
  };
  Emb.init(u, preFiles[u] ? preFiles[u].head : null, get);
  var cr = /bytes (\d+)-/.exec(String((up && up.headers['content-range']) || '')), pos = cr ? +cr[1] : 0;
  return Emb.feed(u, pos);
}

function handleV(req, res, p) {
  var u = p.u, hq = p.h || '', h = headersOf(hq), c = p.c || '', al = p.al, aq = p.aq === '1', ra = p.ra === '1';
  if (!u) { res.writeHead(400, cors(res)); return res.end(); }
  if (c) useChan(c);
  if (ra) raSeen(u);
  // Ese trozo ya lo está bajando el adelanto: se espera (máx. 35 s) en vez de pedirlo otra vez. 30-12: o el comienzo guardado
  // (lista o trozo; máx. 8 s)
  if ((ra || preWait[u]) && inflight[u] && !cache[u]) {
    var waited = false, again = function () { if (waited) return; waited = true; handleV(req, res, p); };
    inflight[u].push(again); setTimeout(again, preWait[u] ? 8000 : 35000); return;
  }
  var hit = cache[u];
  if (process.env.TVCHILE_DEBUG && !/m3u8/.test(u)) console.log('trozo', u.slice(-12), 'rango', req.headers.range || '-', hit ? 'GUARDADO' : 'afuera');
  if (hit) return serveBuffer(req, res, hit.b, hit.t || 'video/mp2t');
  var pl0 = preLists[u];
  if (pl0 && now() - pl0.at < PRE_MS && !c) { delete preLists[u]; return sendList(res, pl0.text, pl0.final, hq, c, u, h, ra); }
  var pm = preMasters[u];
  if (pm && now() - pm.at < PRE_MS && !c) { delete preMasters[u]; var tm = pm.text; if (al) tm = onlyLatino(tm, al, aq); if (aq) tm = startFirst(tm); return sendList(res, tm, pm.final, hq, c, u, h, ra); }
  var pf = preFiles[u];
  if (pf && now() - pf.at < PRE_MS && !c && servePreFile(req, res, u, h, pf)) return;
  var m = masters[u];
  if (m && now() - m.at < masterTtl(u) && !al) { if (masterTtl(u) === MASTER_MS) delete masters[u]; return sendList(res, m.text, m.final, hq, c, u, h, ra); }
  var ll = liveLists[u];
  if (ll && !al) { delete liveLists[u]; if (now() - ll.at < ll.ttl) return sendList(res, ll.text, ll.final, hq, c, u, h, ra); }
  // «bytes=0-» es el archivo entero (así lo pide el reproductor de la TV): se pide sin rango y se puede guardar
  var range = req.headers.range && !/^bytes=0-$/.test(req.headers.range) ? req.headers.range : null;
  // 12-12 (como Android 1.9.430): las LISTAS se piden comprimidas. Las de Vimeos traen 1.049 trozos con direcciones
  // largas: 384 KB cada una sin comprimir y 4 KB comprimidas (por un camino lento a su servidor tapaban el arranque)
  var asList = !range && /\.m3u8?(\?|$)/i.test(urlm.parse(u).pathname || '');
  var preq = null, asks = 0, gone = false;
  (function ask() {
  preq = request(u, { headers: h, range: range, gzip: asList }, function (err, up, final) {
    // 29-12: el trozo que el reproductor necesita YA falló o lo rechazaron (el adelanto tenía muchas conexiones): se cortan
    // las del adelanto y se pide otra vez, en vez de pasarle el error al reproductor (que se detiene)
    var no = !err && (up.statusCode === 403 || up.statusCode === 429 || up.statusCode >= 500);
    if (ra && !gone && (err || no) && asks < 2 && (err || up.statusCode >= 500 || raJobs.length || now() - raAt < 8000)) {
      asks++;
      if (up) up.resume();
      if (no) { raRefused(); raHoldUntil = now() + 3000; raJobs.slice().forEach(function (c) { c.aborted = true; c.tries = Math.max(0, (c.tries || 1) - 1); try { if (c.req) c.req.abort(); } catch (e) {} if (c.done) c.done(null); }); }
      return void setTimeout(function () { if (!gone) ask(); }, 600 * asks);
    }
    if (err) { if (!res.headersSent) { res.writeHead(502, cors(res)); } return res.end(); }
    var ct = String(up.headers['content-type'] || '');
    var isList = /mpegurl/i.test(ct) || /\.m3u8?(\?|$)/i.test(urlm.parse(final).pathname || '') ||
      (asList && /gzip|deflate/i.test(String(up.headers['content-encoding'] || ''))); // se pidió como lista y vino comprimida
    var first = null, fullBody = !range && up.statusCode === 200 && (c || ra) && !isList;
    if (isList) {
      readAll(up, function (e, b) {
        if (e) { res.writeHead(502, cors(res)); return res.end(); }
        var t = b.toString('utf8');
        if (up.statusCode !== 200 || t.indexOf('#EXTM3U') !== 0) { var hh = cors(res); hh['Content-Type'] = ct || 'text/plain'; res.writeHead(up.statusCode === 200 ? 502 : up.statusCode, hh); return res.end(b); }
        // La de Mega queda guardada: volver a abrirla (retroceder, pausar) con el permiso ya vencido daba 401
        if (masterTtl(u) > MASTER_MS && t.indexOf('#EXT-X-STREAM-INF') >= 0) masters[u] = { text: t, final: final, at: now() };
        if (al) t = onlyLatino(t, al, aq);
        if (aq) t = startFirst(t);
        sendList(res, t, final, hq, c, u, h, ra);
      });
      return;
    }
    // Trozo o archivo: se pasa tal cual (y, si es del canal que suena, se guarda para volver atrás)
    up.once('data', function (chunk) {
      first = chunk;
      // Un m3u8 sin el tipo correcto: se reconoce por su comienzo
      if (chunk.slice(0, 7).toString() === '#EXTM3U') {
        var parts = [chunk];
        up.on('data', function (x) { parts.push(x); });
        up.on('end', function () {
          var t = Buffer.concat(parts).toString('utf8'); if (al) t = onlyLatino(t, al, aq); if (aq) t = startFirst(t);
          sendList(res, t, final, hq, c, u, h, ra);
        });
        return;
      }
      var hh = cors(res);
      ['content-type', 'content-length', 'content-range', 'accept-ranges', 'last-modified'].forEach(function (k) { if (up.headers[k]) hh[k] = up.headers[k]; });
      res.writeHead(up.statusCode, hh);
      var keep = fullBody ? [chunk] : null;
      // Película o serie en un archivo (no trozos HLS ni En vivo): sus subtítulos internos se sacan al pasar
      var ef = aq && !c && up.statusCode < 300 ? embFeed(u, h, up) : null;
      res.write(chunk); if (ef) ef.push(chunk);
      up.on('data', function (x) { if (keep) keep.push(x); res.write(x); if (ef) ef.push(x); });
      up.on('end', function () { res.end(); if (keep) { cachePut(u, Buffer.concat(keep), c || 'ra', up.headers['content-type']); if (ra) setTimeout(raPump, 0); } });
    });
    up.on('end', function () { if (!first && !res.headersSent) { var hh = cors(res); hh['Content-Length'] = 0; res.writeHead(up.statusCode, hh); res.end(); } });
    up.on('error', function () { res.end(); });
  });
  })();
  // Si el reproductor corta (cambio de canal, salto), se corta también el pedido de afuera
  res.on('close', function () { gone = true; if (!res.finished) try { preq.abort(); } catch (e) {} });
}

function sendList(res, t, final, hq, c, u, h, ra) {
  if (ra) raRegister(u, t, final, h);
  var out = t;
  if (c) {
    var pl = parseMedia(t, final);
    if (pl) {
      var key = c + '|' + u, st = states[key];
      if (!st) { st = states[key] = { key: key, c: c, url: u, h: h, segs: {}, td: pl.td, timer: null }; if (holding(c)) holdAll(c); }
      st.url = u; st.h = h;
      merge(st, pl);
      out = extended(st, pl);
      if (process.env.TVCHILE_DEBUG) console.log('lista', u.slice(-30), 'atraso', delayOf(c), 'servidor', pl.segs[0].seq + '-' + pl.segs[pl.segs.length - 1].seq, 'entrega', (out.match(/MEDIA-SEQUENCE:(\d+)/) || [])[1], (out.match(/#EXTINF/g) || []).length);
    }
  }
  var hh = cors(res); hh['Content-Type'] = 'application/vnd.apple.mpegurl';
  var b = buf(rewrite(out, final, hq, c, ra), 'utf8'); hh['Content-Length'] = b.length;
  res.writeHead(200, hh); res.end(b);
}

// /pause?c=&on=1|0 (pausa) y /delay?c=&ms=N (cuánto atrás: «Volver 30 s» suma, «En vivo» = 0)
function handlePause(p, res) {
  var c = p.c;
  if (c) {
    var d = chans[c] || (chans[c] = { base: 0, pausedAt: 0 });
    if (p.on === '1') { if (!d.pausedAt) d.pausedAt = now(); }
    else if (d.pausedAt) { d.base += now() - d.pausedAt; d.pausedAt = 0; }
    holdAll(c);
  }
  res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); res.end(JSON.stringify({ delay: c ? delayOf(c) : 0 }));
}
function handleDelay(p, res) {
  var c = p.c;
  if (c) {
    var d = chans[c] || (chans[c] = { base: 0, pausedAt: 0 });
    d.base = Math.max(0, Math.min(HOLD_MAX_MS, +p.ms || 0)); d.pausedAt = 0;
    holdAll(c);
  }
  res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); res.end(JSON.stringify({ delay: c ? delayOf(c) : 0 }));
}

function handleF(req, res, p) {
  if (p.nr) return handleNoRedirect(res, p);
  var h = headersOf(p.h), bodyQ = p.b != null ? buf(String(p.b).replace(/-/g, '+').replace(/_/g, '/'), 'base64').toString('utf8') : null;
  var preq = request(p.u, { headers: h, method: p.m || (bodyQ != null ? 'POST' : 'GET'), body: bodyQ, gzip: true, timeout: +p.t || 15000 }, function (err, up, final) {
    if (err) { res.writeHead(502, cors(res, { 'X-Status': '0' })); return res.end(String(err.code || err.message || 'error')); }
    // Solo hasta encontrar algo (cortar a mitad la página, como Mega.fetchServerKey)
    var stopRe = p.stop ? new RegExp(p.stop) : null;
    if (stopRe) {
      var acc = '', ended = false, s = up;
      var e0 = String(up.headers['content-encoding'] || '').toLowerCase();
      if (e0 === 'gzip') s = up.pipe(zlib.createGunzip()); else if (e0 === 'deflate') s = up.pipe(zlib.createInflate());
      var fin = function () { if (ended) return; ended = true; try { preq.abort(); } catch (e) {} res.writeHead(200, cors(res, { 'X-Status': String(up.statusCode), 'X-Final-Url': final, 'Content-Type': 'text/plain; charset=utf-8' })); res.end(acc); };
      s.on('data', function (x) { acc += x.toString('utf8'); if (stopRe.test(acc) || acc.length > 3e6) fin(); });
      s.on('end', fin); s.on('error', fin);
      return;
    }
    readAll(up, function (e, b) {
      res.writeHead(200, cors(res, { 'X-Status': String(up.statusCode), 'X-Final-Url': final, 'Content-Type': 'text/plain; charset=utf-8' }));
      res.end(b || '');
    });
  });
}

// Un pedido SIN seguir la redirección (Nuve+, como Nuve.kt: se mira cada salto para notar el límite o el aviso). No
// se lee el cuerpo (se pide con Range 0-0): responde { status, location, headers }
function handleNoRedirect(res, p) {
  var h = headersOf(p.h);
  var preq = request(p.u, { headers: h, noRedirect: true, timeout: +p.t || 15000 }, function (err, up) {
    var out = err ? { status: 0, error: String(err.code || err.message || 'error') } : { status: up.statusCode, location: up.headers.location || null, headers: up.headers };
    if (up) { try { up.resume(); preq.abort(); } catch (e) {} }
    res.writeHead(200, cors(res, { 'X-Status': String(out.status), 'Content-Type': 'application/json' }));
    res.end(JSON.stringify(out));
  });
}

// Torrents (torrent.js): abrir los candidatos; responde cuando llegó el comienzo del archivo (o el error)
function torOpen(p, res) {
  var cands = headersOf(p.c); if (!Array.isArray(cands)) cands = [];
  cands = cands.filter(function (c) { return c && /^[0-9a-f]{40}$/.test(c.hash); });
  var answered = false;
  res.on('close', function () { answered = true; });
  if (!cands.length) { res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); return res.end('{"error":"sin torrents"}'); }
  Tor.open(cands, request, function (err, t) {
    if (answered) return; answered = true;
    res.writeHead(200, cors(res, { 'Content-Type': 'application/json' }));
    if (err) return res.end(JSON.stringify({ error: String(err.message) }));
    res.end(JSON.stringify({ ok: true, hash: t.hash, name: t.file.path, size: t.file.length,
      url: 'http://127.0.0.1:' + port + '/tor/s?h=' + t.hash + '&f=' + enc(t.file.path.split('/').pop()) }));
  });
}

// Telegram (tg.js): entrar (si hace falta) y ubicar el video. o = { channel, msg, msgs, api, session }
function tgOpen(p, res) {
  var o = headersOf(p.o), answered = false;
  res.on('close', function () { answered = true; });
  function answer(x) { if (answered) return; answered = true; res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); res.end(JSON.stringify(x)); }
  if (!o || !o.channel || !o.api) return answer({ error: 'sin datos' });
  try { if (!Tg) Tg = require('./tg.js'); } catch (e) { return answer({ error: 'Telegram: ' + e.message }); }
  // La API (aprobar el inicio de sesión y los datos de la cuenta): POST /v1/telegram
  Tg.init(request, function (body, cb) {
    var api = urlm.parse(o.api);
    request(o.api, { method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' }, timeout: 20000 }, function (err, r) {
      if (err) return cb(err);
      readAll(r, function (e, b) { var j = null; try { j = JSON.parse(String(b)); } catch (x) {} cb(r.statusCode === 200 ? null : new Error('API ' + r.statusCode), j); });
    });
  });
  var t = setTimeout(function () { answer({ error: 'Telegram no respondió a tiempo' }); }, 60000);
  try {
    Tg.open(o, o.session || null, function (err, v) {
      clearTimeout(t);
      if (err) return answer({ error: String(err.tg || err.message), notFound: !!err.notFound, session: Tg.session() });
      answer({ ok: true, size: v.size, name: v.parts[0].name, session: Tg.session(),
        url: 'http://127.0.0.1:' + port + '/tg/s?k=' + enc(v.key) + '&f=' + enc(v.parts[0].name || 'video.mkv') });
    });
  } catch (e2) { clearTimeout(t); answer({ error: String(e2.message) }); }
}

function onRequest(req, res) {
  lastUse = now();
  if (req.method === 'OPTIONS') { res.writeHead(204, cors(res)); return res.end(); }
  var u = urlm.parse(req.url, true), p = u.query;
  try {
    if (u.pathname === '/v') return handleV(req, res, p);
    if (u.pathname === '/f') return handleF(req, res, p);
    if (u.pathname === '/pre') return handlePre(p, res);
    if (u.pathname === '/tor/open') return torOpen(p, res);
    if (u.pathname === '/tg/open') return tgOpen(p, res);
    if (u.pathname === '/tg/s') { var tv = Tg && Tg.videos[p.k]; if (!tv) { res.writeHead(404, cors(res)); return res.end(); } return Tg.serve(req, res, tv, function (x) { return cors(res, x); }); }
    if (u.pathname === '/tg/stop') { if (Tg) Tg.release(); res.writeHead(204, cors(res)); return res.end(); }
    if (u.pathname === '/tor/s') { var tt = Tor.running[p.h]; if (!tt || !tt.file) { res.writeHead(404, cors(res)); return res.end(); } return Tor.serve(req, res, tt, function (x) { return cors(res, x); }); }
    if (u.pathname === '/tor/stop') { Tor.stopAll(null); res.writeHead(204, cors(res)); return res.end(); }
    if (u.pathname === '/tor/status') { var st0 = null; for (var hh0 in Tor.running) st0 = Tor.running[hh0].status(); res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); return res.end(JSON.stringify(st0 || {})); }
    if (u.pathname === '/subs') { res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); return res.end(JSON.stringify(Emb.info(p.u, p.n == null ? null : +p.n, p.v))); }
    if (u.pathname === '/warm') { if (p.u) warm(p.u, headersOf(p.h), p.c || '', p.seg === '1'); res.writeHead(204, cors(res)); return res.end(); }
    if (u.pathname === '/pause') return handlePause(p, res);
    if (u.pathname === '/delay') return handleDelay(p, res);
    if (u.pathname === '/ping') { res.writeHead(200, cors(res, { 'Content-Type': 'application/json' })); return res.end(JSON.stringify({ ok: true, port: port, cache: cacheBytes })); }
  } catch (e) { if (!res.headersSent) res.writeHead(500, cors(res)); return res.end(String(e && e.message)); }
  res.writeHead(404, cors(res)); res.end();
}

// Sin uso 5 min: se suelta la memoria (la app sigue suscrita; si se cierra, webOS apaga el servicio)
setInterval(function () {
  if (now() - lastUse > IDLE_MS) { Tor.stopAll(null); if (Tg) Tg.release(); cacheClear(null); raLists = {}; raWhere = {}; masters = {}; chans = {}; for (var k in states) { clearTimeout(states[k].timer); delete states[k]; } activeChan = null; }
  for (var m in masters) if (now() - masters[m].at > masterTtl(m)) delete masters[m];
  for (var l in liveLists) if (now() - liveLists[l].at > 24000) delete liveLists[l];
}, 60000);

function listen(cb) {
  if (server) return cb(port);
  var tryPort = PORT0;
  (function attempt() {
    var s = http.createServer(onRequest);
    s.on('error', function () { if (tryPort < PORT0 + 20) { tryPort++; attempt(); } else cb(0); });
    s.listen(tryPort, '127.0.0.1', function () { server = s; port = tryPort; cb(port); });
  })();
}

// ==== SOLO LG (inicio) ====  (19-12: lo que va entre estas dos marcas no cuenta en la huella del paquete de Samsung,
// scripts/build-wgt.mjs: cambiarlo no obliga a reinstalar las Samsung)
// ---------- webOS: método «start» (la app se suscribe: mientras siga suscrita, el servicio no se apaga) ----------
var Service = null;
try { Service = require('webos-service'); } catch (e) {}
if (Service) {
  var service = new Service('tv.chile.service');
  var subs = {};
  service.register('start', function (message) {
    listen(function (pt) {
      message.respond({ returnValue: !!pt, port: pt, subscribed: !!message.isSubscription });
      if (message.isSubscription) subs[message.uniqueToken] = message;
    });
  }, function (message) {
    delete subs[message.uniqueToken];
    // 1.11.56: la app se cerró del todo con una versión nueva lista para instalar: se instala ya
    if (updPending && !Object.keys(subs).length) runPending('cerrada');
  });

  // Renovar el modo desarrollador EN SILENCIO (1.4.1, pedido del usuario 08-12: «abrir la app Developer Mode es muy
  // invasivo, lo van a ocupar adultos mayores; que sea todo en segundo plano»). Ya NO se abre ninguna app en pantalla.
  //  1) El servicio oficial de la app Developer Mode (`com.palmdts.devmode.service/resetSession`): manda el código de
  //     sesión de la TV a LG y responde `recreated` si quedó renovado (así lo usa el proyecto lg-devmode-forever).
  //  2) Si webOS no nos deja llamarlo: se lee el código de sesión de la TV (`/var/luna/preferences/devmode_enabled`,
  //     64 letras) y se le pide a LG lo mismo que hace el botón «Extend» (`ResetDevModeSession.dev`), y después cuánto
  //     queda (`CheckDevModeSession.dev`, responde «H:M:S»).
  // Sin probar en una LG de verdad. Consumo: 1–2 pedidos a developer.lge.com como mucho 1 vez al día. 0 Worker/D1.
  var LGDEV = 'https://developer.lge.com/secure/';
  function devToken() {
    try {
      var t = String(require('fs').readFileSync('/var/luna/preferences/devmode_enabled', 'utf8')).trim();
      return /^[\x21-\x7e]{64}$/.test(t) ? t : '';
    } catch (e) { return ''; }
  }
  // «999h:12m» (servicio oficial) o «999:12:00» (LG) → minutos
  function minutesOf(s) {
    var m = /^(\d{1,4})h?:(\d{1,2})m?/.exec(String(s || '').trim());
    return m ? parseInt(m[1], 10) * 60 + parseInt(m[2], 10) : -1;
  }
  function lgCall(path, token, cb) {
    request(LGDEV + path + '?sessionToken=' + enc(token), { timeout: 15000 }, function (err, res) {
      if (err) return cb({ ok: false, errorText: String(err.code || err.message || err) });
      readAll(res, function (e2, b) {
        var j = {}; try { j = JSON.parse(String(b || '')); } catch (x) {}
        cb({ ok: j.result === 'success' && String(j.errorCode) === '200', msg: String(j.errorMsg || ''), errorText: j.result ? String(j.errorMsg || j.result) : 'HTTP ' + res.statusCode });
      });
    });
  }
  function officialRemain(cb) {
    service.call('luna://com.palmdts.devmode.service/devSessionTimeStatus', {}, function (r) {
      var pl = (r && r.payload) || {};
      cb(pl.returnValue === false ? -1 : minutesOf(pl.remainSession));
    });
  }
  function lgRemain(cb) {
    var t = devToken(); if (!t) return cb(-1);
    lgCall('CheckDevModeSession.dev', t, function (r) { cb(r.ok ? minutesOf(r.msg) : -1); });
  }
  function remain(cb) { officialRemain(function (m) { if (m >= 0) return cb(m); lgRemain(cb); }); }

  service.register('devStatus', function (message) {
    remain(function (m) { message.respond({ returnValue: m >= 0, remainMin: m }); });
  });
  service.register('devRenew', function (message) {
    var answer = function (ok, how, errorText) {
      remain(function (m) { message.respond({ returnValue: ok, how: how, remainMin: m, errorText: errorText || '' }); });
    };
    service.call('luna://com.palmdts.devmode.service/resetSession', {}, function (r) {
      var pl = (r && r.payload) || {};
      if (pl.statusCode === 'recreated' || (pl.response && pl.response.statusCode === 'recreated')) return answer(true, 'oficial');
      var t = devToken();
      if (!t) return answer(false, '', pl.errorText || 'sin código de sesión');
      lgCall('ResetDevModeSession.dev', t, function (x) { answer(x.ok, 'lg', x.ok ? '' : x.errorText); });
    });
  });

  // ---------- Actualizar la app sola (1.9.0, pedido del usuario 09-12: «que se baje automáticamente la ipk nueva y le
  // aparezca el mensaje ya para actualizar», para personas que no saben usar tecnología) ----------
  // updDownload: baja el .ipk de Pages a /tmp y comprueba tamaño y SHA-256 (el de version.json); si ya está bajado y
  // calza, no baja nada. updInstall: lo instala con el instalador de apps del modo desarrollador
  // (`com.webos.appInstallService/dev/install`, el mismo que usa Homebrew Channel). Al instalarse, webOS cierra la app
  // (y este servicio). Sin probar en una LG de verdad. Consumo: 1 descarga de ~0,7 MB de Pages por versión nueva.
  var fs = require('fs'), crypto = require('crypto');
  var UPD_FILE = '/tmp/tvchile-update.ipk', updBusy = false;
  function fileOk(path, size, sha) {
    try {
      var b = fs.readFileSync(path);
      return b.length === size && crypto.createHash('sha256').update(b).digest('hex') === sha;
    } catch (e) { return false; }
  }
  service.register('updDownload', function (message) {
    var p = message.payload || {}, url = String(p.url || ''), size = +p.size || 0, sha = String(p.sha256 || '').toLowerCase();
    if (!/^https:\/\/tvchile\.pages\.dev\//.test(url) || !size || !/^[0-9a-f]{64}$/.test(sha)) return message.respond({ returnValue: false, errorText: 'datos malos' });
    if (fileOk(UPD_FILE, size, sha)) return message.respond({ returnValue: true, path: UPD_FILE, cached: true });
    if (updBusy) return message.respond({ returnValue: false, errorText: 'ya se está bajando' });
    updBusy = true;
    request(url, { timeout: 60000 }, function (err, res) {
      if (err || res.statusCode !== 200) { updBusy = false; return message.respond({ returnValue: false, errorText: String(err ? (err.code || err.message) : 'HTTP ' + res.statusCode) }); }
      readAll(res, function (e2, b) {
        updBusy = false;
        if (e2 || !b) return message.respond({ returnValue: false, errorText: 'bajada cortada' });
        if (b.length !== size || crypto.createHash('sha256').update(b).digest('hex') !== sha) return message.respond({ returnValue: false, errorText: 'no calza (se está publicando)' });
        try { fs.writeFileSync(UPD_FILE, b); } catch (e3) { return message.respond({ returnValue: false, errorText: 'sin espacio: ' + e3.code }); }
        message.respond({ returnValue: true, path: UPD_FILE });
      });
    });
  });
  // 29-12 (reporte de una LG: «bajar: EPROTO», pegada en una versión vieja): la conexión segura de este servicio (el Node
  // de la TV) a veces no se entiende con Pages, pero el navegador de la app sí. Si updDownload falla, la app baja la
  // .ipk ella misma y la entrega aquí en pedazos (base64); al llegar el último se comprueba igual (tamaño y SHA-256)
  var updParts = null;
  service.register('updPut', function (message) {
    var p = message.payload || {}, size = +p.size || 0, sha = String(p.sha256 || '').toLowerCase(), i = +p.i || 0;
    if (!size || size > 30 * 1048576 || !/^[0-9a-f]{64}$/.test(sha)) return message.respond({ returnValue: false, errorText: 'datos malos' });
    if (i === 0) updParts = { sha: sha, list: [], n: 0 };
    if (!updParts || updParts.sha !== sha || updParts.list.length !== i) { updParts = null; return message.respond({ returnValue: false, errorText: 'pedazos fuera de orden' }); }
    var part = buf(String(p.data || ''), 'base64');
    updParts.list.push(part); updParts.n += part.length;
    if (updParts.n > size) { updParts = null; return message.respond({ returnValue: false, errorText: 'no calza' }); }
    if (!p.last) return message.respond({ returnValue: true });
    var b = Buffer.concat(updParts.list, updParts.n); updParts = null;
    if (b.length !== size || crypto.createHash('sha256').update(b).digest('hex') !== sha) return message.respond({ returnValue: false, errorText: 'no calza (se está publicando)' });
    try { fs.writeFileSync(UPD_FILE, b); } catch (e) { return message.respond({ returnValue: false, errorText: 'sin espacio: ' + e.code }); }
    message.respond({ returnValue: true, path: UPD_FILE });
  });
  // 09-12 (el usuario: «al actualizar dice "No se pudo actualizar"»): el servicio de una app del modo desarrollador NO
  // tiene permiso para llamar al instalador por su propio canal (la TV lo rechaza). Homebrew Channel, sin root, lo pide
  // con el comando del sistema `luna-send-pub -i` (canal público) y con id «testing»: se hace igual. Si ese comando no
  // existe, se prueba `luna-send` y, por último, el canal propio. La respuesta trae el error exacto (se reporta).
  function installVia(cmd, payload, cb) {
    var cp, out = '', done = false;
    var fin = function (r) { if (done) return; done = true; try { cp.kill(); } catch (e) {} cb(r); };
    try {
      cp = require('child_process').spawn(cmd, ['-i', 'luna://com.webos.appInstallService/dev/install', JSON.stringify(payload)]);
    } catch (e) { return cb({ spawnFail: true, errorText: cmd + ': ' + (e.code || e.message) }); }
    cp.on('error', function (e) { fin({ spawnFail: true, errorText: cmd + ': ' + (e.code || e.message) }); });
    cp.stdout.on('data', function (d) {
      out += String(d);
      var i;
      while ((i = out.indexOf('\n')) >= 0) {
        var line = out.slice(0, i).trim(); out = out.slice(i + 1);
        if (!line) continue;
        var pl = {}; try { pl = JSON.parse(line); } catch (e) { continue; }
        var det = pl.details || {};
        if (pl.returnValue === false) return fin({ ok: false, errorText: cmd + ': ' + (pl.errorCode || '') + ' ' + (pl.errorText || 'falló') });
        if (det.errorCode !== undefined) return fin({ ok: false, errorText: cmd + ': ' + det.errorCode + ' ' + (det.reason || '') });
        if (pl.statusValue === 30 || det.state === 'installed') return fin({ ok: true });
      }
    });
    cp.on('exit', function (code) { fin({ ok: false, errorText: cmd + ' terminó (' + code + ')' + (out ? ': ' + out.slice(0, 200) : '') }); });
  }
  function installOwn(payload, cb) {
    var sub = service.subscribe('luna://com.webos.appInstallService/dev/install', payload), done = false;
    var fin = function (r) { if (done) return; done = true; try { sub.cancel(); } catch (e) {} cb(r); };
    setTimeout(function () { fin({ ok: false, errorText: 'propio: sin respuesta en 2 min' }); }, 120000); // 19-12: nunca colgado
    sub.on('response', function (m) {
      var pl = (m && m.payload) || {}, det = pl.details || {}, st = String(det.state || pl.state || '');
      if (pl.returnValue === false || det.errorCode !== undefined || /fail|error/i.test(st)) return fin({ ok: false, errorText: 'propio: ' + (pl.errorCode || det.errorCode || '') + ' ' + (pl.errorText || det.reason || st || 'falló') });
      if (st === 'installed' || pl.statusValue === 30) fin({ ok: true });
    });
  }
  // Instala la .ipk ya bajada (probando las 3 formas de llamar al instalador); cb({ ok, errorText })
  function doInstall(size, sha, cb) {
    if (!fileOk(UPD_FILE, size, sha)) return cb({ ok: false, errorText: 'falta bajarla' });
    var payload = { id: 'testing', ipkUrl: UPD_FILE, subscribe: true }, errs = [];
    var tries = [function (c) { installVia('luna-send-pub', payload, c); }, function (c) { installVia('luna-send', payload, c); },
      function (c) { installOwn(payload, c); }];
    (function next(i) {
      if (i >= tries.length) return cb({ ok: false, errorText: errs.join(' | ').slice(0, 600) });
      tries[i](function (r) {
        if (r.ok) return cb({ ok: true });
        errs.push(r.errorText);
        next(i + 1);
      });
    })(0);
  }
  service.register('updInstall', function (message) {
    var p = message.payload || {}, answered = false;
    var reply = function (r) { if (answered) return; answered = true; message.respond(r); };
    doInstall(+p.size || 0, String(p.sha256 || '').toLowerCase(), function (r) {
      reply(r.ok ? { returnValue: true, state: 'installed' } : { returnValue: false, errorText: r.errorText });
    });
    // Si va bien, webOS cierra la app y este servicio a mitad de la instalación: la pantalla queda en «Actualizando…».
  });

  // ---------- Actualización EN SILENCIO (1.11.56, 19-12; pedido del usuario: «que todos se actualicen solos, sin
  // molestar al usuario, sin que se dé cuenta incluso», «en LG sin la aprobación») ----------
  // La app baja la versión nueva de fondo (updDownload) y, cuando queda ATRÁS (Home, otra entrada, apagar la TV o salir
  // con Atrás), avisa `updLeft`: pasados 90 s se instala sola. Si la app vuelve a la vista antes, `updBack` lo cancela.
  // Si la app se cierra del todo (se corta su suscripción a «start»), se instala al tiro. Antes de instalar se pregunta
  // a webOS qué app está al frente: si es esta (la TV se encendió y la app volvió), no se instala (queda para la
  // próxima vez que se deje). Mientras instala, una «actividad» mantiene vivo el servicio. La falla queda en
  // /tmp/tvchile-upd-err.txt y la app la reporta al volver (`updStatus`). Sin probar en una LG de verdad.
  // Consumo: 0 peticiones (la .ipk ya está bajada).
  var UPD_ERR = '/tmp/tvchile-upd-err.txt', updPending = null, updTimer = 0, updRunning = false;
  function frontApp(cb) {
    var cp, out = '', done = false;
    var fin = function (id) { if (done) return; done = true; try { cp.kill(); } catch (e) {} cb(id); };
    try { cp = require('child_process').spawn('luna-send-pub', ['-n', '1', 'luna://com.webos.applicationManager/getForegroundAppInfo', '{}']); }
    catch (e) { return cb(''); }
    cp.on('error', function () { fin(''); });
    cp.stdout.on('data', function (d) { out += String(d); var m = /"appId"\s*:\s*"([^"]*)"/.exec(out); if (m) fin(m[1]); });
    cp.on('exit', function () { fin(''); });
    setTimeout(function () { fin(''); }, 5000);
  }
  function runPending(why) {
    clearTimeout(updTimer); updTimer = 0;
    if (!updPending || updRunning) return;
    var p = updPending;
    frontApp(function (id) {
      if (!updPending || updRunning) return;
      if (id === 'tv.chile' && why !== 'cerrada') return; // la app está al frente: se espera a que se deje otra vez
      updPending = null; updRunning = true;
      var act = null;
      try { service.activityManager.create('tvchile-actualizar', function (a) { act = a; }); } catch (e) {}
      doInstall(p.size, p.sha, function (r) {
        updRunning = false;
        if (!r.ok) { try { fs.writeFileSync(UPD_ERR, JSON.stringify({ v: p.version || '', error: r.errorText, why: why })); } catch (e) {} }
        try { if (act) service.activityManager.complete(act, function () {}); } catch (e) {}
      });
    });
  }
  service.register('updLeft', function (message) {
    var p = message.payload || {}, size = +p.size || 0, sha = String(p.sha256 || '').toLowerCase();
    if (!fileOk(UPD_FILE, size, sha)) return message.respond({ returnValue: false, errorText: 'falta bajarla' });
    updPending = { size: size, sha: sha, version: String(p.version || '') };
    clearTimeout(updTimer);
    updTimer = setTimeout(function () { runPending('atrás'); }, Math.max(10000, Math.min(600000, +p.delayMs || 90000)));
    message.respond({ returnValue: true, armed: true });
  });
  service.register('updBack', function (message) {
    clearTimeout(updTimer); updTimer = 0;
    message.respond({ returnValue: true });
  });
  service.register('updStatus', function (message) {
    var e = null;
    try { e = JSON.parse(fs.readFileSync(UPD_ERR, 'utf8')); fs.unlinkSync(UPD_ERR); } catch (x) {}
    message.respond({ returnValue: true, error: e });
  });
// ==== SOLO LG (fin) ====
} else {
  // Fuera de LG: pruebas en el PC (node service.js) o Samsung (tizen/servicio.js lo carga)
  if (require.main === module) listen(function (pt) { console.log('Servicio de TV Chile en http://127.0.0.1:' + pt); });
}

module.exports = { listen: listen, startFirst: startFirst, parseMedia: parseMedia, extended: extended, onlyLatino: onlyLatino, bestOnly: bestOnly, rewrite: rewrite };
