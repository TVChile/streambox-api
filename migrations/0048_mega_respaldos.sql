-- 01-01-2027 (pedido del usuario: «haz que Megatiempo y Meganoticias funcionen igual que Mega 2 pero en respaldo»):
-- la señal oficial de cada una (mega:<id de Mediastream>, la misma forma que Mega 2) queda como PRIMER respaldo;
-- el enlace principal no cambia. Las apps ya la saben abrir (Android desde la 1.9.176, LG/Samsung con Mega.PAGES).
UPDATE live_channels
SET backups = CASE WHEN backups IS NULL OR trim(backups) IN ('', '[]') THEN json_array(json_object('url', 'mega:561430ae330428c223687e1e'))
                   ELSE '[' || json_object('url', 'mega:561430ae330428c223687e1e') || ',' || substr(trim(backups), 2) END
WHERE id = 9 AND name = 'Meganoticias' AND url NOT LIKE 'mega:%' AND coalesce(backups, '') NOT LIKE '%mega:561430ae330428c223687e1e%';

UPDATE live_channels
SET backups = CASE WHEN backups IS NULL OR trim(backups) IN ('', '[]') THEN json_array(json_object('url', 'mega:56f97fc0b9bb39786b04a3b0'))
                   ELSE '[' || json_object('url', 'mega:56f97fc0b9bb39786b04a3b0') || ',' || substr(trim(backups), 2) END
WHERE id = 10 AND name = 'Mega Tiempo' AND url NOT LIKE 'mega:%' AND coalesce(backups, '') NOT LIKE '%mega:56f97fc0b9bb39786b04a3b0%';
