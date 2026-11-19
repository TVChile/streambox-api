-- Cambios a mano de un título desde /mifuente (pedido del usuario, 19-11: «poder cambiarle la metadata: fondo, nombre,
-- logo y cosas así»). Una fila por título cambiado (son pocos: la API los tiene todos en memoria). En las columnas de
-- imagen va una dirección (https://…) o 'up' si se subió una imagen (está en title_edit_imgs).
CREATE TABLE title_edits (
  type TEXT NOT NULL,       -- movie o series
  id TEXT NOT NULL,         -- tt… (IMDb)
  name TEXT,
  overview TEXT,
  poster TEXT,
  background TEXT,
  logo TEXT,
  updated INTEGER NOT NULL, -- cambia en cada guardado: va en la dirección de las imágenes subidas (?v=)
  PRIMARY KEY (type, id)
);
-- Imágenes subidas (el navegador las achica antes): en su propia tabla para que leer los cambios no lea datos grandes
CREATE TABLE title_edit_imgs (
  type TEXT NOT NULL,
  id TEXT NOT NULL,
  kind TEXT NOT NULL,       -- poster, background o logo
  mime TEXT NOT NULL,       -- image/jpeg, image/webp o image/png
  data TEXT NOT NULL,       -- base64
  updated INTEGER NOT NULL,
  PRIMARY KEY (type, id, kind)
);
