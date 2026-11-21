-- 21-11: con la 1.9.258–261 el AV1 de 10 bits de Nuve+ no se veía en el equipo de la casa y la app avisó que
-- «Hermanos de Sangre» funcionó con VidRift: la API la mandaba primero para todos. Se olvida (por clave primaria).
DELETE FROM kv WHERE key >= 'seen:series:tt0185906:' AND key < 'seen:series:tt0185906;';
