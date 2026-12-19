-- 19-12, pedido del usuario: «Manda el aviso a todos los dispositivos que puedas para que actualicen».
-- Es lo mismo que «Pedir actualizar» del panel /familias, para todos los equipos que no estén ya en la última
-- versión (APK 1.9.493, LG/Samsung 1.11.56). Cada equipo lo recibe en su próximo aviso (al abrir la app o, si está
-- abierta, en ≤ 5 min). Consumo: 1 escritura por equipo, una sola vez.
UPDATE fam_devices
SET cmd = '{"t":"update","at":1797638400000,"got":0}'
WHERE COALESCE(app, '') NOT IN ('1.9.493', '1.11.56');
