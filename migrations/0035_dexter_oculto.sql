-- 14-12 (pedido del usuario: «quita Dexter de la API por un momento»): Dexter (serie original, tt0773262) oculto.
-- Año 9999 = «aún no se estrena» para verify.js (NOT_FUTURE): ninguna verificación, catálogo ni play lo vuelve a
-- mostrar solo. Para devolverlo: UPDATE titles SET year = 2006, ok = 1, checked = 0 WHERE type = 'series' AND id = 'tt0773262';
UPDATE titles SET ok = 0, checked = 0, year = 9999 WHERE type = 'series' AND id = 'tt0773262';
