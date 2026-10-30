-- Mi fuente (mifuente.js): buckets propios (R2, B2 u otro compatible con S3) y qué título es cada video.
-- Tablas pequeñas: solo lo que el usuario agrega a mano desde /mifuente.
CREATE TABLE my_buckets (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  host TEXT NOT NULL,     -- endpoint S3 (ej. <cuenta>.r2.cloudflarestorage.com, s3.us-west-004.backblazeb2.com)
  region TEXT NOT NULL,
  kind TEXT NOT NULL,     -- r2 | b2 | s3
  bucket TEXT NOT NULL,
  key_id TEXT NOT NULL,
  secret TEXT NOT NULL,   -- cifrado (AES-GCM con la clave de Mi fuente)
  added INTEGER NOT NULL
);

-- title_key: "movie:tt…" o "series:tt…:T:E" (como en el play). Por la clave primaria se lee un título o, con un
-- rango, todos los episodios de una serie.
CREATE TABLE my_videos (
  title_key TEXT NOT NULL,
  bucket INTEGER NOT NULL,
  path TEXT NOT NULL,
  name TEXT,
  PRIMARY KEY (title_key, bucket, path)
) WITHOUT ROWID;
CREATE INDEX my_videos_bucket ON my_videos(bucket);
