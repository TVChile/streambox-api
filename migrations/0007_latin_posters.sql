-- Pósters en latino (posters.js): lp = 1 cuando el cron ya le pidió a TMDB el póster en latino de ese título.
-- Índice parcial: solo los pendientes (los ya revisados salen del índice), así el cron los encuentra sin recorrer
-- la tabla.
ALTER TABLE titles ADD COLUMN lp INTEGER NOT NULL DEFAULT 0;
CREATE INDEX titles_lp ON titles(lp) WHERE lp = 0;
