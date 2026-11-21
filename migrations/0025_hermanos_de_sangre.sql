-- 21-11: «Hermanos de Sangre» (serie, tt0185906) quedó escondida por un aviso /dead de la app 1.9.258–259: su video de
-- Nuve+ es AV1 y el equipo de la casa no lo sabía mostrar (no era un título caído). Vuelve a verse.
UPDATE titles SET ok = 1, checked = 8e15 WHERE type = 'series' AND id = 'tt0185906';
