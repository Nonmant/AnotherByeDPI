# AnotherByeDPI with Telegram

**[Download the signed APK for most Android 8.0+ phones (arm64-v8a)](https://github.com/Nonmant/AnotherByeDPI/releases/latest/download/AnotherByeDPI-arm64-v8a.apk)**

[Other architectures and release notes](https://github.com/Nonmant/AnotherByeDPI/releases/latest)

[Privacy policy](app/src/main/assets/PRIVACY.md)

Based on [zapret2UI-Android](https://github.com/lanopivijo93782-ops/zapret2UI-Android).

Tap **YouTube**, **SoundCloud**, **RedGIFs**, **Instagram**, **X (Twitter)** or
**LinkedIn** to start a local VPN, switch profiles or disconnect. One profile
runs at a time and covers all other apps by default.

YouTube uses the bundled QUIC and web rules. SoundCloud, RedGIFs, X and LinkedIn
each add a rule for their own domains. The built-in Instagram profile uses
the address of `i.instagram.com` for `instagram.com` and `www.instagram.com`
while keeping the original hostname for HTTPS. This DNS setting is specific
to the built-in profile. Copies and JSON imports only carry the regular rules.
Availability varies by network and browser.

Hold a VPN button to edit it. The gear opens **Manage buttons** for reordering,
hiding, duplicating, importing, exporting and restoring profiles. Saving changes to
the active profile reconnects it. Hiding or removing it stops the VPN.
**Test connection** checks encrypted DNS and TLS to example.com with a temporary
proxy. Verify playback in the service itself.

Telegram runs independently. Use its power button to start or stop the local
proxy. **Connect** starts it if needed and opens Telegram for confirmation.
The proxy listens on `127.0.0.1:1443` and uses Telegram WebSocket endpoints over
verified HTTPS. Existing local secrets and ports survive an update with the same
key and package ID. Telegram must be reachable directly.

## Add a built-in VPN button

Create one folder under [assets/profiles](app/src/main/assets/profiles), for example
`30-music/`. Rebuild the app. No Kotlin registration or resource changes are needed.

- Put a `profile.json` in the folder. Copy an existing profile or use **Export profile**
  from the button menu and rename the JSON file. Give it a unique name and a stable,
  unique `id`, or omit `id` to use the folder name.
- Optionally add a square `icon.webp` or `icon.png` alongside the JSON. Include the
  badge background in the image. WebP takes priority. Without an image the app
  uses the yellow sliders icon. JSON exports contain settings only.
- Folder names set the initial order. Newly bundled profiles appear after saved
  buttons. Unmodified profiles follow bundled updates. **Restore original buttons**
  resets built-ins and keeps custom buttons unless you select their deletion.

A minimal `profile.json` looks like this.

```json
{
  "name": "Music",
  "rules": [
    { "name": "Web", "protocol": "TLS", "strategy": "Split", "position": "1" }
  ]
}
```

Rules run in order. The first matching rule wins. The optional `raw` field
overrides visual rules with supported long-form ByeDPI arguments. The app
controls listener settings and file paths. See [VpnProfile.kt](app/src/main/java/com/asterlike/zapret2ui/engine/VpnProfile.kt)
for supported options and defaults.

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
