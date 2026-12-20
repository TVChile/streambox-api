-- 20-12: igual que la 0042, para la APK 1.9.495 / LG y Samsung 1.11.58 («Casa» se puede renombrar, código de invitación
-- en celulares angostos y la ventana de Filemoon). Todos los equipos que no estén ya en esas versiones. Consumo: 1 escritura
-- por equipo, una sola vez.
UPDATE fam_devices
SET cmd = '{"t":"update","at":1797739200000,"got":0}'
WHERE COALESCE(app, '') NOT IN ('1.9.495', '1.11.58');
