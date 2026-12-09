// Subtítulos que vienen DENTRO del archivo (MKV y MP4 de Mi fuente; LG 1.10.0, 09-12, pedido del usuario: «no dejes
// nada fuera»). El reproductor de la TV no se los entrega a la app, así que el servicio los saca del MISMO video
// mientras pasa hacia el reproductor (0 pedidos de más salvo leer la cabecera una vez):
//  - MKV: se lee la cabecera (Info y Tracks; si Tracks está más adelante, se va a buscar con el SeekHead) y, en lo que
//    pasa, cada Cluster: los bloques de las pistas de subtítulos de texto (S_TEXT/UTF8, S_TEXT/ASS|SSA, S_TEXT/WEBVTT).
//  - MP4: se lee el `moov` (al comienzo o al final) y de sus tablas se sabe dónde está cada frase de las pistas de texto
//    (tx3g / mov_text); al pasar esos bytes se toman.
// Las de imagen (PGS, VobSub) no se pueden dibujar como texto: no se ofrecen.
// La app pide /subs?u= (pistas) y /subs?u=&n=<pista>&v=<versión> (frases); llegan a medida que se baja el video.
// Escrito en ES5 (Node 0.12 de las TV viejas).
'use strict';

var states = {}; // dirección → estado

function alloc(n) { return typeof Buffer.alloc === 'function' ? Buffer.alloc(n) : new Buffer(n); }
function vintLen(b0) { for (var i = 0; i < 8; i++) if (b0 & (0x80 >> i)) return i + 1; return 0; }
// Lee un número EBML en b[p]: { v, n } (v = -1 si es «tamaño desconocido»), o null si falta
function vint(b, p, keepMarker) {
  if (p >= b.length) return null;
  var n = vintLen(b[p]); if (!n || p + n > b.length) return null;
  var v = keepMarker ? b[p] : b[p] & (0xff >> n), all = (b[p] & (0xff >> n)) === (0xff >> n);
  for (var i = 1; i < n; i++) { v = v * 256 + b[p + i]; if (b[p + i] !== 0xff) all = false; }
  return { v: !keepMarker && all ? -1 : v, n: n };
}
function uint(b, p, n) { var v = 0; for (var i = 0; i < n; i++) v = v * 256 + b[p + i]; return v; }

// ---------- MKV: cabecera ----------
var ID = { EBML: 0x1A45DFA3, SEGMENT: 0x18538067, SEEKHEAD: 0x114D9B74, SEEK: 0x4DBB, SEEKID: 0x53AB, SEEKPOS: 0x53AC,
  INFO: 0x1549A966, TSSCALE: 0x2AD7B1, TRACKS: 0x1654AE6B, ENTRY: 0xAE, TNUM: 0xD7, TTYPE: 0x83, CODEC: 0x86,
  LANG: 0x22B59C, BCP47: 0x22B59D, NAME: 0x536E, FORCED: 0x55AA, CLUSTER: 0x1F43B675, TS: 0xE7, SBLOCK: 0xA3,
  BGROUP: 0xA0, BLOCK: 0xA1, BDUR: 0x9B, CODECPRIV: 0x63A2 };
function children(b, a, z, fn) {
  var p = a;
  while (p < z) {
    var id = vint(b, p, true); if (!id) return;
    var sz = vint(b, p + id.n); if (!sz) return;
    var d = p + id.n + sz.n, e = sz.v < 0 ? z : d + sz.v;
    if (fn(id.v, d, Math.min(e, z), e) === false) return;
    if (e > z && sz.v >= 0) return;
    p = e;
  }
}
function str(b, a, z) { return b.slice(a, z).toString('utf8').replace(/\0+$/, ''); }
function parseTracks(b, a, z, st) {
  children(b, a, z, function (id, d, e) {
    if (id !== ID.ENTRY) return;
    var t = { n: 0, type: 0, codec: '', lang: 'eng', name: '', forced: false };
    children(b, d, e, function (k, d2, e2) {
      if (k === ID.TNUM) t.n = uint(b, d2, e2 - d2);
      else if (k === ID.TTYPE) t.type = uint(b, d2, e2 - d2);
      else if (k === ID.CODEC) t.codec = str(b, d2, e2);
      else if (k === ID.LANG) t.lang = str(b, d2, e2);
      else if (k === ID.BCP47) t.bcp = str(b, d2, e2);
      else if (k === ID.NAME) t.name = str(b, d2, e2);
      else if (k === ID.FORCED) t.forced = uint(b, d2, e2 - d2) === 1;
    });
    if (t.type === 17 && /^S_TEXT\/(UTF8|ASS|SSA|WEBVTT)/.test(t.codec)) {
      st.tracks.push({ n: t.n, name: t.name, lang: t.bcp || t.lang, codec: t.codec, forced: t.forced });
      st.cues[t.n] = []; st.seen[t.n] = {};
    }
  });
  ready(st);
}
// Cabecera del MKV en `head` (comienzo del archivo). Devuelve la posición de Tracks si no estaba ahí (o -1)
function mkvHead(head, st) {
  var tracksAt = -1;
  children(head, 0, head.length, function (id, d, e, eFull) {
    if (id !== ID.SEGMENT) return;
    st.segData = d;
    children(head, d, head.length, function (k, d2, e2, e2Full) {
      if (k === ID.INFO) children(head, d2, e2, function (x, d3, e3) { if (x === ID.TSSCALE) st.scale = uint(head, d3, e3 - d3); });
      else if (k === ID.TRACKS && e2Full <= head.length) parseTracks(head, d2, e2, st);
      else if (k === ID.SEEKHEAD) children(head, d2, e2, function (x, d3, e3) {
        if (x !== ID.SEEK) return;
        var sid = 0, spos = -1;
        children(head, d3, e3, function (y, d4, e4) { if (y === ID.SEEKID) sid = uint(head, d4, e4 - d4); else if (y === ID.SEEKPOS) spos = uint(head, d4, e4 - d4); });
        if (sid === ID.TRACKS && spos >= 0) tracksAt = d + spos;
      });
      else if (k === ID.CLUSTER) return false;
    });
    return false;
  });
  return st.tracksDone ? -1 : tracksAt;
}

// Texto de un bloque según el códec
function blockText(codec, data) {
  var t = data.toString('utf8');
  if (/ASS|SSA/.test(codec)) {
    // ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text
    var parts = t.split(','); t = parts.length > 8 ? parts.slice(8).join(',') : t;
    t = t.replace(/\{[^}]*\}/g, '').replace(/\\N/gi, '\n').replace(/\\h/g, ' ');
  }
  return t.replace(/\r/g, '').trim();
}
// La cabecera ya se leyó: lo que pasó mientras tanto se lee ahora
function ready(st) {
  if (st.tracksDone) return;
  st.tracksDone = true;
  var w = st.waiters; st.waiters = []; for (var i = 0; i < w.length; i++) w[i]();
}
function addCue(st, n, s, e, t) {
  if (!t || !st.cues[n]) return;
  var key = Math.round(s * 1000) + '|' + t;
  if (st.seen[n][key]) return; st.seen[n][key] = 1;
  st.cues[n].push({ s: s, e: e, t: t }); st.ver++;
}

// ---------- MKV: lo que pasa hacia el reproductor ----------
// Un lector por cada pedido (los pedidos con rango empiezan en cualquier lado: se busca el comienzo de un Cluster)
function MkvFeed(st, pos) { this.st = st; this.pos = pos; this.buf = null; this.skip = 0; this.inCluster = false; this.clEnd = -1; this.clTs = 0; }
MkvFeed.prototype.push = function (chunk) {
  var st = this.st;
  if (!st.tracksDone || !st.tracks.length) { this.pos += chunk.length; return; }
  if (this.skip) {
    var k = Math.min(this.skip, chunk.length); this.skip -= k; this.pos += k; chunk = chunk.slice(k);
    if (!chunk.length) return;
  }
  var b = this.buf ? Buffer.concat([this.buf, chunk]) : chunk, base = this.pos - (this.buf ? this.buf.length : 0), p = 0;
  this.buf = null; this.pos += chunk.length;
  var scale = (st.scale || 1000000) / 1e9;
  while (p < b.length) {
    var abs = base + p;
    if (!this.inCluster || (this.clEnd >= 0 && abs >= this.clEnd)) {
      this.inCluster = false;
      // Buscar el comienzo de un Cluster seguido de su Timestamp
      var i = p, found = -1;
      while (i + 4 <= b.length) {
        if (b[i] === 0x1F && b[i + 1] === 0x43 && b[i + 2] === 0xB6 && b[i + 3] === 0x75) {
          var sz = vint(b, i + 4); if (!sz) break;
          if (i + 4 + sz.n >= b.length) break;
          var nb = b[i + 4 + sz.n];
          if (nb === 0xE7 || nb === 0xBF) { found = i; break; } // su Timestamp (o antes el CRC-32 que ponen algunos)
        }
        i++;
      }
      if (found < 0) { var keep = Math.max(p, b.length - 12); this.buf = b.slice(keep); return; }
      var csz = vint(b, found + 4);
      this.inCluster = true; this.clTs = 0;
      this.clEnd = csz.v < 0 ? -1 : base + found + 4 + csz.n + csz.v;
      p = found + 4 + csz.n;
      continue;
    }
    var id = vint(b, p, true), size = id ? vint(b, p + id.n) : null;
    if (!id || !size) { this.buf = b.slice(p); return; }
    var hd = id.n + size.n, d = p + hd;
    if (id.v === ID.CLUSTER) { this.inCluster = false; continue; } // el siguiente (tamaño desconocido)
    if (size.v < 0 || id.n > 4) { this.inCluster = false; p++; continue; } // algo raro: volver a buscar
    if (id.v === ID.TS) {
      if (d + size.v > b.length) { this.buf = b.slice(p); return; }
      this.clTs = uint(b, d, size.v); p = d + size.v; continue;
    }
    if ((id.v === ID.SBLOCK || id.v === ID.BGROUP) && size.v < 65536) {
      if (d + size.v > b.length) { this.buf = b.slice(p); return; }
      var blk = null, dur = -1;
      if (id.v === ID.SBLOCK) blk = b.slice(d, d + size.v);
      else children(b, d, d + size.v, function (k, d2, e2) { if (k === ID.BLOCK) blk = b.slice(d2, e2); else if (k === ID.BDUR) dur = uint(b, d2, e2 - d2); });
      if (blk && blk.length > 4) {
        var tn = vint(blk, 0);
        if (tn && st.cues[tn.v]) {
          var tr = null; for (var j = 0; j < st.tracks.length; j++) if (st.tracks[j].n === tn.v) tr = st.tracks[j];
          var rel = blk.readInt16BE(tn.n), s0 = (this.clTs + rel) * scale;
          addCue(st, tn.v, s0, dur > 0 ? s0 + dur * scale : s0 + 4, blockText(tr.codec, blk.slice(tn.n + 3)));
        }
      }
      p = d + size.v; continue;
    }
    // Lo demás (video, audio): se salta sin guardarlo
    if (d + size.v <= b.length) { p = d + size.v; continue; }
    this.skip = d + size.v - b.length; return;
  }
};

// ---------- MP4 ----------
function box(b, p) {
  if (p + 8 > b.length) return null;
  var size = b.readUInt32BE(p), type = b.toString('binary', p + 4, p + 8), hd = 8;
  if (size === 1) { if (p + 16 > b.length) return null; size = b.readUInt32BE(p + 8) * 4294967296 + b.readUInt32BE(p + 12); hd = 16; }
  else if (size === 0) size = b.length - p;
  return { type: type, size: size, d: p + hd, e: p + size };
}
function boxes(b, a, z, fn) { var p = a; while (p + 8 <= z) { var x = box(b, p); if (!x || x.size < 8) return; fn(x); p = x.e; } }
function find(b, a, z, path) {
  var hit = null;
  boxes(b, a, z, function (x) { if (hit || x.type !== path[0]) return; hit = path.length === 1 ? x : find(b, x.d, Math.min(x.e, z), path.slice(1)); });
  return hit;
}
function langOf(code) { return String.fromCharCode(((code >> 10) & 31) + 96, ((code >> 5) & 31) + 96, (code & 31) + 96); }
function mp4Moov(m, st) {
  boxes(m, 0, m.length, function (moov) {
    if (moov.type !== 'moov') return;
    boxes(m, moov.d, moov.e, function (trak) {
      if (trak.type !== 'trak') return;
      var hdlr = find(m, trak.d, trak.e, ['mdia', 'hdlr']), mdhd = find(m, trak.d, trak.e, ['mdia', 'mdhd']);
      var stbl = find(m, trak.d, trak.e, ['mdia', 'minf', 'stbl']), tkhd = find(m, trak.d, trak.e, ['tkhd']);
      if (!hdlr || !mdhd || !stbl || !tkhd) return;
      var handler = m.toString('binary', hdlr.d + 8, hdlr.d + 12);
      if (!/^(text|sbtl|subt)$/.test(handler)) return;
      var stsd = find(m, stbl.d, stbl.e, ['stsd']), fmt = stsd ? m.toString('binary', stsd.d + 12, stsd.d + 16) : '';
      if (!/^(tx3g|text)$/.test(fmt)) return;
      var v1 = m[mdhd.d] === 1, scale = m.readUInt32BE(mdhd.d + (v1 ? 20 : 12)), lang = langOf(m.readUInt16BE(mdhd.d + (v1 ? 32 : 20)));
      var tid = m.readUInt32BE(tkhd.d + (m[tkhd.d] === 1 ? 20 : 12));
      var stts = find(m, stbl.d, stbl.e, ['stts']), stsc = find(m, stbl.d, stbl.e, ['stsc']), stsz = find(m, stbl.d, stbl.e, ['stsz']);
      var stco = find(m, stbl.d, stbl.e, ['stco']), co64 = find(m, stbl.d, stbl.e, ['co64']);
      if (!stts || !stsc || !stsz || !(stco || co64)) return;
      var offs = [], i, n;
      if (stco) { n = m.readUInt32BE(stco.d + 4); for (i = 0; i < n; i++) offs.push(m.readUInt32BE(stco.d + 8 + i * 4)); }
      else { n = m.readUInt32BE(co64.d + 4); for (i = 0; i < n; i++) offs.push(m.readUInt32BE(co64.d + 8 + i * 8) * 4294967296 + m.readUInt32BE(co64.d + 12 + i * 8)); }
      var fixed = m.readUInt32BE(stsz.d + 4), count = m.readUInt32BE(stsz.d + 8), sizes = [];
      for (i = 0; i < count; i++) sizes.push(fixed || m.readUInt32BE(stsz.d + 12 + i * 4));
      var durs = [], ne = m.readUInt32BE(stts.d + 4);
      for (i = 0; i < ne; i++) { var c = m.readUInt32BE(stts.d + 8 + i * 8), dl = m.readUInt32BE(stts.d + 12 + i * 8); for (var k = 0; k < c; k++) durs.push(dl); }
      var runs = [], nr = m.readUInt32BE(stsc.d + 4);
      for (i = 0; i < nr; i++) runs.push({ first: m.readUInt32BE(stsc.d + 8 + i * 12), per: m.readUInt32BE(stsc.d + 12 + i * 12) });
      var trackNo = st.tracks.length + 1, sIdx = 0, t = 0;
      st.tracks.push({ n: trackNo, name: '', lang: lang === 'und' ? '' : lang, codec: 'tx3g', forced: false, tid: tid });
      st.cues[trackNo] = []; st.seen[trackNo] = {};
      for (var ch = 0; ch < offs.length && sIdx < count; ch++) {
        var per = 1; for (var r = 0; r < runs.length; r++) if (runs[r].first <= ch + 1) per = runs[r].per;
        var off = offs[ch];
        for (var q = 0; q < per && sIdx < count; q++, sIdx++) {
          var dd = durs[sIdx] || 0;
          if (sizes[sIdx] > 2) st.samples.push({ off: off, size: sizes[sIdx], s: t / scale, e: (t + dd) / scale, n: trackNo });
          off += sizes[sIdx]; t += dd;
        }
      }
    });
  });
  st.samples.sort(function (a, b) { return a.off - b.off; });
  ready(st);
}
function Mp4Feed(st, pos) { this.st = st; this.pos = pos; this.parts = {}; }
Mp4Feed.prototype.push = function (chunk) {
  var st = this.st, a = this.pos, z = a + chunk.length; this.pos = z;
  if (!st.samples.length) return;
  var lo = 0, hi = st.samples.length - 1; // primera que termina después de a
  while (lo < hi) { var mid = (lo + hi) >> 1; if (st.samples[mid].off + st.samples[mid].size <= a) lo = mid + 1; else hi = mid; }
  for (var i = lo; i < st.samples.length; i++) {
    var sm = st.samples[i]; if (sm.off >= z) break;
    if (sm.off + sm.size <= a) continue;
    var from = Math.max(sm.off, a), to = Math.min(sm.off + sm.size, z);
    var acc = this.parts[i] || (this.parts[i] = { got: 0, b: alloc(sm.size) });
    chunk.copy(acc.b, from - sm.off, from - a, to - a); acc.got += to - from;
    if (acc.got >= sm.size) {
      delete this.parts[i];
      var len = acc.b.readUInt16BE(0), txt = acc.b.slice(2, 2 + len).toString('utf8').replace(/\r/g, '').trim();
      addCue(st, sm.n, sm.s, sm.e, txt);
    }
  }
};

// ---------- estado por archivo ----------
// get(range, cb(err, buffer, total)) pide un trozo del archivo (con las cabeceras de la fuente)
function init(u, head, get) {
  var st = states[u];
  if (st) return st;
  st = states[u] = { fmt: null, tracks: [], cues: {}, seen: {}, samples: [], ver: 1, tracksDone: false, waiters: [], scale: 1000000, at: Date.now() };
  for (var k in states) if (Date.now() - states[k].at > 6 * 3600000) delete states[k];
  function withHead(h) {
    if (h.length >= 4 && h.readUInt32BE(0) === ID.EBML) {
      st.fmt = 'mkv';
      var at = mkvHead(h, st);
      if (at > 0) get('bytes=' + at + '-' + (at + 262143), function (e, b) { if (b) { children(b, 0, b.length, function (id, d, e2) { if (id === ID.TRACKS) parseTracks(b, d, e2, st); return false; }); } ready(st); });
      else ready(st);
    } else if (h.length >= 8 && h.toString('binary', 4, 8) === 'ftyp') {
      st.fmt = 'mp4';
      // Buscar el moov: en el comienzo o más adelante (caminando por las cajas)
      var moov = find(h, 0, h.length, ['moov']);
      if (moov && moov.e <= h.length) return mp4Moov(h.slice(moov.d - 8, moov.e), st);
      (function walk(off, hops) {
        if (hops > 12) { ready(st); return; }
        get('bytes=' + off + '-' + (off + 15), function (e, b) {
          if (!b || b.length < 8) { ready(st); return; }
          var x = box(b, 0); if (!x || x.size < 8) { ready(st); return; }
          if (x.type !== 'moov') return walk(off + x.size, hops + 1);
          if (x.size > 64 * 1024 * 1024) { ready(st); return; }
          get('bytes=' + off + '-' + (off + x.size - 1), function (e2, mb) { if (mb) mp4Moov(mb, st); else ready(st); });
        });
      })(nextBox(h), 0);
    } else ready(st);
  }
  function nextBox(h) { var p = 0; while (p + 8 <= h.length) { var x = box(h, p); if (!x || x.size < 8) break; if (x.e > h.length) return x.e; p = x.e; } return p; }
  if (head) withHead(head); else get('bytes=0-262143', function (e, b) { if (b) withHead(b); else ready(st); });
  return st;
}
function feed(u, pos) {
  var st = states[u]; if (!st) return null;
  var f = null, wait = [], waitBytes = 0, flushing = false;
  function make() { f = st.fmt === 'mkv' ? new MkvFeed(st, pos) : st.fmt === 'mp4' ? new Mp4Feed(st, pos) : { push: function () {} }; }
  if (st.tracksDone) make();
  else st.waiters.push(function () { make(); var w = wait; wait = null; for (var i = 0; i < w.length; i++) f.push(w[i]); });
  return {
    push: function (chunk) {
      if (f) return f.push(chunk);
      if (!wait) return;
      // Mientras se lee la cabecera (un viaje): hasta 32 MB guardados; si pasa más, se deja (sin subtítulos de ese tramo)
      waitBytes += chunk.length;
      if (waitBytes > 32 * 1024 * 1024) { wait = null; return; }
      wait.push(chunk);
    }
  };
}
function info(u, n, ver) {
  var st = states[u];
  if (!st) return { ready: false, tracks: [] };
  if (n == null) return { ready: st.tracksDone, tracks: st.tracks.filter(function (t) { return !t.forced; }).map(function (t) { return { n: t.n, name: t.name, lang: t.lang }; }) };
  if (+ver === st.ver) return { same: true, v: st.ver };
  var c = (st.cues[n] || []).slice().sort(function (a, b) { return a.s - b.s; });
  return { v: st.ver, cues: c };
}

module.exports = { init: init, feed: feed, info: info, MkvFeed: MkvFeed, mkvHead: mkvHead, mp4Moov: mp4Moov, states: states };
