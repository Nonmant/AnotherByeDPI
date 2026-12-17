# AnotherByeDPI with Telegram

**[Download the signed APKs for Android 8.0+](https://github.com/Nonmant/AnotherByeDPI/actions/runs/49926723677/artifacts/17057439523)** (ZIP, GitHub sign-in required)
Most phones use `AnotherByeDPI-arm64-v8a.apk` from the archive.

[Privacy policy](app/src/main/assets/PRIVACY.md)

Based on [zapret2UI-Android](https://github.com/lanopivijo93782-ops/zapret2UI-Android).

Android 8.0+: **Connect YouTube** toggles the local VPN. **Enable Telegram proxy**
starts the proxy without opening Telegram; tap **Disable Telegram proxy** to stop it.
**Connect proxy to Telegram** also starts the proxy if needed, then opens Telegram's
proxy confirmation, including when the proxy is already running. Telegram can reconnect
automatically if it is already configured to use this proxy. Both connections can run together and
remain active when you leave the app.

- YouTube uses a local VPN, the bundled ByeDPI engine and encrypted DNS. It keeps
  the existing OOB/TLS-record TCP method and stronger QUIC recipe on UDP 443.
  As in the previous working build, the VPN covers all apps except itself.
- Telegram runs an MTProto proxy on `127.0.0.1:1443`, using official Telegram
  WebSocket endpoints over verified HTTPS. Its secret is generated and stored on the
  device. Existing secrets and ports survive an update signed with the same key and package ID.
  The proxy needs a direct connection to Telegram. On some mobile networks it can
  start locally while the connection to Telegram times out.

There are no profiles, settings screens, hostlist editors, diagnostics, update
checkers, boot receivers or external proxy services. YouTube availability still
varies by network; some videos can start slowly or fail.

## GitHub Actions

Pushes and pull requests to `main` or `master` run unit tests, lint and a release build.
To get APKs, open [Build APK](https://github.com/Nonmant/AnotherByeDPI/actions/workflows/build-apk.yml),
select **Run workflow** on `main`, then download **AnotherByeDPI-release** under
**Artifacts** in the completed run. The archive contains four signed APKs.
Most phones use `AnotherByeDPI-arm64-v8a.apk`. Only manual builds on `main`
use the persistent signing key in the `release` environment.

## Build locally

Use JDK 17 and Android SDK 34. Native binaries are bundled; ordinary APK builds
need no NDK or native compilation.

```sh
./gradlew testDebugUnitTest lintRelease assembleRelease
```

Four small, unsigned release APKs are written to `app/build/outputs/apk/release/`,
one per architecture. Most recent phones use `arm64-v8a`; older 32-bit phones use
`armeabi-v7a`. Install the APK matching your device. Sign releases with your own
persistent Android signing key using `apksigner`; do not publish debug-key builds.
For a development installation use `./gradlew assembleDebug`.

### Galaxy Store

Run `./gradlew -PgalaxyStore=true assembleRelease` to build one unsigned APK
for all four architectures. Sign `app/build/outputs/apk/release/app-release-unsigned.apk`
with the release key before submitting it. This edition uses the package ID
`io.github.nonmant.anotherbyedpi` and installs separately from the GitHub edition.
Stop the other edition before connecting, since both use the same local proxy port.

## Telegram sponsored channel

The middle-proxy backend runs on the phone and uses Telegram's encrypted RPC protocol,
including the advertising-tag envelope, transport framing and quick acknowledgements.
No additional runtime dependency or external proxy server is bundled.

Register a proxy and configure its public promotion channel with
[@MTProxybot](https://t.me/MTProxybot), following the
[official guide](https://core.telegram.org/proxy). Build with the tag it issues:

```sh
./gradlew assembleRelease -PtelegramAdTag=YOUR_32_HEX_CHARACTER_TAG
```

The tag selects the channel registered with Telegram.
For transport testing without an advertising tag, use `-PtelegramMiddleProxy=true`.
The ordinary build continues to use the verified WebSocket connection. An ME build
uses the native relay exclusively, so an unavailable relay cannot silently masquerade
as working sponsorship.

This backend refreshes its public bootstrap/configuration over verified HTTPS at startup,
with a bundled public seed when that website is unreachable, and observes its public
IPv4 address through ipify's HTTPS endpoint. It
currently supports IPv4 and assumes NAT preserves the outbound TCP port, as in the
Python reference. Port-translating mobile NAT and registration of loopback/mobile
proxies remain unverified. Telegram relay reachability and a valid tag are required;
native sponsored-channel display has not yet been verified on a real Telegram relay.

The app uses platform Android widgets, Kotlin coroutines, OkHttp and DataStore.
DataStore is retained only to preserve the existing Telegram credential store.
No Compose, Navigation, Room, KSP, Kotlin serialization, or UI framework is needed.

## Native dependencies and licenses

The MIT app license is in [LICENSE](LICENSE). Required notices are also packaged
in `app/src/main/assets/licenses/`.

- [ByeDPI](https://github.com/hufrea/byedpi), v0.17.3 with local Android/QUIC changes:
  source and pin in `app/src/main/cpp/byedpi/`; rebuild with
  `ANDROID_NDK_HOME=/path/to/ndk/27.2.12479018 bash scripts/build-dpi-engine.sh`.
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel), v2.20.0 rebuilt
  for API 26: see [app/libs/README.md](app/libs/README.md) and
  `scripts/build-tunnel.sh` for the checksum-pinned rebuild procedure.
- The MTProto bridge is adapted from [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy).
- The middle-proxy protocol is adapted from [alexbers/mtprotoproxy](https://github.com/alexbers/mtprotoproxy),
  revision `bd5b03cd998eee5e916c5fcea8519d6d2c331d4d`; its MIT notice is bundled.
  QUIC fixture provenance and hashes are in `app/src/main/assets/youtube-quic/SOURCE.txt`.
