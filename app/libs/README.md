# Native tunnel dependency

`hev-socks5-tunnel-2.20.0-api26.aar` contains the MIT-licensed upstream
[hev-socks5-tunnel 2.20.0](https://github.com/heiher/hev-socks5-tunnel/releases/tag/2.20.0),
rebuilt with Android NDK 27.2.12479018 for API 26. All four ABIs are included.
The official AAR targets API 29 and cannot be used unchanged on Android 8.

Rebuild from the repository root with:

```sh
ANDROID_NDK_HOME=/path/to/android-sdk/ndk/27.2.12479018 bash scripts/build-tunnel.sh
```

The script verifies the upstream source archive and official Java binding AAR
against pinned SHA-256 digests before building. JNI methods retain the default
`hev.htproxy.TProxyService` binding. It compiles native code for API 26; the
manifest is generated to match that actual build target.

Licenses for the tunnel, its core, hev-task-system, lwIP, and libyaml are shipped
in `app/src/main/assets/licenses/`. The tunnel provides TCP/IP-to-SOCKS5 routing.
It does not implement the application's Windows/zapret DPI preset arguments.

# Native DPI engine

The separate executable `app/src/main/jniLibs/*/libciadpi.so` implements TCP DPI
strategies using MIT-licensed hufrea/ByeDPI v0.17.3. Source, pin and compatibility
notes live in `app/src/main/cpp/byedpi/`; rebuild with
`scripts/build-dpi-engine.sh`. These are PIE executables extracted by Android's
native packaging, not JNI libraries loaded with `System.loadLibrary`.
