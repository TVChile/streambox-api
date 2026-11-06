-- "En vivo": canales con DRM (pedido del usuario, 06-11): ClearKey (claves en JSON o kid:clave en hexadecimal, o un
-- servidor de licencias) y Widevine / PlayReady (servidor de licencias + cabeceras). Se guarda ya normalizado como JSON
-- (livetv.js, parseDrm) y la app lo usa al reproducir (LiveDrm.kt). NULL = sin DRM.
ALTER TABLE live_channels ADD COLUMN drm TEXT;
