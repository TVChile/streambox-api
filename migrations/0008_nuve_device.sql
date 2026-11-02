-- Nuve+ en el dispositivo (02-11, pedido del usuario): el Worker ya no revisa el catálogo de Nuve+, así que sus
-- títulos dejan de darse por buenos sin verificar (REGLA 2). Los de confianza (checked >= 8e15 - 1):
--   8e15 + 1 (otra fuente también lo tiene): sigue visible, como título normal (se revisa en 7 días).
--   8e15 + 2 (solo Nuve+): se oculta; se vuelve a probar con las demás fuentes en 7 días.
--   el resto (aún no revisado con otras fuentes, o no se supo): se oculta y entra a la cola de verificación: si otra
--   fuente lo tiene, vuelve a aparecer solo.
-- Escrituras: una por título de confianza, una sola vez.
UPDATE titles SET checked = CAST(strftime('%s', 'now') AS INTEGER) * 1000
WHERE checked = 8000000000000001;

UPDATE titles SET ok = 0, checked = CAST(strftime('%s', 'now') AS INTEGER) * 1000
WHERE checked = 8000000000000002;

UPDATE titles SET ok = 0, checked = 0
WHERE checked >= 7999999999999999 AND checked <= 8000000000000003;
