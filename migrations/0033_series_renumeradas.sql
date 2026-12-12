-- 12-12 (el usuario: «en Robots y abejas muestra Futurama: La gran película de Bender»): las series que ya tienen la
-- numeración de capítulos corregida (epmap.js) van en /v1/edits para que los equipos borren la ficha guardada con los
-- nombres viejos y, desde la app 1.9.433, lo guardado para reproducirlas. Se lee una sola vez el rango de claves
-- 'epmap:…' (por la clave primaria). Desde ahora lo agrega la API sola cuando cambia el mapa de una serie.
INSERT OR REPLACE INTO kv (key, value, fresh, expires)
SELECT 'epmap:recent',
  COALESCE((SELECT json_group_object(substr(key, 7), CAST(strftime('%s', 'now') AS INTEGER) * 1000)
    FROM kv WHERE key > 'epmap:' AND key < 'epmap;' AND key != 'epmap:recent' AND json_extract(value, '$.m') != '{}'), '{}'),
  CAST(strftime('%s', 'now') AS INTEGER) * 1000 + 3153600000000,
  CAST(strftime('%s', 'now') AS INTEGER) * 1000 + 3153600000000;
INSERT OR REPLACE INTO state (key, value) VALUES ('editsv', CAST(CAST(strftime('%s', 'now') AS INTEGER) * 1000 AS TEXT));
