-- "En vivo": logo normal SUBIDO por canal (pedido del usuario, 09-11: «quiero poder subir logos, no solo por url»).
-- Se sube desde /tv (el navegador lo achica) y le gana al logo por dirección. Va en su propia tabla (como live_images y
-- live_wlogos) para que la lista de canales no lea datos grandes; logo_ver cambia al subir otro, así los equipos lo
-- bajan una sola vez.
ALTER TABLE live_channels ADD COLUMN logo_ver INTEGER;
CREATE TABLE live_logos (
  id INTEGER PRIMARY KEY,   -- el id del canal
  type TEXT NOT NULL,       -- image/png, image/webp o image/jpeg
  data TEXT NOT NULL,       -- la imagen en base64
  updated INTEGER NOT NULL
);
