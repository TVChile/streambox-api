-- "En vivo": imagen de fondo por canal (pedido del usuario, 05-11). Se sube desde /tv (el navegador la achica a
-- ~960x540 JPEG antes de subirla) y la app la muestra en el recuadro de arriba de la guía cuando no hay imagen de EPG.
-- La imagen va en su propia tabla para que la lista de canales no lea datos grandes; image_ver cambia al subir una
-- nueva, así los equipos la bajan una sola vez (la dirección lleva la versión y se guarda en su caché).
ALTER TABLE live_channels ADD COLUMN image_ver INTEGER;
CREATE TABLE live_images (
  id INTEGER PRIMARY KEY,   -- el id del canal
  type TEXT NOT NULL,       -- image/jpeg, image/webp o image/png
  data TEXT NOT NULL,       -- la imagen en base64
  updated INTEGER NOT NULL
);
