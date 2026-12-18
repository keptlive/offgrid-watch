# OffGrid Watch — Standalone Wear OS LoRa BLE Messenger

**OffGrid Watch** (`com.iwearlink.offgrid`) turns a Wear OS 3/4/5 smartwatch into an off-grid LoRa radio messenger connected directly over Bluetooth Low Energy to a **Heltec WiFi LoRa 32 V4** (`0.4.1-mesh` / Croton Mesh) or standard **RNode** KISS radio — with **zero phone, zero cell service, zero Internet permission, and zero Location permission**.

Part of the **iWear Watch Suite**, linking seamlessly with **iWear Link Pro** (`com.iwearlink.watch`).

## Features (v1.0.0)
- **Pure-Java RNode KISS + Croton Wire Codec (`LoraKissCodec`):** Full KISS framing (`FEND/FESC/TFEND/TFESC`), streaming `KissDecoder` for arbitrary BLE 20-byte MTU splits, RNode `CMD_DATA / CMD_STAT_RSSI / CMD_STAT_SNR / CMD_DETECT / CMD_CROTON_INFO`, wire-compatible `C:` chat & `P:` ping + Heltec V4 `0.4.1-mesh` Reticulum `CM` chat/peer frames, and FCC Part 15.247 DTS preset metadata (`918.5 MHz · SF12 / 500 kHz DTS`).
- **BLE LoRa Radio Engine (`OffGridLoraEngine`):** Scans and prioritizes Nordic UART (`6e400001-b5a3-f393-e0a9-e50e24dcca9e`), detects Meshtastic (`6ba1b218-15a8-461f-9fa8-5dcae273eafd`), negotiates MTU 247, chunks outgoing GATT writes, tracks live RSSI/SNR + heard peers, persists callsign, and provides a full **Demo Loopback Mode** for testing without hardware.
- **Optional Background Link (`LoraLinkService`):** `connectedDevice` foreground service keeping the Heltec V4 BLE connection alive and posting wrist alerts when incoming LoRa messages arrive.
- **Round AMOLED Watch UI (`MainActivity`) & Jetpack Tile (`OffGridTileService`):** Pure `#000000` UI with **Chat**, **Radio**, and **Setup** tabs, voice-dictation compose box, quick wrist send pills (`Ping`, `OK`, `Check in`, `On my way`, `Need help`), and a 1-tap **iWear Link Pro** suite card.

## Cross-App Suite Intent Contract
- **Target sibling package:** `com.iwearlink.watch` (**iWear Link Pro**)
- **Incoming extras accepted by `com.iwearlink.offgrid.MainActivity`:**
  - `com.iwearlink.offgrid.EXTRA_FROM_SUITE` (`String`, e.g. `"com.iwearlink.watch"`)
  - `com.iwearlink.offgrid.EXTRA_OPEN_TAB` (`String`: `"chat"`, `"radio"`, or `"setup"`)
- **Outgoing extra sent when launching `com.iwearlink.watch`:**
  - `com.iwearlink.watch.EXTRA_FROM_SUITE` = `"com.iwearlink.offgrid"`

## Build & Test

```bash
# 1. Run pure-Java host JVM protocol tests
javac -Xlint:-options -source 17 -target 17 -d /tmp/ogt \
  src/com/iwearlink/offgrid/LoraKissCodec.java tests/LoraKissTest.java && \
  java -cp /tmp/ogt LoraKissTest

# 2. Fetch Jetpack Wear OS Tiles JARs into libs/ & render store/tile PNG assets
./scripts/fetch-wear-libs.sh
python3 scripts/render-assets.py

# 3. Build signed Wear OS APK (verified with apksigner)
./build-apk.sh

# 4. Build & validate signed Google Play App Bundle (.aab)
./build-aab.sh
```
