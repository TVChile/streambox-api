#!/bin/bash
# Al empezar una sesión en la nube, deja Android listo DE FONDO (pedido del usuario 09-12:
# «que cualquier Claude en cualquier sesión genere más rápido las APK»): SDK, librerías de Gradle,
# daemon de Gradle encendido y el jar de Robolectric. La sesión no espera: corre en segundo plano.
# No se salta con una huella: el daemon de Gradle no sobrevive a un contenedor nuevo y encenderlo es
# justamente lo que acelera la 1.ª APK; si ya está todo listo, el script termina en segundos.
set -euo pipefail

if [ "${CLAUDE_CODE_REMOTE:-}" != "true" ]; then
  exit 0
fi

echo '{"async": true, "asyncTimeout": 900000}'

cd "${CLAUDE_PROJECT_DIR:-.}"
log=android/build/preparar-android.log
mkdir -p android/build
bash scripts/preparar-android.sh > "$log" 2>&1
