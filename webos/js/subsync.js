// Subtítulos en español e inglés para los videos que no los traen, calzados solos con las voces (28-12, pedido del usuario:
// «la idea es que lo calce automáticamente siempre»). Lo mismo que SubSync.kt, NetSubs.kt y VoiceScout.kt de Android; este
// archivo lo usan la LG, la Samsung y la web (scripts/deploy-web.mjs lo copia a public/app/subsync.js).
// 1. Se piden las copias que hay por IMDb y capítulo (servicio público de OpenSubtitles para Stremio, sin cuenta).
// 2. Se bajan pedazos de ~15 s repartidos por la película (de la lista de audio o de la calidad más liviana), se pasan a
//    «cuánta voz hay» cada 40 ms y se busca cómo correr cada subtítulo para que sus frases caigan sobre las voces. Con ~100 s
//    casi siempre basta: la voz la reconoce Silero VAD (red chica y libre, licencia MIT, (c) Silero Team; aquí corre con código
//    propio y sus pesos en voz.bin, 252 KB, que se bajan de la web la 1.ª vez). Sin él, sirve igual pero pide más sonido.
// 3. 29-12: se muestra AL TIRO el que mejor calza según los demás subtítulos (guess) y lo de arriba lo confirma o corrige.
// Solo listas HLS (los archivos MKV/MP4 no se pueden leer por partes desde la página). 0 pedidos a la API.
var SubSync = (function () {
  var HOP = 0.04, STEP = 0.12, SPAN = 90, MIN_SURE = 1.7, NEAR = 3, NEAR_SURE = 1.25, MIN_Z = 0.1, MAX_SUBS = 10;
  var RATES = [1, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25 / 24, 24 / 25];
  var BASE = 'https://opensubtitles-v3.strem.io/subtitles/';

  // ---------- voz ----------
  function biquad(high, f, sr) {
    var w = 2 * Math.PI * f / sr, c = Math.cos(w), a = Math.sin(w) / 1.414, a0 = 1 + a, n0 = high ? (1 + c) / 2 : (1 - c) / 2;
    var b0 = n0 / a0, b1 = (high ? -(1 + c) : 1 - c) / a0, a1 = -2 * c / a0, a2 = (1 - a) / a0, x1 = 0, x2 = 0, y1 = 0, y2 = 0;
    return function (x) { var y = b0 * x + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2; x2 = x1; x1 = x; y2 = y1; y1 = y; return y; };
  }
  // l, r: Float32Array a sr muestras por segundo → voz cada 40 ms (centro menos costados, 300–3000 Hz)
  function voice(l, r, sr) {
    var m1 = biquad(true, 300, sr), m2 = biquad(false, 3000, sr), s1 = biquad(true, 300, sr), s2 = biquad(false, 3000, sr);
    var out = [], hop = sr * HOP, next = hop, em = 0, es = 0, c = 0, n = l.length;
    for (var i = 0; i < n; i++) {
      var m = m2(m1((l[i] + r[i]) / 2)), s = s2(s1((l[i] - r[i]) / 2));
      em += m * m; es += s * s; c++;
      if (i + 1 >= next) { next += hop; out.push(Math.max(Math.log(em / c + 1e-7) / Math.LN10, -5) - 0.7 * Math.max(Math.log(es / c + 1e-7) / Math.LN10, -6.5)); em = es = c = 0; }
    }
    return out;
  }
  // ---------- Silero VAD ----------
  var net = null, F_COS = null, F_SIN = null, F_HAN = null, F_REV = null;
  function setNet(buf) {
    var f = new Float32Array(buf, 0, 2433), q = new Int8Array(buf, 2433 * 4), a = 0, b = 0;
    function take(n) { a += n; return f.subarray(a - n, a); }
    function mat(rows, cols, s) { var w = new Float32Array(rows * cols); for (var i = 0; i < rows; i++) for (var j = 0; j < cols; j++) w[i * cols + j] = q[b++] * s[i]; return w; }
    var N = { c: [[129, 128, 1], [128, 64, 2], [64, 64, 2], [64, 128, 1]] }, sc = N.c.map(function (c) { return [take(c[1]), take(c[1])]; }), si = take(512), sh = take(512);
    N.b = take(512); N.o = take(128); N.ob = take(1)[0];
    N.w = N.c.map(function (c, i) { return { w: mat(c[1], c[0] * 3, sc[i][0]), b: sc[i][1] }; }); N.ih = mat(512, 128, si); N.hh = mat(512, 128, sh);
    F_COS = new Float32Array(128); F_SIN = new Float32Array(128); F_HAN = new Float32Array(256); F_REV = new Uint8Array(256);
    for (var i = 0; i < 256; i++) { F_HAN[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / 256); for (var k = 0, x = i, y = 0; k < 8; k++, x >>= 1) y = y << 1 | x & 1; F_REV[i] = y; if (i < 128) { F_COS[i] = Math.cos(2 * Math.PI * i / 256); F_SIN[i] = -Math.sin(2 * Math.PI * i / 256); } }
    net = N;
  }
  var RE = new Float32Array(256), IM = new Float32Array(256);
  function mags(x, at, out, col) { // |FFT| de 256 muestras → columna [col] (de 4) de out
    for (var i = 0; i < 256; i++) { var j = F_REV[i]; RE[j] = x[at + i] * F_HAN[i]; IM[j] = 0; }
    for (var h = 1, st = 128; h < 256; h <<= 1, st >>= 1) for (var s = 0; s < 256; s += h << 1) for (var k = 0; k < h; k++) {
      var a = s + k, b = a + h, c = F_COS[k * st], d = F_SIN[k * st], re = RE[b] * c - IM[b] * d, im = RE[b] * d + IM[b] * c;
      RE[b] = RE[a] - re; IM[b] = IM[a] - im; RE[a] += re; IM[a] += im;
    }
    for (i = 0; i < 129; i++) out[i * 4 + col] = Math.sqrt(RE[i] * RE[i] + IM[i] * IM[i]);
  }
  function conv(x, n, c, k) { // kernel 3, relleno 1, + relu; x: canales × n
    var ins = c[0], outs = c[1], st = c[2], m = Math.floor((n - 1) / st) + 1, y = new Float32Array(outs * m), w = k.w, p = 0;
    for (var o = 0; o < outs; o++, p += ins * 3) for (var t = 0; t < m; t++) {
      var s = k.b[o], c0 = t * st;
      for (var i = 0, q = p, xi = 0; i < ins; i++, q += 3, xi += n) { if (c0 > 0) s += w[q] * x[xi + c0 - 1]; s += w[q + 1] * x[xi + c0]; if (c0 + 1 < n) s += w[q + 2] * x[xi + c0 + 1]; }
      y[o * m + t] = s > 0 ? s : 0;
    }
    return y;
  }
  function sig(x) { return 1 / (1 + Math.exp(-x)); }
  // Escucha de corrido: se le dan 512 muestras (16 kHz) y dice qué tan seguro es que hablan (0 a 1)
  function Ears() { this.h = new Float32Array(128); this.c = new Float32Array(128); this.x = new Float32Array(640); }
  Ears.prototype.next = function (s, at) {
    var x = this.x, h = this.h, c = this.c, i, j, N = net, S = new Float32Array(516);
    for (i = 0; i < 64; i++) x[i] = x[512 + i];
    for (i = 0; i < 512; i++) x[64 + i] = s[at + i];
    for (i = 0; i < 64; i++) x[576 + i] = x[574 - i];
    for (i = 0; i < 4; i++) mags(x, i * 128, S, i);
    var y = conv(conv(conv(conv(S, 4, N.c[0], N.w[0]), 4, N.c[1], N.w[1]), 2, N.c[2], N.w[2]), 1, N.c[3], N.w[3]);
    for (i = 0; i < 64; i++) x[512 + i] = s[at + 448 + i];
    var g = new Float32Array(512);
    for (i = 0; i < 512; i++) { var v = N.b[i], r = i * 128; for (j = 0; j < 128; j++) v += N.ih[r + j] * y[j] + N.hh[r + j] * h[j]; g[i] = v; }
    var o = N.ob;
    for (i = 0; i < 128; i++) { c[i] = sig(g[128 + i]) * c[i] + sig(g[i]) * Math.tanh(g[256 + i]); h[i] = sig(g[384 + i]) * Math.tanh(c[i]); if (h[i] > 0) o += N.o[i] * h[i]; }
    return sig(o);
  };
  // l, r a sr → seguridad de voz cada 40 ms (de a pedazos: la TV no se queda pegada). null si no está el detector
  function talk(l, r, sr) {
    if (!net) return Promise.resolve(null);
    var n = Math.floor(l.length * 16000 / sr), x = new Float32Array(n), k = sr / 16000, i, j;
    for (i = 0; i < n; i++) { var a = Math.floor(i * k), b = Math.max(a + 1, Math.floor((i + 1) * k)), s = 0; for (j = a; j < b; j++) s += l[j] + r[j]; x[i] = s / (2 * (b - a)); }
    var e = new Ears(), p = [], at = 0;
    return new Promise(function (ok) {
      (function turn() {
        var stop = Date.now() + 20; while (at + 512 <= n && Date.now() < stop) { p.push(e.next(x, at)); at += 512; }
        if (at + 512 <= n) return setTimeout(turn, 0);
        var m = Math.round(l.length / sr / HOP), q = [];
        for (i = 0; i < m; i++) { var u = Math.max(0, Math.min(p.length - 1, (i + 0.5) * HOP / 0.032 - 0.5)), f = Math.floor(u); q.push(p[f] + (u - f) * ((p[f + 1] === undefined ? p[f] : p[f + 1]) - p[f])); }
        ok(q);
      })();
    });
  }
  function flat(r) { // media 0, desviación 1 (en cero si casi no varía)
    var n = r.length, m = 0, d = 0, i; for (i = 0; i < n; i++) m += r[i] / n; for (i = 0; i < n; i++) d += (r[i] - m) * (r[i] - m) / n; d = Math.sqrt(d);
    for (i = 0; i < n; i++) r[i] = d > 1e-3 ? (r[i] - m) / d : 0; return d;
  }
  // v: energía de la voz; q: lo que dijo el detector (o nada)
  function win(t0, v, q) {
    var n = v.length, w = Math.round(8 / HOP), sum = new Float64Array(n + 1), r = new Float64Array(n), i, d = 0, m = 0;
    for (i = 0; i < n; i++) sum[i + 1] = sum[i] + v[i];
    for (i = 0; i < n; i++) { var a = Math.max(0, i - w), b = Math.min(n, i + w); r[i] = v[i] - (sum[b] - sum[a]) / (b - a); d += r[i] * r[i]; }
    d = Math.sqrt(d / n) || 1; for (i = 0; i < n; i++) { r[i] = Math.max(-2, Math.min(2, r[i] / d)); m += r[i]; }
    m /= n; d = 0; for (i = 0; i < n; i++) { r[i] -= m; d += r[i] * r[i]; } d = Math.sqrt(d / n) || 1;
    for (i = 0; i < n; i++) r[i] /= d;
    if (q && q.length >= n) { var z = new Float64Array(n); for (i = 0; i < n; i++) z[i] = q[i]; if (flat(z) <= 0.05) for (i = 0; i < n; i++) z[i] = 0; for (i = 0; i < n; i++) r[i] = z[i] + 0.5 * r[i]; flat(r); }
    var p = new Float64Array(n + 1); for (i = 0; i < n; i++) p[i + 1] = p[i] + r[i];
    return { t0: t0, n: n, p: p, sec: n * HOP };
  }

  // ---------- calce ----------
  function score(wins, s, e, rate, off) {
    var max = Math.max, min = Math.min, round = Math.round;
    var num = 0, on = 0, all = 0;
    for (var k = 0; k < wins.length; k++) {
      var w = wins[k], n = w.n, p = w.p, from = (w.t0 - off) / rate - 12, to = (w.t0 + w.sec - off) / rate, lo = 0, hi = s.length, last = 0; all += n;
      while (lo < hi) { var m = (lo + hi) >> 1; if (s[m] < from) lo = m + 1; else hi = m; }
      for (var i = lo; i < s.length && s[i] < to; i++) {
        var a = max(last, round((s[i] * rate + off - w.t0) / HOP)), b = min(n, round((e[i] * rate + off - w.t0) / HOP));
        if (b > a) { num += p[b] - p[a]; on += b - a; last = b; }
      }
    }
    return on > all * 0.05 && on < all * 0.95 ? num / Math.sqrt(on * (all - on) / all) / Math.sqrt(all) : 0;
  }
  var SOUND = /^[\[(♪#][\s\S]*[\])♪#]$/;
  // De a pedazos de 25 ms: el control de la TV nunca se queda pegado. → Promise<{ sure, z, second, rate, offset }>
  function align(wins, cues) {
    var use = cues.filter(function (c) { return !SOUND.test(c.t.trim()); });
    var s = use.map(function (c) { return c.s; }), e = use.map(function (c) { return Math.min(c.e, c.s + 0.6 + 0.07 * c.t.length); });
    var steps = Math.floor(SPAN / STEP), z = [], r = 0, at = 0;
    return new Promise(function (ok) {
      (function turn() {
        if (r < RATES.length) {
          if (!at) z.push(new Float64Array(steps * 2 + 1));
          var row = z[r], stop = Date.now() + 25;
          while (at < row.length && Date.now() < stop) for (var i = 0; i < 20 && at < row.length; i++, at++) row[at] = score(wins, s, e, RATES[r], (at - steps) * STEP);
          if (at >= row.length) { r++; at = 0; }
          return setTimeout(turn, 0);
        }
        // El mejor de todos y, aparte, el mejor sin correr casi nada (±3 s, a cualquier velocidad): casi todos los subtítulos
        // buenos caen ahí, así que con menos ventaja sobre el segundo ya se le puede creer
        var mid = 0; wins.forEach(function (w) { mid += (w.t0 + w.sec / 2) / wins.length; });
        function best(lim) {
          var br = -1, bi = 0, a, b;
          for (a = 0; a < z.length; a++) for (b = 0; b < z[a].length; b++) if (Math.abs(b - steps) * STEP <= lim && (br < 0 || z[a][b] > z[br][bi])) { br = a; bi = b; }
          var top = z[br][bi], coarse = (bi - steps) * STEP, off = coarse;
          for (var d = -0.2; d <= 0.2; d += 0.02) { var x = score(wins, s, e, RATES[br], coarse + d); if (x > top) { top = x; off = coarse + d; } }
          var second = 0;
          for (a = 0; a < z.length; a++) for (b = 0; b < z[a].length; b++)
            if (z[a][b] > second && Math.abs((b - steps) * STEP + RATES[a] * ((mid - off) / RATES[br]) - mid) > 4) second = z[a][b];
          return { z: top, second: second, rate: RATES[br], offset: off, sure: top >= MIN_Z && top >= second * (lim < SPAN ? NEAR_SURE : MIN_SURE) };
        }
        var all = best(1e9), near = best(NEAR);
        ok(!all.sure && near.sure ? near : all);
      })();
    });
  }

  // ---------- calce al instante (29-12) ----------
  // «Tiene que ser prácticamente instantáneo». Las copias que hay de un título se hicieron para los mismos pocos masters: las
  // que coinciden entre sí en los tiempos llevan la hora de la película de verdad. Se compara cada una con las demás (español
  // e inglés juntos: los turnos de habla son los mismos), tal cual y pasada de 25 a 23,976 cuadros, y va primero la que
  // más respaldo tiene y cabe en el largo del video. Se muestra AL TIRO; el sonido solo la confirma o la corrige (refine).
  // Medido el 29-12 con 20 títulos: 15 a menos de 1 s sin escuchar nada; otros 4 con 1 a 3 pedazos de 15 s; uno no tiene ninguno que sirva.
  var PAL = 25 / 23.976, SURE = 4, WEAK = 2.5, FAR = 2.2;
  function hit(a, b, o, tol) { // qué parte de los comienzos de a tiene uno de b a menos de tol
    for (var i = 0, j = 0, n = 0; i < a.length; i++) { var t = a[i] + o; while (j < b.length && b[j] < t - tol) j++; if (j < b.length && b[j] <= t + tol) n++; }
    return n / Math.max(1, Math.min(a.length, b.length));
  }
  // Cuánto hay que correr a para que caiga sobre b (±95 s; la hora que más se repite entre los comienzos) y qué parte calza ahí
  function shift(a, b) {
    var n = 760, h = new Uint16Array(n + 1), i, j = 0, k, bi = 0; if (!a.length || !b.length) return { o: 0, q: 0 };
    for (i = 0; i < a.length; i++) { while (j < b.length && b[j] < a[i] - 95) j++; for (k = j; k < b.length && b[k] < a[i] + 95; k++) h[Math.floor((b[k] - a[i] + 95) * 4)]++; }
    for (i = 0; i < n; i++) if (h[i] + h[i + 1] > h[bi] + h[bi + 1]) bi = i;
    var o = (bi + 1) / 4 - 95; return { o: o, q: hit(a, b, o, 0.4) };
  }
  // subs: [{ l, u, c }] → las posibles en ese idioma, la mejor primero: [{ x: sub, r: velocidad, d: corrida de entrada, w: respaldo }]
  function guess(subs, lang, dur) {
    var H = [];
    subs.forEach(function (x) {
      var n = x.c.length; if (n < 40) return; var end = x.c[n - 1].s;
      [1, PAL].forEach(function (r) { if (end * r > dur * 0.6 && end * r < dur * 1.25) H.push({ x: x, r: r, d: 0, w: 0, fit: end * r < dur + (r === 1 ? 60 : 5), s: x.c.map(function (c) { return c.s * r; }) }); });
    });
    // La Bella y la Bestia (29-12): el único en español de esa copia venía 34 s corrido (sin el logo del comienzo). Comparado con
    // los demás textos se sabe al tiro: entra también corrido lo que diga la mayoría
    var M = [];
    H.forEach(function (h) {
      if (h.x.l !== lang) return; var seen = [];
      H.forEach(function (g) { if (g.x === h.x || g.r !== 1) return; var f = shift(h.s, g.s); if (Math.abs(f.o) < 5 || f.q < 0.5) return;
        var c = seen.filter(function (y) { return Math.abs(y.o - f.o) < 1.5; })[0]; if (c) c.n += f.q; else seen.push({ o: f.o, n: f.q }); });
      seen.sort(function (a, b) { return b.n - a.n; }).slice(0, 2).forEach(function (y) {
        var end = h.s[h.s.length - 1] + y.o; if (y.n < 1 || end > dur + 5 || end < dur * 0.6) return;
        M.push({ x: h.x, r: h.r, d: y.o, w: 0, fit: true, s: h.s.map(function (t) { return t + y.o; }) });
      });
    });
    H.concat(M).forEach(function (h) {
      if (!h.fit) return;
      H.forEach(function (g) { if (g.x !== h.x && (g.fit || h.d)) h.w += Math.max(0, (hit(h.s, g.s, 0, 0.5) - 0.35) / 0.65) * (g.r === 1 ? 1 : 0.4); });
      if (h.d) h.w *= 0.6; // corrida, tiene que ganar claro
      if (h.r !== 1) { h.w -= 0.5; return; }
      if (h.s[h.s.length - 1] > dur + 5) h.w = h.w * 0.3 - 0.5; // sigue hablando después del final
      // Existe la misma a velocidad de cine y también cabe: esta es de una copia acelerada
      if (h.d || h.s[h.s.length - 1] * PAL >= dur + 5) return;
      var a = h.s.map(function (t) { return t * PAL; }), m = 0;
      H.forEach(function (g) { if (g.x !== h.x && g.r === 1) for (var o = -1.5; o <= 1.5; o += 0.5) m = Math.max(m, hit(a, g.s, o, 0.3)); });
      if (m > 0.4) h.w *= 0.3;
    });
    // Con el mismo respaldo, en español gana la que suena latina
    H = H.concat(M).filter(function (h) { return h.fit && h.x.l === lang; });
    H.forEach(function (h) { h.v = h.w + (lang === 'es' ? Math.max(-20, Math.min(20, latin(h.x.c))) / 40 : 0); h.s = null; });
    return H.sort(function (a, b) { return b.v - a.v; }).slice(0, 8);
  }
  // Con lo escuchado hasta ahora: ¿sigue siendo la que se ve (cur), un poco corrida, u otra? Correrla poco cuesta poco; saltar
  // a otra hora distinta, harto. → { cur, best } (S = parecido con las voces + respaldo; t = solo el parecido)
  function refine(wins, hyps, dur, cur) {
    var RR = [1, 0.999, 1.001], sec = 0, mid = 0, best = null; wins.forEach(function (w) { sec += w.sec; mid += (w.t0 + w.sec / 2) * w.sec; }); var k = Math.sqrt(sec); mid /= sec || 1;
    function lines(h) { if (!h.a) { var u = h.x.c.filter(function (c) { return !SOUND.test(c.t.trim()); }); var d = (h.d || 0) / h.r; h.a = u.map(function (c) { return c.s + d; }); h.b = u.map(function (c) { return Math.min(c.e, c.s + 0.6 + 0.07 * c.t.length) + d; }); } }
    function rate(h, r, o) { lines(h); var t = score(wins, h.a, h.b, h.r * r, o) * k; return { h: h, r: r, o: o, t: t, S: t + Math.min(h.w, 4) * 0.35 - gap(Math.max(Math.abs(o + (r - 1) * dur / 2), Math.abs(o + (r - 1) * mid))) - (r !== 1 ? 0.3 : 0) }; }
    function gap(a) { return a <= 5.5 ? Math.min(1.5, a * 0.4) : FAR; }
    hyps.forEach(function (h) { RR.forEach(function (r) { for (var i = -25; i <= 25; i++) { var x = rate(h, r, i * 0.2); if (!best || x.S > best.S) best = x; } });
      for (var i = 6; i <= 30; i += 0.3) for (var g = -1; g < 2; g += 2) { var x = rate(h, 1, g * i); if (x.S > best.S) best = x; } });
    var now = rate(cur.h, cur.r, cur.o), far = cur.h === best.h ? Math.abs((best.r - now.r) * dur / 2 + best.o - now.o) > 2 : now.t < best.t - 1;
    return { cur: best.S > now.S + (far ? 1.5 : 0.5) ? best : now, best: best };
  }

  // La hora fina de un calce ya elegido (±0,6 s). Se confirma SIEMPRE la mejor que se encontró, no la que estaba en pantalla
  function polish(wins, p) {
    var z = -1e9, o = p.o; for (var i = -15; i <= 15; i++) { var x = p.o + i * 0.04, v = score(wins, p.h.a, p.h.b, p.h.r * p.r, x); if (v > z) { z = v; o = x; } }
    return { h: p.h, r: p.r, o: o, t: p.t, S: p.S };
  }

  // ---------- textos ----------
  function secs(t) { var m = /(?:(\d+):)?(\d{1,2}):(\d{1,2})[.,](\d{1,3})/.exec(t || ''); return m ? (+m[1] || 0) * 3600 + m[2] * 60 + +m[3] + (m[4] + '00').slice(0, 3) / 1000 : null; }
  var AD = /opensubtitles|subdivx|subscene|tusubtitulo|addic7ed|yify|yts\.|www\.|https?:\/\/|sincronizad[oa] por|subt[ií]tulos? (?:por|de|descargados?)|traducid[oa] por|synced|subtitles? by|corrected by/i;
  function parse(text) {
    var out = [];
    String(text || '').replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n').split(/\n[ \t]*\n+/).forEach(function (b) {
      var l = b.split('\n'), i = 0; while (i < l.length && l[i].indexOf('-->') < 0) i++;
      if (i >= l.length) return;
      var p = l[i].split('-->'), s = secs(p[0]), e = secs(p[1]), t = l.slice(i + 1).join('\n').replace(/\{\\?[^}]*\}|<\/?[a-zA-Z][^>]*>/g, '').trim();
      if (s != null && e > s && t && !AD.test(t)) out.push({ s: s, e: e, t: t });
    });
    return out.sort(function (a, b) { return a.s - b.s; });
  }
  var L = 'a-záéíóúñü';
  var SPAIN = new RegExp('(^|[^' + L + '])(vosotr[oa]s|vuestr[oa]s?|os|sois|estáis|habéis|tenéis|vais|tíos?|joder|gilipollas|vale|coged?|coño|ordenador|móvil|[' + L + ']+(áis|éis))(?![' + L + '])', 'i');
  var LATIN = new RegExp('(^|[^' + L + '])(ustedes|carajo|demonios|maldito sea|celular|computadora|auto|carro|apúrense|vengan|miren|oigan|esperen|chicos|okey|enojad[oa])(?![' + L + '])', 'i');
  function latin(cues) { var x = 0; cues.forEach(function (c) { if (SPAIN.test(c.t)) x--; if (LATIN.test(c.t)) x++; }); return x * 1000 / Math.max(1, cues.length); }

  var lists = {}, texts = {};
  // key: «movie/tt…» o «series/tt…:t:c» → { es: [url], en: [url] } (null si no respondió)
  function list(key) {
    if (lists[key]) return Promise.resolve(lists[key]);
    return fetchText(BASE + key + '.json').then(function (t) {
      var out = { es: [], en: [] };
      (JSON.parse(t).subtitles || []).forEach(function (s) {
        var l = /^(spa|spl|ea|es)$/.test(s.lang) ? 'es' : /^(eng|en)$/.test(s.lang) ? 'en' : null;
        if (!l || !/^http/.test(s.url || '') || /\b(cd|part|parte|disc)[ ._-]?[1-4]\b/i.test((s.subtitleFileName || '') + ' ' + (s.movieReleaseName || ''))) return;
        if (out[l].length < MAX_SUBS && out[l].indexOf(s.url) < 0) out[l].push(s.url);
      });
      return (lists[key] = out);
    }).catch(function () { return null; });
  }
  // Los que la fuente del título trae aparte (31-12): al pasar a la copia en inglés se siguen ofreciendo, calzados con ella
  var lent = {};
  function add(key, subs, get) {
    var h = lists[key]; if (!h) return; var out = { es: h.es, en: h.en };
    ['es', 'en'].forEach(function (l) {
      var more = subs.filter(function (s) { return String(s.lang || '').toLowerCase().split('-')[0] === l && !/forced|forzad/i.test((s.label || '') + s.url) && !/\.(ass|ssa|ttml|dfxp)($|[?#])/i.test(s.url) && h[l].indexOf(s.url) < 0; }).slice(0, 3).map(function (s) { lent[s.url] = get; return s.url; });
      out[l] = more.concat(h[l]);
    });
    lists[key] = out; delete warms[key];
  }
  function cuesOf(url) {
    if (texts[url]) return Promise.resolve(texts[url]);
    return (lent[url] || fetchText)(url).then(function (t) { return (texts[url] = parse(t)); }, function () { return []; });
  }
  // Los textos de un título, todos a la vez (español e inglés). Al abrir el panel ya se van bajando: al elegir, salen al tiro.
  // Los que tardan más de 2,5 s no se esperan
  var warms = {};
  function warm(key) {
    return warms[key] || (warms[key] = list(key).then(function (l) {
      var all = [], jobs = [];
      ['es', 'en'].forEach(function (g) { ((l && l[g]) || []).forEach(function (u) { jobs.push(cuesOf(u).then(function (c) { if (c.length) all.push({ l: g, u: u, c: c }); })); }); });
      return Promise.race([Promise.all(jobs), wait(2500).then(function () { return all.length ? 0 : Promise.all(jobs); })]).then(function () { if (!all.length || all.length < jobs.length) delete warms[key]; return all.slice(); });
    }));
  }
  function fetchText(url) {
    return new Promise(function (ok, no) {
      var x = new XMLHttpRequest(); x.open('GET', url, true); x.timeout = 12000;
      x.onload = function () { if (x.status === 200) ok(x.responseText); else no(new Error('HTTP ' + x.status)); }; x.onerror = x.ontimeout = function () { no(new Error('red')); }; x.send();
    });
  }

  // ---------- el sonido ----------
  function abs(b, u) { try { return new URL(u, b).toString(); } catch (e) { return u; } }
  // Qué lista escuchar: la de audio elegida, o la calidad más liviana. null = el maestro ya es una lista de trozos
  function pick(master, url, audio) {
    var m, re = /#EXT-X-MEDIA:[^\n]*TYPE=AUDIO[^\n]*/g, any = null;
    while ((m = re.exec(master))) { var u = (/URI="([^"]*)"/.exec(m[0]) || [])[1]; if (!u) continue; if (!any || (/NAME="([^"]*)"/.exec(m[0]) || [])[1] === audio) any = u; }
    if (any) return abs(url, any);
    var best = null; re = /#EXT-X-STREAM-INF:([^\n]*)\n+([^#\s][^\n]*)/g;
    while ((m = re.exec(master.replace(/\r/g, '')))) { var bw = +(/[:,]BANDWIDTH=(\d+)/.exec(':' + m[1]) || [])[1] || 1e9; if (!best || bw < best.bw) best = { bw: bw, u: m[2].trim() }; }
    return best ? abs(url, best.u) : null;
  }
  function segments(text, url) {
    var t = 0, d = 0, key = null, map = null, seq = +(/#EXT-X-MEDIA-SEQUENCE:(\d+)/.exec(text) || [0, 0])[1], out = [], bad = false;
    text.split('\n').forEach(function (l) {
      l = l.trim(); if (!l) return;
      if (l.indexOf('#EXTINF:') === 0) d = parseFloat(l.slice(8)) || 0;
      else if (l.indexOf('#EXT-X-BYTERANGE') === 0) bad = true;
      else if (l.indexOf('#EXT-X-KEY:') === 0) key = /METHOD=AES-128/.test(l) ? { u: abs(url, (/URI="([^"]*)"/.exec(l) || [])[1]), iv: (/IV=0x([0-9a-f]+)/i.exec(l) || [])[1] } : /METHOD=NONE/.test(l) ? null : (bad = true, null);
      else if (l.indexOf('#EXT-X-MAP:') === 0) map = abs(url, (/URI="([^"]*)"/.exec(l) || [])[1]);
      else if (l[0] !== '#') { out.push({ t: t, d: d, u: abs(url, l), key: key, map: map, n: seq++ }); t += d; }
    });
    return bad || !/#EXT-X-ENDLIST/.test(text) ? [] : out;
  }
  // El audio AAC de un trozo .ts, suelto (ADTS)
  function tsAudio(b) {
    var p = 0, pmt = -1, pid = -1, parts = [], len = 0, on = false;
    while (p < b.length && !(b[p] === 0x47 && (p + 188 >= b.length || b[p + 188] === 0x47))) p++;
    for (; p + 188 <= b.length; p += 188) {
      if (b[p] !== 0x47) continue;
      var id = ((b[p + 1] & 31) << 8) | b[p + 2], start = b[p + 1] & 64, ad = (b[p + 3] >> 4) & 3, o = p + 4, end = p + 188;
      if (!(ad & 1)) continue; if (ad & 2) o += 1 + b[o]; if (o >= end) continue;
      if (id === 0 && start) { o += 1 + b[o]; pmt = ((b[o + 10] & 31) << 8) | b[o + 11]; }
      else if (id === pmt && start && pid < 0) {
        o += 1 + b[o]; var stop = Math.min(end, o + 3 + (((b[o + 1] & 15) << 8) | b[o + 2]) - 4), q = o + 12 + (((b[o + 10] & 15) << 8) | b[o + 11]);
        for (; q + 5 <= stop; q += 5 + (((b[q + 3] & 15) << 8) | b[q + 4])) if (b[q] === 15) { pid = ((b[q + 1] & 31) << 8) | b[q + 2]; break; }
      } else if (id === pid) {
        if (start) { on = b[o] === 0 && b[o + 1] === 0 && b[o + 2] === 1; o += 9 + b[o + 8]; }
        if (on && o < end) { parts.push(b.subarray(o, end)); len += end - o; }
      }
    }
    var out = new Uint8Array(len), k = 0; parts.forEach(function (x) { out.set(x, k); k += x.length; });
    return out;
  }
  function sound(bytes, map) {
    var ts = bytes[0] === 0x47 || bytes[188] === 0x47, d = ts ? tsAudio(bytes) : bytes;
    if (!ts && map) { d = new Uint8Array(map.length + bytes.length); d.set(map); d.set(bytes, map.length); }
    if (!d.length) return Promise.reject(new Error('sin audio'));
    var C = window.OfflineAudioContext || window.webkitOfflineAudioContext, ctx;
    try { ctx = new C(2, 1, 16000); } catch (e) { ctx = new C(2, 1, 44100); } // los más viejos no aceptan 16 kHz
    var ab = d.buffer.byteLength === d.length ? d.buffer : d.buffer.slice(d.byteOffset, d.byteOffset + d.length);
    return new Promise(function (ok, no) { var p = ctx.decodeAudioData(ab, ok, function (e) { no(e || new Error('no se pudo leer el audio')); }); if (p && p.catch) p.catch(function () {}); });
  }
  function decrypt(s, bytes, load) {
    if (!s.key) return Promise.resolve(bytes);
    if (!window.crypto || !crypto.subtle) return Promise.reject(new Error('cifrado'));
    var iv = new Uint8Array(16), i; if (s.key.iv) { var h = ('0'.repeat(32) + s.key.iv).slice(-32); for (i = 0; i < 16; i++) iv[i] = parseInt(h.substr(i * 2, 2), 16); } else { var n = s.n; for (i = 15; n && i > 7; i--) { iv[i] = n & 255; n = Math.floor(n / 256); } }
    return load(s.key.u).then(function (k) { return crypto.subtle.importKey('raw', k, 'AES-CBC', false, ['decrypt']); })
      .then(function (k) { return crypto.subtle.decrypt({ name: 'AES-CBC', iv: iv }, k, bytes); }).then(function (r) { return new Uint8Array(r); });
  }
  function wait(ms) { return new Promise(function (ok) { setTimeout(ok, ms); }); }

  // Los pesos del detector, de la web (una vez; después los guarda el navegador). Si no llegan, se sigue sin él
  function loadNet(o) {
    if (net) return Promise.resolve();
    var u = o.net || (typeof location !== 'undefined' && /^https?:$/.test(location.protocol) && !/^(127|localhost)/.test(location.hostname) ? '' : 'https://tvchile.pages.dev') + '/voz.bin';
    return new Promise(function (ok) {
      var x = new XMLHttpRequest(); x.open('GET', u, true); x.responseType = 'arraybuffer'; x.timeout = 15000;
      x.onload = function () { try { if (x.response && x.response.byteLength === 251780) setNet(x.response); } catch (e) {} ok(); }; x.onerror = x.ontimeout = function () { ok(); }; x.send();
    });
  }

  // ---------- sin español: el inglés traducido (29-12, SubTr.kt) ----------
  // La API lo traduce de a 24 frases y lo guarda para todos los equipos. Solo se pide lo que se ve y los próximos 5 min.
  // cues: se les va poniendo su texto en español (.es). → { first: Promise<bool>, stop }
  function translator(cues, o) {
    var N = 24, state = [], fails = [], going = 0, off = false, timer, done, told = false;
    var first = new Promise(function (ok) { done = function (x) { if (!told) { told = true; ok(x); } }; });
    function at(t) { var lo = 0, hi = cues.length; while (lo < hi) { var m = (lo + hi) >> 1; if (cues[m].e <= t) lo = m + 1; else hi = m; } return Math.floor(Math.max(0, Math.min(lo, cues.length - 1)) / N); }
    function load(p) {
      var part = cues.slice(p * N, p * N + N); state[p] = 1; going++;
      o.translate(part.map(function (c) { return c.t; })).then(function (r) {
        if (r && r.off) off = true;
        if (!r || !r.t || r.t.length !== part.length) throw new Error('sin traducción');
        part.forEach(function (c, i) { c.es = r.t[i].replace(/ *\/\/ */g, '\n'); }); state[p] = 2;
      }).catch(function () { fails[p] = (fails[p] || 0) + 1; state[p] = 3; setTimeout(function () { state[p] = 0; }, 2000); }).then(function () { going--; turn(); });
    }
    // Hora del texto: la del video menos lo corrido
    function turn() {
      if (!o.alive()) return stop();
      var f = o.fit(), t = (o.pos() - f.offset) / f.rate, now = at(t);
      for (var p = now; !off && going < 2 && p * N < cues.length && (p === now || cues[p * N].s < t + 300); p++) if (!state[p] && !(fails[p] >= 3)) load(p);
      if (state[now] === 2) done(true); else if (off || fails[now] >= 3) done(false);
    }
    function stop() { clearInterval(timer); done(false); }
    timer = setInterval(turn, 400); setTimeout(turn, 0);
    return { cues: cues, first: first, stop: stop };
  }

  // ¿Se puede ofrecer «Español»? Solo inglés: si la API lo puede traducir hoy o ya lo tiene traducido entero. ask(texts|null) → Promise<bool>
  var trs = {};
  function askTr(key, dur, ask) {
    var h = lists[key]; if (!h || h.es.length || !h.en.length || trs[key] != null) return Promise.resolve(false);
    trs[key] = false;
    return ask(null).then(function (on) { return on || warm(key).then(function (subs) { var g = guess(subs, 'en', dur)[0]; return g ? ask(g.x.c.map(function (c) { return c.t; })) : false; }); })
      .then(function (on) { trs[key] = !!on; return !!on; }, function () { return false; });
  }
  // Los idiomas que se pueden ofrecer
  function langs(key) { var h = lists[key]; return !h ? [] : ['es', 'en'].filter(function (l) { return h[l].length || l === 'es' && trs[key] === true; }); }

  // o = { key, lang, url (null = no se puede escuchar aparte), master, audio, duration, copy, bytes(url) → Promise<ArrayBuffer>,
  //       translate([frase]) → Promise<{ t: [traducida] } | { off: true }>, pos() → segundo del video,
  //       text(url), allow() → bool, alive() → bool, show({ cues, rate, offset }), shared, share }
  // show se llama AL TIRO con el que calza según los demás subtítulos, y otra vez solo si el sonido dice que hay que corregirlo.
  // → Promise<lo último mostrado | null> cuando ya no hay nada más que revisar
  function find(o, noSpanish) {
    var store = 'subsync3', src = o.lang, id, saved = {}, last = null, tr = null, others = null;
    function idOf(l) { return [o.key, l, o.copy, Math.round(o.duration)].join('|'); }
    try { saved = JSON.parse(localStorage.getItem(store) || '{}'); } catch (e) {}
    function show(cues, rate, off) {
      if (!o.alive()) return last;
      last = { cues: cues.map(function (c) { return { s: c.s * rate + off, e: c.e * rate + off, get t() { return src === o.lang ? c.t : c.es || ''; } }; }), rate: rate, offset: off };
      if (src !== o.lang) { // en español no hay: el inglés traducido sale cuando llega el primer pedazo
        if (!tr || tr.cues !== cues) { if (tr) tr.stop(); tr = translator(cues, { translate: o.translate, pos: o.pos, alive: o.alive, fit: function () { return last; } }); }
        var mine = tr; mine.first.then(function (ok) { if (ok && tr === mine && o.show && o.alive()) o.show(last); });
      } else if (o.show) o.show(last);
      return last;
    }
    // Lo que ya se calzó con esta misma copia del video, aquí o en otro equipo (o.shared)
    function known(l) {
      id = idOf(l); if (saved[id]) return Promise.resolve(saved[id]); if (!o.shared) return Promise.resolve(null);
      others = others || o.shared(o.key + '|' + o.copy + '|' + Math.floor(o.duration)).catch(function () { return null; });
      return Promise.race([wait(1500), others.then(function (f) { f = f && f[l]; return f ? { u: f[0], r: f[1], o: f[2] } : null; })]);
    }
    var can = o.lang === 'es' && o.translate && o.pos;
    var texts = warm(o.key);
    var mine = (noSpanish ? Promise.resolve(null) : known(src)).then(function (g) {
      return g || !can ? g : list(o.key).then(function (l) { if (!l || !l.en.length || l.es.length && !noSpanish) return null; src = 'en'; return known('en'); });
    });
    function end2(r) { return !r || src === o.lang || !tr ? r : tr.first.then(function (ok) { return ok ? r : null; }); }
    return mine.then(function (g) { return !g ? null : cuesOf(g.u).then(function (c) { return c.length ? show(c, g.r, g.o) : null; }); }).then(function (r) {
      if (r) return r;
      return texts.then(function (subs) {
        var hyps = guess(subs, src, o.duration);
        if (!hyps.length && can && src === 'es') { hyps = guess(subs, 'en', o.duration); if (hyps.length) { src = 'en'; id = idOf(src); } }
        if (!hyps.length || !o.alive()) return null;
        var cur = { h: hyps[0], r: 1, o: 0 }, shown = null;
        // Se cambia lo que se ve solo si es otro texto o se corre más de 0,15 s en alguna parte
        function put(sure) {
          var c = cur, rate = c.h.r * c.r, off = c.o + (c.h.d || 0) * c.r;
          if (!shown || shown.h !== c.h || Math.abs(c.o - shown.o) > 0.15 || Math.abs((c.r - shown.r) * o.duration + c.o - shown.o) > 0.15) { shown = c; show(c.h.x.c, rate, off); }
          if (!sure) return;
          var u = c.h.x.u;
          try { if (Object.keys(saved).length > 100) saved = {}; saved[id] = { u: u, r: rate, o: off }; localStorage.setItem(store, JSON.stringify(saved)); } catch (e) {}
          if (sure === 1 && o.share && !lent[u]) try { o.share({ k: o.key + '|' + o.copy + '|' + Math.floor(o.duration), lang: src, u: u, r: rate, o: off }); } catch (e) {}
        }
        put(0);
        if (o.duration < 300 || !o.url) return last;
        return loadNet(o).then(function () { return listen(o); }).then(function (segs) {
          if (!segs.length) return last;
          // Pedazos de trozos enteros (15 s o más): 8 repartidos por toda la película y otros 8 entremedio por si hacen falta
          var plan = [], wins = [], k = 0, fails = 0, best = null; [0.3, 0.75].forEach(function (x) { [4, 1, 6, 3, 0, 5, 2, 7].forEach(function (i) { plan.push((0.03 + 0.92 * (i + x) / 8) * o.duration); }); });
          function turn() {
            if (!o.alive() || fails > 3) return last;
            if (k >= plan.length) return end();
            return hear(o, segs, plan[k++]).then(function (w) { wins.push(w); }, function () { fails++; }).then(function () {
              if (!o.alive()) return last;
              if (!wins.length) return turn();
              var f = refine(wins, hyps, o.duration, cur); cur = f.cur; best = f.best;
              if (wins.length >= 3 && best.S > SURE) { cur = polish(wins, best); put(1); return last; }
              put(0);
              // Con 2 min escuchados y nada claro: puede que todos vengan corridos. Se busca en ±90 s, uno por uno
              return wins.length === 8 && best.t < WEAK ? wide().then(function (y) { return y ? last : turn(); }) : turn();
            });
          }
          function wide() {
            var i = 0, good = null, tried = [];
            return (function each() {
              while (i < hyps.length && tried.indexOf(hyps[i].x) >= 0) i++;
              if (i >= hyps.length || !o.alive()) return Promise.resolve(!!good);
              var h = hyps[i]; tried.push(h.x);
              return align(wins, h.x.c).then(function (f) { if (f.sure && (!good || f.z > good.z)) { good = f; cur = { h: { x: h.x, r: f.rate, w: 0 }, r: 1, o: f.offset }; } return each(); });
            })().then(function (y) { if (y) put(1); return y; });
          }
          // Escuchado todo: lo que se ve no calza con ninguna voz → no se deja uno corrido
          function end() { if (best && best.S < 2) {
            // Ninguno en español es de esta copia: queda el inglés traducido
            if (can && src === 'es' && ((lists[o.key] || {}).en || []).length) return find(o, true);
            if (tr) tr.stop(); if (o.show) o.show(null); return null; } if (best && best.S >= 3.2) { cur = polish(wins, best); put(2); } else put(0); return last; }
          return turn();
        });
      });
    }).then(end2);
  }
  function listen(o) {
    var u = o.master ? pick(o.master, o.url, o.audio) : null;
    var got = u ? o.text(u) : o.master ? Promise.resolve(o.master) : o.text(o.url);
    return got.then(function (t) {
      if (!u && /#EXT-X-STREAM-INF/.test(t)) { u = pick(t, o.url, o.audio); return u ? o.text(u).then(function (x) { return segments(x, u); }) : []; }
      return segments(t, u || o.url);
    }).catch(function () { return []; });
  }
  function hear(o, segs, from) {
    var j = 0, sum = 0, use = []; while (j < segs.length - 1 && segs[j].t + segs[j].d <= from) j++;
    while (j < segs.length && sum < 14) { use.push(segs[j]); sum += segs[j++].d; }
    var q = [], v = [], i = 0, maps = {}, got = [];
    if (!use.length) return Promise.reject(new Error('sin trozos'));
    function free() { return o.alive() && !o.allow() ? wait(400).then(free) : Promise.resolve(); }
    // El trozo siguiente se va bajando mientras se lee este (dos conexiones)
    function load(j) { if (use[j] && !got[j]) { got[j] = o.bytes(use[j].u); got[j].catch(function () {}); } return got[j]; }
    function next() {
      if (i >= use.length || !o.alive()) return Promise.resolve();
      var at = i, s = use[i++];
      return free().then(function () { return s.map ? (maps[s.map] = maps[s.map] || o.bytes(s.map)) : null; }).then(function (m) {
        var mine = load(at); load(at + 1); got[at] = 1;
        return mine.then(function (b) { return decrypt(s, new Uint8Array(b), o.bytes); }).then(function (b) { return sound(b, m && new Uint8Array(m)); });
      }).then(function (a) {
        var l = a.getChannelData(a.numberOfChannels >= 6 ? 2 : 0), r = a.numberOfChannels === 2 ? a.getChannelData(1) : l, x = voice(l, r, a.sampleRate);
        // Cada trozo en su lugar exacto (lo que sobra o falta por el cambio de trozo no corre a los demás)
        var end = Math.round((s.t + s.d - use[0].t) / HOP);
        function put(a, y) { y.forEach(function (z) { if (a.length < end) a.push(z); }); while (a.length && a.length < end) a.push(a[a.length - 1]); }
        put(v, x);
        return talk(l, r, a.sampleRate).then(function (y) { if (y) put(q, y); return next(); });
      });
    }
    return next().then(function () { return win(use[0].t, v, q.length === v.length ? q : null); });
  }

  function keyOf(type, id, season, episode) { return !/^tt\d+$/.test(id || '') ? null : type === 'series' ? (episode ? 'series/' + id + ':' + season + ':' + episode : null) : 'movie/' + id; }
  return { find: find, list: list, add: add, warm: warm, guess: guess, refine: refine, known: function (k) { return lists[k] || null; }, askTr: askTr, langs: langs, keyOf: keyOf, align: align, parse: parse, latin: latin, voice: voice, win: win, segments: segments, setNet: setNet, talk: talk, Ears: Ears, pick: pick, tsAudio: tsAudio };
})();
if (typeof window !== 'undefined') window.SubSync = SubSync;
