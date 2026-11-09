-- "En vivo": enlaces de respaldo por canal (pedido del usuario, 09-11: «si falla uno, que siga otro»). JSON con hasta 4
-- [{"url":"…","drm":{…},"headers":{…}}] en orden: m3u8, mpd, page:… o mega:…, cada uno con su DRM y cabeceras opcionales.
-- La app empieza por el principal (o por el que funcionó hace poco) y, si falla, pasa sola al siguiente.
ALTER TABLE live_channels ADD COLUMN backups TEXT;
