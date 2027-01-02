-- 02-01-2027 (el usuario: «la cerré y volví a abrir, sigue igual»): Dragon Ball (1986) ya tiene sus capítulos en la
-- API (salen de TMDB), pero los equipos guardaron la ficha vieja sin capítulos (no vence y queda 30 min en memoria).
-- Va en /v1/edits (epmap:recent) para que la borren y la pidan de nuevo. Desde ahora la API lo hace sola cuando una
-- serie sin capítulos pasa a tenerlos (catalog.js, getDetails).
UPDATE kv SET value = json_set(value, '$.tt0088509', CAST(strftime('%s', 'now') AS INTEGER) * 1000) WHERE key = 'epmap:recent';
INSERT OR REPLACE INTO state (key, value) VALUES ('editsv', CAST(CAST(strftime('%s', 'now') AS INTEGER) * 1000 AS TEXT));
