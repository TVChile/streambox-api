-- "En vivo": volumen por canal en % (pedido del usuario, 09-11: hay canales que suenan más fuerte o más bajo que otros).
-- 100 = normal; de 25 (más bajo) a 300 (amplificado). Se elige en /tv al agregar o editar; la app lo aplica al sonido.
ALTER TABLE live_channels ADD COLUMN volume INTEGER NOT NULL DEFAULT 100;
