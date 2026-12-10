// Arranque de la app de Samsung con «código que se actualiza» (10-12, pedido del usuario: «quiero actualizar la app desde
// configuración»). Tizen no deja que una app instale un paquete (.wgt) nuevo por sí sola (el permiso es solo de Samsung),
// pero la app SÍ puede bajar su propio código nuevo: Configuración → «Buscar actualizaciones» baja
// tvchile.pages.dev/samsung/code.json (pantallas, estilos y programas de la app, ~450 KB) y lo guarda en la TV; al
// reiniciarse, este archivo arranca con ese código en vez del que vino en el paquete. Las librerías, imágenes, letras y
// el servicio siguen siendo los del paquete: si una versión nueva los cambia (`pkg` distinto), hay que reinstalar el
// .wgt desde el celular (el aviso lo dice).
// Seguridad: si el código guardado no llega a funcionar 12 s seguidos 2 veces, se borra y vuelve el del paquete.
(function () {
  var PKG_V = '@VERSION@', PKG_HASH = '@PKG@', SCRIPTS = @SCRIPTS@;
  function newer(a, b) {
    var x = String(a).split('.'), y = String(b).split('.');
    for (var i = 0; i < Math.max(x.length, y.length); i++) { var d = (parseInt(x[i], 10) || 0) - (parseInt(y[i], 10) || 0); if (d) return d > 0; }
    return false;
  }
  function drop() { try { localStorage.removeItem('tvcode'); localStorage.removeItem('tvcode_fail'); } catch (e) {} }
  var code = null;
  try {
    var raw = localStorage.getItem('tvcode');
    if (raw) {
      code = JSON.parse(raw);
      if (!code || !code.scripts || code.pkg !== PKG_HASH || !newer(code.version, PKG_V) ||
          (parseInt(localStorage.getItem('tvcode_fail') || '0', 10) >= 2)) { drop(); code = null; }
    }
  } catch (e) { drop(); code = null; }

  window.TVBOOT = {
    pkgVersion: PKG_V, pkg: PKG_HASH, version: code ? code.version : PKG_V, stored: !!code, newer: newer,
    save: function (c) { localStorage.setItem('tvcode', JSON.stringify(c)); localStorage.setItem('tvcode_fail', '0'); },
    reload: function () { location.reload(); }
  };
  function esc(t) { return String(t).replace(/<\/script/gi, '<\\/script'); }

  if (!code) { SCRIPTS.forEach(function (s) { document.write('<script src="' + s + '"><\/script>'); }); return; }

  // Código guardado: cuenta un intento; si la app sigue viva 12 s, vale
  try { localStorage.setItem('tvcode_fail', String((parseInt(localStorage.getItem('tvcode_fail') || '0', 10)) + 1)); } catch (e) {}
  setTimeout(function () { try { localStorage.setItem('tvcode_fail', '0'); } catch (e) {} }, 12000);
  // Estilos y pantalla nuevos (lo que el paquete trae antes de este archivo se cambia por lo guardado)
  var me = document.currentScript, body = document.body;
  Array.prototype.slice.call(body.childNodes).forEach(function (n) { if (n !== me) body.removeChild(n); });
  me.insertAdjacentHTML('beforebegin', code.body);
  var link = document.querySelector('link[rel=stylesheet]');
  var st = document.createElement('style'); st.textContent = code.css;
  if (link) link.parentNode.replaceChild(st, link); else document.head.appendChild(st);
  // Programas: las librerías del paquete y los de la app guardados, en el mismo orden
  code.scripts.forEach(function (s) {
    if (s[1] === null) document.write('<script src="' + s[0] + '"><\/script>');
    else document.write('<script>' + esc(s[1]) + '\n//# sourceURL=' + s[0] + '\n<\/script>');
  });
})();
