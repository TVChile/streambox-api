-- Canales simulados 24/7 editables desde /tv (worker/src/sim.js).
-- Guarda la grilla (mismo formato que public/app/sim/<id>.json) para poder crear canales nuevos o editar los
-- existentes (Heidi, Candy, Mundo Natural) desde el panel web sin republicar la web ni las apps.
-- Si un canal base no está aquí, la Pages Function /sim/<id>.json sirve el archivo estático de siempre.
CREATE TABLE sim_channels (
  id TEXT PRIMARY KEY,        -- identificador de sim:<id> (minúsculas, números y guiones, 1-40)
  name TEXT NOT NULL,         -- nombre visible (ej. Heidi)
  imdb_id TEXT,               -- id de IMDb opcional (ej. tt0070968)
  epoch INTEGER NOT NULL,     -- comienzo del capítulo 1 en ms desde época Unix
  items TEXT NOT NULL,        -- JSON con la lista de capítulos [{s,e,t,dur,url?,play?,nm?,ott?,d?,img?,full?,movie?}]
  updated INTEGER NOT NULL
);
