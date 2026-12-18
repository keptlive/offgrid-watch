# Privacy Policy — OffGrid Watch

**Effective date:** December 18, 2026

**OffGrid Watch** (`com.iwearlink.offgrid`) is a standalone Wear OS Bluetooth Low Energy (BLE) LoRa radio messaging utility designed to communicate directly with nearby Heltec V4 and RNode hardware without a phone, cell network, or cloud service.

## 1. Zero Data Collection
- OffGrid Watch **does not collect, transmit to any server, sell, or share any personal data**.
- The app requests **zero Internet permission** and **zero Location permissions**.
- All radio frames travel solely over your local Bluetooth Low Energy connection between your watch and your LoRa radio hardware.

## 2. Permissions Used
- **Bluetooth (`BLUETOOTH_SCAN` with `neverForLocation`, `BLUETOOTH_CONNECT`):** Required solely to scan for and connect to nearby BLE LoRa transceivers (Nordic UART / RNode / Meshtastic).
- **Notifications (`POST_NOTIFICATIONS`) & Vibration (`VIBRATE`):** Used to alert you when incoming off-grid LoRa messages arrive.
- **Foreground Service (`FOREGROUND_SERVICE_CONNECTED_DEVICE`):** Optional user-enabled background mode to keep your local BLE LoRa link active while the watch screen sleeps.

## 3. Local Storage
Your custom radio callsign (default `WATCH`) is stored exclusively on your watch in local Android `SharedPreferences` and is deleted when you clear app storage or uninstall OffGrid Watch.

## 4. Contact
Questions or support requests: update with your support email prior to Google Play publication.
