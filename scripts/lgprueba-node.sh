#!/usr/bin/env bash
# Deja Node para Android (nodejs-mobile 18.20.4, licencia MIT) en android/lgprueba/src/main/jniLibs/<procesador>/libnode.so,
# sacado del paquete público de npm «nodejs-mobile-react-native» (trae Node ya compilado para Android).
# No va en git (60 MB por procesador). Idempotente: si ya está, no hace nada.
set -euo pipefail
cd "$(dirname "$0")/.."
DEST=android/lgprueba/src/main/jniLibs
VER=18.20.4
if [ -f "$DEST/arm64-v8a/libnode.so" ] && [ -f "$DEST/armeabi-v7a/libnode.so" ]; then exit 0; fi
TMP=$(mktemp -d)
( cd "$TMP" && npm pack "nodejs-mobile-react-native@$VER" >/dev/null 2>&1 )
for abi in arm64-v8a armeabi-v7a; do
  mkdir -p "$DEST/$abi"
  tar xzf "$TMP"/nodejs-mobile-react-native-$VER.tgz -C "$TMP" "package/android/libnode/bin/$abi/libnode.so"
  mv "$TMP/package/android/libnode/bin/$abi/libnode.so" "$DEST/$abi/libnode.so"
done
rm -rf "$TMP"
echo "Node $VER listo en $DEST"
