-- "En vivo": volumen medido de cada canal (pedido del usuario, 11-11: «volumen parejo», y que no quede solo en el equipo).
-- Lo mide la app mientras el canal suena (LUFS, volumen percibido) y lo manda una vez; así todos los equipos lo usan
-- desde el primer segundo. JSON {"<clave del enlace>": LUFS}: la clave es el hashCode de Java del enlace configurado
-- (principal o respaldo, en hexadecimal), porque cada enlace puede sonar distinto.
ALTER TABLE live_channels ADD COLUMN loud TEXT;
