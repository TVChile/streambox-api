-- Enlaces de video fijos (sin token ni vencimiento) de fuentes sin límite de reproducciones (Addon Latam):
-- se siguen usando aunque la fuente se caiga, mientras el video responda. Si deja de responder, se borra.
CREATE TABLE saved_links (
  title_key TEXT NOT NULL, -- "movie:tt0126029" o "series:tt0903747:1:2"
  url TEXT NOT NULL,       -- dirección final del video (tras las redirecciones de la fuente)
  pool TEXT NOT NULL,      -- id del addon de origen: conserva su preferencia
  info TEXT NOT NULL,      -- JSON: nombre, calidad, códec, idiomas
  PRIMARY KEY (title_key, url)
) WITHOUT ROWID;
