# Bundled ByeDPI engine

MIT-licensed ByeDPI v0.17.3; see LICENSE and UPSTREAM for attribution and source pin.
This dependency is kept as source so the bundled native binaries can be rebuilt.

The app uses one fixed command assembled by `engine/QuicProfileFiles.kt`:
loopback SOCKS, `--wait-send`, UDP 443 fake packets (Google2 x4, Google3 tail,
TTL 64, padding 32), then a TCP group with OOB 1 and TLS record split at -5+se.
The local QUIC support recognizes bounded v1/v2 Initial packets; other UDP passes
through without fake injection. These are local changes on top of upstream.

Rebuild all four Android ABIs from the project root:

```sh
ANDROID_NDK_HOME=/path/to/ndk/27.2.12479018 bash scripts/build-dpi-engine.sh
```
