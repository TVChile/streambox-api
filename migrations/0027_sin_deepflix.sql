-- 02-12: DeepFlix se quitó (en la casa del usuario nunca reprodujo, pero la verificación lo daba por bueno: así
-- aparecían títulos como «Operación Cachorro» que no se podían ver). Se vuelven a verificar ya, sin DeepFlix, todos
-- los títulos visibles que no son de confianza de Nuve+ (TRUSTED = 8e15): los que solo tenía DeepFlix se ocultan.
-- La verificación del cron los toma por orden (16 cada 5 min, lo mismo que hace igual cada 7 días): ~1 escritura por título.
UPDATE titles SET checked = 0 WHERE ok = 1 AND checked < 8000000000000000;
