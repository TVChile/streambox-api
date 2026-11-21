#!/usr/bin/env bash
# 1.9.260: arma de nuevo app/src/main/jniLibs/<abi>/libdav1dJNI.so (decodificador de AV1 por software, dav1d 1.5.1 +
# el puente JNI de Media3 1.9.0). Solo hace falta si se quiere cambiar de versión: los .so ya van en el repositorio.
# Necesita: NDK 27.2.12479018 y CMake 3.22.1 en /opt/android-sdk, meson (pip install meson), ninja y git.
set -euo pipefail
W=${1:-$(mktemp -d)}; SDK=/opt/android-sdk; N=$SDK/ndk/27.2.12479018; T=$N/toolchains/llvm/prebuilt/linux-x86_64/bin
APP=$(cd "$(dirname "$0")/../app" && pwd)
cd "$W"
[ -d media ] || { git clone -q --depth 1 --branch 1.9.0 --filter=blob:none --sparse https://github.com/androidx/media.git media && (cd media && git sparse-checkout set libraries/decoder_av1); }
J=$W/media/libraries/decoder_av1/src/main/jni
[ -d $J/cpu_features ] || git clone -q --depth 1 https://github.com/google/cpu_features $J/cpu_features
[ -d $J/dav1d ] || git clone -q --depth 1 --branch 1.5.1 https://code.videolan.org/videolan/dav1d.git $J/dav1d
for pair in "arm64-v8a aarch64-android aarch64-linux-android21" "armeabi-v7a arm-android armv7a-linux-androideabi21"; do
  set -- $pair; B=$W/build/$1; mkdir -p $B
  sed -e "s|c = .*|c = '$T/$3-clang'|" -e "s|cpp = .*|cpp = '$T/$3-clang++'|" -e "s|ar = .*|ar = '$T/llvm-ar'|" -e "s|strip = .*|strip = '$T/llvm-strip'|" $J/dav1d/package/crossfiles/$2.meson > $B/cross.meson
  # 10 bits: la superficie recibe la imagen convertida a 8 bits (los AV1 de Nuve+ vienen en 10 bits)
  grep -q CopyPlaneHbd $J/dav1d_jni.cc || patch -d $J -p1 < "$(dirname "$0")/dav1d_jni-10bits.patch"
  (cd $J/dav1d && meson setup $B/out --cross-file=$B/cross.meson --default-library=static --buildtype=release -Denable_tools=false -Denable_tests=false -Dbitdepths=8,16 && ninja -C $B/out)
  mkdir -p $J/nativelib/$1 && cp $B/out/src/libdav1d.a $J/nativelib/$1/
  $SDK/cmake/3.22.1/bin/cmake -S $J -B $B/jni -G Ninja -DCMAKE_MAKE_PROGRAM=$(command -v ninja) -DCMAKE_TOOLCHAIN_FILE=$N/build/cmake/android.toolchain.cmake \
    -DANDROID_ABI=$1 -DANDROID_PLATFORM=android-21 -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF -DCMAKE_CXX_FLAGS="-I$B/out/include"
  $SDK/cmake/3.22.1/bin/cmake --build $B/jni --target dav1dJNI
  $T/llvm-strip --strip-unneeded $B/jni/libdav1dJNI.so && cp $B/jni/libdav1dJNI.so $APP/src/main/jniLibs/$1/
done
