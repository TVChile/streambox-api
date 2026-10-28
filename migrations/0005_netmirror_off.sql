-- NetMirror apagada (28-10, pedido del usuario). Los títulos que tienen NetMirror (su id quedó guardado en kv)
-- se vuelven a verificar primero (checked = 0): si ninguna otra fuente los tiene, se ocultan (REGLA 2).
-- Los de confianza (Nuve+, checked >= 8e15) no se tocan. Escrituras: una por título afectado, una sola vez.
UPDATE titles SET checked = 0
WHERE ok = 1 AND checked < 8000000000000000
  AND (type || ':' || id) IN (
    SELECT substr(key, 14) FROM kv
    WHERE key >= 'netmirror:id:' AND key < 'netmirror:id;' AND value != 'null'
  );
