-- 16-12 (pedido del usuario: «haz que aparezca igual», «solo para este caso en específico, no como regla», «sin una
-- actualización de app, que a todas les aparezca incluso desactualizadas»): Avengers: Doomsday (tt21357150) se estrena
-- el 18-12 y hoy solo existe en GnulaHD como copia de cine (CAM) en inglés con subtítulos en español pegados en la
-- imagen («Avengers Doomsday.2026.VOSE», 2 h 29 min; revisado con imágenes del video). Ninguna fuente la tiene en
-- latino y la app solo toma lo latino de GnulaHD, así que no aparecía.
-- Excepción SOLO para este título, sin tocar código:
--   1) el título entra al catálogo y al buscador, visible y «de confianza» (checked = TRUSTED + 1, verify.js: la
--      verificación periódica no lo vuelve a tomar y un /dead no lo oculta);
--   2) sus servidores de GnulaHD quedan como videos guardados (hosters.js, kv emb:): las apps desde la 1.9.333 (y la
--      LG) los abren directo como «Vidara/Savefiles/Filemoon/Voe guardado».
-- DESHACER (cuando salga en latino, para que lo subtitulado no le gane la carrera):
--   DELETE FROM kv WHERE key = 'emb:movie:tt21357150';
--   UPDATE titles SET checked = 0 WHERE type = 'movie' AND id = 'tt21357150';
INSERT OR IGNORE INTO titles (type, id, title, year, poster)
  VALUES ('movie', 'tt21357150', 'Avengers: Doomsday', 2026, 'https://image.tmdb.org/t/p/w500/jzPwsojjFStf5lR5Nm07w2hH56G.jpg');
UPDATE titles SET ok = 1, checked = 8000000000000001 WHERE type = 'movie' AND id = 'tt21357150';
-- Fila básica del buscador (rowid = número de IMDb × 2, popularidad 0, como saveTitles); enrich.js la completa después
INSERT OR REPLACE INTO search_fts (rowid, names, people, tags, type, id, title, year, poster, pop)
  VALUES (42714300, 'avengers doomsday', '', '', 'movie', 'tt21357150', 'Avengers: Doomsday', 2026,
          'https://image.tmdb.org/t/p/w500/jzPwsojjFStf5lR5Nm07w2hH56G.jpg', 0);
INSERT OR IGNORE INTO enrich_queue (type, id) VALUES ('movie', 'tt21357150');
INSERT OR REPLACE INTO state (key, value) VALUES ('enrich', '1');
-- Vidara primero (1080p, el que se probó), después Savefiles, Filemoon y Voe (apps 1.9.476+)
INSERT OR REPLACE INTO kv (key, value, fresh, expires) VALUES ('emb:movie:tt21357150',
  '[{"h":"vidara","c":"XNT32mS9NmVTC","at":1797465142000},{"h":"savefiles","c":"hdw1oy6avoph","at":1797465142000},{"h":"filemoon","c":"mboprd0k1am4","at":1797465142000},{"h":"voe","c":"xqtisryns5bf","at":1797465142000}]',
  4102444800000, 4102444800000);
