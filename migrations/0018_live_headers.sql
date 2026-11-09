-- "En vivo": cabeceras HTTP del video por canal (pedido del usuario, 09-11: «¿existe para poner Referer?»). Algunos
-- canales solo entregan el m3u8/mpd con un Referer, Origin o User-Agent propio. Se guardan como JSON
-- ({"Referer":"https://…","User-Agent":"…"}); la app las manda en cada pedido de ese canal (lista y trozos).
ALTER TABLE live_channels ADD COLUMN headers TEXT;
