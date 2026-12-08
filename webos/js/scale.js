// Escala del escenario: igual que TvScale.kt. El diseño está en «dp de TV»: tienen que caber 540 de alto Y 1200 de
// ancho, así que la escala es la menor de las dos. En una TV 1920x1080: 1,6 (el escenario mide 1200 x 675).
(function () {
  var DESIGN_H = 540, DESIGN_W = 1200;
  function fit() {
    var w = window.innerWidth || 1920, h = window.innerHeight || 1080;
    var s = Math.min(h / DESIGN_H, w / DESIGN_W);
    var st = document.getElementById('stage');
    st.style.width = (w / s) + 'px';
    st.style.height = (h / s) + 'px';
    st.style.transform = 'scale(' + s + ')';
    window.TV_SCALE = s;
  }
  window.addEventListener('resize', fit);
  fit();
})();
