-- 15-12 (pedido del usuario: «más control de los equipos en el panel familia… conectado / desconectado (última
-- conexión), pedirle que actualice la app desde el panel y saber su historial de canales y películas/series»).
-- live: lo que pasa ahora en el equipo, JSON {on, w:{t,k,n,ep,p,since}} (lo manda la app cada 5 min mientras está abierta)
-- log:  historial del equipo, JSON [{at,t,k,n,ep,p,m}] (lo visto 1 min o más; hasta 150, lo más nuevo al final)
-- cmd:  pedido pendiente del panel, JSON {t:"update", at, got}
ALTER TABLE fam_devices ADD COLUMN live TEXT;
ALTER TABLE fam_devices ADD COLUMN log TEXT;
ALTER TABLE fam_devices ADD COLUMN cmd TEXT;
