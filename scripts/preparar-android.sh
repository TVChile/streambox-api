#!/usr/bin/env bash
# Deja la sesión lista para armar la APK y correr las pruebas de Android lo más rápido posible
# (pedido del usuario 09-12: «que cualquier Claude en cualquier sesión genere más rápido las APK»).
# Se puede correr siempre: lo que ya está listo se salta en segundos.
#   1) SDK de Android en $ANDROID_SDK_DIR (por defecto /opt/android-sdk) con lo que usa el proyecto
#   2) android/local.properties apuntando al SDK
#   3) librerías de Gradle bajadas y el daemon de Gradle encendido (la 1.ª APK no espera a nada de eso)
#   4) el jar de Android para Robolectric en android/.robo (las pruebas corren sin bajar nada)
# Uso: bash scripts/preparar-android.sh   (desde la raíz del repositorio o desde cualquier lado)
set -euo pipefail
cd "$(dirname "$0")/.."
SDK="${ANDROID_SDK_DIR:-/opt/android-sdk}"
TOOLS_ZIP="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "[android] bajando las herramientas del SDK…"
  tmp="$(mktemp -d)"
  curl -fsSL "$TOOLS_ZIP" -o "$tmp/tools.zip"
  mkdir -p "$SDK/cmdline-tools"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi
if [ ! -d "$SDK/platforms/android-35" ] || [ ! -d "$SDK/build-tools/35.0.0" ]; then
  echo "[android] instalando android-35 y build-tools 35.0.0…"
  yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null || true
  "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-35" "build-tools;35.0.0" "platform-tools" >/dev/null
fi
echo "sdk.dir=$SDK" > android/local.properties

# Librerías del proyecto (también las de las pruebas) y el daemon de Gradle encendido para lo que sigue
echo "[android] librerías de Gradle…"
(cd android && ./gradlew -q :app:compileReleaseKotlin :app:compileReleaseUnitTestKotlin >/dev/null)

# Jar de Android para Robolectric: queda en android/.robo y build.gradle.kts lo usa solo (sin -ProboDir)
jar="$(find "$HOME/.gradle/caches/modules-2" -name 'android-all-instrumented-*.jar' 2>/dev/null | head -1 || true)"
# 10-12: compilar no lo baja (es solo de las pruebas al correr): si no está, lo baja Gradle y lo deja en android/.robo
if [ -z "$jar" ] && ! ls android/.robo/android-all-instrumented-*.jar >/dev/null 2>&1; then
  (cd android && ./gradlew -q :app:jarRobolectric >/dev/null 2>&1) || true
fi
if [ -n "$jar" ]; then mkdir -p android/.robo; cp -n "$jar" android/.robo/ 2>/dev/null || true; fi

echo "[android] listo: npm run build:apk (APK) · cd android && ./gradlew testReleaseUnitTest (pruebas)"
