# Shado — Android app for the Shengmai T150/T240 "Record Card"

Shado pairs with the recorder over Bluetooth Low Energy, saves recordings to the phone
**live while they are being made**, catches up on anything missed with a Bluetooth sync,
and plays and shares recordings as standard audio.

Verified on a real T150(BLE) (BLE fw 13.9, WiFi fw 1.6): pairing, live recording started
from the app or the recorder's button (CRC-matched with the recorder's own copy), recording
with the phone locked, automatic reconnect after the recorder restarts, Bluetooth sync,
playback, in-app updates.

## Using it

- **Home** — record / pause / stop, recorder battery and free space, **Sync now**.
- **Recordings** — grouped by day; tap to play; ⋮ → **Share audio** (16 kHz mono WAV).
  Recordings marked *Incomplete* were cut short on the phone (out of range); the next sync
  fetches the full copy from the recorder.
- **Settings** — recorder details, *Stay connected in the background*, pair or forget a
  recorder, **Check for updates**, **Diagnostics** (log, live support, USB disk, WiFi tests).
- On the T150 the **right button records** (long press to start/stop) and the left is power.

## How it works (code under `app/src/main/java/com/dsr/t240ble/`)

| File | Role |
|---|---|
| `T150.kt` | The recorder engine: one per process, all BLE work on one thread; connection policy (autoConnect to the saved address, so it reconnects with the screen off); handshake/bind; commands. Screens observe `T150.ui`. |
| `LiveRecorder.kt` | Real-time audio (`0x14`…`0x17`). A capture that is complete and CRC-matched is saved under the recorder's file name; anything less gets a `-partial` name so sync fetches the full file. |
| `BleSync.kt` | Bulk sync: `0x74` sync mode, `0x1B` list, `0x1C` pull, `0x1D` CRC. Pulls only new `.opus` files. |
| `RecorderAudio.kt`, `Player.kt` | Audio decoding and playback (see below). |
| `LiveService.kt` | Foreground service that keeps the engine alive with the screen off. |
| `Updater.kt` | In-app updates from GitHub Releases, or from the developer's computer on the LAN. |
| `SupportLink.kt` | Live support: streams the log to a computer on the LAN and runs its commands. |
| `WifiSession.kt`, `WifiTransfer.kt` | Experimental WiFi transfer (doc 三、3) — see Known issues. |
| `ui/` | Jetpack Compose screens. `ScreensTest` renders every screen state with Roborazzi. |

### The recorder's audio format

The `.opus` files (and the live stream) are a sequence of 80-byte slots, one per 20 ms:
`'K'(0x4B) | flags | pad | Opus packet without its TOC byte | zero padding`. Flag bit 0x40
means the pad byte is present (otherwise the packet fills bytes 2–79). The missing TOC is
always `0x48` — SILK wideband, 20 ms, mono. Restore it and the packet is standard Opus.
Worked out with `FormatProbe.kt` (a recording of known tones) and confirmed by ear on real
speech. Live frames are `02 | 14 00 | index (high byte first) | 320 bytes` = four slots.

## Known issues

- **WiFi doesn't work on the test unit.** `0x0A` returns success and the WiFi chip takes the
  SD card, but no hotspot is ever broadcast (also fails in the vendor's VocMass app). After
  `0x0B` the recorder reports `MemoryFull` and an impossible capacity, and won't record until
  restarted. Reported to the supplier.
- Updates outside the LAN need GitHub Actions (`.github/workflows/build-t240-apk.yml`) and the
  `SHADO_KEYSTORE_B64` secret.

## Building

`./gradlew assembleDebug` (JDK 17, Android SDK 34). `./gradlew recordRoborazziDebug` renders
the screen catalogue to `app/build/outputs/roborazzi/`. The protocol document is in `docs/`.
