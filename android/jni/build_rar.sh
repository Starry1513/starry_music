#!/bin/bash
# 编 rar 解压的原生库（RARLAB unrar 源码 + rarjni.cpp）→ libs/native/arm64-v8a/libstarryrar.so
# 需要：Android NDK（NDK=…）；unrar 源码会自动下载到 build/unrar
set -e
cd "$(dirname "$0")/.."
NDK=${NDK:-/opt/ndk/android-ndk-r27c}
V=${UNRAR_VER:-7.1.8}
SRC=build/unrar/unrar
[ -f "$SRC/dll.cpp" ] || { mkdir -p build/unrar && curl -sfL https://www.rarlab.com/rar/unrarsrc-$V.tar.gz | tar xz -C build/unrar; }
CXX=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang++
OBJ=build/rarobj; rm -rf $OBJ; mkdir -p $OBJ libs/native/arm64-v8a
FL="-O2 -std=c++11 -fPIC -DRARDLL -D_FILE_OFFSET_BITS=64 -D_LARGEFILE_SOURCE -DRAR_SMP -Wno-logical-op-parentheses -Wno-switch -Wno-dangling-else -w"
SRCS="rar strlist strfn pathfn smallfn global file filefn filcreat archive arcread unicode system crypt crc rawread encname resource match timefn rdwrfn consio options errhnd rarvm secpassword rijndael getbits sha1 sha256 blake2s hash extinfo extract volume list find unpack headers threadpool rs16 cmddata ui largepage filestr scantree dll qopen"
echo $SRCS | tr " " "\n" | xargs -P 3 -I{} $CXX $FL -c $SRC/{}.cpp -o $OBJ/{}.o
$CXX $FL -I$SRC -c jni/rarjni.cpp -o $OBJ/rarjni.o
$CXX -shared -o libs/native/arm64-v8a/libstarryrar.so $OBJ/*.o -static-libstdc++ -pthread -Wl,--no-undefined -Wl,--gc-sections -s
ls -la libs/native/arm64-v8a/libstarryrar.so
