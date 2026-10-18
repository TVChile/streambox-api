-- Caché clave/valor (sustituye a la Cache API, que no funciona en *.workers.dev)
CREATE TABLE kv (
  key TEXT PRIMARY KEY,
  value TEXT NOT NULL,
  fresh INTEGER NOT NULL,   -- hasta cuándo el dato es fresco (ms)
  expires INTEGER NOT NULL  -- hasta cuándo se puede servir como "viejo" (ms)
) WITHOUT ROWID;
CREATE INDEX kv_expires ON kv(expires);

-- Estado de cada cuenta (solo se escribe cuando cambia)
CREATE TABLE accounts (
  id TEXT PRIMARY KEY,
  paused_until INTEGER NOT NULL DEFAULT 0,
  failures INTEGER NOT NULL DEFAULT 0,
  last_error TEXT
) WITHOUT ROWID;

-- Índice de títulos para búsqueda
CREATE TABLE titles (
  type TEXT NOT NULL,
  id TEXT NOT NULL,
  title TEXT NOT NULL,
  year INTEGER,
  poster TEXT,
  PRIMARY KEY (type, id)
) WITHOUT ROWID;
CREATE VIRTUAL TABLE titles_fts USING fts5(norm, type UNINDEXED, id UNINDEXED, tokenize = 'unicode61 remove_diacritics 2');

-- Detección de señuelos: misma huella en títulos distintos
CREATE TABLE fingerprints (
  fp TEXT NOT NULL,
  title_key TEXT NOT NULL,
  PRIMARY KEY (fp, title_key)
) WITHOUT ROWID;
CREATE TABLE decoys (fp TEXT PRIMARY KEY) WITHOUT ROWID;

-- Progreso del índice (lo avanza el cron por partes)
CREATE TABLE crawl (
  catalog TEXT PRIMARY KEY,
  skip INTEGER NOT NULL DEFAULT 0,
  done INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT) WITHOUT ROWID;
