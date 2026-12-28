# Changelog

## [0.8.44] - 2026-12-28

- The camera's photo list and thumbnails are now kept on the phone. They show at once when you come
  back, also with the camera unplugged, and reconnecting only reads new photos. Loading continues
  while you use other apps, with a notification, and starts when the camera is plugged in.
- New Preview: hold a photo, or select some and tap Preview, to see them full screen without copying
  them. Videos play straight from the camera.
- Thumbnails for HEIC and video files the camera has none for. The newest 300 are made in the
  background, older ones when you scroll to them.
- Android can offer to open Shutterline when a Fujifilm camera is plugged in.

## [0.8.43] - 2026-12-28

- HEIC photos are now saved to the phone as full-size JPEG, so Gallery, Google Photos and other apps
  can open them. The date, camera details and location are kept, and the original stays on the
  camera. If a photo can't be converted, it is copied unchanged.
- HEIC photos already on the phone now open full size in the Photos tab.
- The app includes its own HEIC decoder (libheif and libde265, LGPL-3.0; see Open-source licences).
  Tested with generated 10-bit photos, not yet with one from the camera.

## [0.8.42] - 2026-12-27

- New: browse the camera's card over a USB cable and copy the photos you pick. The newest photos
  load first, and you can search by name or number and filter by file type. On the camera, set the
  USB connection mode to USB CARD READER. It only reads: nothing on the card is changed or deleted.
  Tested against a simulated camera, not yet a real one.

## [0.8.41] - 2026-12-27

- New Photos tab: see the photos in your import folder and open them full screen, with zoom and
  swipe. It shows JPEG, HEIC and RAF (using the full JPEG inside each RAF); videos open in your
  video player. If the phone can't decode a camera HEIC, it shows the small preview in the file.
- Import now includes HEIC, TIFF and video files. Before, it skipped everything but JPEG and RAF.
  The import card moved to the Photos tab.

## [0.8.40] - 2026-12-27

- Fixes a bug that could lose saved profiles. If the profiles file couldn't be read, the app showed
  an empty list and the next save replaced the old profiles. An unreadable file is now set aside and
  kept, interrupted saves no longer damage the file, and the app says when a change wasn't saved.

## [0.8.39] - 2026-12-27

- New: read the camera's recipe over a USB cable and save it as a profile. Set the camera's USB
  connection mode to USB RAW CONV./BACKUP RESTORE, plug it into the phone, then tap "Read recipe
  over USB cable" under Setting profiles. It only reads, and it reads the base settings, not the
  custom slots. Tested against a simulated camera; not yet tried from a phone.

## [0.8.38] - 2026-12-26

- Correct camera codes for the recipe settings: grain, color chrome, FX blue, highlight, shadow,
  color, sharpness, high ISO noise reduction and clarity. They were matched to the X-T50's menus
  over USB; several of the old codes were wrong. This prepares for reading recipes over a USB cable,
  which the app can't do yet.
- Grain now has a size (small or large), as on the camera. Saved profiles are not changed; their
  Weak and Strong grain is shown as the small size.

## [0.8.37] - 2026-12-25

- New: import photos from the camera over Wi-Fi into a folder you choose. On the Camera tab, pick
  any folder with the system folder picker, then "Import from camera" copies every photo not
  already in that folder (JPEG and RAF). It uses the camera's image-transfer mode — not the
  remote-control handshake — so it avoids that path entirely. Connect over Bluetooth first; the
  import turns on the camera's Wi-Fi itself and releases it when done. First cut — please test.

## [0.8.36] - 2026-12-24

- Restores reliable full-remote connection (real ISO, shutter, aperture, etc.). Versions 0.8.33–35
  had dropped two handshake steps thought to be redundant; it turned out those steps are what make
  the camera publish its full settings, so the app had been stuck on the basic handful. The proven
  sequence is back. Reaching full remote takes ~15 s (the camera paces it); trimming that is a
  later task — correctness first.

## [0.8.35] - 2026-12-24

- Full settings (ISO, shutter, etc.) should now load on connect. The camera flags "remote access"
  within a second, but it then takes 10–15 s to actually publish its full settings; 0.8.34 saw the
  early flag and stopped, so it only ever got the basic handful. The app now waits (gently, without
  flooding the camera) for the full set to arrive before declaring the connection ready.

## [0.8.34] - 2026-12-24

- More reliable reconnecting. 0.8.33 could hammer the camera for ~30 s and drop the connection
  (broken pipe) when reconnecting to a Wi-Fi session that was already up, because it waited for the
  camera's event list to refill — which it doesn't do on a reused session. The handshake now treats
  the camera's own "remote access granted" flag as the signal (and stops as soon as it's set), then
  confirms whether the full settings are exposed, so it no longer over-polls and breaks the link.

## [0.8.33] - 2026-12-24

- Full remote now connects fast and reports success correctly. 0.8.32 already reached full remote
  (real ISO/shutter/aperture) but one leftover handshake read stalled ~15 s while the camera was
  busy promoting, so the app wrongly reported "basic settings only". The handshake now triggers
  the switch with writes alone — dropping the reads the camera won't answer mid-switch — then
  polls its state until the full settings appear, so it's both quicker and reports accurately.

## [0.8.32] - 2026-12-23

- Really fixes full remote mode (0.8.31 still landed in a limited state). The switch to live-view
  mode, which is what unlocks the full settings, was being skipped whenever the camera momentarily
  reported "remote" during the earlier gallery step, leaving the camera in gallery mode with only a
  few properties. The handshake now always runs the full switch and only considers itself done once
  the camera reports remote access *and* the complete property set — retrying until it does.

## [0.8.31] - 2026-12-23

- Fixes full remote mode, which 0.8.30 broke. Dropping the two dead reads in 0.8.30 also dropped
  the settle time the camera needs after the session opens before it will leave its limited state,
  so the mode switch was firing too early and the camera stayed limited (ISO/shutter showed as
  Auto). Instead of a fixed wait, the handshake now drives the switch and polls the camera's state,
  waiting only as long as the camera actually needs — fast when it's ready, reliable when it isn't.

## [0.8.30] - 2026-12-23

- Faster connecting: the remote-mode handshake no longer reads two camera properties that the
  X-T50 does not answer in its limited state — each was stalling to the socket timeout, which
  was most of the ~16 s wait to reach remote mode. The handshake also now logs its own timing
  breakdown (accept / gallery / live-view) so any remaining slow step is visible.

## [0.8.29] - 2026-12-23

- One shared camera Wi-Fi connection for every action (read, dump, write test, live control)
  instead of each opening its own. Running one action while another was connected used to make
  the two fight over the phone's Wi-Fi binding — one's teardown dropped the other's socket, which
  showed up as "left the camera Wi-Fi", connection aborted and broken-pipe errors. Now actions
  take turns on the same connection, so a second action is instant (no re-join, no mode select)
  and the drops are gone. The connection is released when the camera's Bluetooth link ends.

## [0.8.28] - 2026-12-22

- More reliable, faster connecting: retry transient Bluetooth connect failures (status 133/147)
  in place with a fresh link instead of failing and rescanning for the camera, which was the slow
  part. This targets the drop-and-retry churn seen in the logs.

## [0.8.27] - 2026-12-22

- Live control stays in the camera's live-view remote mode again. In plain remote mode the camera
  accepted setting changes but ignored them (read-only); writing appears to need live-view mode.
  The camera blanks its own screen in this mode — that is the camera's behaviour during remote
  control, not something the app controls.

## [0.8.26] - 2026-12-22

- Live control now confirms a change clearly ("Film simulation is now Velvia ✓") and records it
  in the log, so you can tell a change applied even though the camera's own screen is locked
  while connected. It also retries the first connection automatically, since the camera
  sometimes refuses it right after switching modes.

## [0.8.25] - 2026-12-22

- Keep the camera's own screen on during Live control. Reaching remote access briefly used the
  camera's live-view mode, which blanks its screen; the app now switches to plain remote mode
  straight after, so the camera screen stays usable while settings remain readable and writable.

## [0.8.24] - 2026-12-21

- New Live control (Testing tab): keeps the Wi-Fi connection to the camera open so you can see
  the settings update live and change them without reconnecting each time. You can change the
  film simulation from a dropdown and it applies on the camera immediately; more settings to
  follow. The connection is kept alive with a periodic refresh and closed with Disconnect.

## [0.8.23] - 2026-12-20

- The current-settings read now also shows settings it can't label yet (e.g. white balance) with
  their raw value, greyed out, so their meaning can be worked out by changing them on the camera.

## [0.8.22] - 2026-12-20

- "Read current settings from camera" (in Setting profiles) now lists each setting and its value
  on screen — film simulation, white balance, ISO, aperture, shutter speed, exposure compensation
  — instead of just a count. This is where you can see the camera's live settings in the app.

## [0.8.21] - 2026-12-20

- Show shutter speed in normal form (e.g. 1/2, 1/125, 2") instead of a raw number.

## [0.8.20] - 2026-12-20

- Now that the camera reaches full remote mode, read shutter speed and aperture from the correct
  properties (aperture shows as an f-number; shutter speed is raw for now). The exposure settings
  — film simulation, white balance, ISO, aperture, shutter speed and more — now read live.

## [0.8.19] - 2026-12-20

- Always ask the camera for remote-shooting mode when starting Wi-Fi, even if its Wi-Fi is
  already on. Before, a camera whose Wi-Fi was already up was reused in whatever mode it was last
  in (often a limited image-transfer mode), which kept the settings read stuck in that state.

## [0.8.18] - 2026-12-20

- Full-remote entry now follows the modern app's real sequence: enter the camera's gallery mode
  first, then switch to live-view remote (the switch is what promotes the camera out of the
  limited state). Aimed at unlocking the recipe and the remaining settings for reading.

## [0.8.17] - 2026-12-20

- The write test now sends its result to For Claude (like the settings dump), so the outcome is
  captured reliably. Stop repeated "Bluetooth is off" scan errors from flooding the log.

## [0.8.16] - 2026-12-20

- Start covering the exposure controls: add shutter speed and aperture to the settings the app
  reads from the camera (shown as raw values for now, until their encoding is mapped). ISO and
  exposure compensation were already covered.

## [0.8.15] - 2026-12-20

- Add a write test: Shutterline can now change a setting on the camera (toggles film simulation
  and reads it back) — first proof of writing settings, the basis for applying profiles.
- Stop the full-remote attempt from stalling the settings read: it is now time-bounded and
  best-effort, since the X-T50 ignores InitiateOpenCapture (the recipe stays unavailable for now).

## [0.8.14] - 2026-12-19

- Complete the full-remote handshake: after switching to remote mode, send InitiateOpenCapture
  and connect the camera's event channel (port 55741). The camera was staying in a limited state
  that hid the recipe and the look settings; this is the step that should unlock them.

## [0.8.13] - 2026-12-19

- Tidy the Testing tab: remove the camera Wi-Fi test (the Wi-Fi hand-off is confirmed and is
  now exercised by the settings dump) and drop the unused clock/location self-test code. The
  shutter, clock sync, settings dump and connection log are unchanged.

## [0.8.12] - 2026-12-15

- Enter full remote mode the way Fujifilm's own app does over Wi-Fi (set camera state to remote
  access, switch to the live-view remote mode, echo the handshake property). The camera was
  staying in a limited state that hid the recipe and the look settings; this should unlock them.

## [0.8.11] - 2026-12-14

- The settings dump now includes the recent connection log at the end, so one tap shares both
  the settings and the context (no need to share the log separately).

## [0.8.10] - 2026-12-14

- Read the camera's whole "recipe" in one go from its RawConvProfile blob (property 0xD185),
  which holds all the look settings (grain, tone, colour, sharpness, NR, clarity, colour chrome,
  WB shift, dynamic range) that the camera won't return one by one. The dump now lists its
  fields, ready to be mapped into the settings schema.

## [0.8.9] - 2026-12-14

- Read the settings the camera only reports in bulk (grain, tone, colour, clarity, noise
  reduction, WB shift): capture the camera's current-values snapshot when connecting and use it
  for any setting the camera won't hand over individually. ISO now reads correctly as Auto.

## [0.8.8] - 2026-12-13

- Fix the settings read dropping the camera connection: the X-T50 hangs on Fujifilm's
  descriptor operation (0x902B), so read current values from the bulk event list instead, and
  add a read timeout so a stalled request fails quickly rather than breaking the whole session.

## [0.8.7] - 2026-12-13

- Register with the camera as a remote (the step Fujifilm's own app does) after connecting
  over Wi-Fi, so the camera exposes its full set of settings instead of just film simulation,
  white balance and exposure compensation. ISO now uses the camera's own code.
- The settings dump now also records the camera's full property descriptor list and live
  event values, to finish mapping the remaining settings.

## [0.8.6] - 2026-12-13

- The settings dump now records the exact bytes the camera returns for every setting, and no
  longer shows settings the camera reports as "unavailable" as if they were real values (-1).
  This is to work out how the remaining settings (tone, grain, colour) are encoded.

## [0.8.5] - 2026-12-14

- Fix reading camera settings over Wi-Fi: use the correct PTP transaction numbering so the
  camera accepts the session (it was returning "session not open" for every setting). The
  settings dump now also records the diagnostics in the file itself.

## [0.8.4] - 2026-12-14

- Reading camera settings now puts the camera into remote-shooting mode, where the settings
  are actually available (it was using image-viewing mode, where every setting read failed).
  The connection log now shows the exact error if a read still fails.

## [0.8.3] - 2026-12-14

- Fix reading settings / Wi-Fi tools when the camera's Wi-Fi is already on: Shutterline now
  notices it's up instead of waiting for it to start and timing out. Joining the camera's
  Wi-Fi now works (0.8.2 added the needed permission).

## [0.8.2] - 2026-12-14

- Fix joining the camera's Wi-Fi: add the CHANGE_NETWORK_STATE permission that Android
  requires to connect to a specific network. (0.4.0-0.8.1 could start the camera's Wi-Fi
  but not join it.) Install-time permission; no prompt.

## [0.8.1] - 2026-12-13

- Testing-tab reports now follow the shared ReVaas naming (shutterline-test-… and
  shutterline-crash-…), so they're easy to find. No visible change.

## [0.8.0] - 2026-12-13

- New Camera / Testing tabs. The experimental tools (camera Wi-Fi, diagnostics, connection
  log) now live under Testing, keeping the Camera tab for everyday use.
- Diagnostics: "Dump settings to For Claude" reads every camera setting and sends the report
  to For Claude via Relay, so the remaining settings can be mapped.
- If the app ever closes unexpectedly, it offers to send the crash to For Claude next time.

## [0.7.0] - 2026-12-13

- Read the camera's current settings over Wi-Fi: in Profiles, "Read current settings from
  camera" connects over Wi-Fi, reads the live settings, and lets you save them as a profile.
  Settings that read cleanly today include film simulation, white balance and dynamic range;
  more are being mapped. (Needs the camera connected over Bluetooth and Location on.)

## [0.6.1] - 2026-12-13

- Tidied the screen: removed the self-test buttons and the "write a test photo" button for
  features that are already working. The detailed-log switch moved into the connection log.

## [0.6.0] - 2026-12-13

- AI assist can now include a photo: attach a picture, and Claude or Gemini analyses it
  alongside your goal and the chosen settings, then suggests a profile to match. (Reading
  the camera's live settings into the prompt arrives with Wi-Fi camera control.)

## [0.5.1] - 2026-12-13

- The camera Wi-Fi test now explains why it failed, in the connection log and on screen
  (for example if Location is off or the connection prompt wasn't approved).

## [0.5.0] - 2026-12-13

- New: setting profiles. Save as many camera looks as you like, edit every setting, and get
  help from Claude or Gemini — describe the look you want, send the prompt to the app, and
  paste the answer back as a profile. Applying a profile to the camera arrives with Wi-Fi
  camera control; for now profiles are created and saved on the phone.

## [0.4.0] - 2026-12-13

- Shutterline can now turn on the camera's Wi-Fi over Bluetooth and join it, with a
  "Test camera Wi-Fi" button to check the connection. Importing photos over this Wi-Fi
  comes next. Adds the standard Wi-Fi permissions needed to join the camera's network.

## [0.3.0] - 2026-12-13

- Shutterline now has its own photo album, Pictures/Shutterline, visible in your Gallery
  and Files. A "Write a test photo" button proves the app can create and delete files
  there. Importing photos from the camera into this album comes next.

## [0.2.0] - 2026-12-13

- Time-zone sync: the camera's clock now follows your phone's time zone and daylight
  saving, not just the local time. Set the camera's Time Difference to Home to use it.

## [0.1.6] - 2026-12-09

- Releases now follow the shared ReVaas process. Nothing changes in the app itself.

## [0.1.5] - 2026-12-07

- Self-test: clock test, location test, and a read-only look at the camera's time and
  location data.
- A quieter connection log, with a switch for the detailed version.
- Location requests say why they weren't answered.

## [0.1.4] - 2026-12-07

- Pairing with the X-T50 works: Shutterline finishes setup on the connection where you
  confirmed the code.

## [0.1.3] - 2026-12-07

- Warns when Android still remembers the camera from an earlier pairing.
- The update check explains when Shutterline has no internet access (GrapheneOS Network
  permission).

## [0.1.2] - 2026-12-07

- Check for updates and install them from inside the app.

## [0.1.1] - 2026-12-07

- Connection log you can share.
- Finds the camera again after pairing.

## [0.1.0] - 2026-12-07

- First test build: Bluetooth pairing, remote shutter, clock sync and optional location sync.
