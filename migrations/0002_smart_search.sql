-- Buscador inteligente: una fila por título con todo lo que se puede buscar.
--   names:  título + títulos alternativos en español/inglés, normalizados, separados por " | "
--   people: reparto famoso, dirección y creadores
--   tags:   géneros, saga, idioma, país, estudio y cadena
-- La popularidad va en el rowid (pop * 1e10 + id), así ORDER BY rowid DESC da primero lo más popular.
DROP TABLE IF EXISTS titles_fts;
CREATE VIRTUAL TABLE search_fts USING fts5(
  names, people, tags,
  type UNINDEXED, id UNINDEXED, title UNINDEXED, year UNINDEXED, poster UNINDEXED, pop UNINDEXED,
  tokenize = 'unicode61 remove_diacritics 2', prefix = '2 3'
);

-- Vocabulario del índice (para corregir errores de escritura) con su clave fonética. Solo se
-- escriben palabras nuevas; el cron lo copia ordenado a state.vocab (una fila) y el buscador
-- lo carga una vez por instancia.
CREATE TABLE vocab (term TEXT PRIMARY KEY, ph TEXT NOT NULL) WITHOUT ROWID;

-- Títulos que esperan datos extra (los procesa el cron por tandas: enrich.js)
CREATE TABLE enrich_queue (
  type TEXT NOT NULL,
  id TEXT NOT NULL,
  PRIMARY KEY (type, id)
) WITHOUT ROWID;

-- Los títulos ya indexados pasan por la cola una vez
INSERT INTO enrich_queue (type, id) SELECT type, id FROM titles;
INSERT OR REPLACE INTO state (key, value) SELECT 'enrich', '1' WHERE EXISTS (SELECT 1 FROM titles);
