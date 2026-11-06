-- Canales "page:<url>" (su m3u8 cambia de servidor): la app saca el m3u8 actual y lo guarda aquí para TODOS los
-- usuarios (pedido del usuario, 06-11). Así solo el primero paga el costo de extraerlo; los demás lo reciben listo.
-- Cuando falla (cambió de servidor o venció), la app lo vuelve a sacar y reemplaza este valor. 'resolved_at' es la
-- fecha (ms) en que se guardó, para refrescarlo si queda muy viejo. El 'url' del canal sigue siendo el "page:..."
-- (la fuente de donde se refresca).
ALTER TABLE live_channels ADD COLUMN resolved_url TEXT;
ALTER TABLE live_channels ADD COLUMN resolved_at INTEGER;
