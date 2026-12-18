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
 * Standalone BLE LoRa Radio Engine for OffGrid Watch.
 *
 * Connects a Wear OS watch directly to any Heltec WiFi LoRa 32 V4 running RNode / Croton Mesh
 * (`0.4.1-mesh`) over Nordic UART BLE (`6e400001-...`), auto-detects Meshtastic BLE nodes
 * (`6ba1b218-...`), and includes a full KISS Demo Loopback mode for hardware-free testing.
 */
@SuppressLint("MissingPermission")
public final class OffGridLoraEngine {

    public static final UUID UUID_NUS_SERVICE   = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID UUID_NUS_RX_WRITE  = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID UUID_NUS_TX_NOTIFY = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID UUID_MESH_SERVICE  = UUID.fromString("6ba1b218-15a8-461f-9fa8-5dcae273eafd");
    public static final UUID UUID_CCCD          = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final String PREFS_NAME   = "offgrid_watch_prefs";
    private static final String KEY_CALLSIGN = "offgrid_lora_callsign";
    private static final int MAX_MESSAGES    = 40;
    private static final int MAX_PEERS       = 16;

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
        public final String name;
        public final String address;
        public volatile int rssi;
        int shownRssi;
        public final boolean isRNode;
        public final boolean isMeshtastic;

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
    public volatile String callsign = "WATCH";
    public volatile boolean rnodeDetected = false;
    public volatile boolean crotonMeshDetected = false;
    public volatile String firmwareVersion = "";
    public volatile String boardRole = "";
    public volatile String activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
    public volatile int bleRssi = 0;
    public volatile int lastRssi = 0;
    public volatile float lastSnr = 0f;
    public volatile int txCount = 0;
    public volatile int rxCount = 0;
    public volatile boolean backgroundServiceActive = false;

    private final CopyOnWriteArrayList<ScannedNode> scannedNodes = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<RadioMsg> messages = new CopyOnWriteArrayList<>();

    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic nusWriteChar;
    private volatile int bleMtu = 20;
    private volatile boolean scanning = false;
    private final AtomicBoolean discoveryStarted = new AtomicBoolean(false);
    private final AtomicBoolean handshakeSent = new AtomicBoolean(false);
    private volatile CountDownLatch writeLatch = null;
    private Runnable scanTimeoutTask = null;
    private int demoReplySeq = 0;

    private OffGridLoraEngine(Context ctx) {
        this.appCtx = ctx;
        this.prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.callsign = LoraKissCodec.sanitizeCallsign(prefs.getString(KEY_CALLSIGN, "WATCH"));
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

    public boolean isConnected() {
        return mode == LinkMode.BLE_RNODE || mode == LinkMode.BLE_MESHTASTIC || mode == LinkMode.DEMO;
    }

    public boolean isScanning() {
        return scanning;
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
                boolean moved = Math.abs(existing.shownRssi - rssi) >= 8;
                existing.rssi = rssi;
                if (moved) existing.shownRssi = rssi;
                return moved;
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
        bleRssi = node.rssi;
        deviceName = node.name;
        connect(node.device);
    }

    public void connect(BluetoothDevice dev) {
        if (dev == null) return;
        stopScanInternal();
        closeGattOnly();

        kissDecoder.reset();
        discoveryStarted.set(false);
        handshakeSent.set(false);
        rnodeDetected = false;
        crotonMeshDetected = false;
        firmwareVersion = "";
        boardRole = "";
        bleMtu = 20;

        String label = deviceName;
        if (label == null || label.isEmpty() || "No LoRa Node".equals(label) || "Searching…".equals(label)) {
            try { label = dev.getName(); } catch (SecurityException ignored) { label = null; }
            if (label == null || label.trim().isEmpty()) label = dev.getAddress();
            deviceName = label;
        }
        mode = LinkMode.CONNECTING;
        statusText = "Connecting to " + deviceName + "…";
        notifyState();

        try {
            gatt = dev.connectGatt(appCtx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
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

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (g != gatt) {
                try { g.close(); } catch (Exception ignored) {}
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                statusText = "Negotiating MTU 247…";
                notifyState();
                boolean mtuReq = false;
                try { mtuReq = g.requestMtu(247); } catch (Exception ignored) {}
                mainHandler.postDelayed(() -> {
                    if (gatt == g && discoveryStarted.compareAndSet(false, true)) {
                        try { g.discoverServices(); } catch (Exception ignored) {}
                    }
                }, mtuReq ? 1200L : 150L);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                nusWriteChar = null;
                rnodeDetected = false;
                crotonMeshDetected = false;
                connectedAddress = "";
                releaseWriteLatch();
                try { g.close(); } catch (Exception ignored) {}
                gatt = null;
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
            BluetoothGattService nus = g.getService(UUID_NUS_SERVICE);
            if (nus != null) {
                nusWriteChar = nus.getCharacteristic(UUID_NUS_RX_WRITE);
                BluetoothGattCharacteristic notifyChar = nus.getCharacteristic(UUID_NUS_TX_NOTIFY);
                mode = LinkMode.BLE_RNODE;
                connectedAddress = g.getDevice().getAddress();
                statusText = "Linked · " + deviceName;
                pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Radio",
                        "BLE Heltec V4 linked (" + deviceName + ", MTU " + bleMtu + ")", bleRssi, 0f,
                        System.currentTimeMillis(), false));
                enableNotificationsWithRetry(g, notifyChar, 0);
                // Safety watchdog: re-subscribe + re-probe DETECT if no ACK within 3s
                mainHandler.postDelayed(() -> {
                    if (gatt == g && mode == LinkMode.BLE_RNODE && !rnodeDetected) {
                        enableNotificationsWithRetry(g, notifyChar, 0);
                        writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
                    }
                }, 3000L);
                notifyState();
                return;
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
                notifyState();
                return;
            }

            statusText = "No RNode or Meshtastic GATT service";
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "Radio",
                    "Connected to " + deviceName + " but no Nordic UART or Meshtastic service found.",
                    0, 0f, System.currentTimeMillis(), false));
            notifyState();
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            if (g != gatt) return;
            if (status != BluetoothGatt.GATT_SUCCESS && descriptor != null) {
                mainHandler.postDelayed(() -> enableNotificationsWithRetry(g, descriptor.getCharacteristic(), 1), 250L);
                return;
            }
            triggerHandshakeOnce();
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic characteristic, int status) {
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

    private void enableNotificationsWithRetry(BluetoothGatt g, BluetoothGattCharacteristic notifyChar, int attempt) {
        if (g == null || g != gatt || notifyChar == null) {
            triggerHandshakeOnce();
            return;
        }
        g.setCharacteristicNotification(notifyChar, true);
        BluetoothGattDescriptor cccd = notifyChar.getDescriptor(UUID_CCCD);
        if (cccd == null) {
            triggerHandshakeOnce();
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
        if (accepted) {
            mainHandler.postDelayed(this::triggerHandshakeOnce, 650L);
        } else if (attempt < 5) {
            mainHandler.postDelayed(() -> enableNotificationsWithRetry(g, notifyChar, attempt + 1), 250L);
        } else {
            triggerHandshakeOnce();
        }
    }

    private void triggerHandshakeOnce() {
        if (mode == LinkMode.BLE_RNODE && handshakeSent.compareAndSet(false, true)) {
            writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
            writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
        }
    }

    public void disconnect() {
        disconnectInternal(true);
    }

    private void disconnectInternal(boolean notify) {
        stopScanInternal();
        closeGattOnly();
        rnodeDetected = false;
        crotonMeshDetected = false;
        connectedAddress = "";
        firmwareVersion = "";
        boardRole = "";
        mode = LinkMode.DISCONNECTED;
        deviceName = "No LoRa Node";
        statusText = "Disconnected";
        if (notify) notifyState();
    }

    private void closeGattOnly() {
        releaseWriteLatch();
        BluetoothGatt old = gatt;
        gatt = null;
        nusWriteChar = null;
        if (old != null) {
            try { old.disconnect(); old.close(); } catch (Exception ignored) {}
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
        notifyState();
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
            notifyState();
            return true;
        }

        byte[] payload = crotonMeshDetected
                ? LoraKissCodec.encodeReticulumChatPacket(LoraKissCodec.DEFAULT_CROTON_CHANNEL, callsign, clean)
                : LoraKissCodec.encodeChatPacket(callsign, clean);
        writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, payload));
        notifyState();
        return true;
    }

    public boolean sendPing() {
        if (!isConnected()) {
            statusText = "Connect V4 or enable Demo Mode";
            notifyState();
            return false;
        }
        if (mode == LinkMode.BLE_MESHTASTIC) {
            if (gatt != null) {
                try { gatt.readRemoteRssi(); } catch (Exception ignored) {}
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
            notifyState();
            return true;
        }

        writeRawKiss(LoraKissCodec.buildRNodeDetectFrame());
        if (crotonMeshDetected) {
            byte[] beacon = LoraKissCodec.encodeReticulumPeerBeacon(
                    LoraKissCodec.DEFAULT_CROTON_CHANNEL, callsign, "OffGrid-Watch");
            byte[] ping = LoraKissCodec.encodeReticulumPingPacket(
                    LoraKissCodec.DEFAULT_CROTON_CHANNEL, callsign);
            writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, beacon));
            writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, ping));
        } else {
            byte[] ping = LoraKissCodec.encodePingPacket(callsign);
            writeRawKiss(LoraKissCodec.wrapKissFrame(LoraKissCodec.CMD_DATA, ping));
        }
        notifyState();
        return true;
    }

    /** Sends the FCC Part 15.247 DTS preset (918.5 MHz · SF12 / 500 kHz / CR 4/6) to a linked RNode. */
    public boolean applyFccDtsPreset() {
        if (mode == LinkMode.DEMO) {
            activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
            pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "PHY",
                    "Applied " + LoraKissCodec.FCC_DTS_PRESET_LABEL, lastRssi, lastSnr, System.currentTimeMillis(), false));
            notifyState();
            return true;
        }
        if (mode != LinkMode.BLE_RNODE) return false;
        writeRawKiss(LoraKissCodec.buildFccDtsConfigFrames());
        activePhyLabel = LoraKissCodec.FCC_DTS_PRESET_LABEL;
        pushMessage(new RadioMsg(RadioMsg.Direction.SYS, "PHY",
                "Sent " + LoraKissCodec.FCC_DTS_PRESET_LABEL + " to V4", lastRssi, lastSnr, System.currentTimeMillis(), false));
        mainHandler.postDelayed(() -> {
            if (mode == LinkMode.BLE_RNODE) writeRawKiss(LoraKissCodec.buildCrotonInfoRequestFrame());
        }, 500L);
        notifyState();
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
                if (g == null || ch == null || mode != LinkMode.BLE_RNODE) break;
                byte[] slice = Arrays.copyOfRange(framed, off, Math.min(framed.length, off + step));
                int writeType = ((ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0)
                        ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
                for (int attempt = 0; attempt < 3; attempt++) {
                    CountDownLatch latch = new CountDownLatch(1);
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
                            latch.await(200L, TimeUnit.MILLISECONDS);
                            break;
                        }
                        Thread.sleep(25L);
                    } catch (Exception ignored) {
                        break;
                    } finally {
                        writeLatch = null;
                    }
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

        boolean changed = false;
        for (LoraKissCodec.KissFrame f : frames) {
            if (f.cmd == LoraKissCodec.CMD_DETECT && f.payload.length >= 1
                    && f.payload[0] == LoraKissCodec.DETECT_RESP) {
                rnodeDetected = true;
                statusText = "RNode ACK · " + deviceName;
                changed = true;
            } else if (f.cmd == LoraKissCodec.CMD_CROTON_INFO && f.payload.length > 0) {
                crotonMeshDetected = true;
                rnodeDetected = true;
                String raw = new String(f.payload, StandardCharsets.UTF_8);
                Map<String, String> info = LoraKissCodec.parseCrotonInfo(raw);
                String fw = info.get("fw");
                String role = info.get("role");
                if (fw != null && !fw.isEmpty()) firmwareVersion = fw;
                if (role != null && !role.isEmpty()) boardRole = role;
                String phy = formatBoardPhy(info);
                if (phy != null) activePhyLabel = phy;
                statusText = "V4 " + (firmwareVersion.isEmpty() ? "RNode" : firmwareVersion) + " ready";
                changed = true;
            } else if (f.cmd == LoraKissCodec.CMD_STAT_RSSI && f.payload.length >= 1) {
                lastRssi = LoraKissCodec.decodeRssiDbm(f.payload[0]);
                changed = true;
            } else if (f.cmd == LoraKissCodec.CMD_STAT_SNR && f.payload.length >= 1) {
                lastSnr = LoraKissCodec.decodeSnrDb(f.payload[0]);
                changed = true;
            } else if (f.cmd == LoraKissCodec.CMD_DATA && f.payload.length > 0) {
                rxCount++;
                handleIncomingDataPayload(f.payload);
                changed = true;
            }
        }
        if (changed) notifyState();
    }

    private void handleIncomingDataPayload(byte[] payload) {
        LoraKissCodec.DecodedPacket pkt = LoraKissCodec.decodePayload(payload);
        if (pkt == null) return;
        long now = System.currentTimeMillis();

        if (pkt.kind == LoraKissCodec.PacketKind.PEER_BEACON) {
            peerTable.record(pkt.sender, pkt.text, lastRssi, lastSnr, now, callsign);
            return;
        }
        if (pkt.kind == LoraKissCodec.PacketKind.PING) {
            peerTable.record(pkt.sender, pkt.reticulumWrapped ? "V4 Mesh" : "LoRa", lastRssi, lastSnr, now, callsign);
            RadioMsg msg = new RadioMsg(RadioMsg.Direction.RX, pkt.sender,
                    pkt.text.isEmpty() ? "Ping received" : pkt.text, lastRssi, lastSnr, now, true);
            pushMessageAndNotifyRx(msg);
            return;
        }
        if (pkt.kind == LoraKissCodec.PacketKind.CHAT) {
            peerTable.record(pkt.sender, pkt.reticulumWrapped ? "V4 Mesh" : "LoRa", lastRssi, lastSnr, now, callsign);
            RadioMsg msg = new RadioMsg(RadioMsg.Direction.RX, pkt.sender, pkt.text, lastRssi, lastSnr, now, false);
            pushMessageAndNotifyRx(msg);
            return;
        }
        // Plain UTF-8 fallback
        RadioMsg msg = new RadioMsg(RadioMsg.Direction.RX, pkt.sender, pkt.text, lastRssi, lastSnr, now, false);
        pushMessageAndNotifyRx(msg);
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
        for (Listener l : listeners) {
            mainHandler.post(() -> {
                l.onIncomingRadioMessage(msg);
                l.onLoraStateChanged();
            });
        }
    }

    private void notifyState() {
        for (Listener l : listeners) {
            mainHandler.post(l::onLoraStateChanged);
        }
    }
}
