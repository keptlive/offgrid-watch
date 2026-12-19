package com.iwearlink.offgrid;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import androidx.wear.tiles.TileService;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standalone BLE LoRa Radio Engine for OffGrid Radio.
 *
 * Connects a Wear OS watch directly to any Heltec WiFi LoRa 32 V4 running RNode / Croton Mesh
 * (`0.4.1-mesh`) over Nordic UART BLE (`6e400001-...`), auto-detects Meshtastic BLE nodes
 * (`6ba1b218-...`), persists the paired default radio & active mesh channel, and includes a full
 * KISS Demo Loopback mode for hardware-free testing.
 */
@SuppressLint("MissingPermission")
public final class OffGridLoraEngine {

    public static final UUID UUID_NUS_SERVICE   = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID UUID_NUS_RX_WRITE  = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID UUID_NUS_TX_NOTIFY = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID UUID_MESH_SERVICE  = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd");
    public static final UUID UUID_CCCD          = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final String PREFS_NAME           = "offgrid_watch_prefs";
    private static final String KEY_CALLSIGN         = "offgrid_lora_callsign";
    private static final String KEY_SAVED_RADIO_ADDR = "offgrid_saved_radio_addr";
    private static final String KEY_SAVED_RADIO_NAME = "offgrid_saved_radio_name";
    private static final String KEY_ACTIVE_CHANNEL   = "offgrid_active_channel";
    private static final int MAX_MESSAGES            = 40;
    private static final int MAX_PEERS               = 16;

    public enum LinkMode {
        DISCONNECTED("Disconnected"),
        SCANNING("Scanning…"),
        CONNECTING("Connecting…"),
        BLE_RNODE("BLE Heltec V4"),
        BLE_MESHTASTIC("Meshtastic BLE"),
        DEMO("Demo Mode");

        public final String label;
        LinkMode(String label) { this.label = label; }
    }

    public static final class ScannedNode {
        public final BluetoothDevice device;
        public volatile String name;
        public final String address;
        public volatile int rssi;
        int shownRssi;
        public volatile boolean isRNode;
        public volatile boolean isMeshtastic;

        public ScannedNode(BluetoothDevice device, String name, int rssi, boolean isRNode, boolean isMeshtastic) {
            this.device = device;
            this.name = name;
            this.address = device.getAddress();
            this.rssi = rssi;
            this.shownRssi = rssi;
            this.isRNode = isRNode;
            this.isMeshtastic = isMeshtastic;
        }
    }

    public static final class RadioMsg {
        public enum Direction { TX, RX, SYS }

        public final Direction direction;
        public final String sender;
        public final String text;
        public final int rssi;
        public final float snr;
        public final long timeMs;
        public final boolean isPing;

        public RadioMsg(Direction direction, String sender, String text, int rssi, float snr, long timeMs, boolean isPing) {
            this.direction = direction;
            this.sender = (sender == null || sender.isEmpty()) ? "Node" : sender;
            this.text = (text == null) ? "" : text;
            this.rssi = rssi;
            this.snr = snr;
            this.timeMs = timeMs;
            this.isPing = isPing;
        }
    }

    public interface Listener {
        void onLoraStateChanged();
        default void onIncomingRadioMessage(RadioMsg msg) {}
    }

    private static volatile OffGridLoraEngine instance;

    public static OffGridLoraEngine get(Context ctx) {
        if (instance == null) {
            synchronized (OffGridLoraEngine.class) {
                if (instance == null) {
                    instance = new OffGridLoraEngine(ctx.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private final Context appCtx;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService txExec = Executors.newSingleThreadExecutor();
    private final LoraKissCodec.KissDecoder kissDecoder = new LoraKissCodec.KissDecoder();
    private final LoraKissCodec.PeerTable peerTable = new LoraKissCodec.PeerTable(MAX_PEERS);
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    // Observable live state
    public volatile LinkMode mode = LinkMode.DISCONNECTED;
    public volatile String statusText = "Tap Scan V4 or Demo";
    public volatile String deviceName = "No LoRa Node";
    public volatile String connectedAddress = "";
    public volatile String savedRadioAddr = "";
    public volatile String savedRadioName = "";
    public volatile String callsign = "WATCH";
    public volatile boolean rnodeDetected = false;
    public volatile boolean crotonMeshDetected = false;
    public volatile String firmwareVersion = "";
    public volatile String boardRole = "";
    public volatile String activeChannel = LoraKissCodec.DEFAULT_CROTON_CHANNEL;
    public volatile String activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
    public volatile int bleRssi = 0;
    public volatile int lastRssi = 0;
    public volatile float lastSnr = 0f;
    public volatile int txCount = 0;
    public volatile int rxCount = 0;
    public volatile boolean backgroundServiceActive = false;
    public volatile boolean uiInForeground = false;

    private final CopyOnWriteArrayList<ScannedNode> scannedNodes = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<RadioMsg> messages = new CopyOnWriteArrayList<>();

    private BluetoothLeScanner scanner;
    private volatile BluetoothGatt gatt;
    private volatile BluetoothGattCharacteristic nusWriteChar;
    private volatile int bleMtu = 20;
    private volatile boolean scanning = false;
    private final AtomicBoolean discoveryStarted = new AtomicBoolean(false);
    private final AtomicBoolean servicesHandled = new AtomicBoolean(false);
    private final AtomicBoolean handshakeSent = new AtomicBoolean(false);
    private volatile boolean cccdEnabled = false;
    private volatile int cccdErrorRetries = 0;
    private volatile CountDownLatch writeLatch = null;
    private volatile int lastWriteStatus = BluetoothGatt.GATT_SUCCESS;
    private volatile int connectRetryCount = 0;
    private volatile BluetoothDevice lastTargetDevice = null;
    private Runnable scanTimeoutTask = null;
    private Runnable connectRetryTask = null;
    private int demoReplySeq = 0;

    // Throttled Wear OS Tile updater tracking
    private static final long TILE_UPDATE_MIN_INTERVAL_MS = 3_000L;
    private LinkMode lastTileMode = null;
    private int lastTilePeerCount = -1;
    private int lastTileRssi = Integer.MIN_VALUE;
    private String lastTileSavedAddr = null;
    private long lastTileUpdateMs = 0L;
    private boolean tileUpdatePending = false;

    private OffGridLoraEngine(Context ctx) {
        this.appCtx = ctx;
        this.prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.callsign = LoraKissCodec.sanitizeCallsign(prefs.getString(KEY_CALLSIGN, "WATCH"));
        String addr = prefs.getString(KEY_SAVED_RADIO_ADDR, "");
        String name = prefs.getString(KEY_SAVED_RADIO_NAME, "");
        this.savedRadioAddr = (addr == null) ? "" : addr.trim();
        this.savedRadioName = (name == null) ? "" : name.trim();
        this.activeChannel = LoraKissCodec.normalizeAspect(
                prefs.getString(KEY_ACTIVE_CHANNEL, LoraKissCodec.DEFAULT_CROTON_CHANNEL));
        if (!this.savedRadioAddr.isEmpty()) {
            String label = this.savedRadioName.isEmpty() ? this.savedRadioAddr : this.savedRadioName;
            this.statusText = "Saved: " + label;
        }
    }

    // ------------------------------------------------------------------ Listeners & Snapshots

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        if (l != null) listeners.remove(l);
    }

    public String getCallsign() {
        return callsign;
    }

    public void setCallsign(String cs) {
        String clean = LoraKissCodec.sanitizeCallsign(cs);
        this.callsign = clean;
        try {
            prefs.edit().putString(KEY_CALLSIGN, clean).apply();
        } catch (Throwable ignored) {}
        notifyState();
    }

    public String getSavedRadioAddr() {
        return savedRadioAddr;
    }

    public String getSavedRadioName() {
        return savedRadioName;
    }

    public boolean hasSavedRadio() {
        return savedRadioAddr != null && !savedRadioAddr.isEmpty();
    }

    public String getActiveChannel() {
        return activeChannel;
    }

    public void setActiveChannel(String ch) {
        String clean = LoraKissCodec.normalizeAspect(ch);
        this.activeChannel = clean;
        try {
            prefs.edit().putString(KEY_ACTIVE_CHANNEL, clean).apply();
        } catch (Throwable ignored) {}
        notifyState();
    }

    private void persistSavedRadio(String addr, String name) {
        if (addr == null || addr.trim().isEmpty()) return;
        String cleanAddr = addr.trim();
        String rawName = (name == null) ? "" : name.trim();
        String cleanName = (rawName.isEmpty()
                || "No LoRa Node".equals(rawName)
                || "Searching…".equals(rawName))
                ? cleanAddr : rawName;
        this.savedRadioAddr = cleanAddr;
        this.savedRadioName = cleanName;
        try {
            prefs.edit()
                    .putString(KEY_SAVED_RADIO_ADDR, cleanAddr)
                    .putString(KEY_SAVED_RADIO_NAME, cleanName)
                    .apply();
        } catch (Throwable ignored) {}
    }

    public boolean connectSavedRadio() {
        String addr = this.savedRadioAddr;
        if (addr == null || addr.isEmpty()) {
            statusText = "No saved radio — tap Scan V4";
            notifyState();
            return false;
        }
        BluetoothManager bm = (BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = (bm != null) ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            mode = LinkMode.DISCONNECTED;
            statusText = "Enable Bluetooth first";
            notifyState();
            return false;
        }
        if (!BluetoothAdapter.checkBluetoothAddress(addr)) {
            statusText = "Invalid saved radio address";
            notifyState();
            return false;
        }
        try {
            BluetoothDevice dev = adapter.getRemoteDevice(addr);
            String label = (savedRadioName != null && !savedRadioName.isEmpty()) ? savedRadioName : addr;
            connectInternal(dev, label, 0, 0);
            return true;
        } catch (SecurityException se) {
            mode = LinkMode.DISCONNECTED;
            statusText = "Bluetooth permission required";
            notifyState();
            return false;
        } catch (Exception e) {
            mode = LinkMode.DISCONNECTED;
            statusText = "Reconnect failed: " + e.getMessage();
            notifyState();
            return false;
        }
    }

    public void forgetSavedRadio() {
        String oldAddr = this.savedRadioAddr;
        this.savedRadioAddr = "";
        this.savedRadioName = "";
        try {
            prefs.edit()
                    .remove(KEY_SAVED_RADIO_ADDR)
                    .remove(KEY_SAVED_RADIO_NAME)
                    .apply();
        } catch (Throwable ignored) {}
        if (!oldAddr.isEmpty()
                && (oldAddr.equalsIgnoreCase(connectedAddress)
                    || (lastTargetDevice != null && oldAddr.equalsIgnoreCase(lastTargetDevice.getAddress())))
                && mode != LinkMode.DEMO) {
            disconnectInternal(false);
        }
        if (mode == LinkMode.DISCONNECTED) {
            statusText = "Saved radio cleared · Tap Scan V4";
        }
        notifyState();
    }

    public boolean isConnected() {
        return mode == LinkMode.BLE_RNODE || mode == LinkMode.BLE_MESHTASTIC || mode == LinkMode.DEMO;
    }

    public boolean isScanning() {
        return scanning;
    }

    public void setBackgroundServiceActive(boolean active) {
        this.backgroundServiceActive = active;
        notifyState();
    }

    public boolean isUiInForeground() {
        return uiInForeground;
    }

    public boolean isPhyLockedRole() {
        return "base".equalsIgnoreCase(boardRole) || "relay".equalsIgnoreCase(boardRole);
    }

    public List<ScannedNode> getScannedNodesSnapshot() {
        return new ArrayList<>(scannedNodes);
    }

    public List<LoraKissCodec.PeerInfo> getPeersSnapshot() {
        return peerTable.snapshot();
    }

    public int getPeerCount() {
        return peerTable.size();
    }

    public List<RadioMsg> getMessagesSnapshot() {
        return new ArrayList<>(messages);
    }

    // ------------------------------------------------------------------ BLE Scanning

    public void startScan() {
        disconnectInternal(false);
        BluetoothManager bm = (BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = (bm != null) ? bm.getAdapter() : null;
        if (adapter == null || !adapter.isEnabled()) {
            mode = LinkMode.DISCONNECTED;
            statusText = "Enable Bluetooth first";
            notifyState();
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            mode = LinkMode.DISCONNECTED;
            statusText = "BLE scanner unavailable";
            notifyState();
            return;
        }

        scannedNodes.clear();
        scanning = true;
        mode = LinkMode.SCANNING;
        deviceName = "Searching…";
        statusText = "Scanning for Heltec V4 / RNode…";
        notifyState();

        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        try {
            scanner.startScan(null, settings, scanCallback);
            cancelScanTimeout();
            scanTimeoutTask = () -> {
                if (scanning && mode == LinkMode.SCANNING) {
                    stopScanInternal();
                    mode = LinkMode.DISCONNECTED;
                    statusText = scannedNodes.isEmpty()
                            ? "No LoRa BLE node found nearby"
                            : ("Found " + scannedNodes.size() + " node(s) — tap to connect");
                    notifyState();
                }
            };
            mainHandler.postDelayed(scanTimeoutTask, 12_000L);
        } catch (SecurityException se) {
            scanning = false;
            mode = LinkMode.DISCONNECTED;
            statusText = "Bluetooth permission required";
            notifyState();
        } catch (Exception e) {
            scanning = false;
            mode = LinkMode.DISCONNECTED;
            statusText = "Scan failed: " + e.getMessage();
            notifyState();
        }
    }

    public void stopScan() {
        stopScanInternal();
        if (mode == LinkMode.SCANNING) {
            mode = LinkMode.DISCONNECTED;
            statusText = scannedNodes.isEmpty() ? "Scan stopped" : "Tap a node below to connect";
            notifyState();
        }
    }

    private void stopScanInternal() {
        cancelScanTimeout();
        if (scanning && scanner != null) {
            try { scanner.stopScan(scanCallback); } catch (Exception ignored) {}
        }
        scanning = false;
    }

    private void cancelScanTimeout() {
        if (scanTimeoutTask != null) {
            mainHandler.removeCallbacks(scanTimeoutTask);
            scanTimeoutTask = null;
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (!scanning || result == null || result.getDevice() == null) return;
            BluetoothDevice dev = result.getDevice();
            ScanRecord rec = result.getScanRecord();
            // Prefer fresh advertisement name over Android's potentially stale cached name
            String name = (rec != null) ? rec.getDeviceName() : null;
            if (name == null || name.trim().isEmpty()) {
                try { name = dev.getName(); } catch (SecurityException ignored) { name = null; }
            }

            boolean hasNus = false;
            boolean hasMesh = false;
            if (rec != null && rec.getServiceUuids() != null) {
                for (ParcelUuid pu : rec.getServiceUuids()) {
                    if (UUID_NUS_SERVICE.equals(pu.getUuid())) hasNus = true;
                    if (UUID_MESH_SERVICE.equals(pu.getUuid())) hasMesh = true;
                }
            }

            String low = (name == null) ? "" : name.toLowerCase(Locale.US);
            boolean nameMatch = low.contains("heltec") || low.contains("croton")
                    || low.contains("rnode") || low.contains("lora")
                    || low.contains("mesh") || low.contains("v4");

            if (!hasNus && !hasMesh && !nameMatch) return;

            String label = (name != null && !name.trim().isEmpty()) ? name.trim() : dev.getAddress();
            boolean isRNode = hasNus || low.contains("croton") || low.contains("rnode");
            boolean isMesh = hasMesh || low.contains("meshtastic");
            if (upsertScannedNode(dev, label, result.getRssi(), isRNode, isMesh)) {
                notifyState();
            }
        }
    };

    private boolean upsertScannedNode(BluetoothDevice dev, String label, int rssi, boolean isRNode, boolean isMesh) {
        String addr = dev.getAddress();
        for (ScannedNode existing : scannedNodes) {
            if (existing.address.equals(addr)) {
                boolean changed = false;
                boolean moved = Math.abs(existing.shownRssi - rssi) >= 8;
                existing.rssi = rssi;
                if (moved) {
                    existing.shownRssi = rssi;
                    changed = true;
                }
                if (label != null && !label.isEmpty() && !label.equals(addr)
                        && (existing.name == null || existing.name.equals(addr) || !existing.name.equals(label))) {
                    existing.name = label;
                    changed = true;
                }
                if (isRNode && !existing.isRNode) {
                    existing.isRNode = true;
                    changed = true;
                }
                if (isMesh && !existing.isMeshtastic) {
                    existing.isMeshtastic = true;
                    changed = true;
                }
                return changed;
            }
        }
        ScannedNode added = new ScannedNode(dev, label, rssi, isRNode, isMesh);
        if (isRNode) {
            scannedNodes.add(0, added);
        } else {
            scannedNodes.add(added);
        }
        return true;
    }

    // ------------------------------------------------------------------ BLE GATT Connection

    public void connect(ScannedNode node) {
        if (node == null || node.device == null) return;
        connectInternal(node.device, node.name, node.rssi, 0);
    }

    public void connect(BluetoothDevice dev) {
        if (dev == null) return;
        connectInternal(dev, null, 0, 0);
    }

    private void connectInternal(BluetoothDevice dev, String preferredName, int initialBleRssi, int retryAttempt) {
        if (dev == null) return;
        stopScanInternal();
        cancelConnectRetry();
        closeGattOnly();

        if (retryAttempt == 0) {
            peerTable.clear();
            lastRssi = 0;
            lastSnr = 0f;
            bleRssi = initialBleRssi;
        }
        kissDecoder.reset();
        discoveryStarted.set(false);
        servicesHandled.set(false);
        handshakeSent.set(false);
        cccdEnabled = false;
        cccdErrorRetries = 0;
        rnodeDetected = false;
        crotonMeshDetected = false;
        connectedAddress = "";
        firmwareVersion = "";
        boardRole = "";
        activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
        bleMtu = 20;
        connectRetryCount = retryAttempt;
        lastTargetDevice = dev;

        String label = preferredName;
        if (label == null || label.trim().isEmpty()
                || "No LoRa Node".equals(label) || "Searching…".equals(label)) {
            try { label = dev.getName(); } catch (SecurityException ignored) { label = null; }
            if (label == null || label.trim().isEmpty()) label = dev.getAddress();
        }
        deviceName = label.trim();
        mode = LinkMode.CONNECTING;
        statusText = (retryAttempt > 0)
                ? ("Retrying " + deviceName + " (" + retryAttempt + "/2)…")
                : ("Connecting to " + deviceName + "…");
        notifyState();

        try {
            BluetoothGatt opened = dev.connectGatt(appCtx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            gatt = opened;
            if (opened == null) {
                mode = LinkMode.DISCONNECTED;
                statusText = "Unable to open BLE GATT";
                notifyState();
            }
        } catch (SecurityException se) {
            mode = LinkMode.DISCONNECTED;
            statusText = "Bluetooth permission required";
            notifyState();
        } catch (Exception e) {
            mode = LinkMode.DISCONNECTED;
            statusText = "Connect error: " + e.getMessage();
            notifyState();
        }
    }

    private void cancelConnectRetry() {
        if (connectRetryTask != null) {
            mainHandler.removeCallbacks(connectRetryTask);
            connectRetryTask = null;
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (g != gatt) {
                try { g.close(); } catch (Exception ignored) {}
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                cancelConnectRetry();
                connectRetryCount = 0;
                statusText = "Negotiating MTU 247…";
                notifyState();
                boolean mtuReq = false;
                try { mtuReq = g.requestMtu(247); } catch (Exception ignored) {}
                final BluetoothGatt expected = g;
                mainHandler.postDelayed(() -> {
                    if (gatt == expected && discoveryStarted.compareAndSet(false, true)) {
                        try { expected.discoverServices(); } catch (Exception ignored) {}
                    }
                }, mtuReq ? 1200L : 150L);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                boolean wasConnecting = (mode == LinkMode.CONNECTING);
                BluetoothDevice retryDev = lastTargetDevice;
                String retryName = deviceName;
                int retryBleRssi = bleRssi;

                gatt = null;
                nusWriteChar = null;
                releaseWriteLatch();
                try { g.close(); } catch (Exception ignored) {}
                rnodeDetected = false;
                crotonMeshDetected = false;
                cccdEnabled = false;
                connectedAddress = "";

                if (wasConnecting && status != BluetoothGatt.GATT_SUCCESS
                        && retryDev != null && connectRetryCount < 2) {
                    final int nextRetry = connectRetryCount + 1;
                    connectRetryCount = nextRetry;
                    statusText = "BLE status " + status + " · retrying (" + nextRetry + "/2)…";
                    notifyState();
                    cancelConnectRetry();
                    connectRetryTask = () -> {
                        if (mode == LinkMode.CONNECTING && lastTargetDevice == retryDev) {
                            connectInternal(retryDev, retryName, retryBleRssi, nextRetry);
                        }
                    };
                    mainHandler.postDelayed(connectRetryTask, 600L);
                    return;
                }

                mode = LinkMode.DISCONNECTED;
                statusText = (status == BluetoothGatt.GATT_SUCCESS)
                        ? "Disconnected"
                        : ("BLE disconnected (status " + status + ")");
                notifyState();
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (g != gatt) return;
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) {
                bleMtu = Math.max(20, mtu - 3);
            }
            if (discoveryStarted.compareAndSet(false, true)) {
                try { g.discoverServices(); } catch (Exception ignored) {}
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                closeGattOnly();
                mode = LinkMode.DISCONNECTED;
                connectedAddress = "";
                statusText = "Service discovery failed (" + status + ")";
                notifyState();
                return;
            }
            if (!servicesHandled.compareAndSet(false, true)) {
                return;
            }

            BluetoothGattService nus = g.getService(UUID_NUS_SERVICE);
            if (nus != null) {
                BluetoothGattCharacteristic writeChar = nus.getCharacteristic(UUID_NUS_RX_WRITE);
                BluetoothGattCharacteristic notifyChar = nus.getCharacteristic(UUID_NUS_TX_NOTIFY);
                if (writeChar != null) {
                    nusWriteChar = writeChar;
                    mode = LinkMode.BLE_RNODE;
                    connectedAddress = g.getDevice().getAddress();
                    persistSavedRadio(connectedAddress, deviceName);
                    statusText = "Linked · " + deviceName;
                    pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Radio",
                            "BLE Heltec V4 linked & saved (" + deviceName + ", MTU " + bleMtu + ")", bleRssi, 0f,
                            System.currentTimeMillis(), false));
                    enableNotificationsWithRetry(g, notifyChar, 0);
                    // Safety watchdog: avoid GATT collision, probe DETECT + CROTON_INFO
                    final BluetoothGatt expected = g;
                    mainHandler.postDelayed(() -> {
                        if (gatt != expected || mode != LinkMode.BLE_RNODE) return;
                        if (!rnodeDetected) {
                            if (!cccdEnabled) {
                                enableNotificationsWithRetry(expected, notifyChar, 0);
                                mainHandler.postDelayed(() -> {
                                    if (gatt == expected && mode == LinkMode.BLE_RNODE && !rnodeDetected) {
                                        writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
                                        writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
                                    }
                                }, 300L);
                            } else {
                                writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
                                writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
                            }
                        } else if (!crotonMeshDetected) {
                            writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
                        }
                    }, 3000L);
                    return;
                }
            }

            BluetoothGattService mesh = g.getService(UUID_MESH_SERVICE);
            if (mesh != null) {
                mode = LinkMode.BLE_MESHTASTIC;
                connectedAddress = g.getDevice().getAddress();
                statusText = "Meshtastic BLE verified";
                pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Radio",
                        "Meshtastic BLE node verified (" + deviceName + "). Flash RNode/Croton FW for KISS chat.",
                        bleRssi, 0f, System.currentTimeMillis(), false));
                try { g.readRemoteRssi(); } catch (Exception ignored) {}
                return;
            }

            closeGattOnly();
            mode = LinkMode.DISCONNECTED;
            connectedAddress = "";
            statusText = "No RNode or Meshtastic GATT service";
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Radio",
                    "Connected to " + deviceName + " but no Nordic UART or Meshtastic service found.",
                    0, 0f, System.currentTimeMillis(), false));
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            if (g != gatt) return;
            if (status == BluetoothGatt.GATT_SUCCESS) {
                cccdEnabled = true;
                cccdErrorRetries = 0;
                triggerHandshakeOnce(g);
                return;
            }
            if (descriptor != null && cccdErrorRetries < 5) {
                final int retry = ++cccdErrorRetries;
                final BluetoothGatt expected = g;
                mainHandler.postDelayed(() -> {
                    if (gatt == expected && mode == LinkMode.BLE_RNODE && !cccdEnabled) {
                        enableNotificationsWithRetry(expected, descriptor.getCharacteristic(), retry);
                    }
                }, 250L);
                return;
            }
            triggerHandshakeOnce(g);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic characteristic, int status) {
            if (g != gatt) return;
            lastWriteStatus = status;
            releaseWriteLatch();
        }

        @Override
        public void onReadRemoteRssi(BluetoothGatt g, int rssi, int status) {
            if (g == gatt && status == BluetoothGatt.GATT_SUCCESS) {
                bleRssi = rssi;
                notifyState();
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            if (g == gatt && value != null) handleIncomingKissBytes(value, 0, value.length);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (Build.VERSION.SDK_INT < 33 && g == gatt && ch != null) {
                byte[] val = ch.getValue();
                if (val != null) handleIncomingKissBytes(val, 0, val.length);
            }
        }
    };

    private void enableNotificationsWithRetry(final BluetoothGatt g,
                                              final BluetoothGattCharacteristic notifyChar,
                                              final int attempt) {
        if (g == null || g != gatt) return;
        if (notifyChar == null) {
            triggerHandshakeOnce(g);
            return;
        }
        try {
            g.setCharacteristicNotification(notifyChar, true);
        } catch (Exception ignored) {}
        BluetoothGattDescriptor cccd = notifyChar.getDescriptor(UUID_CCCD);
        if (cccd == null) {
            cccdEnabled = true;
            triggerHandshakeOnce(g);
            return;
        }
        boolean accepted;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                accepted = (g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0);
            } else {
                cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                accepted = g.writeDescriptor(cccd);
            }
        } catch (Exception e) {
            accepted = false;
        }
        final BluetoothGatt expected = g;
        if (accepted) {
            mainHandler.postDelayed(() -> {
                if (gatt == expected) {
                    triggerHandshakeOnce(expected);
                }
            }, 650L);
        } else if (attempt < 5) {
            mainHandler.postDelayed(() -> {
                if (gatt == expected && !cccdEnabled) {
                    enableNotificationsWithRetry(expected, notifyChar, attempt + 1);
                }
            }, 250L);
        } else {
            triggerHandshakeOnce(expected);
        }
    }

    private void triggerHandshakeOnce(BluetoothGatt expected) {
        if (expected == null || gatt != expected) return;
        if (mode == LinkMode.BLE_RNODE && handshakeSent.compareAndSet(false, true)) {
            writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
            writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
            mainHandler.postDelayed(() -> {
                if (gatt == expected && mode == LinkMode.BLE_RNODE) {
                    try { expected.readRemoteRssi(); } catch (Exception ignored) {}
                }
            }, 1000L);
        }
    }

    public void disconnect() {
        disconnectInternal(true);
    }

    private void disconnectInternal(boolean notify) {
        boolean wasDemo = (mode == LinkMode.DEMO);
        stopScanInternal();
        cancelConnectRetry();
        closeGattOnly();
        lastTargetDevice = null;
        connectRetryCount = 0;
        if (wasDemo) {
            peerTable.clear();
            lastRssi = 0;
            lastSnr = 0f;
            bleRssi = 0;
        }
        rnodeDetected = false;
        crotonMeshDetected = false;
        cccdEnabled = false;
        cccdErrorRetries = 0;
        connectedAddress = "";
        firmwareVersion = "";
        boardRole = "";
        mode = LinkMode.DISCONNECTED;
        deviceName = "No LoRa Node";
        statusText = "Disconnected";
        if (notify) notifyState();
    }

    private void closeGattOnly() {
        BluetoothGatt old = gatt;
        gatt = null;
        nusWriteChar = null;
        releaseWriteLatch();
        if (old != null) {
            try { old.disconnect(); } catch (Exception ignored) {}
            try { old.close(); } catch (Exception ignored) {}
        }
    }

    private void releaseWriteLatch() {
        CountDownLatch l = writeLatch;
        if (l != null) l.countDown();
    }

    // ------------------------------------------------------------------ Demo Mode

    public void enableDemoMode(boolean on) {
        if (!on) {
            if (mode == LinkMode.DEMO) {
                disconnect();
            }
            return;
        }
        disconnectInternal(false);
        kissDecoder.reset();
        peerTable.clear();
        mode = LinkMode.DEMO;
        deviceName = "Heltec V4 (Demo)";
        statusText = "Demo Loopback Active";
        activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
        rnodeDetected = true;
        crotonMeshDetected = true;
        firmwareVersion = "0.4.1-mesh";
        boardRole = "field";
        bleRssi = -52;
        lastRssi = -78;
        lastSnr = 9.25f;

        long now = System.currentTimeMillis();
        peerTable.record("Base-V4", "Attic Base", -78, 9.25f, now - 15_000L, callsign);
        peerTable.record("Ridge-R1", "Solar Relay", -92, 5.5f, now - 65_000L, callsign);
        peerTable.record("Trail-02", "Handheld", -104, 1.25f, now - 180_000L, callsign);

        pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Demo",
                "Loopback radio ready (" + LoraKissCodec.FCC_DTS_PRESET_LABEL + "). Tap Ping or send a message!",
                lastRssi, lastSnr, now, false));
    }

    // ------------------------------------------------------------------ Outgoing LoRa TX

    public boolean sendMessage(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String clean = text.trim();
        if (!isConnected()) {
            statusText = "Connect V4 or enable Demo Mode";
            notifyState();
            return false;
        }
        if (mode == LinkMode.BLE_MESHTASTIC) {
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Radio",
                    "Meshtastic BLE is detect-only; flash Heltec V4 RNode/Croton FW for KISS messaging.",
                    bleRssi, 0f, System.currentTimeMillis(), false));
            return false;
        }

        txCount++;
        long now = System.currentTimeMillis();
        pushMessage(new RadioMsg(RadioMsg.Direction.TX, callsign, clean, 0, 0f, now, false));

        if (mode == LinkMode.DEMO) {
            // Exercise real KISS encode + chunked simulated reply through KissDecoder
            final int replyIdx = demoReplySeq++;
            final String replySender = (replyIdx % 2 == 0) ? "Base-V4" : "Ridge-R1";
            final int simRssi = (replyIdx % 2 == 0) ? (-76 - (replyIdx % 7)) : (-91 - (replyIdx % 9));
            final float simSnr = (replyIdx % 2 == 0) ? 9.5f : 5.25f;
            final String replyText = buildDemoReply(clean);
            mainHandler.postDelayed(() -> {
                if (mode != LinkMode.DEMO) return;
                byte[] pkt = LoraKissCodec.encodeChatPacket(replySender, replyText);
                byte[] block = LoraKissCodec.buildRxStatAndDataBlock(simRssi, simSnr, pkt);
                feedInChunks(block, 20);
            }, 650L);
            return true;
        }

        byte[] payload = crotonMeshDetected
                ? LoraKissCodec.encodeReticulumChatPacket(activeChannel, callsign, clean)
                : LoraKissCodec.encodeChatPacket(callsign, clean);
        writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, payload));
        return true;
    }

    public boolean sendPing() {
        if (!isConnected()) {
            statusText = "Connect V4 or enable Demo Mode";
            notifyState();
            return false;
        }
        if (mode == LinkMode.BLE_MESHTASTIC) {
            BluetoothGatt g = gatt;
            if (g != null) {
                try { g.readRemoteRssi(); } catch (Exception ignored) {}
            }
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Mesh",
                    "Meshtastic BLE link alive (" + bleRssi + " dBm)", bleRssi, 0f, System.currentTimeMillis(), true));
            return true;
        }

        txCount++;
        long now = System.currentTimeMillis();
        pushMessage(new RadioMsg(RadioMsg.Direction.TX, callsign, "Ping → mesh", 0, 0f, now, true));

        if (mode == LinkMode.DEMO) {
            final int simRssi = -75 - (txCount % 9);
            final float simSnr = 9.75f;
            mainHandler.postDelayed(() -> {
                if (mode != LinkMode.DEMO) return;
                byte[] pkt = LoraKissCodec.encodeChatPacket("Base-V4",
                        "Pong! Heard " + callsign + " (" + simRssi + " dBm)");
                byte[] block = LoraKissCodec.buildRxStatAndDataBlock(simRssi, simSnr, pkt);
                feedInChunks(block, 20);
            }, 550L);
            return true;
        }

        BluetoothGatt g = gatt;
        if (g != null) {
            try { g.readRemoteRssi(); } catch (Exception ignored) {}
        }
        writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
        if (crotonMeshDetected) {
            byte[] beacon = LoraKissCodec.encodeReticulumPeerBeacon(
                    activeChannel, callsign, "OffGrid-Radio");
            byte[] ping = LoraKissCodec.encodeReticulumPingPacket(
                    activeChannel, callsign);
            writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, beacon));
            writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, ping));
        } else {
            byte[] ping = LoraKissCodec.encodePingPacket(callsign);
            writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, ping));
        }
        return true;
    }

    /** Sends the FCC Part 15.247 DTS preset (918.5 MHz · SF12 / 500 kHz / CR 4/6) to a linked RNode. */
    public boolean applyFccDtsPreset() {
        if (mode == LinkMode.DEMO) {
            activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "PHY",
                    "Applied " + LoraKissCodec.FCC_DTS_PRESET_LABEL, lastRssi, lastSnr, System.currentTimeMillis(), false));
            return true;
        }
        if (mode != LinkMode.BLE_RNODE) return false;
        if (isPhyLockedRole()) {
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "PHY",
                    "Warning: '" + boardRole + "' node PHY is firmware-locked; KISS preset skipped.",
                    lastRssi, lastSnr, System.currentTimeMillis(), false));
            return false;
        }
        writeRawKiss(LoraKissCodec.buildFccDtsConfigFrames());
        activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
        pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "PHY",
                "Sent " + LoraKissCodec.FCC_DTS_PRESET_LABEL + " to V4", lastRssi, lastSnr, System.currentTimeMillis(), false));
        mainHandler.postDelayed(() -> {
            if (mode == LinkMode.BLE_RNODE) writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
        }, 500L);
        return true;
    }

    private void writeRawKiss(byte[] framed) {
        if (framed == null || framed.length == 0) return;
        if (mode != LinkMode.BLE_RNODE || gatt == null || nusWriteChar == null) return;

        txExec.execute(() -> {
            int step = Math.max(20, Math.min(180, bleMtu));
            for (int off = 0; off < framed.length; off += step) {
                BluetoothGatt g = gatt;
                BluetoothGattCharacteristic ch = nusWriteChar;
                if (g == null || ch == null || mode != LinkMode.BLE_RNODE) return;
                byte[] slice = Arrays.copyOfRange(framed, off, Math.min(framed.length, off + step));
                int writeType = ((ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0)
                        ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
                boolean chunkOk = false;
                for (int attempt = 0; attempt < 3; attempt++) {
                    if (gatt != g || nusWriteChar == null || mode != LinkMode.BLE_RNODE) return;
                    CountDownLatch latch = new CountDownLatch(1);
                    lastWriteStatus = -1;
                    writeLatch = latch;
                    boolean accepted;
                    try {
                        if (Build.VERSION.SDK_INT >= 33) {
                            accepted = (g.writeCharacteristic(ch, slice, writeType) == 0);
                        } else {
                            ch.setWriteType(writeType);
                            ch.setValue(slice);
                            accepted = g.writeCharacteristic(ch);
                        }
                        if (accepted) {
                            boolean signaled = latch.await(300L, TimeUnit.MILLISECONDS);
                            if (gatt != g || mode != LinkMode.BLE_RNODE) return;
                            if (signaled && lastWriteStatus == BluetoothGatt.GATT_SUCCESS) {
                                chunkOk = true;
                                break;
                            }
                        }
                        Thread.sleep(30L);
                    } catch (Exception ignored) {
                        return;
                    } finally {
                        writeLatch = null;
                    }
                }
                if (!chunkOk) {
                    // Abort remaining slices so we never transmit a corrupt partial KISS frame
                    return;
                }
            }
        });
    }

    // ------------------------------------------------------------------ Incoming KISS Dispatch

    private void feedInChunks(byte[] bytes, int chunkSize) {
        for (int pos = 0; pos < bytes.length; pos += chunkSize) {
            handleIncomingKissBytes(bytes, pos, Math.min(chunkSize, bytes.length - pos));
        }
    }

    private void handleIncomingKissBytes(byte[] data, int offset, int len) {
        List<LoraKissCodec.KissFrame> frames = kissDecoder.feed(data, offset, len);
        if (frames.isEmpty()) return;

        boolean needNotify = false;
        for (LoraKissCodec.KissFrame f : frames) {
            if (f.cmd == LoraKissCodec.CMD_DETECT && f.payload.length >= 1
                    && f.payload[0] == LoraKissCodec.DETECT_RESP) {
                rnodeDetected = true;
                statusText = "RNode ACK · " + deviceName;
                needNotify = true;
            } else if (f.cmd == LoraKissCodec.CMD_CROTON_INFO && f.payload.length > 0) {
                crotonMeshDetected = true;
                rnodeDetected = true;
                String raw = new String(f.payload, StandardCharsets.UTF_8);
                Map<String, String> info = LoraKissCodec.parseCrotonInfo(raw);
                String fw = info.get("fw");
                String role = info.get("role");
                if (fw != null && !fw.isEmpty()) firmwareVersion = fw;
                if (role != null && !role.isEmpty()) boardRole = role;
                String chanFromBoard = info.get("channel");
                if (chanFromBoard != null && !chanFromBoard.trim().isEmpty()) {
                    String norm = LoraKissCodec.normalizeAspect(chanFromBoard);
                    activeChannel = norm;
                    try {
                        prefs.edit().putString(KEY_ACTIVE_CHANNEL, norm).apply();
                    } catch (Throwable ignored) {}
                }
                String phy = formatBoardPhy(info);
                if (phy != null) activePhyLabel = phy;
                statusText = "V4 " + (firmwareVersion.isEmpty() ? "RNode" : firmwareVersion) + " ready";
                needNotify = true;
            } else if (f.cmd == LoraKissCodec.CMD_STAT_RSSI && f.payload.length >= 1) {
                lastRssi = LoraKissCodec.decodeRssiDbm(f.payload[0]);
                needNotify = true;
            } else if (f.cmd == LoraKissCodec.CMD_STAT_SNR && f.payload.length >= 1) {
                lastSnr = LoraKissCodec.decodeSnrDb(f.payload[0]);
                needNotify = true;
            } else if (f.cmd == LoraKissCodec.CMD_DATA && f.payload.length > 0) {
                rxCount++;
                if (handleIncomingDataPayload(f.payload)) {
                    needNotify = false; // pushMessageAndNotifyRx already triggers state & Tile updates
                } else {
                    needNotify = true;
                }
            }
        }
        if (needNotify) notifyState();
    }

    /** Returns true if it pushed a message & already notified listeners, false otherwise. */
    private boolean handleIncomingDataPayload(byte[] payload) {
        LoraKissCodec.DecodedPacket pkt = LoraKissCodec.decodePayload(payload, activeChannel, callsign);
        if (pkt == null) return false;
        long now = System.currentTimeMillis();

        if (pkt.kind == LoraKissCodec.PacketKind.PEER_BEACON) {
            peerTable.record(pkt.sender, pkt.text, lastRssi, lastSnr, now, callsign);
            return false;
        }
        if (pkt.kind == LoraKissCodec.PacketKind.PING) {
            peerTable.record(pkt.sender, pkt.reticulumWrapped ? "V4 Mesh" : "LoRa", lastRssi, lastSnr, now, callsign);
            RadioMsg msg = new RadioMsg(RadioMsg.Direction.RX, pkt.sender,
                    pkt.text.isEmpty() ? "Ping received" : pkt.text, lastRssi, lastSnr, now, true);
            pushMessageAndNotifyRx(msg);
            return true;
        }
        if (pkt.kind == LoraKissCodec.PacketKind.CHAT) {
            peerTable.record(pkt.sender, pkt.reticulumWrapped ? "V4 Mesh" : "LoRa", lastRssi, lastSnr, now, callsign);
            String body = pkt.isDirectMessage() ? ("[DM] " + pkt.text) : pkt.text;
            RadioMsg msg = new RadioMsg(RadioMsg.Direction.RX, pkt.sender, body, lastRssi, lastSnr, now, false);
            pushMessageAndNotifyRx(msg);
            return true;
        }
        // Plain UTF-8 fallback
        RadioMsg msg = new RadioMsg(RadioMsg.Direction.RX, pkt.sender, pkt.text, lastRssi, lastSnr, now, false);
        pushMessageAndNotifyRx(msg);
        return true;
    }

    private static String formatBoardPhy(Map<String, String> info) {
        try {
            String freqStr = info.get("freq");
            String sfStr = info.get("sf");
            String bwStr = info.get("bw");
            if (freqStr == null || sfStr == null || bwStr == null) return null;
            double mhz = Double.parseDouble(freqStr) / 1_000_000.0;
            int sf = Integer.parseInt(sfStr);
            int bwKhz = Math.round(Float.parseFloat(bwStr) / 1000f);
            String suffix = (bwKhz >= 500) ? " DTS" : "";
            return String.format(Locale.US, "%.1f MHz · SF%d / %d kHz%s", mhz, sf, bwKhz, suffix);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String buildDemoReply(String sent) {
        String low = sent.toLowerCase(Locale.US);
        if (low.contains("help")) return "Copy — heading your way now, stay put!";
        if (low.contains("way")) return "Roger that, see you at camp.";
        if (low.contains("check")) return "All clear on 918.5 MHz DTS.";
        if (low.equals("ok")) return "10-4, signal loud and clear.";
        return "Copy: \"" + (sent.length() > 32 ? sent.substring(0, 32) + "…" : sent) + "\"";
    }

    private void pushMessage(RadioMsg msg) {
        messages.add(0, msg);
        while (messages.size() > MAX_MESSAGES) {
            messages.remove(messages.size() - 1);
        }
        notifyState();
    }

    private void pushMessageAndNotifyRx(RadioMsg msg) {
        messages.add(0, msg);
        while (messages.size() > MAX_MESSAGES) {
            messages.remove(messages.size() - 1);
        }
        maybeRequestTileUpdate();
        for (Listener l : listeners) {
            mainHandler.post(() -> {
                l.onIncomingRadioMessage(msg);
                l.onLoraStateChanged();
            });
        }
    }

    private void notifyState() {
        maybeRequestTileUpdate();
        for (Listener l : listeners) {
            mainHandler.post(l::onLoraStateChanged);
        }
    }

    private synchronized void maybeRequestTileUpdate() {
        LinkMode curMode = mode;
        int curPeers = peerTable.size();
        int curRssi = (curMode == LinkMode.BLE_MESHTASTIC) ? bleRssi : lastRssi;
        String curSaved = (savedRadioAddr == null) ? "" : savedRadioAddr;
        boolean modeChanged = (curMode != lastTileMode);
        boolean peersChanged = (curPeers != lastTilePeerCount);
        boolean rssiChanged = (curRssi != lastTileRssi);
        boolean savedChanged = !curSaved.equals(lastTileSavedAddr);
        if (!modeChanged && !peersChanged && !rssiChanged && !savedChanged) return;

        long now = System.currentTimeMillis();
        long elapsed = now - lastTileUpdateMs;
        if (modeChanged || savedChanged || elapsed >= TILE_UPDATE_MIN_INTERVAL_MS) {
            dispatchTileUpdateNow(curMode, curPeers, curRssi, curSaved, now);
        } else if (!tileUpdatePending) {
            tileUpdatePending = true;
            long delay = TILE_UPDATE_MIN_INTERVAL_MS - elapsed;
            mainHandler.postDelayed(() -> {
                synchronized (OffGridLoraEngine.this) {
                    tileUpdatePending = false;
                    LinkMode m = mode;
                    int p = peerTable.size();
                    int r = (m == LinkMode.BLE_MESHTASTIC) ? bleRssi : lastRssi;
                    String s = (savedRadioAddr == null) ? "" : savedRadioAddr;
                    if (m != lastTileMode || p != lastTilePeerCount || r != lastTileRssi || !s.equals(lastTileSavedAddr)) {
                        dispatchTileUpdateNow(m, p, r, s, System.currentTimeMillis());
                    }
                }
            }, delay);
        }
    }

    private void dispatchTileUpdateNow(LinkMode curMode, int curPeers, int curRssi, String curSaved, long now) {
        lastTileMode = curMode;
        lastTilePeerCount = curPeers;
        lastTileRssi = curRssi;
        lastTileSavedAddr = curSaved;
        lastTileUpdateMs = now;
        try {
            TileService.getUpdater(appCtx).requestUpdate(OffGridTileService.class);
        } catch (Throwable ignored) {}
    }
}
