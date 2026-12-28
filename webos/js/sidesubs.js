// Subtítulos que la fuente entrega APARTE del video (28-12, pedido del usuario: «haz que todas las fuentes entreguen todos
// sus subtítulos»; lo mismo que SideSubs.kt): Vimeos, StreamWish, Savefiles, Uqload… los traen en su página
// (`tracks:[{file:"…_spa.vtt",label:"Spanish",kind:"captions"}]`), otros en el JSON de donde se saca el video y los addons en
// `subtitles`. Quien saca un video los anota con su dirección (put) y el reproductor los suma al panel (of). 0 pedidos
// nuevos: salen de la misma respuesta; el archivo se baja al elegirlo.
var SideSubs = (function () {
  var map = {}, order = [];
  var EXT = /\.(vtt|srt)(?:$|[?#])/i; // los .ass no los sabe dibujar subs.js
  var NOT_SUB = /\/empty\.(?:srt|vtt)|_sli\.vtt|_search\.vtt|get_slides|thumb|sprite|storyboard|preview|chapter|\.(?:ass|ssa)(?:$|[?#])/i;
  var KEY = /subt|caption|\btracks?\b|texttrack/i;
  var NAMES = [['es', /^(spa|es|esp|spanish.*|español|espanol)$/i], ['en', /^(eng|en|english.*|ingl[eé]s)$/i], ['pt-br', /^(pob|pt-br|brazil.*|portugu.*bra.*)$/i], ['pt', /^(por|pt|portugu.*)$/i],
    ['fr', /^(fre|fra|fr|french|franc[eé]s)$/i], ['it', /^(ita|it|italian.*)$/i], ['de', /^(ger|deu|de|german|alem[aá]n)$/i], ['ja', /^(jpn|ja|jp|japanese|japon[eé]s)$/i], ['ko', /^(kor|ko|korean|coreano)$/i],
    ['zh', /^(chi|zho|zh|chinese|chino)$/i], ['ru', /^(rus|ru|russian|ruso)$/i], ['ar', /^(ara|ar|arabic|[aá]rabe)$/i], ['tr', /^(tur|tr|turkish|turco)$/i], ['nl', /^(dut|nld|nl|dutch)$/i], ['pl', /^(pol|pl|polish|polaco)$/i],
    ['sv', /^(swe|sv|swedish|sueco)$/i], ['da', /^(dan|da|danish)$/i], ['fi', /^(fin|fi|finnish)$/i], ['no', /^(nor|nob|no|nb|norwegian|noruego)$/i], ['cs', /^(cze|ces|cs|czech|checo)$/i], ['el', /^(gre|ell|el|greek|griego)$/i],
    ['he', /^(heb|he|iw|hebrew)$/i], ['hi', /^(hin|hi|hindi)$/i], ['hu', /^(hun|hu|hungarian)$/i], ['id', /^(ind|id|indonesian)$/i], ['ro', /^(rum|ron|ro|romanian)$/i], ['th', /^(tha|th|thai)$/i], ['uk', /^(ukr|uk|ukrainian)$/i], ['vi', /^(vie|vi|vietnamese)$/i]];
  function code(s) {
    s = String(s || '').trim(); if (!s) return '';
    if (/latin|latam|es-419|es-mx|es-la/i.test(s)) return 'es-419';
    if (/castell|castilian|european spanish|españa|es-es|spain/i.test(s)) return 'es-es';
    var t = s.replace(/\s*[\[(].*?[\])]|\s*\d+$/g, '');
    for (var i = 0; i < NAMES.length; i++) if (NAMES[i][1].test(t)) return NAMES[i][0];
    return /^[a-z]{2,3}(-[a-z0-9]{2,8})?$/i.test(t) ? t.toLowerCase() : '';
  }
  function make(base, u, lang, label) {
    u = String(u || '').trim();
    if (/^\/\//.test(u)) u = 'https:' + u;
    if (!/^https?:/.test(u)) { if (!base) return null; try { u = new URL(u, base).toString(); } catch (e) { return null; } }
    if (!/^https?:/.test(u) || NOT_SUB.test(u)) return null;
    var tail = (/_([a-z]{2,3})(?:_?\d+)?\.(?:vtt|srt)(?:$|[?#])/.exec(u) || [])[1];
    return { url: u, lang: code(lang) || code(label) || code(tail), label: label || lang || '' };
  }
  function uniq(list) { var seen = {}; return list.filter(function (s) { if (!s || seen[s.url]) return false; seen[s.url] = 1; return true; }); }
  function f(rx, s) { return (rx.exec(s) || [])[1]; }
  // De una página ya bajada; `unpacked` = su script empaquetado, decodificado como texto
  function inPage(html, unpacked, base) {
    var text = (String(html || '') + '\n' + (unpacked || '')).replace(/\\\//g, '/').replace(/\\'/g, "'").replace(/\\"/g, '"'), out = [], m, re = /\{[^{}]{4,1500}\}/g;
    while ((m = re.exec(text))) {
      var o = m[0], kind = f(/["']?\bkind["']?\s*:\s*["']([^"']*)["']/, o), u = f(/["']?\b(?:file|src|url|link)["']?\s*:\s*["']([^"']+)["']/, o);
      if (!u || (kind && !/^(captions|subtitles)$/i.test(kind)) || (!kind && !EXT.test(u))) continue;
      out.push(make(base, u, f(/["']?\b(?:srclang|language|lang|code)["']?\s*:\s*["']([^"']*)["']/, o), f(/["']?\b(?:label|name|title)["']?\s*:\s*["']([^"']*)["']/, o)));
    }
    re = /<track\b[^>]*>/gi;
    while ((m = re.exec(text))) {
      var k = f(/\bkind\s*=\s*["']([^"']*)["']/i, m[0]), s = f(/\bsrc\s*=\s*["']([^"']*)["']/i, m[0]);
      if (s && (!k || /^(captions|subtitles)$/i.test(k))) out.push(make(base, s, f(/\bsrclang\s*=\s*["']([^"']*)["']/i, m[0]), f(/\blabel\s*=\s*["']([^"']*)["']/i, m[0])));
    }
    var r = f(/MDCore\.remotesub\s*=\s*"([^"]+)"/, text); if (r) out.push(make(base, r));
    return uniq(out);
  }
  // De un JSON: bajo «subtitles», «captions», «tracks»… o cualquier dirección .vtt/.srt
  function inJson(node, base) {
    var out = [];
    function str(o, ks) { for (var i = 0; i < ks.length; i++) if (typeof o[ks[i]] === 'string' && o[ks[i]]) return o[ks[i]]; return null; }
    function walk(n, key, hint, d) {
      if (n == null || d > 12) return;
      if (typeof n === 'string') { if (EXT.test(n) && n.indexOf('\n') < 0) out.push(make(base, n, hint ? key : null)); return; }
      if (typeof n !== 'object') return;
      if (Array.isArray(n)) { n.forEach(function (x) { walk(x, key, hint, d + 1); }); return; }
      var u = str(n, ['file', 'url', 'src', 'link']), kind = str(n, ['kind']);
      if (u && (!kind || /^(captions|subtitles)$/i.test(kind)) && (hint || EXT.test(u))) {
        out.push(make(base, u, str(n, ['lang', 'language', 'srclang', 'code']), str(n, ['label', 'name', 'title', 'display', 'languageName']))); return;
      }
      for (var k in n) walk(n[k], k, hint || KEY.test(k), d + 1);
    }
    walk(node, '', Array.isArray(node), 0);
    return uniq(out);
  }
  function put(url, list) {
    if (!url || !list || !list.length) return;
    if (!map[url]) { order.push(url); if (order.length > 60) delete map[order.shift()]; }
    map[url] = uniq((map[url] || []).concat(list)).slice(0, 60);
  }
  return { put: put, of: function (url) { return map[url] || []; }, inPage: inPage, inJson: inJson, code: code };
})();
