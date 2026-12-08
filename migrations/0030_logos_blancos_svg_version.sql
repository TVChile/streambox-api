-- El SVG del logo blanco con versión propia (07-12): cambiarlo (p. ej. por el logo oficial) no cambia el PNG, y los
-- equipos tienen que enterarse. wsvg_src = la versión del PNG del que salió; wsvg_ver = cuándo se guardó el SVG.
ALTER TABLE live_channels ADD COLUMN wsvg_src INTEGER;
UPDATE live_channels SET wsvg_src = wsvg_ver WHERE wsvg_ver IS NOT NULL;
