#!/usr/bin/env bash
set -euo pipefail
repo_dir=$(cd "$(dirname "$0")/.." && pwd)
ndk_dir=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK 27.2.12479018}
compiler_dir="$ndk_dir/toolchains/llvm/prebuilt/linux-x86_64/bin"
source_dir="$repo_dir/app/src/main/cpp/byedpi"
for platform in 'armeabi-v7a:armv7a-linux-androideabi' 'arm64-v8a:aarch64-linux-android' 'x86:i686-linux-android' 'x86_64:x86_64-linux-android'; do
    abi=${platform%%:*}
    triple=${platform#*:}
    mkdir -p "$repo_dir/app/src/main/jniLibs/$abi"
    "$compiler_dir/${triple}26-clang" -D_DEFAULT_SOURCE -D_GNU_SOURCE -std=c99 -O2 -ffile-prefix-map="$source_dir"=. \
      -fPIE -pie -fstack-protector-strong -Wl,-z,relro -Wl,-z,now \
      -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -I"$source_dir" \
      "$source_dir/packets.c" "$source_dir/main.c" "$source_dir/conev.c" \
      "$source_dir/proxy.c" "$source_dir/desync.c" "$source_dir/mpool.c" "$source_dir/extend.c" \
      -o "$repo_dir/app/src/main/jniLibs/$abi/libciadpi.so"
    "$compiler_dir/llvm-strip" "$repo_dir/app/src/main/jniLibs/$abi/libciadpi.so"
    printf 'Built ByeDPI 17.3 for %s (API 26)\n' "$abi"
done
