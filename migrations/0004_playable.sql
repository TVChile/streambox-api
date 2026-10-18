-- Solo se muestra lo que se puede reproducir (verify.js).
--   ok: 1 = tiene un enlace que funciona (verificado); 0 = sin verificar o sin enlaces que funcionen.
--   checked: cuándo se verificó por última vez (0 = nunca). El índice deja tomar los más atrasados leyendo
--   solo esas filas.
ALTER TABLE titles ADD COLUMN ok INTEGER NOT NULL DEFAULT 0;
ALTER TABLE titles ADD COLUMN checked INTEGER NOT NULL DEFAULT 0;
CREATE INDEX titles_checked ON titles(checked);
