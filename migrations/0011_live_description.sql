-- "En vivo": descripción por defecto de cada canal (pedido del usuario, 05-11). Se escribe en /tv al agregar o editar
-- y la app la muestra arriba en la guía cuando no hay EPG (o la EPG no trae descripción).
ALTER TABLE live_channels ADD COLUMN description TEXT;
