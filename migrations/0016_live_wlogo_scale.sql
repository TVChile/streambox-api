-- "En vivo": tamaño del logo blanco por canal (pedido del usuario, 07-11: "cada logo es distinto"). Porcentaje del
-- tamaño normal (100 = 34 dp de alto en la TV, 28 dp en el celular); se elige en /tv al agregar o editar (50 a 200).
ALTER TABLE live_channels ADD COLUMN wlogo_scale INTEGER NOT NULL DEFAULT 100;
