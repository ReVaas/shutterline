# Shutterline

An open-source Android companion app for Fujifilm X-series cameras, built first
for the X-T50. No account, no analytics, no cloud backend of its own. The only
internet use is the in-app update check, and only when you tap it.

## Roadmap

1. **Bluetooth basics** (in progress): pairing, remote shutter, automatic
   clock and time-zone sync, optional location sync (Off / While the app is
   open / Always while the camera is connected; off by default).
2. **Image import over Wi-Fi**: per photo, choose upload to Google Photos at
   full quality, save to the phone, or leave on the camera; honours the
   camera's own transfer selection.
3. **Setting profiles**: unlimited profiles covering every camera setting,
   with optional help from Claude or Gemini to tune them.
4. **Live view and remote control.**

## Try it

Every push builds a debug APK in GitHub Actions (Actions tab, latest run, artifact
`shutterline-debug-apk`). Requires Android 13 or later and a camera on firmware
with the secure Bluetooth profile (X-T50 1.30 or later).

Protocol notes: [`docs/PROTOCOL.md`](docs/PROTOCOL.md).

## Clean-room notes

Shutterline is written from scratch. Protocol knowledge comes from public,
permissively licensed documentation and our own testing. No code from
the manufacturer's app is included in this repository, and no GPL code is
copied into it. Projects whose documentation helped are credited in
[`docs/CREDITS.md`](docs/CREDITS.md).

Fujifilm and X-T50 are trademarks of FUJIFILM Corporation. This project is
not affiliated with or endorsed by FUJIFILM.

## License

MIT, see [LICENSE](LICENSE).
