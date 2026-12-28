# Fujifilm Bluetooth LE protocol: what Shutterline uses

Our own summary. Sources: furble (MIT), libfuji (MIT) and FujiKit's protocol notes (MIT),
plus our own testing. Status column: **doc** = from public documentation, not yet
confirmed by us; **tested** = confirmed on our X-T50 (firmware 1.32).

## Finding the camera

| Item | Detail | Status |
|---|---|---|
| Manufacturer data | Company ID `0x04D8`. Next byte is the profile: `01` secure, `02` basic | doc |
| Secure advert | `01` + 5 ASCII characters (a short tag the camera derives itself) | doc |
| Reconnect | A bonded secure camera must be seen advertising before it accepts a connection, so we scan first | doc |

The X-T50 moved to the secure profile in firmware 1.30. Shutterline supports only the
secure profile for now.

## Secure pairing and every connection

1. Connect. If Android has no bond yet, start bonding. The camera and the phone each show
   the same 6-digit code, and the user confirms both.
2. After the code is confirmed, the camera drops the link. Reconnect.
3. Read the 4-byte identification status (`123d8f06…` / `f557d96b…`) and write back the same
   bytes with byte 3 set to `0x20`. Do this on **every** connection, always from a fresh read. *(doc)*
4. Write the client name, UTF-8 + NUL, at most 30 bytes (`85b9163e…`). The camera shows it. *(doc)*
5. Subscribe: camera state `4c0020fe…` (`a68e3f66`, `bd17ba04`, `f9150137` time request,
   `ad06c7b7` location request); settings `4e941240…` (`bf6dc9cf`, `75823784`, then the rest
   best-effort). *(doc)*
6. Subscribe to `c95d91ae…` (location interval) and write a u16 interval, 10 seconds. *(doc)*

## Requests the camera makes

| Camera notifies | We write | Format | Status |
|---|---|---|---|
| `f9150137` (any value) | `e872b11f…` / `b9bfd37f…` | 7 bytes: u16 year LE, month, day, hour, minute, second (local time) | tested |
| `f9150137` (any value) | `e872b11f…` / `c52edbce…` | 12 bytes: 7-byte **UTC** date/time, int32 LE zone code, 1-byte DST flag (below) | tested 0.2.0 |
| `ad06c7b7` = `01 00` | `3b46ec2b…` / `0f36ec14…` | 23 bytes: int32 lat x1e7, int32 lon x1e7, int32 altitude m, 4 zero bytes, 7-byte time (UTC) | tested |

## Shutter

Service `6514eb81…`, characteristic `7fcf49c6…`. Each action is two writes: `01 00`, then
`02 00` (press), `03 00` (half press / focus) or `00 00` (release). *(press tested; half press doc)*

## What we have seen on the X-T50 (firmware 1.32)

- Bonding with the 6-digit code works through Android's `createBond()`.
- Reconnecting after bonding and then writing the identification acknowledgement made the
  camera hang up (status 19), with identification flags `21 00`. Staying on the pairing link
  (as fuji-bridge does on Android) fixed it. *(tested, 0.1.4)*
- Once registered, every reconnect reads flags `01 00`, the acknowledgement is accepted and the
  camera asks for the time straight away, then for a location every 10 seconds. *(tested)*
- MTU 255 is granted. 14 services. `2a125640` and `deef7187` do not exist on this body; the
  other 9 subscriptions succeed. *(tested)*
- Device Information model string reads `FF240001`, firmware `01.32`. *(tested)*
- The camera hangs up (status 19) when it sleeps or is switched off; scanning finds it again
  when it wakes. *(tested)*
- Clock: writing local time to `b9bfd37f` gives correct dates and times on photos (camera's
  Time difference on Home). *(tested, 0.1.5 self-test)*
- Location: writing a fix to `0f36ec14` puts latitude and longitude in the next photo.
  *(tested, 0.1.5 self-test)*
- `c52edbce` (UTC time and time zone) is in the time service `e872b11f`; it, `b9bfd37f` and
  `0f36ec14` are write-only. *(tested)*
- After the camera powers down, the link drops with status 257; reconnects work. *(tested)*

## Time-zone code (characteristic `c52edbce`, 12 bytes)

Worked out for interoperability (our own description; no third-party code is included):

- Bytes 0-6: UTC date and time, same 7-byte layout as the clock above.
- Bytes 7-10: int32 little-endian **zone code** = the home zone's STANDARD offset (daylight
  saving excluded) as `hours * 100` plus a quarter-hour part (`:15`→25, `:30`→50, `:45`→75,
  taking the offset's sign). Examples: UTC+9:00 → 900, UTC+5:30 → 550, UTC-3:30 → -350,
  UTC+12:45 → 1275.
- Byte 11: 1 if the zone is currently in daylight saving, else 0. The camera adds the extra
  hour itself.
- The camera must have Time Difference set to **Home** for this to apply.

## Open questions

- **Preselected transfer** (images marked on the camera for transfer): the camera's BLE table
  has image-transfer-setting characteristics (`caedb497-…` and `98934b2c-…`) and a
  file-transfer service. Their formats aren't worked out yet (issue #10, Milestone B).
- **Preselected transfer** (images marked on the camera for transfer): not documented publicly.
- Whether the X-T50 needs every optional subscription above.

## Wi-Fi hand-off (tested-ready, from XApp + fuji-bridge)

To start image import over Wi-Fi:

1. Write u16 **3** (InCameraViewing) to the function-launch characteristic `600655e6` in the
   camera-control service `6514eb81`. (Codes: 1 ImportImage, 3 InCameraViewing, 4 RemoteShooting,
   5 firmware. XApp uses 3 for Wi-Fi image import.)
2. Wait for the access-point-state characteristic `a68e3f66` (camera-state service `4c0020fe`,
   already subscribed) to notify a value meaning up: u16 **0x8001** Launched or **0x8003**
   LaunchedForReservedImageTransfer (0x8000 NotLaunched, 0x8002 Launching).
3. Read the SSID `bf6dc9cf` and passphrase `e809256a` from the camera-setting service
   `4e941240`; both are UTF-8, NUL-terminated, and regenerated per session (read them after
   the AP is up, never cache). **Never log the passphrase.**
4. Join that Wi-Fi (WPA2) and reach the camera at `192.168.0.1`, PTP/IP ports **55740**
   command, **55741** through, **55742** event.

## PTP/IP over Wi-Fi (reading settings)

Reimplemented from libfuji / fuji-bridge (MIT); our own code. All little-endian.

- **Transport:** TCP to `192.168.0.1:55740`.
- **Init (82 bytes):** u32 length `0x52`, u32 `1`, u32 version `0x8F53E4F2`, a fixed 16-byte
  client GUID (`5d48a5ad 0b7fb287 d0ded5d3 00000000`), then the client name as UTF-16LE from
  offset 28. The reply is a failure when its u32 at offset 4 is `5`.
- **Container:** u32 length, u16 type (1 command, 2 data, 3 response), u16 op/response code,
  u32 transaction id, then u32 params (command) or payload (data) from offset 12.
- **Sequence:** init → wait ~80 ms → OpenSession (`0x1002`, param 1) with **transaction id 1**,
  expect response `0x2001`; operations then continue with transaction ids 2, 3, 4… Using the
  wrong id for OpenSession makes the camera accept it but reject every later op with
  `0x2003` (session not open).
- **Read a setting:** GetDevicePropValue (`0x1015`, param = property code). The camera sends a
  data packet (value bytes) then a response. Most look properties are u16.
- **Reading a packet:** read the 4-byte length, then length−4 more bytes.

**Image import (plain PTP object transfer).** In InCameraViewing mode (function `3`), after
OpenSession, no remote registration is needed — use standard PTP object operations:

- **GetStorageIDs** (`0x1004`, no params) → data is u32 count then that many u32 storage IDs.
- **GetObjectHandles** (`0x1007`, params `storageId, 0, 0`) → u32 count then that many u32 handles
  (format `0` = all, association `0` = all objects on the store).
- **GetObjectInfo** (`0x1008`, param = handle) → the ObjectInfo dataset: a 52-byte fixed header
  (`u32 StorageID`, `u16 ObjectFormat`, `u16 ProtectionStatus`, `u32 ObjectCompressedSize`, thumb
  format/size, thumb w/h, image w/h, bit depth, parent, `u16 AssociationType`, `u32 AssociationDesc`,
  `u32 SequenceNumber`), then **Filename** as a PTP string (a u8 character count including the NUL,
  then that many UTF-16LE code units). We read format, size and filename; photos and videos are recognised
  by extension (`PhotoType`).
- **GetObject** (`0x1009`, param = handle) → one or more data packets carrying the file bytes, then
  the response. Stream the data-packet bodies straight to disk (per packet: read the 12-byte header,
  copy `length−12` bytes) so a large RAF is never held whole in memory.

**Function mode matters:** launch Wi-Fi with function code **4 (RemoteShooting)** to read or
write shooting settings over PTP; code **3 (InCameraViewing)** is the image-import/gallery mode
and does NOT expose the shooting device-properties (every GetDevicePropValue returns an error).

**Register as a remote (required to see most settings).** After OpenSession the camera only
exposes a handful of always-available properties (film simulation `D001`, white balance `5005`,
exposure compensation `5010`); everything else returns an empty data phase until the client
registers as a remote, the same step XApp performs:

1. Poll GetDevicePropValue(`D212`, the EventList) and read CameraState `DF00` from it; `0`
   means "waiting for the user to accept" (on our BLE-launched link the camera usually grants
   access immediately, so this passes without a prompt).
2. Read `DF25` (RemoteGetObjectVersion) — best effort.
3. The modern XApp wireless handshake (what the X-T50 needs — mode `5` alone, or jumping straight
   to live view, leaves it in a limited state, `DF00` stays `18` = `FUJI_LIMITED_IMG_TRANSMISSION`,
   and the recipe/look settings stay hidden). The app first enters **gallery** mode, then
   **switches** to live view, and it is that switch that promotes `DF00` to remote access:
   a. **SetDevicePropValue(`DF01`, u16 `20`)** (ClientState → `REMOTE_IMG_VIEW_XAPP`, the gallery),
      then **read `DF28` and write it back** (RemotePhotoViewExVersion ack).
   b. **SetDevicePropValue(`DF00`, u16 `6`)** (CameraState → remote access),
      **SetDevicePropValue(`DF01`, u16 `22`)** (ClientState → `REMOTE_LIVE_VIEW_XAPP`), then
      **read `DF2A` and write it back**.
   c. Live-view mode blanks the camera's own screen (it streams live view to the client). To keep
      the camera screen on while staying in remote access, immediately **SetDevicePropValue(`DF01`,
      u16 `5`)** (`FUJI_REMOTE_MODE`, no live-view streaming); settings stay readable/writable.
4. Optionally read `DF24` then SetDevicePropValue(`DF24`, u32 `0x0002000C`).
5. **InitiateOpenCapture** (`0x101C`, params `0, 0`): tells the camera to open its remote-mode
   sockets. Then connect the **event channel** — a second plain TCP socket to `192.168.0.1:55741`
   (Fujifilm sends no init packet on it; the bare connection is enough, and we keep it open
   without reading). The liveview socket (`55742`) is only for live-view frames and is not
   needed to read settings. Only once the event channel is connected does the camera leave the
   limited state and expose the recipe blob and the look settings.

**`GetDeviceInfo` (`0x1001`) is not used over Wi-Fi** — it returns an empty payload. Fujifilm's
real "device info" is vendor operation **`0x902B` (GetPropertyDescriptors)**: a u32 entry count,
then per entry a u32 record length (covers the whole record), u16 code, u16 type, a reserved
byte, then — for 16-bit types `3`/`4` — a u32 current value, a reserved byte, a u16 item count
and that many u16 allowed values; for the 32-bit type `6`, two u32 words, a reserved byte, a u16
item count and that many u32 allowed values. Skip unknown types by the record length. This gives
the supported-code list, current values and allowed-value enumerations in one call. **Caveat: the
X-T50 (firmware 1.32) does not answer `0x902B` — it hangs and then drops the connection — so on
this body read current values from the `D212` event list instead. A short socket read timeout
keeps a stall from breaking the whole session.**

**Bulk current values:** GetDevicePropValue(`D212`) returns a u16 count then that many
`{u16 code, u32 value}` records. It is a **change queue, not a snapshot**: the first read after
the session opens carries the full current state, and each later read carries only what has
changed since, so accumulate the reads into one map. In the **limited** state it carries only
housekeeping (CameraState `DF00`, SelectedImgsMode `D220`, `DF41`). Once in **full remote**
(`DF00` = 6, reached only after the gallery→live-view sequence AND asking for RemoteShooting mode
on every Wi-Fi start — see below), it carries ~27 entries with the live exposure state: film
simulation `D001`, white balance `5005` (remote WB uses `0x800x` codes), ISO `D02A` (real value,
e.g. 2000), aperture `5007`, shutter speed `D240`, exposure program `500E`, focus mode `500A`,
metering `D17C`, and more. The look recipe is still absent even here — it is JPEG-only.

**Reaching full remote needs the mode-select on every Wi-Fi start.** If the camera's Wi-Fi is
already up and we reuse it without re-sending the BLE function-launch for RemoteShooting, the
camera stays in its previous (limited image-transfer) mode and `DF00` never leaves 18. Always
send the function-launch for the wanted mode, even when the access point is already up.

**The recipe blob (`D185`, "RawConvProfile").** The X-T50 does not expose the look settings as
individual properties (grain, tone, colour, sharpness, NR, clarity, colour chrome, WB shift,
dynamic range all return an empty `0x1015` data phase). They live together in one blob read with
GetDevicePropValue(`D185`). Layout: u16 field count at offset 0; u8 IOPCode string length; that
many UTF-16 chars (the IOPCode as a hex string); zero padding; then at **offset 0x201** a packed
array of u32 field values, one per field index. Field order (0-based): 0 shooting condition,
1 file type, 2 image size, 3 image quality, 4 exposure bias, 5 dynamic range, 6 wide-DR,
7 film simulation, 8 grain effect+size, 9 colour chrome effect, 10 WB shoot condition,
11 WB mode, 12 WB shift R–G, 13 WB shift B–Y, 14 WB colour temp, 15 highlight tone,
16 shadow tone, 17 colour, 18 sharpness, 19 noise reduction, 20 lens modulation, 21 colour space,
22 black image tone, 23 unknown, 24 colour chrome FX blue, 25 monochromatic colour R-G,
26 clarity, 27–28 unknown. Writing the recipe sends the same blob back (build the u32 array,
the camera does not even require the trailing NUL in the IOPCode). Value→meaning maps per field
are being worked out from captures.

**Property codes (libfuji / gphoto2, both checked):** film simulation `D001`, white balance
`5005`, exposure compensation `5010`, **ISO `D02A`** (ExposureIndex, *not* the standard `500F`),
**shutter speed `D240`** (low 31 bits = exposure time in microseconds, top bit flags a normal
non-bulb exposure; e.g. `0x8007A120` → 500000 µs → 1/2 s) and **aperture `5007`** (standard
FNumber = f-number × 100, e.g. `560` = f/5.6) — not `D219`/`D218`, which read empty,
highlight tone `D320`, shadow tone `D321`, colour/saturation `D008`, noise reduction `D01C`,
grain `D023`, colour chrome FX blue `D030`, dynamic range `D007`, clarity `D032`, WB shift
`D00B`/`D00C`. Sharpness and plain colour-chrome have no documented Wi-Fi code — enumerate them
from the `0x902B` list on the actual body. Value→meaning maps for the tone/detail ranges are
still being worked out from captures (set a known value on the camera, read it back).

Writing settings (SetDevicePropValue `0x1016`: command with param = code, then a data packet
carrying the value bytes, both sharing one transaction id) and image transfer use the same framing.

## Photos over USB (built 2026-12-27, not tested on the camera yet)

In USB CARD READER mode the X-T50 is a PTP device (class 6) that offers the same object operations as
the Wi-Fi import, plus GetThumb (`0x100A`) and GetPartialObject (`0x101B`). `UsbPhotoReader` gets all handles in one request, then asks
for names from the newest end, because each name is its own request. The list is saved with the handles;
on reconnecting, a sample is compared with the camera before the rest is trusted, and every photo is
checked again before it is copied or previewed. Whether handles stay the same between connections on
this body is not known yet; if not, the names are read again. Open question: whether photos
marked on the camera for transfer can be recognised over USB (see also #11).

## Recipe settings over USB (X-T50, firmware 1.32, read 2026-12-26)

The body offers three USB modes: USB CARD READER, USB WEBCAM and USB RAW CONV./BACKUP RESTORE; there
is no tether mode. Only RAW CONV. exposes recipe settings (61 properties). It was read from a Windows
PC with GetDeviceInfo and GetDevicePropValue (`0x1015`) only. GetDevicePropDesc (`0x1014`) returns
`0x2002` for every property there, and `D185` is not readable. ISO, shutter speed, aperture, exposure
compensation and exposure mode are not supported in this mode (`0x200A`). Writing is untested.

| Setting | Property | Matched to the camera's menu | Documented, not checked |
|---|---|---|---|
| Film simulation | `D001` | Velvia 2, Classic Chrome 11, Acros 12 | the others |
| White balance | `5005` | Auto 2, Daylight 4 | `0x8001` Fluorescent 1 |
| Dynamic range | `D007` | DR200 = 200, DR400 = 400 | DR100 = 100 |
| Grain | `D023` | off 6, weak/large 4 | weak/small 2, strong/small 3, strong/large 5, off 1 or 7 |
| Color chrome, FX blue | `D029`, `D030` | off 1, strong 3 | weak 2 |
| Highlight, shadow | `D320`, `D321` | signed 16-bit, menu value x10 (+1 = 10, -1 = -10) | half steps |
| Color, sharpness, clarity | `D008`, `5015`, `D032` | menu value x10 (+2 = 20) | negative values |
| High ISO NR | `D01C` | 0 = `0x2000`, -2 = `0x4000` | +4 `5000`, +3 `6000`, +2 `0000`, +1 `1000`, -1 `3000`, -3 `7000`, -4 `8000` |
| WB shift red, blue | `D00B`, `D00C` | - | signed menu value |

**Reading it in the app** (`UsbRecipeReader`; design informed by FujiKit's public example, MIT): PTP
class interface (USB class 6), OpenSession with transaction id 0, GetDeviceInfo, then `D16E`, which
reads 6 in this mode, then each recipe property, then CloseSession. The main codes hold the base
settings: they did not change with custom slot C1 active on the camera.

`D18C`-`D1A5` switches between two sets of values between reads for no known reason. It may be a
stored custom setting; don't use it for the current settings.
