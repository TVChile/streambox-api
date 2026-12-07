-- 07-12 (el usuario: «es tonto que esté Cómo entrenar a tu dragón 2 (2027) si aún no estamos en 2027»): lo que aún no
-- se estrena se oculta (REGLA 2) y entra a la cola de verificación; verify.js ya no lo vuelve a marcar hasta su año.
UPDATE titles SET ok = 0, checked = 0 WHERE year > 2026 AND ok = 1;
