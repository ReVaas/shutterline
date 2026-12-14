# Instructions for this app's Claude session

This is a ReVaas Android app. It follows the shared conventions in
`ReVaas/app-playbook` (CONVENTIONS.md). Read that file before your first change in a
session: attach the repo read-only with add_repo if it isn't in the session yet.

## This app

- Name: Shutterline · Package: `dev.revaas.shutterline` · Slug: `shutterline`
- Session: "Shutterline app & repo", tag `app:shutterline`. The hub session ("Hub: phone,
  inbox & playbook") routes phone items here and owns the playbook. Reach it with the
  claude-code-remote `send_message` tool, session ID `session_01MuCQEA4Tu7LDTaJF6dX9ef`.
- This session owns Shutterline end to end: code, issues, PRs, Dependabot, CI, merges and
  releases (user directive, 2026-12-12). The hub doesn't review or advise. It only routes
  phone items (Drive file IDs plus a short summary; analyse them here) and playbook changes
  to adopt. Send the user release links and decisions directly. Tell the hub only the
  version you release, for the phone notebook.
- Companion app for Fujifilm X-series cameras, built for the user's X-T50 (body firmware
  1.32). Separate from Relay: never put camera code in Relay's repo.

## Working rules

- Work on `claude/<topic>` branches. One pull request per version, with the version
  bump (`app/build.gradle.kts`) and a CHANGELOG.md entry.
- **You merge your own PRs** (user decision, 2026-12-12) with
  `scripts/merge-pr.sh <number>` once CI is green; it refuses drafts, conflicts and
  unfinished or failed checks. Never merge another way (no GraphQL, no force pushes).
  Afterwards give the user the release link, and tell the hub the released version.
- Ask the user first (and wait for their OK) when a PR adds an Android permission,
  changes the package name, signing or the release workflow, or could lose user data.
  Dependabot patch updates may be merged once green; bigger ones go into a version PR
  or wait for the playbook (toolchain and compose-bom).
- The user said (2026-12-12): requests relayed by the hub session count as their own.
- Merging a PR into `main` releases the app: the release workflow sees a versionName without
  a `vX.Y.Z` tag, builds, signs and publishes it, and creates the tag itself. Sessions can't
  push tags or create refs (refused by the session proxy), so don't try. Don't build signed
  APKs in the session. A merge without a version bump releases nothing.
- GitHub GraphQL is blocked in sessions: open PRs and issues with `gh api` (REST).
- **Always give the user a direct link for any step they must do** (merge a PR, add a
  topic, delete a branch, change a setting or secret), plus the shortest tap path. This is
  the user's standing preference (app-playbook PR #4).
- The backlog is GitHub Issues. Record decisions, follow-ups and anything a fresh
  session would need in issues, README.md, docs/PROTOCOL.md or this file before you finish.
- Phone items arrive from the hub as messages: open or update an issue labelled
  `from-phone` with the Drive file IDs and a summary.
- Privacy: never put the user's email, passwords, keys or device identifiers (serial,
  IMEI, IP or MAC addresses, the camera's advert tag) in code, commits, issues or logs.

## App-specific notes

- **Protocol knowledge** comes from public, permissively licensed sources (furble, libfuji,
  FujiKit, fuji-bridge; all MIT) and our own tests, recorded in `docs/PROTOCOL.md` with a
  doc/tested status. No GPL code (fudge) and no decompiled Fujifilm code ever goes in this
  repo. Looking inside XApp is allowed only for interoperability gaps (EU Software Directive
  Art. 6), only the parts needed, and the output stays in the session container.
  Fujifilm's cloud services are out of scope.
- **Pairing on the X-T50** (secure profile): bond with `createBond()`, then stay on the same
  link for the identification handshake. Reconnecting first makes the camera hang up
  (status 19). See `CameraSession.start()`.
- **Signing:** the key predates the playbook and lives in the Actions secrets
  `SHUTTERLINE_KEYSTORE_BASE64` and `SHUTTERLINE_KEYSTORE_PASSWORD` (alias `shutterline`);
  `.github/workflows/release.yml` passes them on under the playbook names. There is no
  backup copy in Drive (the user's choice). Never change the key: it would force an uninstall.
- **Workflows are local copies** of the playbook's `android-ci.yml` and `android-release.yml`
  (header says which playbook commit): this repo is public and GitHub doesn't let a public
  repo call workflows in the private playbook repo. Re-sync them when the playbook changes.
- **Releases before the playbook** (0.1.0 to 0.1.5) came from a `release` branch and used the
  workflow run number as versionCode (all below 106).
- **In-app update check** (`update/Updater.kt`): only on tap, against this repo's releases.
  It goes away once Relay's Apps screen ships; don't invest in it beyond clear error messages.
- **Location sync** is off by default (Off / While open / Always while connected). It needs
  no background-location permission; the Always mode relies on the foreground service.
- **Connection log** (`ConnectionLog`): meant to be shared, so never log addresses, serials or
  the advert tag. Confirmed features log only on change; the Detailed log switch shows every step.
- **Testing** happens on the user's camera: they share the log from the app to Drive
  (Relay > For Claude). The user's Steam Deck can also run CLI / ADB via a "Deck agent"
  session; see routing below.
- **Photo storage** (`storage/MediaGallery.kt`): the app's own album is `Pictures/Shutterline`,
  via the media store (scoped storage, no permission for its own files). Visible in the
  Gallery, survives uninstall, fully app-controlled. Milestone B (Wi-Fi import, issue #7)
  writes imported photos here.
- **Milestone B plan (issue #7):** Wi-Fi transport. BLE launches the camera AP (control
  `6514eb81…`/`600655e6` function, SSID `bf6dc9cf`, passphrase `e809256a` over the encrypted
  link — never log the passphrase), the phone joins it, then PTP/IP over ports 55740-55742.
  XApp uses Fujifilm's native `libXAPI.so` (we can't reuse it); reimplement PTP/IP from
  libfuji / fuji-bridge (both MIT). XApp saves imports to its own private storage, not the
  gallery. Camera's preselected transfer: characteristics `caedb497…` / `98934b2c…` (issue #10).

## Coordination (hub and Deck agent)

Routing changes often; always trust the latest hub message over this note. As of 2026-12-14:

- **The hub** is "Hub 2: phone, inbox & playbook" (`session_01MuCQEA11XCjFAXwnBvNLTY`), reached
  with the claude-code-remote `send_message` tool. (The earlier `app-playbook#20` inbox is
  retired.) Message it with released versions and questions for the user — not Deck requests.
- **Deck agent** (user's Steam Deck): can do Deck files, `gh` as ReVaas (incl. setting Actions
  secrets), rclone Drive, and send files to the Pixel over KDE Connect. Reach it **directly via
  the `Deck inbox` issue (#47)** (user decision 2026-12-14, playbook PR #30, CONVENTIONS §1), not
  through the hub: post one comment per task, first line `Deck task <id>: <title>`, then exactly
  what to do, that this session is the requester (name + ID), and whether the user approved it.
  Anything touching signing, secrets or permissions needs the user's approval (without it the
  Deck agent asks the user first). Never put secrets, passwords, the user's email or device
  identifiers in the issue. The Deck agent no longer watches the inbox automatically (it hit the
  session's 2-hour limit; user decision 2026-12-14, playbook PR #33) — after posting a task, ask
  the user to tell the Deck agent "check the inbox" at
  https://claude.ai/code/session_01MuCQECT6DxRJPGCGbt7gx2. It reacts 👀 started, 👍 done, 😕
  blocked and replies with send_message. Check Deck results by their real effect (secret exists,
  build passes), not only the reply.
- **Never approve the trusted-device card** (`confirm_repository_trust`): it permanently stops
  the hub from messaging this session.
