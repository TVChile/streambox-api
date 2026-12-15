-- 15-12 (pedido del usuario: «haz que aparezca nuevamente Dexter con su Continuar viendo»): se deshace la 0035.
UPDATE titles SET year = 2006, ok = 1, checked = 0 WHERE type = 'series' AND id = 'tt0773262';
