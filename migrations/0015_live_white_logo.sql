-- "En vivo": logo blanco por canal (PNG con transparencia; pedido del usuario, 07-11). Se sube desde /tv y la app lo
-- muestra arriba de la guía, al lado de "ESTÁS VIENDO" / "EN VIVO". Va en su propia tabla (como live_images) para que
-- la lista de canales no lea datos grandes; wlogo_ver cambia al subir otro, así los equipos lo bajan una sola vez.
ALTER TABLE live_channels ADD COLUMN wlogo_ver INTEGER;
CREATE TABLE live_wlogos (
  id INTEGER PRIMARY KEY,   -- el id del canal
  type TEXT NOT NULL,       -- image/png
  data TEXT NOT NULL,       -- el PNG en base64
  updated INTEGER NOT NULL
);
