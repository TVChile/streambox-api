// Torrents en la LG (LaMovie y Peerflix; LG 1.10.0, 09-12, pedido del usuario: «no dejes nada fuera»). Es lo que en
// Android hace libtorrent (Torrent.kt), escrito en JavaScript para el Node de la TV (ES5: las TV viejas traen Node 0.12).
//
// SIN COMPARTIR (pedido del usuario, igual que Android): la TV nunca le sube video a nadie. Cómo:
//  - no escucha conexiones de afuera (solo sale a conectarse);
//  - nunca manda «unchoke» (nadie queda desbloqueado para pedirnos piezas) ni dice qué piezas tiene (sin bitfield ni
//    have): para los demás, la TV no tiene nada;
//  - los pedidos de piezas que lleguen se ignoran; no usa «fast extension» (sin piezas «allowed fast»).
//  - En la DHT pregunta como nodo de solo lectura (`ro: 1`, BEP 43) y no contesta a nadie.
//
// Cómo arranca rápido y no se traba (como Torrent.kt):
//  - Se buscan personas en TODOS los trackers a la vez (los del magnet + los extra) y en la DHT.
//  - Del archivo se piden primero el comienzo y el final (el índice del MKV/MP4); después, una ventana que sigue a lo
//    que lee el reproductor: 24 MB urgentes (se piden a varios a la vez si se demoran) y hasta 96 MB por delante.
//  - Se prueban 2 torrents a la vez y se queda el primero que entrega el comienzo; a los 20 s sin nada, entran 2 más.
// Las piezas quedan en MEMORIA (tope 160 MB; la TV no tiene disco libre para la app): lo que ya pasó se suelta primero
// (el comienzo y el final del archivo se guardan siempre). Al salir del reproductor se borra todo y se desconecta.
'use strict';
var net = require('net'), dgram = require('dgram'), crypto = require('crypto'), urlm = require('url');

var MEM_MAX = 160 * 1024 * 1024, URGENT = 24 * 1024 * 1024, AHEAD = 96 * 1024 * 1024, EDGE = 4 * 1024 * 1024;
var BLOCK = 16384, MAX_CONNS = 45, MAX_REQ = 24, OPEN_MS = 45000;
var EXTRA_TRACKERS = [
  'udp://tracker.opentrackr.org:1337/announce', 'udp://open.demonii.com:1337/announce', 'udp://open.stealth.si:80/announce',
  'udp://tracker.torrent.eu.org:451/announce', 'udp://exodus.desync.com:6969/announce', 'udp://tracker.dler.org:6969/announce',
  'udp://open.tracker.cl:1337/announce', 'https://tracker.tamersunion.org:443/announce'
];
var DHT_BOOT = [['router.bittorrent.com', 6881], ['router.utorrent.com', 6881], ['dht.transmissionbt.com', 6881], ['dht.libtorrent.org', 25401]];
var VIDEO = /\.(mkv|mp4|m4v|avi|webm|mov|ts)$/i;

function alloc(n) { return typeof Buffer.alloc === 'function' ? Buffer.alloc(n) : new Buffer(n); }
function from(x, enc) { return typeof Buffer.from === 'function' && Buffer.from !== Uint8Array.from ? Buffer.from(x, enc) : new Buffer(x, enc); }
function now() { return Date.now(); }
var PEER_ID = from('-TC0110-' + crypto.randomBytes(6).toString('hex'), 'binary');

// ---------- bencode ----------
function bdecode(b) {
  var p = 0;
  function one() {
    var c = b[p];
    if (c === 0x69) { var e = b.indexOf(0x65, p); var n = parseInt(b.toString('binary', p + 1, e), 10); p = e + 1; return n; }
    if (c === 0x6c) { p++; var a = []; while (b[p] !== 0x65) a.push(one()); p++; return a; }
    if (c === 0x64) {
      p++; var o = {};
      while (b[p] !== 0x65) { var k = one().toString('binary'); var start = p; o[k] = one(); if (k === 'info') o._infoRaw = b.slice(start, p); }
      p++; return o;
    }
    var colon = b.indexOf(0x3a, p), len = parseInt(b.toString('binary', p, colon), 10);
    var s = b.slice(colon + 1, colon + 1 + len); p = colon + 1 + len; return s;
  }
  var v = one(); v && typeof v === 'object' && (v._end = p); return v;
}
function bencode(v) {
  if (typeof v === 'number') return from('i' + Math.floor(v) + 'e', 'binary');
  if (Buffer.isBuffer(v)) return Buffer.concat([from(v.length + ':', 'binary'), v]);
  if (typeof v === 'string') { var s = from(v, 'utf8'); return Buffer.concat([from(s.length + ':', 'binary'), s]); }
  if (Array.isArray(v)) return Buffer.concat([from('l', 'binary')].concat(v.map(bencode), [from('e', 'binary')]));
  var keys = Object.keys(v).filter(function (k) { return v[k] != null && k.charAt(0) !== '_'; }).sort(), parts = [from('d', 'binary')];
  keys.forEach(function (k) { parts.push(bencode(k), bencode(v[k])); });
  parts.push(from('e', 'binary'));
  return Buffer.concat(parts);
}
function str(x) { return Buffer.isBuffer(x) ? x.toString('utf8') : String(x == null ? '' : x); }
function compactPeers(b) { var out = []; for (var i = 0; i + 6 <= b.length; i += 6) out.push(b[i] + '.' + b[i + 1] + '.' + b[i + 2] + '.' + b[i + 3] + ':' + b.readUInt16BE(i + 4)); return out; }

// ---------- DHT (solo preguntar: get_peers) ----------
var dht = { sock: null, id: crypto.randomBytes(20), pend: {}, tid: 0, nodes: {} };
function dhtSock() {
  if (dht.sock) return dht.sock;
  var s = dht.sock = dgram.createSocket('udp4');
  s.on('error', function () { try { s.close(); } catch (e) {} dht.sock = null; });
  s.on('message', function (msg, rinfo) {
    var m; try { m = bdecode(msg); } catch (e) { return; }
    if (!m || !m.t || !Buffer.isBuffer(m.t)) return;
    var t = m.t.toString('hex'), cb = dht.pend[t]; if (!cb) return; // preguntas de otros: no se contestan
    delete dht.pend[t]; cb(m.r || null, rinfo);
  });
  try { s.bind(0); } catch (e) {}
  return s;
}
function dhtQuery(host, port, infoHash, cb) {
  var s = dhtSock(), tid = alloc(2); tid.writeUInt16BE((dht.tid = (dht.tid + 1) & 0xffff), 0);
  var key = tid.toString('hex'), done = false;
  dht.pend[key] = function (r) { if (done) return; done = true; cb(r); };
  setTimeout(function () { if (dht.pend[key]) { delete dht.pend[key]; if (!done) { done = true; cb(null); } } }, 3000);
  var q = bencode({ t: tid, y: 'q', q: 'get_peers', ro: 1, a: { id: dht.id, info_hash: infoHash } });
  try { s.send(q, 0, q.length, port, host); } catch (e) { delete dht.pend[key]; cb(null); }
}
function xorDist(a, b) { var o = alloc(20); for (var i = 0; i < 20; i++) o[i] = a[i] ^ b[i]; return o.toString('hex'); }
// Búsqueda iterativa: de los nodos más cercanos al hash, hasta 120 preguntas (8 a la vez)
function dhtLookup(t) {
  var hash = t.hashBuf, seen = {}, cand = [], asked = 0, inflight = 0;
  function add(host, port, id) {
    var k = host + ':' + port; if (seen[k]) return; seen[k] = 1;
    cand.push({ host: host, port: port, d: id ? xorDist(id, hash) : 'ff' });
  }
  DHT_BOOT.forEach(function (b) { add(b[0], b[1], null); });
  for (var k in dht.nodes) { var n = dht.nodes[k]; add(n.host, n.port, n.id); }
  function pump() {
    if (t.dead) return;
    cand.sort(function (a, b) { return a.d < b.d ? -1 : a.d > b.d ? 1 : 0; });
    while (inflight < 8 && asked < 120 && cand.length) {
      var c = cand.shift(); asked++; inflight++;
      dhtQuery(c.host, c.port, hash, function (r) {
        inflight--;
        if (r) {
          if (r.values) r.values.forEach(function (v) { if (Buffer.isBuffer(v) && v.length === 6) compactPeers(v).forEach(function (p) { t.addPeer(p); }); });
          if (Buffer.isBuffer(r.nodes)) for (var i = 0; i + 26 <= r.nodes.length; i += 26) {
            var id = r.nodes.slice(i, i + 20), host = r.nodes[i + 20] + '.' + r.nodes[i + 21] + '.' + r.nodes[i + 22] + '.' + r.nodes[i + 23], port = r.nodes.readUInt16BE(i + 24);
            add(host, port, id); if (Object.keys(dht.nodes).length < 300) dht.nodes[host + ':' + port] = { host: host, port: port, id: id };
          }
        }
        pump();
      });
    }
  }
  pump();
}

// ---------- trackers ----------
function announceUdp(t, tracker) {
  var u = urlm.parse(tracker), s = dgram.createSocket('udp4'), tid = crypto.randomBytes(4), done = false;
  function end() { if (done) return; done = true; try { s.close(); } catch (e) {} }
  s.on('error', end);
  setTimeout(end, 15000);
  s.on('message', function (m) {
    if (m.length < 8 || m.readUInt32BE(4) !== tid.readUInt32BE(0)) return;
    var action = m.readUInt32BE(0);
    if (action === 0 && m.length >= 16) {
      var cid = m.slice(8, 16); tid = crypto.randomBytes(4);
      var a = alloc(98); cid.copy(a, 0); a.writeUInt32BE(1, 8); tid.copy(a, 12); t.hashBuf.copy(a, 16); PEER_ID.copy(a, 36);
      // descargado 0, falta «mucho», subido 0, evento 2 (empezó), IP 0, clave, quiere 200, puerto 6881
      a.fill(0, 56, 64); a.writeUInt32BE(0, 64); a.writeUInt32BE(0x3fffffff, 68); a.fill(0, 72, 80);
      a.writeUInt32BE(2, 80); a.writeUInt32BE(0, 84); crypto.randomBytes(4).copy(a, 88); a.writeInt32BE(200, 92); a.writeUInt16BE(6881, 96);
      try { s.send(a, 0, a.length, +u.port || 80, u.hostname); } catch (e) { end(); }
    } else if (action === 1 && m.length >= 20) { compactPeers(m.slice(20)).forEach(function (p) { t.addPeer(p); }); end(); }
    else if (action === 3) end();
  });
  var c = alloc(16); c.writeUInt32BE(0x417, 0); c.writeUInt32BE(0x27101980, 4); c.writeUInt32BE(0, 8); tid.copy(c, 12);
  try { s.send(c, 0, c.length, +u.port || 80, u.hostname); } catch (e) { end(); }
}
function announceHttp(t, tracker, request) {
  var q = 'info_hash=' + t.hashBuf.toString('binary').split('').map(function (ch) { var x = ch.charCodeAt(0); return /[A-Za-z0-9.\-_~]/.test(ch) ? ch : '%' + (x < 16 ? '0' : '') + x.toString(16); }).join('') +
    '&peer_id=' + escape(PEER_ID.toString('binary')) + '&port=6881&uploaded=0&downloaded=0&left=1000000000&compact=1&event=started&numwant=200';
  request(tracker + (tracker.indexOf('?') >= 0 ? '&' : '?') + q, { timeout: 15000 }, function (err, res) {
    if (err) return;
    var parts = []; res.on('data', function (x) { parts.push(x); });
    res.on('end', function () {
      try {
        var r = bdecode(Buffer.concat(parts));
        if (Buffer.isBuffer(r.peers)) compactPeers(r.peers).forEach(function (p) { t.addPeer(p); });
        else if (Array.isArray(r.peers)) r.peers.forEach(function (p) { if (p.ip && p.port) t.addPeer(str(p.ip) + ':' + p.port); });
      } catch (e) {}
    });
  });
}

// ---------- un torrent ----------
function Torrent(c, request) {
  this.hash = c.hash; this.hashBuf = from(c.hash, 'hex'); this.fileIdx = c.fileIdx; this.trackers = (c.trackers || []).concat(EXTRA_TRACKERS);
  this.request = request; this.peers = {}; this.queue = []; this.conns = []; this.info = null; this.meta = null;
  this.store = {}; this.storeBytes = 0; this.pieceState = {}; this.waiters = []; this.focus = 0; this.dead = false;
  this.got = 0; this.at = now(); this.lastAnnounce = 0;
  var self = this;
  this.timer = setInterval(function () { self.tick(); }, 1000);
  this.announce();
}
Torrent.prototype.announce = function () {
  var self = this; this.lastAnnounce = now();
  this.trackers.forEach(function (tr) {
    if (/^udp:/.test(tr)) announceUdp(self, tr);
    else if (/^https?:/.test(tr)) announceHttp(self, tr, self.request);
  });
  dhtLookup(this);
};
Torrent.prototype.addPeer = function (p) {
  if (this.dead || this.peers[p] || /^0\./.test(p) || (/^127\./.test(p) && !process.env.TVCHILE_TEST)) return;
  this.peers[p] = { tries: 0 }; this.queue.push(p); this.connectMore();
};
Torrent.prototype.connectMore = function () {
  while (!this.dead && this.conns.length < MAX_CONNS && this.queue.length) new Peer(this, this.queue.shift());
};
Torrent.prototype.tick = function () {
  if (this.dead) return;
  // Pocas personas: se vuelve a preguntar (cada 2 min)
  var active = this.conns.filter(function (c) { return c.ready && !c.choked; }).length;
  if (active < 6 && now() - this.lastAnnounce > 120000) this.announce();
  // Bloques pedidos hace mucho sin llegar: se pueden pedir a otro
  var self = this;
  for (var i in this.pieceState) {
    var ps = this.pieceState[i];
    for (var b in ps.req) if (now() - ps.req[b].at > (this.isUrgent(+i) ? 4000 : 15000)) delete ps.req[b];
  }
  this.conns.forEach(function (c) { c.fill(); });
  // Las personas que no sirven (bloqueadas mucho rato) dejan lugar a otras
  if (this.queue.length) this.conns.forEach(function (c) { if (c.ready && c.choked && now() - c.since > 30000) c.destroy(); });
  this.connectMore();
};
Torrent.prototype.setInfo = function (raw) {
  var info = bdecode(raw), files = [], off = 0;
  if (info.files) info.files.forEach(function (f) { files.push({ path: f.path.map(str).join('/'), length: f.length, offset: off }); off += f.length; });
  else { files.push({ path: str(info.name), length: info.length, offset: 0 }); off = info.length; }
  this.info = { name: str(info.name), pieceLen: info['piece length'], pieces: info.pieces, total: off, files: files, count: info.pieces.length / 20 };
  // El archivo: el que dijo la fuente o el video más grande
  var idx = this.fileIdx;
  if (!(idx >= 0 && idx < files.length)) { idx = 0; files.forEach(function (f, i) { if (VIDEO.test(f.path) && f.length > files[idx].length) idx = i; }); }
  this.file = files[idx]; this.file.idx = idx;
  this.focus = this.file.offset;
  this.conns.forEach(function (c) { c.onMeta(); });
};
Torrent.prototype.pieceOf = function (abs) { return Math.floor(abs / this.info.pieceLen); };
Torrent.prototype.pieceSize = function (i) { return i === this.info.count - 1 ? this.info.total - i * this.info.pieceLen : this.info.pieceLen; };
Torrent.prototype.isUrgent = function (i) {
  if (!this.info) return false;
  var a = this.pieceOf(this.focus), z = this.pieceOf(Math.min(this.file.offset + this.file.length - 1, this.focus + URGENT));
  return i >= a && i <= z;
};
// Lo que conviene pedir ahora, en orden: comienzo y final del archivo, ventana urgente y por delante
Torrent.prototype.wanted = function () {
  var f = this.file, out = [], seen = {}, self = this, i;
  function add(a, z) { for (var k = self.pieceOf(a); k <= self.pieceOf(z); k++) if (!seen[k] && !self.store[k]) { seen[k] = 1; out.push(k); } }
  var end = f.offset + f.length - 1;
  add(f.offset, Math.min(end, f.offset + EDGE));
  add(Math.max(f.offset, end - EDGE), end);
  add(this.focus, Math.min(end, this.focus + URGENT));
  if (this.storeBytes < MEM_MAX - 8 * 1024 * 1024) add(Math.min(end, this.focus + URGENT), Math.min(end, this.focus + AHEAD));
  return out;
};
Torrent.prototype.store_ = function (i, b) {
  this.store[i] = b; this.storeBytes += b.length; this.got += b.length;
  var w = this.waiters; this.waiters = [];
  var self = this; w.forEach(function (x) { if (self.store[x.i]) x.cb(); else self.waiters.push(x); });
  // Memoria llena: se suelta lo que ya pasó (menos el comienzo y el final del archivo), después lo más lejano
  if (this.storeBytes > MEM_MAX) {
    var f = this.file, fp = this.pieceOf(this.focus), keepA = this.pieceOf(f.offset + EDGE), keepZ = this.pieceOf(f.offset + f.length - 1 - EDGE);
    var ks = Object.keys(this.store).map(Number).filter(function (k) { return k > keepA && k < keepZ; })
      .sort(function (a, b) { var da = a < fp ? 1e9 + fp - a : a - fp, db = b < fp ? 1e9 + fp - b : b - fp; return db - da; });
    while (this.storeBytes > MEM_MAX * 0.9 && ks.length) { var k = ks.shift(); if (k === fp) continue; this.storeBytes -= this.store[k].length; delete this.store[k]; }
  }
};
Torrent.prototype.gotBlock = function (i, begin, data) {
  if (this.store[i]) return;
  var ps = this.pieceState[i]; if (!ps) return;
  var b = begin / BLOCK; if (ps.have[b]) return;
  data.copy(ps.buf, begin); ps.have[b] = 1; ps.n++; delete ps.req[b];
  if (ps.n < ps.blocks) return;
  delete this.pieceState[i];
  var sha = crypto.createHash('sha1').update(ps.buf).digest();
  if (sha.toString('hex') !== this.info.pieces.slice(i * 20, i * 20 + 20).toString('hex')) return; // dañada: se vuelve a pedir
  this.store_(i, ps.buf);
};
// El siguiente bloque para esta persona (o null)
Torrent.prototype.nextBlock = function (peer) {
  var w = this.wanted();
  for (var j = 0; j < w.length; j++) {
    var i = w[j]; if (!peer.has(i)) continue;
    var ps = this.pieceState[i];
    if (!ps) { var sz = this.pieceSize(i); ps = this.pieceState[i] = { buf: alloc(sz), blocks: Math.ceil(sz / BLOCK), n: 0, have: {}, req: {} }; }
    for (var b = 0; b < ps.blocks; b++) {
      if (ps.have[b]) continue;
      var r = ps.req[b];
      // Lo urgente se pide también a un segundo si el primero se demora (2 s)
      if (!r || (this.isUrgent(i) && r.peer !== peer && now() - r.at > 2000 && !r.twice)) {
        if (r) r.twice = true; else ps.req[b] = { peer: peer, at: now() };
        var len = Math.min(BLOCK, this.pieceSize(i) - b * BLOCK);
        return { i: i, begin: b * BLOCK, len: len };
      }
    }
  }
  return null;
};
Torrent.prototype.waitPiece = function (i, cb) { if (this.store[i]) return cb(); this.waiters.push({ i: i, cb: cb }); this.conns.forEach(function (c) { c.fill(); }); };
Torrent.prototype.destroy = function () {
  this.dead = true; clearInterval(this.timer);
  this.conns.slice().forEach(function (c) { c.destroy(); });
  this.store = {}; this.pieceState = {}; this.storeBytes = 0; this.waiters = [];
};
Torrent.prototype.status = function () {
  return { peers: this.conns.filter(function (c) { return c.ready; }).length, sending: this.conns.filter(function (c) { return c.ready && !c.choked; }).length,
    known: Object.keys(this.peers).length, got: this.got, meta: !!this.info };
};

// ---------- una persona ----------
function Peer(t, addr) {
  this.t = t; this.addr = addr; this.buf = null; this.shaken = false; this.ready = false; this.choked = true; this.bits = null;
  this.out = 0; this.ext = {}; this.meta = null; this.since = now();
  var hp = addr.split(':'), self = this;
  t.conns.push(this);
  var s = this.sock = net.connect({ host: hp[0], port: +hp[1] });
  s.setTimeout(10000, function () { self.destroy(); });
  s.on('connect', function () {
    s.setTimeout(60000);
    var h = alloc(68); h[0] = 19; h.write('BitTorrent protocol', 1, 'binary'); h.fill(0, 20, 28); h[25] = 0x10; // solo «extensiones» (BEP 10)
    t.hashBuf.copy(h, 28); PEER_ID.copy(h, 48); s.write(h);
  });
  s.on('data', function (d) { self.onData(d); });
  s.on('error', function () { self.destroy(); });
  s.on('close', function () { self.destroy(); });
}
Peer.prototype.destroy = function () {
  if (this.gone) return; this.gone = true;
  try { this.sock.destroy(); } catch (e) {}
  var t = this.t, i = t.conns.indexOf(this); if (i >= 0) t.conns.splice(i, 1);
  // Sus bloques pedidos quedan libres para otro
  for (var k in t.pieceState) { var ps = t.pieceState[k]; for (var b in ps.req) if (ps.req[b].peer === this) delete ps.req[b]; }
  t.connectMore();
};
Peer.prototype.send = function (id, payload) {
  var len = 1 + (payload ? payload.length : 0), h = alloc(5); h.writeUInt32BE(len, 0); h[4] = id;
  try { this.sock.write(payload ? Buffer.concat([h, payload]) : h); } catch (e) {}
};
Peer.prototype.has = function (i) { return !!this.bits && !!(this.bits[i >> 3] & (0x80 >> (i & 7))); };
Peer.prototype.onData = function (d) {
  this.buf = this.buf ? Buffer.concat([this.buf, d]) : d;
  if (!this.shaken) {
    if (this.buf.length < 68) return;
    if (this.buf[0] !== 19 || this.buf.toString('hex', 28, 48) !== this.t.hash) return this.destroy();
    this.extOk = !!(this.buf[25] & 0x10);
    this.buf = this.buf.slice(68); this.shaken = true; this.ready = true;
    // Saludo de extensiones: solo para pedir la ficha (ut_metadata). Nada de piezas ni de «tengo»
    if (this.extOk) this.send(20, Buffer.concat([alloc(1), bencode({ m: { ut_metadata: 1 }, v: 'TV Chile' })]));
    if (this.t.info) this.onMeta();
  }
  while (this.buf && this.buf.length >= 4) {
    var len = this.buf.readUInt32BE(0);
    if (len > 2 * 1024 * 1024) return this.destroy();
    if (this.buf.length < 4 + len) return;
    var msg = this.buf.slice(4, 4 + len); this.buf = this.buf.slice(4 + len);
    if (len) this.onMsg(msg[0], msg.slice(1));
  }
};
Peer.prototype.onMeta = function () { if (!this.sentInterested) { this.sentInterested = true; this.send(2); } this.fill(); };
Peer.prototype.onMsg = function (id, p) {
  var t = this.t;
  if (id === 0) { this.choked = true; this.out = 0; this.since = now(); }
  else if (id === 1) { this.choked = false; this.fill(); }
  else if (id === 4) { if (!this.bits) this.bits = alloc(Math.ceil((t.info ? t.info.count : 1e5) / 8)); var i = p.readUInt32BE(0); if ((i >> 3) < this.bits.length) this.bits[i >> 3] |= 0x80 >> (i & 7); this.fill(); }
  else if (id === 5) { this.bits = from(p); this.fill(); }
  else if (id === 7) {
    this.out = Math.max(0, this.out - 1);
    if (t.info) t.gotBlock(p.readUInt32BE(0), p.readUInt32BE(4), p.slice(8));
    this.fill();
  }
  else if (id === 20) this.onExt(p);
  // 6 (nos piden una pieza): se ignora siempre (no se comparte)
};
Peer.prototype.onExt = function (p) {
  var t = this.t;
  if (p[0] === 0) {
    var hs; try { hs = bdecode(p.slice(1)); } catch (e) { return; }
    this.ext.meta = hs.m && hs.m.ut_metadata; this.metaSize = hs.metadata_size;
    if (!t.info && this.ext.meta && this.metaSize > 0 && this.metaSize < 16 * 1024 * 1024) this.askMeta();
    return;
  }
  if (p[0] !== 1 || t.info) return; // nuestro id local de ut_metadata es 1
  var d; try { d = bdecode(p.slice(1)); } catch (e) { return; }
  if (d.msg_type !== 1) return;
  var data = p.slice(1 + d._end);
  if (!t.meta || t.meta.size !== this.metaSize) t.meta = { size: this.metaSize, parts: {}, n: Math.ceil(this.metaSize / BLOCK) };
  t.meta.parts[d.piece] = data;
  if (Object.keys(t.meta.parts).length < t.meta.n) return this.askMeta();
  var parts = []; for (var i = 0; i < t.meta.n; i++) parts.push(t.meta.parts[i]);
  var raw = Buffer.concat(parts);
  if (crypto.createHash('sha1').update(raw).digest('hex') !== t.hash) { t.meta = null; return; }
  t.setInfo(raw);
};
Peer.prototype.askMeta = function () {
  var t = this.t, n = Math.ceil(this.metaSize / BLOCK);
  for (var i = 0; i < n; i++) if (!t.meta || !t.meta.parts[i]) { this.send(20, Buffer.concat([from([this.ext.meta]), bencode({ msg_type: 0, piece: i })])); return; }
};
Peer.prototype.fill = function () {
  var t = this.t;
  if (!t.info || this.choked || !this.ready || this.gone) return;
  while (this.out < MAX_REQ) {
    var r = t.nextBlock(this); if (!r) return;
    var p = alloc(12); p.writeUInt32BE(r.i, 0); p.writeUInt32BE(r.begin, 4); p.writeUInt32BE(r.len, 8);
    this.send(6, p); this.out++;
  }
};

// ---------- lo que usa el servicio ----------
var running = {}; // hash → Torrent
function stopAll(except) { for (var h in running) if (h !== except) { running[h].destroy(); delete running[h]; } }
// Abrir: cands = [{ hash, fileIdx, trackers }] del mejor al peor. cb(err, torrent) cuando llegó el comienzo del archivo
function open(cands, request, cb) {
  var done = false, started = 0;
  function start(n) {
    for (var k = 0; k < n && started < cands.length; k++, started++) (function (c) {
      var t = running[c.hash] || (running[c.hash] = new Torrent(c, request));
      (function waitHead() {
        if (done || t.dead) return;
        if (!t.info) return setTimeout(waitHead, 300);
        t.waitPiece(t.pieceOf(t.file.offset), function () {
          if (done) return; done = true;
          stopAll(c.hash); cb(null, t);
        });
      })();
    })(cands[started]);
  }
  start(2);
  var more = setTimeout(function () { if (!done) start(2); }, 20000);
  setTimeout(function () { if (done) return; done = true; clearTimeout(more); stopAll(null); cb(new Error('nadie lo comparte ahora')); }, OPEN_MS);
}
// Entrega el archivo con rangos, esperando cada pieza (hasta 60 s: si no llega, se corta y la app pasa a otra opción)
function serve(req, res, t, cors) {
  var f = t.file, size = f.length;
  var m = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range || ''), a = m ? +m[1] : 0, z = m && m[2] ? Math.min(+m[2], size - 1) : size - 1;
  if (a >= size) { res.writeHead(416, cors({ 'Content-Range': 'bytes */' + size })); return res.end(); }
  var type = /\.mp4$|\.m4v$/i.test(f.path) ? 'video/mp4' : /\.webm$/i.test(f.path) ? 'video/webm' : /\.ts$/i.test(f.path) ? 'video/mp2t' : 'video/x-matroska';
  var hh = cors({ 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Content-Length': z - a + 1 });
  if (m) hh['Content-Range'] = 'bytes ' + a + '-' + z + '/' + size;
  res.writeHead(m ? 206 : 200, hh);
  var pos = a, closed = false;
  res.on('close', function () { closed = true; });
  (function next() {
    if (closed || t.dead) return res.end();
    if (pos > z) return res.end();
    var abs = f.offset + pos, i = t.pieceOf(abs);
    if (abs < f.offset + f.length - EDGE) t.focus = abs; // leer el índice del final no mueve la ventana
    var timer = setTimeout(function () { closed = true; res.end(); }, 60000);
    t.waitPiece(i, function () {
      clearTimeout(timer);
      if (closed) return;
      var piece = t.store[i]; if (!piece) return next();
      var s = abs - i * t.info.pieceLen, e = Math.min(piece.length, s + (z - pos + 1));
      var chunk = piece.slice(s, e); pos += chunk.length;
      if (res.write(chunk)) next(); else res.once('drain', next);
    });
  })();
}

module.exports = { open: open, serve: serve, stopAll: stopAll, running: running, bdecode: bdecode, bencode: bencode, Torrent: Torrent };
