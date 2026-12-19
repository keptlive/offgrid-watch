# Privacy Policy — OffGrid Radio

**Effective date:** December 19, 2026

**OffGrid Radio** (`com.iwearlink.offgrid`) is a standalone Wear OS Bluetooth Low Energy (BLE) LoRa radio management, RF configuration, and diagnostics utility designed to communicate directly with nearby Heltec V4 and RNode hardware without a phone, cell network, or cloud service.

## 1. Zero Data Collection
- OffGrid Radio **does not collect, transmit to any server, sell, or share any personal data**.
- The app requests **zero Internet permission** and **zero Location permissions** on Wear OS 3.5+ (API 31+; legacy `ACCESS_FINE_LOCATION` is scoped strictly to `maxSdkVersion="30"` for Wear OS 3.0 BLE discovery only).
- All radio frames travel solely over your local Bluetooth Low Energy connection between your watch and your LoRa radio hardware.

## 2. Permissions Used
- **Bluetooth (`BLUETOOTH_SCAN` with `neverForLocation`, `BLUETOOTH_CONNECT`):** Required solely to scan for, pair, reconnect, and configure nearby BLE LoRa transceivers (Nordic UART / RNode / Meshtastic).
- **Notifications (`POST_NOTIFICATIONS`) & Vibration (`VIBRATE`):** Used for optional background link status and incoming RF frame alerts.
- **Foreground Service (`FOREGROUND_SERVICE_CONNECTED_DEVICE`):** Optional user-enabled background mode to keep your local BLE LoRa link active while the watch screen sleeps.

## 3. Local Storage
Your custom radio callsign (default `WATCH`), active mesh channel (default `croton`), and paired default radio Bluetooth address/name are stored exclusively on your watch in local Android `SharedPreferences` and are deleted when you clear app storage, tap **Forget Saved Radio**, or uninstall OffGrid Radio.

## 4. Contact
Questions or support requests: update with your support email prior to Google Play publication.
