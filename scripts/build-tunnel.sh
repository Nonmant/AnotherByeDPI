#!/usr/bin/env bash
set -euo pipefail
repo_dir=$(cd "$(dirname "$0")/.." && pwd)
build_dir=${TUNNEL_BUILD_DIR:-"$repo_dir/.local/tunnel-build"}
ndk_dir=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK 27.2.12479018}
mkdir -p "$build_dir"
curl -fL --connect-timeout 15 --max-time 120 -sS \
  https://github.com/heiher/hev-socks5-tunnel/releases/download/2.20.0/hev-socks5-tunnel-2.20.0.tar.xz \
  -o "$build_dir/source.tar.xz"
echo "bc2ce746a0beeb71030d3ffe299f5a9d48e2895902d3883c2cac1a551ee128e9  $build_dir/source.tar.xz" | sha256sum -c -
curl -fL --connect-timeout 15 --max-time 120 -sS \
  https://github.com/heiher/hev-socks5-tunnel/releases/download/2.20.0/hev-socks5-tunnel.aar \
  -o "$build_dir/upstream.aar"
echo "ae8a2e96b80b4eccccd037805a4bb4a278090c89dbcae8bc6fcb7634e9a255b9  $build_dir/upstream.aar" | sha256sum -c -
tar -xJf "$build_dir/source.tar.xz" -C "$build_dir"
source_dir="$build_dir/hev-socks5-tunnel-2.20.0"
"$ndk_dir/ndk-build" -j2 NDK_PROJECT_PATH="$source_dir" \
  APP_BUILD_SCRIPT="$source_dir/Android.mk" NDK_APPLICATION_MK="$source_dir/Application.mk" \
  APP_CFLAGS="-O3 -ffile-prefix-map=$source_dir=." APP_PLATFORM=android-26 APP_ABI='armeabi-v7a arm64-v8a x86 x86_64' \
  APP_MODULES=hev-socks5-tunnel NDK_OUT="$build_dir/obj" NDK_LIBS_OUT="$build_dir/libs"
python3 - "$build_dir" "$repo_dir" <<'PY'
import pathlib, sys, zipfile
work, repo = map(pathlib.Path, sys.argv[1:])
target = repo / 'app/libs/hev-socks5-tunnel-2.20.0-api26.aar'
manifest = b'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="hev.socks5.tunnel"><uses-sdk android:minSdkVersion="26"/></manifest>'
with zipfile.ZipFile(work / 'upstream.aar') as original, zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED) as output:
    entries = {'AndroidManifest.xml': manifest,
               'classes.jar': original.read('classes.jar'),
               'proguard.txt': original.read('proguard.txt')}
    for abi in ('armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64'):
        entries[f'jni/{abi}/libhev-socks5-tunnel.so'] = (work / 'libs' / abi / 'libhev-socks5-tunnel.so').read_bytes()
    for name, payload in sorted(entries.items()):
        entry = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
        entry.compress_type = zipfile.ZIP_DEFLATED
        output.writestr(entry, payload)
print(target)
PY
