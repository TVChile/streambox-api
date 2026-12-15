-- 15-12: «Valor sentimental» (tt27714581) no lo tiene ninguna fuente: videoapi.la y AllCalidad apuntan al mismo video de
-- Vimeos, que fue borrado («File is no longer available»). Se oculta ya (REGLA 2); la verificación lo vuelve a revisar
-- en 7 días y, si una fuente lo trae de verdad, vuelve solo.
UPDATE titles SET ok = 0, checked = CAST(strftime('%s','now') AS INTEGER) * 1000 WHERE type = 'movie' AND id = 'tt27714581';
