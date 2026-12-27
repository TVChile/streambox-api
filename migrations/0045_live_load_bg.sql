-- "En vivo": fondo de la pantalla de carga cuando el programa no trae imagen (pedido del usuario, 27-12). Se elige en /tv:
-- NULL = gris sólido; 'img' = la imagen de fondo del canal; '#rrggbb,#rrggbb' = degradado de esos dos colores.
ALTER TABLE live_channels ADD COLUMN load_bg TEXT;
