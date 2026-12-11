// Telegram en la LG (Mi fuente en Telegram; LG 1.10.0, 09-12, pedido del usuario: «no dejes nada fuera»). Es lo que en
// Android hace TDLib (Telegram.kt), escrito en JavaScript para el Node de la TV (ES5: las TV viejas traen Node 0.12).
//  - MTProto 2.0 por TCP (transporte «intermedio») a los servidores de Telegram. AES-IGE sobre el AES de Node, RSA y
//    potencias grandes con `crypto.createDiffieHellman` (OpenSSL hace la cuenta: rápido aun en una TV lenta).
//  - Los mensajes se leen y se arman con el esquema de la capa 198 (tl198.txt, el mismo de la API y de /telegram).
//  - ENTRA SOLO, como Android: la TV crea su propia clave, pide un «inicio con QR» (auth.exportLoginToken) y la API lo
//    aprueba con la sesión de la casa (POST /v1/telegram approve). Si la cuenta tiene verificación en dos pasos, la
//    contraseña la entrega la API (action: app) y se comprueba con SRP. Cada TV tiene su propia sesión (una misma
//    sesión en dos lugares la anula Telegram). La sesión la guarda la app (localStorage) y la pasa al abrir.
//  - Video: el documento del mensaje del canal (channels.getMessages) se pide de a 1 MB (upload.getFile) en el
//    servidor donde vive (si es otro, la sesión se exporta allá). Un video en varias partes (`msgs`) se ve como uno.
//    Los trozos quedan en memoria (tope 48 MB) y se piden 2 por delante de lo que lee el reproductor.
// Consumo: 0 Worker/D1 salvo 1 pedido a la API para entrar (app) y 1 aprobación la primera vez de cada TV.
'use strict';
var net = require('net'), crypto = require('crypto'), fs = require('fs'), path = require('path'), zlib = require('zlib');

var LAYER = 198, CHUNK = 1048576, MEM_MAX = 48 * 1024 * 1024;
var DCS = { 1: '149.154.175.53', 2: '149.154.167.51', 3: '149.154.175.100', 4: '149.154.167.91', 5: '91.108.56.130' };
// Clave pública principal de Telegram (huella d09d1d85de64fd85), sacada de GramJS
var RSA_N = 'e8bb3305c0b52c6cf2afdf7637313489e63e05268e5badb601af417786472e5f93b85438968e20e6729a301c0afc121bf7151f834436f7fda680847a66bf64accec78ee21c0b316f0edafe2f41908da7bd1f4a5107638eeb67040ace472a14f90d9f7c2b7def99688ba3073adb5750bb02964902a359fe745d8170e36876d4fd8a5d41b2a76cbff9a13267eb9580b2d06d10357448d20d9da2191cb5d8c93982961cdfdeda629e37f1fb09a0722027696032fe61ed663db7a37f6f263d370f69db53a0dc0a1748bdaaff6209d5645485e6e001d1953255757e4b8e42813347b11da6ab500fd0ace7e6dfa3736199ccaf9397ed0745a427dcfa6cd67bcb1acff3';
var RSA_FP = 'd09d1d85de64fd85';

function alloc(n) { return typeof Buffer.alloc === 'function' ? Buffer.alloc(n) : new Buffer(n); }
function from(x, enc) { return typeof Buffer.from === 'function' && Buffer.from !== Uint8Array.from ? Buffer.from(x, enc) : new Buffer(x, enc); }
function rnd(n) { return crypto.randomBytes(n); }
function sha1(b) { return crypto.createHash('sha1').update(b).digest(); }
function sha256(b) { return crypto.createHash('sha256').update(b).digest(); }
function cat() { return Buffer.concat([].slice.call(arguments)); }
function xor(a, b) { var o = alloc(a.length); for (var i = 0; i < a.length; i++) o[i] = a[i] ^ b[i]; return o; }
function rev(b) { var o = alloc(b.length); for (var i = 0; i < b.length; i++) o[i] = b[b.length - 1 - i]; return o; }
function pad(b, n) { if (b.length >= n) return b.slice(b.length - n); return cat(alloc(n - b.length), b); }
function strip(b) { var i = 0; while (i < b.length - 1 && b[i] === 0) i++; return b.slice(i); }

// ---------- números grandes ----------
// base^exp mod m con OpenSSL (como Diffie-Hellman: la «clave privada» es el exponente). base debe estar entre 2 y m-2
function modpow(base, exp, m) {
  var dh = crypto.createDiffieHellman(strip(m));
  dh.setPrivateKey(strip(exp));
  return pad(dh.computeSecret(strip(base)), m.length);
}
// Números chicos y medianos (pq, SRP) en grupos de 16 bits, del menos al más significativo
function N(buf) { var b = strip(buf), a = []; for (var i = b.length; i > 0; i -= 2) a.push((i >= 2 ? b[i - 2] << 8 : 0) | b[i - 1]); return trim(a); }
function trim(a) { while (a.length > 1 && !a[a.length - 1]) a.pop(); return a; }
function toBuf(a, len) { var o = []; for (var i = a.length - 1; i >= 0; i--) o.push(a[i] >> 8, a[i] & 255); var b = strip(from(o)); return len ? pad(b, len) : b; }
function cmp(a, b) { if (a.length !== b.length) return a.length - b.length; for (var i = a.length - 1; i >= 0; i--) if (a[i] !== b[i]) return a[i] - b[i]; return 0; }
function add(a, b) { var o = [], c = 0; for (var i = 0; i < Math.max(a.length, b.length) || c; i++) { var s = (a[i] || 0) + (b[i] || 0) + c; o.push(s & 0xffff); c = s >> 16; } return trim(o); }
function sub(a, b) { var o = [], c = 0; for (var i = 0; i < a.length; i++) { var s = a[i] - (b[i] || 0) - c; c = s < 0 ? 1 : 0; o.push(s & 0xffff); } return trim(o); }
function mul(a, b) {
  var o = []; for (var k = 0; k < a.length + b.length; k++) o.push(0);
  for (var i = 0; i < a.length; i++) { var c = 0; for (var j = 0; j < b.length; j++) { var s = o[i + j] + a[i] * b[j] + c; o[i + j] = s % 65536; c = Math.floor(s / 65536); } o[i + b.length] += c; }
  return trim(o);
}
function shl1(a) { var o = [], c = 0; for (var i = 0; i < a.length; i++) { var s = (a[i] << 1) | c; o.push(s & 0xffff); c = s >> 16; } if (c) o.push(c); return o; }
function bitLen(a) { var t = a[a.length - 1], n = 0; while (t) { n++; t >>= 1; } return (a.length - 1) * 16 + n; }
function mod(a, m) { // división binaria: alcanza para lo que se usa (pocas veces)
  if (cmp(a, m) < 0) return a.slice();
  var r = [0];
  for (var i = bitLen(a) - 1; i >= 0; i--) { r = shl1(r); if ((a[i >> 4] >> (i & 15)) & 1) r[0] |= 1; r = trim(r); if (cmp(r, m) >= 0) r = sub(r, m); }
  return r;
}
// pq (producto de dos primos de ~32 bits): rho de Pollard con el método de Brent. Con BigInt si el Node de la TV lo
// tiene (Node 10.4+); si no, con números de 64 bits en dos mitades de 32 (más lento, pero una sola vez por servidor)
function factor(pqBuf) {
  var r = typeof BigInt === 'function' ? factorBig(pqBuf.toString('hex')) : factor64(pqBuf);
  var p = r[0], q = r[1];
  function buf(x) { var h = x.toString(16); if (h.length % 2) h = '0' + h; return from(h, 'hex'); }
  return p < q ? [buf(p), buf(q)] : [buf(q), buf(p)];
}
function factorBig(hex) {
  var B = BigInt, n = B('0x' + hex), one = B(1), zero = B(0);
  function gcdB(a, b) { while (b !== zero) { var t = a % b; a = b; b = t; } return a; }
  for (var c = B(1); c < B(64); c += one) {
    var y = B(2), m = 128, g = one, rr = 1, q = one, x, ys, k;
    while (g === one) {
      x = y; for (var i = 0; i < rr; i++) y = (y * y + c) % n;
      k = 0;
      while (k < rr && g === one) { ys = y; for (var j = 0; j < Math.min(m, rr - k); j++) { y = (y * y + c) % n; q = q * (x > y ? x - y : y - x) % n; } g = gcdB(q, n); k += m; }
      rr *= 2;
    }
    if (g === n) { do { ys = (ys * ys + c) % n; g = gcdB(x > ys ? x - ys : ys - x, n); } while (g === one); }
    if (g !== n) return [g, n / g];
  }
  throw new Error('no se pudo factorizar pq');
}
// 64 bits sin BigInt: [alto, bajo] de 32 bits cada uno
function f64(buf) { var b = pad(buf, 8); return [b.readUInt32BE(0), b.readUInt32BE(4)]; }
function lt(a, b) { return a[0] < b[0] || (a[0] === b[0] && a[1] < b[1]); }
function eq(a, b) { return a[0] === b[0] && a[1] === b[1]; }
function sub64(a, b) { var lo = a[1] - b[1], hi = a[0] - b[0]; if (lo < 0) { lo += 4294967296; hi--; } return [hi, lo]; }
function addmod(a, b, m) { // a + b mod m (a, b < m < 2^63)
  var lo = a[1] + b[1], hi = a[0] + b[0]; if (lo >= 4294967296) { lo -= 4294967296; hi++; }
  var s = [hi, lo]; return lt(s, m) ? s : sub64(s, m);
}
function mulmod(a, b, m) { // método del campesino ruso
  var r = [0, 0], x = a;
  for (var w = 1; w >= 0; w--) for (var bit = 0; bit < 32; bit++) {
    var word = w === 1 ? b[1] : b[0];
    if ((word >>> bit) & 1) r = addmod(r, x, m);
    x = addmod(x, x, m);
  }
  return r;
}
function mod64(a, m) { var r = [0, 0]; for (var i = 63; i >= 0; i--) { r = addmod(r, r, m); if (((i >= 32 ? a[0] : a[1]) >>> (i & 31)) & 1) r = addmod(r, [0, 1], m); } return r; }
function gcd64(a, b) { while (!(b[0] === 0 && b[1] === 0)) { var t = mod64(a, b); a = b; b = t; } return a; }
function factor64(pqBuf) {
  var n = f64(pqBuf), one = [0, 1];
  for (var c = 1; c < 64; c++) {
    var cc = [0, c], y = [0, 2], m = 128, g = one, rr = 1, q = one, x, ys, k;
    var f = function (v) { return addmod(mulmod(v, v, n), cc, n); };
    while (eq(g, one)) {
      x = y; for (var i = 0; i < rr; i++) y = f(y);
      k = 0;
      while (k < rr && eq(g, one)) { ys = y; for (var j = 0; j < Math.min(m, rr - k); j++) { y = f(y); q = mulmod(q, lt(y, x) ? sub64(x, y) : sub64(y, x), n); } g = gcd64(q, n); k += m; }
      rr *= 2;
    }
    if (eq(g, n)) { do { ys = f(ys); g = gcd64(lt(ys, x) ? sub64(x, ys) : sub64(ys, x), n); } while (eq(g, one)); }
    if (!eq(g, n)) {
      var p = g[0] * 4294967296 + g[1], other = 0, nn = n[0] * 4294967296 + n[1];
      // el otro factor: división exacta (p y q < 2^32: se prueba con números normales y se confirma)
      other = Math.round(nn / p);
      for (var d = -2; d <= 2; d++) { var cand = other + d; if (check(p, cand, n)) return [p, cand]; }
    }
  }
  throw new Error('no se pudo factorizar pq');
}
function check(p, q, n) { // p*q == n, en 16 bits por parte
  var a = [p & 0xffff, Math.floor(p / 65536) & 0xffff, Math.floor(p / 4294967296)], b = [q & 0xffff, Math.floor(q / 65536) & 0xffff, Math.floor(q / 4294967296)];
  var r = mul(trim(a), trim(b)), nb = N(from([n[0] >>> 24, (n[0] >>> 16) & 255, (n[0] >>> 8) & 255, n[0] & 255, n[1] >>> 24, (n[1] >>> 16) & 255, (n[1] >>> 8) & 255, n[1] & 255]));
  return cmp(r, nb) === 0;
}

// ---------- AES-IGE ----------
function ige(data, key, iv, enc) {
  var c = enc ? crypto.createCipheriv('aes-256-ecb', key, '') : crypto.createDecipheriv('aes-256-ecb', key, '');
  c.setAutoPadding(false);
  var x = iv.slice(0, 16), y = iv.slice(16, 32), out = alloc(data.length);
  for (var i = 0; i < data.length; i += 16) {
    var blk = data.slice(i, i + 16), r;
    if (enc) { r = xor(c.update(xor(blk, x)), y); x = r; y = blk; }
    else { r = xor(c.update(xor(blk, y)), x); x = blk; y = r; }
    r.copy(out, i);
  }
  return out;
}

// ---------- esquema TL ----------
var TL = null;
function loadTL() {
  if (TL) return TL;
  TL = { byId: {}, byName: {} };
  var text = fs.readFileSync(path.join(__dirname, 'tl198.txt'), 'utf8');
  text.split('\n').forEach(function (l) {
    var m = /^([\w.]+)#([0-9a-f]+)((?:\s+[^=\s]+)*)\s*=\s*([\w.<>]+);/.exec(l.trim()); if (!m) return;
    var params = [];
    m[3].trim().split(/\s+/).forEach(function (p) {
      if (!p || p.charAt(0) === '{') return;
      var i = p.indexOf(':'); if (i < 0) return;
      var name = p.slice(0, i), type = p.slice(i + 1), fl = /^(\w+)\.(\d+)\?(.+)$/.exec(type);
      params.push(fl ? { name: name, type: fl[3], flag: fl[1], bit: +fl[2] } : { name: name, type: type });
    });
    var d = { name: m[1], id: parseInt(m[2], 16) >>> 0, params: params, type: m[4] };
    TL.byId[d.id] = d; TL.byName[d.name] = d;
  });
  return TL;
}
function R(b) { this.b = b; this.p = 0; }
R.prototype.int = function () { var v = this.b.readInt32LE(this.p); this.p += 4; return v; };
R.prototype.uint = function () { var v = this.b.readUInt32LE(this.p); this.p += 4; return v; };
R.prototype.long = function () { var v = this.b.slice(this.p, this.p + 8); this.p += 8; return v; };
R.prototype.raw = function (n) { var v = this.b.slice(this.p, this.p + n); this.p += n; return v; };
R.prototype.bytes = function () {
  var l = this.b[this.p], h = 1;
  if (l === 254) { l = this.b[this.p + 1] | (this.b[this.p + 2] << 8) | (this.b[this.p + 3] << 16); h = 4; }
  var v = this.b.slice(this.p + h, this.p + h + l); this.p += h + l; this.p += (4 - (this.p % 4)) % 4; return v;
};
R.prototype.obj = function () {
  var id = this.uint();
  if (id === 0x1cb5c415) { var n = this.int(), a = []; for (var i = 0; i < n; i++) a.push(this.obj()); return a; }
  if (id === 0x3072cfa1) return new R(zlib.gunzipSync(this.bytes())).obj();
  if (id === 0x997275b5) return true; if (id === 0xbc799737) return false;
  var d = loadTL().byId[id]; if (!d) throw new Error('TL: no conozco ' + id.toString(16));
  return this.fields(d);
};
R.prototype.fields = function (d) {
  var o = { _: d.name }, self = this;
  d.params.forEach(function (p) {
    if (p.flag && !((o[p.flag] >>> p.bit) & 1)) return;
    o[p.name] = self.val(p.type);
  });
  return o;
};
R.prototype.val = function (t) {
  if (t === '#' || t === 'int') return this.int();
  if (t === 'long') return this.long();
  if (t === 'int128') return this.raw(16);
  if (t === 'int256') return this.raw(32);
  if (t === 'double') return this.b.readDoubleLE((this.p += 8) - 8);
  if (t === 'string' || t === 'bytes') return this.bytes();
  if (t === 'true') return true;
  if (t === 'Bool') return this.uint() === 0x997275b5;
  var vm = /^([Vv])ector<(.+)>$/.exec(t);
  if (vm) {
    if (vm[1] === 'V') this.uint();
    var n = this.int(), a = [];
    for (var i = 0; i < n; i++) a.push(this.val(vm[2]));
    return a;
  }
  if (/^[a-z]/.test(t.split('.').pop()) && loadTL().byName[t]) return this.fields(loadTL().byName[t]); // tipo desnudo
  return this.obj();
};
function W() { this.parts = []; }
W.prototype.int = function (v) { var b = alloc(4); b.writeInt32LE(v | 0, 0); this.parts.push(b); return this; };
W.prototype.uint = function (v) { var b = alloc(4); b.writeUInt32LE(v >>> 0, 0); this.parts.push(b); return this; };
W.prototype.raw = function (b) { this.parts.push(b); return this; };
W.prototype.bytes = function (b) {
  b = Buffer.isBuffer(b) ? b : from(String(b), 'utf8');
  var h = b.length < 254 ? from([b.length]) : from([254, b.length & 255, (b.length >> 8) & 255, (b.length >> 16) & 255]);
  var all = h.length + b.length; this.parts.push(h, b, alloc((4 - (all % 4)) % 4)); return this;
};
W.prototype.done = function () { return Buffer.concat(this.parts); };
// Arma un objeto/función: name y sus campos (los flags se calculan solos)
function build(name, o, w) {
  var d = loadTL().byName[name]; if (!d) throw new Error('TL: falta ' + name);
  w = w || new W(); w.uint(d.id); fields(d, o || {}, w); return w;
}
function fields(d, o, w) {
  var flags = {};
  d.params.forEach(function (p) { if (p.flag && o[p.name] != null && o[p.name] !== false) flags[p.flag] = (flags[p.flag] || 0) | (1 << p.bit); });
  d.params.forEach(function (p) {
    if (p.type === '#') return w.uint(flags[p.name] || 0);
    if (p.flag && (o[p.name] == null || o[p.name] === false)) return;
    val(p.type, o[p.name], w);
  });
}
function val(t, v, w) {
  if (t === 'int') return w.int(v || 0);
  if (t === 'long') return w.raw(Buffer.isBuffer(v) ? v : longBuf(v || 0));
  if (t === 'int128' || t === 'int256') return w.raw(v);
  if (t === 'string' || t === 'bytes') return w.bytes(v || '');
  if (t === 'true') return;
  if (t === 'Bool') return w.uint(v ? 0x997275b5 : 0xbc799737);
  if (t === 'double') { var d = alloc(8); d.writeDoubleLE(v, 0); return w.raw(d); }
  var vm = /^([Vv])ector<(.+)>$/.exec(t);
  if (vm) { if (vm[1] === 'V') w.uint(0x1cb5c415); w.int(v.length); v.forEach(function (x) { val(vm[2], x, w); }); return; }
  if (t === '!X' || Buffer.isBuffer(v)) return w.raw(v);
  return build(v._, v, w);
}
function longBuf(n) { var b = alloc(8); b.writeUInt32LE(n % 4294967296, 0); b.writeUInt32LE(Math.floor(n / 4294967296), 4); return b; }
function longStr(b) { var lo = b.readUInt32LE(0), hi = b.readUInt32LE(4); return String(hi * 4294967296 + lo); } // ids de canal (< 2^53)

// ---------- conexión con un servidor ----------
function Conn(dc, key) {
  this.dc = dc; this.key = key || null; this.salt = alloc(8); this.session = rnd(8); this.seq = 0; this.lastId = 0;
  this.pend = {}; this.acks = []; this.buf = alloc(0); this.closed = false; this.raw = null; this.initDone = false;
}
Conn.prototype.open = function (cb) {
  var self = this, s = this.sock = net.connect({ host: DCS[this.dc], port: 443 });
  s.setTimeout(30000, function () { self.close(new Error('Telegram: no responde')); });
  s.on('connect', function () { s.write(from([0xee, 0xee, 0xee, 0xee])); cb(); });
  s.on('data', function (d) { self.onData(d); });
  s.on('error', function (e) { self.close(e); });
  s.on('close', function () { self.close(new Error('Telegram: conexión cerrada')); });
};
Conn.prototype.close = function (err) {
  if (this.closed) return; this.closed = true;
  try { this.sock.destroy(); } catch (e) {}
  var p = this.pend; this.pend = {}; for (var k in p) p[k].cb(err || new Error('cerrada'));
  if (this.raw) { var r = this.raw; this.raw = null; r(err || new Error('cerrada')); }
  if (this.onClose) this.onClose();
};
// 11-12 (probado contra Telegram): el número va en dos mitades (segundos y fracción). Antes se sumaba en un solo número
// de JavaScript, que no alcanza a guardar 64 bits exactos: dos mensajes seguidos salían con el MISMO número (el «+4» se
// perdía) y Telegram rechazaba el primer envío con varios mensajes («mensaje rechazado 64»): la LG nunca entraba
Conn.prototype.msgId = function () {
  var t = Date.now() / 1000 + (this.timeOff || 0), hi = Math.floor(t), lo = (Math.floor((t - hi) * 4294967296) & ~3) >>> 0;
  var last = this.lastId || [0, 0];
  if (hi < last[0] || (hi === last[0] && lo <= last[1])) { hi = last[0]; lo = last[1] + 4; if (lo >= 4294967296) { hi++; lo = 0; } }
  this.lastId = [hi, lo];
  var b = alloc(8); b.writeUInt32LE(lo, 0); b.writeUInt32LE(hi, 4); return b;
};
Conn.prototype.send = function (payload) { var h = alloc(4); h.writeUInt32LE(payload.length, 0); this.sock.write(cat(h, payload)); };
Conn.prototype.onData = function (d) {
  this.buf = cat(this.buf, d);
  while (this.buf.length >= 4) {
    var len = this.buf.readUInt32LE(0); if (this.buf.length < 4 + len) return;
    var pkt = this.buf.slice(4, 4 + len); this.buf = this.buf.slice(4 + len);
    if (pkt.length === 4) { this.close(new Error('Telegram: error ' + pkt.readInt32LE(0))); return; }
    try { this.onPacket(pkt); } catch (e) { this.close(e); return; }
  }
};
// Sin cifrar (solo para crear la clave)
Conn.prototype.plain = function (body, cb) {
  this.raw = cb;
  this.send(cat(alloc(8), this.msgId(), (function () { var b = alloc(4); b.writeUInt32LE(body.length, 0); return b; })(), body));
};
Conn.prototype.keyParts = function (msgKey, x) {
  var k = this.key, a = sha256(cat(msgKey, k.slice(x, x + 36))), b = sha256(cat(k.slice(40 + x, 76 + x), msgKey));
  return { key: cat(a.slice(0, 8), b.slice(8, 24), a.slice(24, 32)), iv: cat(b.slice(0, 8), a.slice(8, 24), b.slice(24, 32)) };
};
Conn.prototype.onPacket = function (pkt) {
  if (pkt.readUInt32LE(0) === 0 && pkt.readUInt32LE(4) === 0) {
    var r = this.raw; this.raw = null; if (r) r(null, new R(pkt.slice(20, 20 + pkt.readUInt32LE(16))).obj()); return;
  }
  var mk = pkt.slice(8, 24), kp = this.keyParts(mk, 8), pl = ige(pkt.slice(24), kp.key, kp.iv, false);
  var len = pl.readUInt32LE(28);
  this.handle(pl.slice(16, 24), new R(pl.slice(32, 32 + len)));
};
Conn.prototype.handle = function (msgIdB, r) {
  var id = r.uint(), self = this;
  if (id === 0x73f1f8dc) { var n = r.int(); for (var i = 0; i < n; i++) { var mid = r.raw(8); r.int(); var l = r.int(); this.handle(mid, new R(r.raw(l))); } return; }
  this.acks.push(msgIdB);
  if (id === 0xf35c6d01) {
    var req = r.raw(8).toString('hex'), p = this.pend[req]; delete this.pend[req];
    var t = r.b.readUInt32LE(r.p);
    if (t === 0x2144ca19) { r.uint(); var code = r.int(), msg = r.bytes().toString(); if (p) { var e = new Error(msg); e.code = code; e.tg = msg; p.cb(e); } return; }
    var out; try { out = t === 0x96a18d5 ? this.uploadFile(r) : r.obj(); } catch (e2) { if (p) p.cb(e2); return; }
    if (p) p.cb(null, out); return;
  }
  if (id === 0xedab447b) { // sal del servidor nueva: se repite el pedido
    var bad = r.raw(8).toString('hex'); r.int(); r.int(); this.salt = r.raw(8);
    var pp = this.pend[bad]; if (pp) { delete this.pend[bad]; this.call(pp.body, pp.cb, true); } return;
  }
  if (id === 0xa7eff811) {
    var bad2 = r.raw(8).toString('hex'); r.int(); var ec = r.int(), p2 = this.pend[bad2];
    if (p2 && (ec === 16 || ec === 17)) { this.timeOff = (msgIdB.readUInt32LE(4) - Date.now() / 1000); delete this.pend[bad2]; this.call(p2.body, p2.cb, true); }
    else if (p2) { delete this.pend[bad2]; p2.cb(new Error('Telegram: mensaje rechazado ' + ec)); }
    return;
  }
  if (id === 0x9ec20908) { r.raw(8); r.raw(8); this.salt = r.raw(8); return; }
  // lo demás (avisos, actualizaciones): no interesa
};
// upload.file leído a mano (sin copiar el esquema de storage.FileType): tipo, mtime, bytes
Conn.prototype.uploadFile = function (r) { r.uint(); r.uint(); r.int(); return { _: 'upload.file', bytes: r.bytes() }; };
Conn.prototype.call = function (body, cb, again) {
  if (this.closed) return cb(new Error('cerrada'));
  // Primer pedido de esta conexión: con la capa y los datos del equipo
  if (!this.initDone && !again) {
    this.initDone = true;
    body = build('invokeWithLayer', { layer: LAYER, query: build('initConnection', {
      api_id: this.apiId || 0, device_model: 'LG webOS TV', system_version: 'webOS', app_version: '1.10.0',
      system_lang_code: 'es', lang_pack: '', lang_code: 'es', query: body }).done() }).done();
  }
  // 11-12 (probado contra Telegram: «mensaje rechazado 64» = contenedor no válido): dentro del contenedor los números
  // de mensaje van en orden creciente y el del contenedor es el mayor; antes el «recibido» llevaba un número mayor que
  // el pedido que iba después y Telegram rechazaba el envío (la LG nunca pudo entrar a Telegram)
  var acks = this.acks.length ? this.acks.splice(0) : null, aid = acks ? this.msgId() : null;
  var ackSeq = this.seq * 2, reqMid = this.msgId(), reqSeq = this.seq * 2 + 1; this.seq++; // y la secuencia, también en orden
  var inner = body, outMid = reqMid, outSeq = reqSeq;
  if (acks) { // los «recibidos» van en el mismo envío (contenedor)
    var ack = build('msgs_ack', { msg_ids: acks }).done();
    inner = new W().uint(0x73f1f8dc).int(2).raw(aid).int(ackSeq).int(ack.length).raw(ack)
      .raw(reqMid).int(reqSeq).int(body.length).raw(body).done();
    outMid = this.msgId(); outSeq = this.seq * 2;
  }
  var head = new W().raw(this.salt).raw(this.session).raw(outMid).int(outSeq).int(inner.length).raw(inner).done();
  var padLen = 12 + ((16 - ((head.length + 12) % 16)) % 16), plain = cat(head, rnd(padLen));
  var mk = sha256(cat(this.key.slice(88, 120), plain)).slice(8, 24), kp = this.keyParts(mk, 0);
  this.pend[reqMid.toString('hex')] = { body: body, cb: cb };
  this.send(cat(sha1(this.key).slice(12, 20), mk, ige(plain, kp.key, kp.iv, true)));
};
Conn.prototype.invoke = function (name, o, cb) { this.call(build(name, o).done(), cb); };

// ---------- crear la clave con un servidor ----------
Conn.prototype.createKey = function (cb) {
  var self = this, nonce = rnd(16), newNonce = rnd(32);
  this.plain(build('req_pq_multi', { nonce: nonce }).done(), function (err, res) {
    if (err) return cb(err);
    var fps = res.server_public_key_fingerprints.map(function (f) { return rev(f).toString('hex'); });
    if (fps.indexOf(RSA_FP) < 0) return cb(new Error('Telegram: clave del servidor desconocida'));
    var pq = factor(res.pq), sn = res.server_nonce;
    var inner = build('p_q_inner_data_dc', { pq: res.pq, p: pq[0], q: pq[1], nonce: nonce, server_nonce: sn, new_nonce: newNonce, dc: self.dc }).done();
    var nMod = from(RSA_N, 'hex'), enc;
    for (var tries = 0; tries < 20; tries++) { // RSA_PAD (MTProto 2.0)
      var data = cat(inner, rnd(192 - inner.length)), tmp = rnd(32);
      var hashed = cat(rev(data), sha256(cat(tmp, data)));
      var aesEnc = ige(hashed, tmp, alloc(32), true), kx = cat(xor(tmp, sha256(aesEnc)), aesEnc);
      if (cmp(N(kx), N(nMod)) < 0) { enc = modpow(kx, from([1, 0, 1]), nMod); break; }
    }
    self.plain(build('req_DH_params', { nonce: nonce, server_nonce: sn, p: pq[0], q: pq[1], public_key_fingerprint: rev(from(RSA_FP, 'hex')), encrypted_data: enc }).done(), function (err2, dh) {
      if (err2) return cb(err2);
      if (dh._ !== 'server_DH_params_ok') return cb(new Error('Telegram: sin parámetros DH'));
      var tk = cat(sha1(cat(newNonce, sn)), sha1(cat(sn, newNonce)).slice(0, 12));
      var tiv = cat(sha1(cat(sn, newNonce)).slice(12, 20), sha1(cat(newNonce, newNonce)), newNonce.slice(0, 4));
      var ans = ige(dh.encrypted_answer, tk, tiv, false), inn = new R(ans.slice(20)).obj();
      var p = inn.dh_prime, g = from([inn.g]), b = rnd(256);
      var gb = modpow(g, b, p), key = modpow(inn.g_a, b, p);
      self.timeOff = inn.server_time - Date.now() / 1000;
      var cd = build('client_DH_inner_data', { nonce: nonce, server_nonce: sn, retry_id: alloc(8), g_b: gb }).done();
      var wh = cat(sha1(cd), cd); wh = cat(wh, rnd((16 - (wh.length % 16)) % 16));
      self.plain(build('set_client_DH_params', { nonce: nonce, server_nonce: sn, encrypted_data: ige(wh, tk, tiv, true) }).done(), function (err3, ok) {
        if (err3) return cb(err3);
        if (ok._ !== 'dh_gen_ok') return cb(new Error('Telegram: ' + ok._));
        self.key = key; self.salt = xor(newNonce.slice(0, 8), sn.slice(0, 8));
        cb(null);
      });
    });
  });
};

// ---------- la sesión de esta TV ----------
var S = { main: 2, keys: {}, authed: {}, chans: {} }; // keys/authed por servidor; chans: canal → access_hash
var conns = {}, cfg = null, request = null, apiPost = null, busy = null;
function session() { var o = { main: S.main, keys: {}, authed: S.authed, chans: S.chans }; for (var k in S.keys) o.keys[k] = S.keys[k].toString('hex'); return o; }
function loadSession(o) {
  if (!o || !o.keys || S.authed[S.main]) return;
  S.main = o.main || 2; S.authed = o.authed || {}; S.chans = o.chans || {}; S.keys = {};
  for (var k in o.keys) S.keys[k] = from(o.keys[k], 'hex');
}
function conn(dc, cb) {
  var c = conns[dc];
  if (c && !c.closed) return c.ready ? cb(null, c) : c.waiting.push(cb);
  c = conns[dc] = new Conn(dc, S.keys[dc]); c.waiting = [cb]; c.apiId = cfg ? cfg.apiId : 0;
  c.onClose = function () { if (conns[dc] === c) delete conns[dc]; };
  function done(err) { var w = c.waiting; c.waiting = []; if (!err) c.ready = true; w.forEach(function (f) { f(err, err ? null : c); }); }
  c.open(function () {
    if (c.key) return done(null);
    c.createKey(function (err) { if (!err) { S.keys[dc] = c.key; delete S.authed[dc]; } done(err); });
  });
}
function call(dc, name, o, cb) { conn(dc, function (err, c) { if (err) return cb(err); c.invoke(name, o, cb); }); }

// SRP de la verificación en dos pasos (como Telegram lo explica en core.telegram.org/api/srp)
function srp(pw, password) {
  var algo = pw.current_algo, p = algo.p, g = from([algo.g]), gPad = pad(g, 256), B = pw.srp_B;
  function H(x) { return sha256(x); }
  function SH(d, s) { return H(cat(s, d, s)); }
  var ph1 = SH(SH(from(password, 'utf8'), algo.salt1), algo.salt2);
  var x = SH(crypto.pbkdf2Sync(ph1, algo.salt1, 100000, 64, 'sha512'), algo.salt2);
  var pN = N(p), v = modpow(g, x, p), k = H(cat(p, gPad)), a = rnd(256), A = modpow(g, a, p), u = H(cat(A, pad(B, 256)));
  var kv = mod(mul(N(k), N(v)), pN), bN = N(B);
  var gb = cmp(bN, kv) >= 0 ? sub(bN, kv) : sub(add(bN, pN), kv);
  var exp = add(N(a), mul(N(u), N(x)));
  var Sx = modpow(toBuf(gb, 256), toBuf(exp), p), K = H(Sx);
  var M1 = H(cat(xor(H(p), H(gPad)), H(algo.salt1), H(algo.salt2), A, pad(B, 256), K));
  return { _: 'inputCheckPasswordSRP', srp_id: pw.srp_id, A: A, M1: M1 };
}
// Entrar con QR aprobado por la API (Telegram.kt). cb(err)
function login(cb) {
  var dc = S.main, tries = 0;
  function finish(auth) { S.authed[dc] = true; S.main = dc; cb(null); }
  function onErr(err) {
    if (err && /SESSION_PASSWORD_NEEDED/.test(err.tg || '')) {
      if (!cfg.password) return cb(new Error('Telegram: la cuenta pide contraseña'));
      return call(dc, 'account.getPassword', {}, function (e2, pw) {
        if (e2) return cb(e2);
        var chk; try { chk = srp(pw, cfg.password); } catch (e3) { return cb(e3); }
        call(dc, 'auth.checkPassword', { password: chk }, function (e4) { if (e4) return cb(e4); finish(); });
      });
    }
    cb(err);
  }
  function ask() {
    call(dc, 'auth.exportLoginToken', { api_id: cfg.apiId, api_hash: cfg.apiHash, except_ids: [] }, function (err, t) {
      if (err) return onErr(err);
      if (t._ === 'auth.loginTokenSuccess') return finish(t.authorization);
      if (t._ === 'auth.loginTokenMigrateTo') {
        dc = t.dc_id;
        return call(dc, 'auth.importLoginToken', { token: t.token }, function (e2, t2) {
          if (e2) return onErr(e2);
          if (t2._ === 'auth.loginTokenSuccess') return finish(t2.authorization);
          cb(new Error('Telegram: no se pudo entrar'));
        });
      }
      // Token nuevo: que la API lo apruebe con la sesión de la casa, y volver a preguntar
      if (++tries > 6) return cb(new Error('Telegram: la API no aprobó el inicio'));
      var link = 'tg://login?token=' + t.token.toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
      apiPost({ action: 'approve', token: link }, function () { setTimeout(ask, 1500); });
    });
  }
  ask();
}
function ensure(cb) {
  if (S.authed[S.main]) return cb(null);
  if (busy) return busy.push(cb);
  busy = [cb];
  function done(err) { var w = busy; busy = null; w.forEach(function (f) { f(err); }); }
  if (cfg) return login(done);
  apiPost({ action: 'app' }, function (err, r) {
    if (err || !r || !r.apiId) return done(new Error('Telegram: la API no tiene la cuenta configurada'));
    cfg = { apiId: +r.apiId, apiHash: String(r.apiHash), password: r.password || '' };
    login(done);
  });
}
// Una llamada con la sesión (si Telegram pide otro servidor, se cambia)
function api(name, o, cb, dc) {
  dc = dc || S.main;
  call(dc, name, o, function (err, r) {
    var m = err && /^(PHONE|USER|NETWORK)_MIGRATE_(\d+)$/.exec(err.tg || '');
    if (m) { S.main = +m[2]; return ensure(function (e2) { if (e2) return cb(e2); api(name, o, cb); }); }
    if (err && /AUTH_KEY_UNREGISTERED|SESSION_REVOKED|AUTH_KEY_INVALID/.test(err.tg || '')) { S.authed = {}; S.keys = {}; for (var k in conns) conns[k].close(); return ensure(function (e3) { if (e3) return cb(e3); api(name, o, cb); }); }
    cb(err, r);
  });
}
// El access_hash del canal: de los chats de la cuenta (una vez; queda guardado en la sesión)
function channelHash(id, cb) {
  if (S.chans[id]) return cb(null, from(S.chans[id], 'hex'));
  var offDate = 0, offId = 0, offPeer = { _: 'inputPeerEmpty' }, pages = 0;
  (function page() {
    api('messages.getDialogs', { offset_date: offDate, offset_id: offId, offset_peer: offPeer, limit: 100, hash: 0 }, function (err, r) {
      if (err) return cb(err);
      (r.chats || []).forEach(function (c) { if (c._ === 'channel' && c.access_hash) S.chans[longStr(c.id)] = c.access_hash.toString('hex'); });
      if (S.chans[id]) return cb(null, from(S.chans[id], 'hex'));
      if (r._ !== 'messages.dialogsSlice' || !(r.messages || []).length || ++pages > 20) return cb(new Error('Telegram: no estoy en ese canal'));
      var last = r.messages[r.messages.length - 1]; offDate = last.date || 0; offId = last.id || 0; offPeer = { _: 'inputPeerEmpty' };
      page();
    });
  })();
}
function documentOf(chan, hash, msgId, cb) {
  api('channels.getMessages', { channel: { _: 'inputChannel', channel_id: longBuf(+chan), access_hash: hash }, id: [{ _: 'inputMessageID', id: msgId }] }, function (err, r) {
    if (err) return cb(err);
    var m = (r.messages || [])[0], d = m && m.media && m.media.document;
    if (!d || d._ !== 'document') { var e = new Error('Telegram: el mensaje ya no está'); e.notFound = true; return cb(e); }
    var name = ''; (d.attributes || []).forEach(function (a) { if (a._ === 'documentAttributeFilename') name = a.file_name.toString(); });
    cb(null, { id: d.id, access_hash: d.access_hash, ref: d.file_reference, dc: d.dc_id, size: readLong(d.size), mime: d.mime_type.toString(), name: name, msg: msgId });
  });
}
function readLong(b) { return Buffer.isBuffer(b) ? b.readUInt32LE(4) * 4294967296 + b.readUInt32LE(0) : +b; }
// Servidor del archivo: si es otro, la sesión se exporta allá una vez
function fileDc(dc, cb) {
  if (dc === S.main || S.authed[dc]) return cb(null);
  api('auth.exportAuthorization', { dc_id: dc }, function (err, ex) {
    if (err) return cb(err);
    call(dc, 'auth.importAuthorization', { id: ex.id, bytes: ex.bytes }, function (e2) { if (e2) return cb(e2); S.authed[dc] = true; cb(null); });
  });
}

// ---------- videos abiertos ----------
var videos = {}; // clave → { parts: [doc], size, chunks: {n: Buffer}, bytes, waiting: {} }
function open(o, sess, cb) {
  loadSession(sess);
  ensure(function (err) {
    if (err) return cb(err);
    channelHash(String(o.channel), function (e2, hash) {
      if (e2) return cb(e2);
      var ids = o.msgs && o.msgs.length ? o.msgs : [o.msg], docs = [], i = 0;
      (function next() {
        if (i >= ids.length) {
          var key = o.channel + ':' + ids.join('+'), off = 0;
          docs.forEach(function (d) { d.off = off; off += d.size; });
          for (var k in videos) if (k !== key) delete videos[k];
          var v = videos[key] || (videos[key] = { key: key, parts: docs, size: off, chunks: {}, bytes: 0, waiting: {}, chan: o.channel, hash: hash });
          return fileDc(docs[0].dc, function (e4) { if (e4) return cb(e4); cb(null, v); });
        }
        documentOf(o.channel, hash, ids[i++], function (e3, d) { if (e3) return cb(e3); docs.push(d); next(); });
      })();
    });
  });
}
// Trozo n (1 MB) de una parte: upload.getFile en el servidor del archivo
function fetchChunk(v, part, n, cb) {
  var d = v.parts[part], key = part + ':' + n;
  if (v.chunks[key]) return cb(null, v.chunks[key]);
  if (v.waiting[key]) return v.waiting[key].push(cb);
  v.waiting[key] = [cb];
  function done(err, b) { var w = v.waiting[key]; delete v.waiting[key]; if (b) store(v, key, b); (w || []).forEach(function (f) { f(err, b); }); }
  function get(retry) {
    fileDc(d.dc, function (e0) {
      if (e0) return done(e0);
      call(d.dc, 'upload.getFile', { location: { _: 'inputDocumentFileLocation', id: d.id, access_hash: d.access_hash, file_reference: d.ref, thumb_size: '' }, offset: longBuf(n * CHUNK), limit: CHUNK }, function (err, r) {
        if (err && /FILE_REFERENCE/.test(err.tg || '') && !retry) {
          return documentOf(v.chan, v.hash, d.msg, function (e2, nd) { if (e2) return done(e2); d.ref = nd.ref; get(true); });
        }
        var fl = err && /FLOOD_WAIT_(\d+)/.exec(err.tg || '');
        if (fl && !retry) return setTimeout(function () { get(true); }, Math.min(30, +fl[1]) * 1000);
        if (err) return done(err);
        done(null, r.bytes);
      });
    });
  }
  get(false);
}
function store(v, key, b) {
  v.chunks[key] = b; v.bytes += b.length; v.order = (v.order || []).concat([key]);
  while (v.bytes > MEM_MAX && v.order.length > 4) { var old = v.order.shift(); if (v.chunks[old]) { v.bytes -= v.chunks[old].length; delete v.chunks[old]; } }
}
function locate(v, pos) { for (var i = 0; i < v.parts.length; i++) if (pos < v.parts[i].off + v.parts[i].size) return { part: i, at: pos - v.parts[i].off }; return null; }
function serve(req, res, v, cors) {
  var size = v.size, m = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range || ''), a = m ? +m[1] : 0, z = m && m[2] ? Math.min(+m[2], size - 1) : size - 1;
  if (a >= size) { res.writeHead(416, cors({ 'Content-Range': 'bytes */' + size })); return res.end(); }
  var name = v.parts[0].name || '', type = /\.mp4$|\.m4v$/i.test(name) || /mp4/.test(v.parts[0].mime) ? 'video/mp4' : 'video/x-matroska';
  var hh = cors({ 'Content-Type': type, 'Accept-Ranges': 'bytes', 'Content-Length': z - a + 1 });
  if (m) hh['Content-Range'] = 'bytes ' + a + '-' + z + '/' + size;
  res.writeHead(m ? 206 : 200, hh);
  var pos = a, closed = false;
  res.on('close', function () { closed = true; });
  (function next() {
    if (closed || pos > z) return res.end();
    var l = locate(v, pos); if (!l) return res.end();
    var n = Math.floor(l.at / CHUNK);
    // Los 2 trozos siguientes se piden por delante
    for (var k = 1; k <= 2; k++) { var nl = locate(v, v.parts[l.part].off + (n + k) * CHUNK); if (nl) fetchChunk(v, nl.part, Math.floor(nl.at / CHUNK), function () {}); }
    fetchChunk(v, l.part, n, function (err, b) {
      if (closed) return;
      if (err || !b) return res.end();
      var s = l.at - n * CHUNK, e = Math.min(b.length, s + (z - pos + 1));
      if (e <= s) return res.end();
      var chunk = b.slice(s, e); pos += chunk.length;
      if (res.write(chunk)) next(); else res.once('drain', next);
    });
  })();
}

module.exports = {
  init: function (req, post) { request = req; apiPost = post; },
  open: open, serve: serve, videos: videos, session: session,
  release: function () { for (var k in videos) delete videos[k]; },
  // para las pruebas
  _: { factor: factor, modpow: modpow, ige: ige, build: build, R: R, srp: srp, N: N, toBuf: toBuf, mod: mod, mul: mul, sub: sub, add: add }
};
