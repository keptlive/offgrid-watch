# OffGrid Radio — Wear OS Heltec V4 / LoRa Radio Manager & RF Diagnostics

**OffGrid Radio** (`com.iwearlink.offgrid`, v2.0.0) is the dedicated Wear OS 3/4/5 radio management, pairing, RF preset, and signal diagnostics companion for **Heltec WiFi LoRa 32 V4** (`0.4.1-mesh` / Croton Mesh) and standard **RNode** KISS BLE transceivers — with **zero phone, zero cell service, zero Internet permission, and zero Location permission on Wear OS 3.5+**.

Part of the **iWear Watch Suite**, pairing cleanly with:
- **OffGrid Messages** (`com.iwearlink.messages`) — standalone off-grid LoRa messenger (1-tap BLE handoff!)
- **iWear Link Pro** (`com.iwearlink.watch`) — standalone iPhone ANCS/calls/media watch bridge

## What's New in v2.0.0 (`versionCode=3`)
- **Management-First 3-Tab Watch UI (`MainActivity`):** Pure `#000000` round-AMOLED layout with **Radio** (home), **RF Config**, and **Suite** tabs plus full rotary bezel/crown scrolling.
- **Persisted Default Radio & Active Channel (`OffGridLoraEngine`):** Automatically saves the paired Heltec V4 / RNode address & name on clean connect (`getSavedRadioAddr()`, `getSavedRadioName()`, `connectSavedRadio()`, `forgetSavedRadio()`) and persists normalized mesh channels (`croton`, `town`, `field`, or custom via `getActiveChannel()` / `setActiveChannel()`).
- **Clean 1-Tap Handoff to OffGrid Messages:** Captures active/saved radio address, radio name, callsign, and channel, cleanly calls `engine.disconnect()` and stops `LoraLinkService` to eliminate BLE slot contention, and launches `com.iwearlink.messages` with full handoff extras.
- **Live RF & BLE Diagnostics:** Real-time RF RSSI (dBm), SNR (dB), BLE RSSI, firmware version & board role (`base`/`relay`/`field`), heard mesh peers, FCC Part 15.247 DTS preset (`918.5 MHz · SF12 / 500 kHz DTS`) with `base`/`relay` lock safety, and a compact last-10 RF activity log.
- **Updated Wear OS Tile (`OffGridTileService`):** Displays `OffGrid Radio`, live RSSI/node status, primary `Radio` pill, and secondary `RF Config` / `Suite` pills.

## Cross-App Handoff & Suite Intent Contract

### Outgoing Handoff to OffGrid Messages (`com.iwearlink.messages`)
When launching `com.iwearlink.messages` (`MainActivity`), OffGrid Radio cleanly releases BLE (`LoraLinkService.stop()` + `engine.disconnect()`) and passes:
- `com.iwearlink.messages.EXTRA_RADIO_ADDR` (`String` — active or saved BLE MAC address)
- `com.iwearlink.messages.EXTRA_RADIO_NAME` (`String` — active or saved radio name)
- `com.iwearlink.messages.EXTRA_CALLSIGN` (`String` — configured callsign)
- `com.iwearlink.messages.EXTRA_CHANNEL` (`String` — normalized active mesh channel)
- `com.iwearlink.messages.EXTRA_FROM_SUITE` (`String` = `"com.iwearlink.offgrid"`)

If `com.iwearlink.messages` is not installed, opens `https://keptlive.github.io/iwear-fdroid/` (falling back to `market://details?id=com.iwearlink.messages`).

### Outgoing Launch to iWear Link Pro (`com.iwearlink.watch`)
- `com.iwearlink.watch.EXTRA_FROM_SUITE` = `"com.iwearlink.offgrid"`

### Incoming Extras Accepted by `com.iwearlink.offgrid.MainActivity`
- `com.iwearlink.offgrid.EXTRA_FROM_SUITE` (`String`, e.g. `"com.iwearlink.messages"` or `"com.iwearlink.watch"`)
- `com.iwearlink.offgrid.EXTRA_OPEN_TAB` (`String`: `"radio"`, `"rf"` / `"config"`, `"suite"` / `"setup"`, or legacy `"chat"` → `"radio"`)

## Build & Test

```bash
# 1. Run pure-Java host JVM protocol tests
./scripts/run-tests.sh

# 2. Fetch Jetpack Wear OS Tiles JARs into libs/ & render store/tile PNG assets
./scripts/fetch-wear-libs.sh
python3 scripts/render-assets.py

# 3. Build signed Wear OS APK (verified with apksigner)
KEYSTORE=/path/to/upload.keystore KEY_PASS=... ./build-apk.sh

# 4. Build & validate signed Google Play App Bundle (.aab)
KEYSTORE=/path/to/upload.keystore KEY_PASS=... ./build-aab.sh
```

`KEYSTORE` and `KEY_PASS` are required; `KEY_ALIAS` defaults to `offgrid-upload`. The scripts never create a key.
`UNSIGNED=1 ./build-apk.sh` builds without one.
