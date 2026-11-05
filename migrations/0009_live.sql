-- "En vivo" (livetv.js): canales en directo por m3u8 que el usuario agrega desde /tv (pedido del usuario, 04-11).
-- No son IPTV: los enlaces pasan por isIptv() (health.js) y se rechazan los de tipo IPTV; se prueba que respondan
-- antes de guardar. Tabla pequeña (solo lo que se agrega a mano). El EPG (tvg_id) queda guardado para después.
CREATE TABLE live_channels (
  id INTEGER PRIMARY KEY,
  name TEXT NOT NULL,
  category TEXT,            -- grupo (Deportes, Noticias, Cine…); sale del M3U (group-title) o se pone a mano
  url TEXT NOT NULL,        -- m3u8 (u otro HLS/http de video; nunca IPTV)
  logo TEXT,               -- logo del canal (opcional)
  tvg_id TEXT,             -- id para el EPG (opcional, del M3U)
  pos INTEGER NOT NULL DEFAULT 0,
  added INTEGER NOT NULL
);
CREATE INDEX live_channels_pos ON live_channels(pos);
