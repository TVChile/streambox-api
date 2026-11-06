-- "En vivo": por defecto la app redondea las esquinas de los logos de los canales (RoundLogo.kt). Pedido del
-- usuario (06-11): poder dejar algunos canales sin redondear, desde /tv al agregar o editar. 1 = logo sin redondear.
ALTER TABLE live_channels ADD COLUMN logo_flat INTEGER NOT NULL DEFAULT 0;
