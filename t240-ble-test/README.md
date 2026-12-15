# T240 BLE Connect Test

## Verified on real hardware — T150(BLE), 2026-08-14

Confirmed the T150 speaks the T240 protocol byte-for-byte; no adaptation was needed.

| Step | Frame | Result |
| --- | --- | --- |
| Bind | `RX 01 01 00 02 00` + info JSON | **Bound ✓** in 300 ms (5 s window) |
| Time sync | `01 04 00` + 14 ASCII chars | echoed exactly |
| Battery | `RX 01 09 00 59` | 89% |
| Close WiFi | `RX 01 0B 00` | ack |
| Enable storage | `RX 01 70 00 01` | success |
| Verify storage | `RX 01 71 00 00` | storage allowed → USB disk on |

Device reported: `name T150(BLE)`, `SN 351504224120000008`, `brand 升迈`,
`model Record Card`, `deviceVerson 2024-06-06`, `screen no`,
`WifiSsid T150(016a7d0d3263)`. MTU negotiated to 509 (payload 506).

Notes for the next phase: the WiFi hotspot password is the **first 8 chars of the
device UUID** (here `560fcdd9`), and `0x70` is only accepted when
`isAudioRecorded` is `"0"` — it is rejected mid-recording.

Minimal Android app whose only job is to prove a custom app can talk to the
Shengmai T240 "Record Card" over BLE:

1. **Scan & Connect** — finds the recorder and connects. The **Name** box at the top
   is the scan filter (default `T150`; real units ship as `T240(BLE)`, `T150(BLE)`,
   `M2(...)`, …). Matching is case-insensitive and partial, a device advertising
   service `1910` is accepted regardless of name, and clearing the box takes the
   first `1910` device seen. Every device found is listed in the log, so a wrong
   filter is obvious immediately.
2. **Handshake/bind** — enables notifications on `1911` (this opens the data
   channel and starts the device's 5-second handshake window), receives the
   device UUID, replies with a persisted app-generated UUID + timestamp, and
   waits for the bind result (`0x00` = **Bound ✓**).
   On success it immediately sends the time-sync command (`0x04`).
3. **Read Battery** — `01 09 00`, shows the returned percentage.
4. **Enable USB Disk** — see below.
5. **Send raw** — type any frame in hex (e.g. `01 02 00` for SN) to poke other
   protocol commands while debugging. Every TX/RX frame is logged in hex.

## "Enable USB Disk"

The protocol doc has **no dedicated "open USB disk" opcode**. USB-disk (U盘)
mode is the device's *default* state and is blocked by exactly two things:

- **WiFi open** (`0x0A`): "打开WIFI后，SD卡控制权移交到WIFI芯片，此时U盘功能将被屏蔽"
  — opening WiFi hands the SD card to the WiFi chip and *masks the USB-disk
  function*. Close WiFi with `01 0B 00`.
- **Storage disabled** (`0x70` param `0x01`): "禁用存储指不可当成U盘接在电脑使用"
  — disabled storage means the device *cannot be used as a USB drive on a
  computer*. Re-enable with `01 70 00 00`; query state with `01 71 00`
  (reply `0x00` = storage allowed).

So the button runs: `01 0B 00` (close WiFi) → `01 70 00 00` (enable storage)
→ `01 71 00` (verify). When the final reply is `0x00`, plug the T240 into a
computer over USB and it should mount as a browsable drive. Note the device
must not be recording (`0x70` is rejected mid-recording) and per the doc it
must be plugged into the computer to mount — BLE can stay connected.

## Protocol summary implemented

Frame: `0x01 <cmdL> <cmdH> [data...]` on GATT service `1910`
(write-without-response `1912`, notify `1911`). MTU 247 is requested on
connect because handshake JSON payloads exceed 20 bytes; notification
reassembly handles JSON split across notifications (brace-balanced).

| Command | Frame | Reply |
|---|---|---|
| Handshake hello | dev→app `01 01 00 00` + JSON `{uuid}` | — |
| Bind | app→dev `01 01 00 01` + JSON `{time,uuid}` | `01 01 00 02 <code>` (+ info JSON if `00`) |
| Time sync | `01 04 00` + `YYYYMMDDhhmmss` | echo |
| Battery | `01 09 00` | `01 09 00 <0..0x64>` |
| Close WiFi | `01 0B 00` | `01 0B 00` |
| Storage enable/disable | `01 70 00 <00/01>` | `01 70 00 <01 ok/00 fail>` |
| Storage state | `01 71 00` | `01 71 00 <00 allowed/01 disabled>` |

Bind failure codes: `01` app-UUID check failed (device is bound to another
app — unbind via raw `01 05 00`), `02` bad length, `03` command before
handshake, `04` handshake timeout (>5 s).

## Live Mode (real-time audio over BLE)

The device streams audio to the connected phone *while it records* (protocol doc 三、1),
and saves the same recording to its card. `LiveRecorder.kt` captures that stream.

- Recording starts from the device button or **● Start Rec** (`0x14`); the device replies
  with the file name, then sends `02 | 14 00 | index | ≤320 B` frames. **■ Stop Rec**
  (`0x17`) ends it with a CRC. **Pause / Resume** are `0x15` / `0x16`.
- A capture that is complete, gap-free and CRC-matched is saved under the device's own file
  name — the same name bulk sync uses, so bulk sync skips it. Anything less (link lost,
  missing frames, CRC mismatch, connected mid-recording) is saved as `*.live-partial.opus`
  / `LIVE-*-partial.opus`, leaving the real name for bulk sync to fetch in full later.
- **Live Mode: ON** starts `LiveService`, a foreground service with an ongoing notification,
  so the link survives the screen going off. On an unexpected disconnect it reconnects by
  itself (3 s, 10 s, 30 s, then every 60 s), straight to the device's address with
  `autoConnect` — Android pauses unfiltered scans with the screen off, so a scan from a
  pocket would never find it. Pressing **Disconnect** stops the retries.
- Real-time audio needs the device's WiFi off, so `0x0B` is sent on each bind in Live Mode.
- Rotating the phone no longer recreates the activity (`configChanges`), which would have
  dropped the link mid-recording. Swiping the app away from recents still ends everything.

## BLE sync (pull recordings over Bluetooth)

**BLE: Sync Recordings** pulls every `.opus` file off the device over the existing BLE
link (protocol doc 三、2), in `BleSync.kt`:

`0x0B` close WiFi → `0x74 01` sync mode on → `0x1B` file list (`{"FileNum":N}` then N
file JSONs) → `0x1C <name>` per file, audio arrives as `02 | 1C 00 | index | ≤320 B` →
`0x1D crcL crcH` end of file → `0x74 00` sync mode off.

- Files land in `Android/data/com.dsr.t240ble/files/recordings/`. A file already there
  with the same size is skipped, so repeated syncs only pull what is new.
- Each file is written as `<name>.part` and renamed only when the byte count matches the
  list; the whole-file CRC from `0x1D` is checked and reported.
- `MemoryBusy` (device scanning its card) is retried; **Stop Sync** sends `0x74 00`.
- During a sync, notifications bypass the UI thread and the hex log, and the app asks for
  a high-priority connection and 2M PHY. Throughput is logged per file in KB/s.
- WAV files are listed but not pulled.

## WiFi transfer (pull recordings off the device)

BLE is far too slow for audio files, so the vendor's bulk path is WiFi: the device
raises its own hotspot and runs a TCP server. **WiFi: Pull Recordings** runs the
whole sequence and logs every step.

1. Over BLE, `01 0A 00` opens the hotspot. Reply `0x00` = up (bit 0 = busy with the SD card).
2. The phone joins the AP — **SSID** from the bind JSON (`WifiSsid`), **password** =
   the **first 8 characters of the device UUID**. On Android 10+ this uses
   `WifiNetworkSpecifier`, so a system popup asks the user to approve the join.
3. TCP socket to `192.168.1.1:32769`, bound to that WiFi `Network` so traffic
   cannot leak to cellular. **The device drops BLE once the socket is up — expected.**
4. A heartbeat (`0xFF`) goes out every 3 s; without it the device reverts to BLE after a minute.
5. `0x74 01` enter sync mode → `0x1B` file list (one JSON: `FileNum` + `AudioFileArray`)
   → `0x1C <filename>` per file, streaming until `0x1D crcL crcH` → `0x74 00` leave
   sync mode → `0x0B` close WiFi, and the device returns to BLE.

Files land in the app's external files dir, `Android/data/com.dsr.t240ble/files/recordings/`.

### Socket framing (protocol doc ch.1 §3)

```
"MeChoWifiStart" (14B) | cmdL | cmdH | seqL | seqH | len (4B LE) | crcL | crcH
                       | data (len bytes, <= 40KB) | "MeChoWifiEnd" (12B)
```

App→device frames leave `seq`/`crc` zero as the doc allows; device→app frames fill
every field, so each file's CRC is accumulated frame-by-frame and compared against the
`0x1D` value. The reader resynchronises on the header magic, so a corrupt frame cannot
wedge the stream.

`crc16()` is transcribed from the doc's C `crc16_compute()` and verified against it on
2000 random inputs; it yields the standard CRC-16/CCITT-FALSE check value `0x29B1` for
`"123456789"`.

## Build

```
cd t240-ble-test
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17+ and the Android SDK (compileSdk 34). minSdk 26, targetSdk 34.
Runtime permissions: `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT` on Android 12+,
`ACCESS_FINE_LOCATION` (plus location services ON) on Android 11 and below.

Two files, no dependencies beyond the Android SDK:
`app/src/main/java/com/dsr/t240ble/MainActivity.kt` (UI + BLE) and
`WifiTransfer.kt` (WiFi framing, CRC, socket).
