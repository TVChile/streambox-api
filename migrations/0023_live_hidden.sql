-- "En vivo": canales ocultos (pedido del usuario, 15-11: «oculta 13 Cocina y permite desde /tv ocultar canales»).
-- Un canal oculto sigue guardado con todo (enlaces, logos, orden) pero /v1/live no lo entrega a la app; desde /tv se
-- vuelve a mostrar con un toque. 0 = visible, 1 = oculto.
ALTER TABLE live_channels ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0;
