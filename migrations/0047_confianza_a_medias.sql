-- 30-12: si una vuelta del índice quedó a medias con los títulos «de confianza» marcados como pendientes (TRUSTED - 1),
-- vuelven a su lugar: esa re-confirmación ya no se hace (catalog.js, crawlStep: ocultaba ~7.400 títulos cada 24 h)
UPDATE titles SET checked = 8000000000000000 WHERE ok = 1 AND checked = 7999999999999999;
