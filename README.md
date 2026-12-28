# Shutterline

An open-source Android companion app for Fujifilm X-series cameras, built first for the
X-T50. No account, no analytics, no cloud backend of its own.

## What it does

Now (Bluetooth):
- Pairs with the camera using its secure Bluetooth pairing (X-T50 firmware 1.30 or later).
- Remote shutter: tap to take a photo, press and hold to focus.
- Sets the camera's clock when it connects.
- Optional location sync for geotagged photos: Off (default), only while Shutterline is
  open, or always while the camera is connected.
- Reconnects by itself when the camera wakes up.
- Self-tests and a shareable connection log.

Planned (see the [issues](https://github.com/ReVaas/shutterline/issues)): time-zone sync, Wi-Fi
import with a per-photo choice (Google Photos at full quality, phone, or stay on the camera),
unlimited setting profiles with help from Claude or Gemini, and live view.

## Install

Releases are on the [Releases page](https://github.com/ReVaas/shutterline/releases) as
`shutterline-X.Y.Z.apk`, with a SHA-256 file. Android 13 or later. Updates install over the
previous version (same signing key). Inside the app, **Check for updates** does the same.

## Use

1. On the camera: MENU › Network/USB setting › Bluetooth/Smartphone setting › Pairing.
2. In Shutterline: **Search for cameras**, tap the camera, and confirm the same 6-digit code
   on the phone and the camera.
3. Once connected: shutter button, clock sync, self-tests. Pick a location mode below.

If pairing fails, forget the camera in Android's Bluetooth settings and on the camera, then
pair again. Share the connection log (bottom of the screen) when reporting a problem.

## Permissions

| Permission | Why |
|---|---|
| Nearby devices (Bluetooth scan and connect) | Find and talk to the camera. Scans are never used for location. |
| Location (only if you turn location sync on) | Send the phone's position to the camera. No background-location permission. |
| Notifications, foreground service | A visible notification keeps the camera connection alive. |
| Internet | Only when you tap **Check for updates**. |
| Install apps | Install an update you downloaded in the app. |

## Privacy

- Nothing is sent anywhere except to your camera over Bluetooth, and to GitHub when you
  check for updates.
- Location sync is off by default. When on, the location is written into each photo by the
  camera.
- Settings stay on the phone; Android backup and device transfer are off.
- The connection log contains no Bluetooth addresses or serial numbers.

## Develop

- Kotlin, Jetpack Compose, Gradle 8.14, AGP 8.13. Build with `./gradlew assembleDebug`;
  tests with `./gradlew testDebugUnitTest`.
- Follows the ReVaas app conventions in
  `ReVaas/app-playbook`: one PR per version, `vX.Y.Z` tags trigger the release workflow, and
  the backlog lives in GitHub Issues.
- Protocol notes: [`docs/PROTOCOL.md`](docs/PROTOCOL.md).

## Code layout

```
app/src/main/java/dev/revaas/shutterline/
  ble/          Bluetooth: UUIDs, packet encoders, GATT client, pairing, camera session, scanner
  location/     Phone location for the camera (Android LocationManager, no Play services)
  service/      Foreground service that keeps the connection alive
  data/         Local settings
  update/       In-app update check (until Relay's Apps screen replaces it)
  ui/           Compose screens
  CameraController.kt, ConnectionLog.kt, MainActivity.kt
docs/PROTOCOL.md, docs/CREDITS.md
```

## Clean-room notes and credits

Shutterline is written from scratch. Protocol knowledge comes from public, permissively
licensed documentation and our own testing; no code from the manufacturer's app and no GPL
code is included. Projects whose documentation helped are credited in
[`docs/CREDITS.md`](docs/CREDITS.md).

Fujifilm and X-T50 are trademarks of FUJIFILM Corporation. This project is not affiliated
with or endorsed by FUJIFILM.

## License

MIT, see [LICENSE](LICENSE).

HEIC photos are opened with [libheif](https://github.com/strukturag/libheif) 1.23.7 and
[libde265](https://github.com/strukturag/libde265) 1.1.3, used under the LGPL-3.0. Their licence texts are
in `app/src/main/assets/licenses`. They are built from the official sources as separate shared libraries;
to use a modified version, change the source or commit in `app/src/main/cpp/CMakeLists.txt` and build the app.
