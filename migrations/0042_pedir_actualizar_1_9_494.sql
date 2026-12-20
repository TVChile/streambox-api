-- 20-12: igual que la 0041, para la APK 1.9.494 / LG y Samsung 1.11.57 (Filemoon sin el error que se arreglaba con
-- Reintentar). Todos los equipos que no estén ya en esas versiones. Consumo: 1 escritura por equipo, una sola vez.
UPDATE fam_devices
SET cmd = '{"t":"update","at":1797724800000,"got":0}'
WHERE COALESCE(app, '') NOT IN ('1.9.494', '1.11.57');
