-- Logos blancos de En vivo en vector (07-12, pedido del usuario: «se ven borrosos»). El SVG va aparte del PNG (las
-- versiones viejas de la app siguen con el PNG). wsvg_ver = la versión del PNG del que salió: solo se entrega si
-- coincide con wlogo_ver (si se sube otro PNG, el SVG viejo deja de usarse hasta que se calque el nuevo).
CREATE TABLE IF NOT EXISTS live_wsvgs (id INTEGER PRIMARY KEY, type TEXT NOT NULL, data TEXT NOT NULL, updated INTEGER NOT NULL);
ALTER TABLE live_channels ADD COLUMN wsvg_ver INTEGER;
