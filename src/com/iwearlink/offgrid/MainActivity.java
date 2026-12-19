package com.iwearlink.offgrid;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * OffGrid Radio v2.0.0 — Dedicated Wear OS Heltec V4 / LoRa Radio Management & RF Diagnostics App.
 *
 * Pure black (#000000) circular-safe AMOLED UI matching the iWear Studio visual language:
 *  - Radio     : Live Heltec V4 status, firmware/role, RSSI/SNR/BLE RSSI/Peers, 1-tap handoff to
 *                OffGrid Messages (cleanly releasing BLE), quick RF controls, node scanner & peers
 *  - RF Config : Callsign, active mesh channel presets/custom, FCC Part 15.247 DTS preset apply,
 *                Background Link toggle, Forget Saved Radio, and compact last-10 RF activity log
 *  - Suite     : Companion cards for OffGrid Messages & iWear Link Pro, plus About v2.0.0
 */
public final class MainActivity extends Activity implements OffGridLoraEngine.Listener {

    // Cross-App Handoff Contract — OffGrid Messages (sibling standalone LoRa messenger)
    public static final String OFFGRID_MESSAGES_PACKAGE = "com.iwearlink.messages";
    public static final String MSG_EXTRA_RADIO_ADDR     = "com.iwearlink.messages.EXTRA_RADIO_ADDR";
    public static final String MSG_EXTRA_RADIO_NAME     = "com.iwearlink.messages.EXTRA_RADIO_NAME";
    public static final String MSG_EXTRA_CALLSIGN       = "com.iwearlink.messages.EXTRA_CALLSIGN";
    public static final String MSG_EXTRA_CHANNEL        = "com.iwearlink.messages.EXTRA_CHANNEL";
    public static final String MSG_EXTRA_FROM_SUITE     = "com.iwearlink.messages.EXTRA_FROM_SUITE";

    // Cross-App Suite Contract — iWear Link Pro (sibling iPhone ANCS/calls/media bridge)
    public static final String IWEAR_PRO_PACKAGE        = "com.iwearlink.watch";
    public static final String IWEAR_PRO_FROM_SUITE     = "com.iwearlink.watch.EXTRA_FROM_SUITE";

    // Incoming intent extras accepted by OffGrid Radio
    public static final String EXTRA_FROM_SUITE         = "com.iwearlink.offgrid.EXTRA_FROM_SUITE";
    public static final String EXTRA_OPEN_TAB           = "com.iwearlink.offgrid.EXTRA_OPEN_TAB";
    public static final String TAB_NAME_RADIO           = "radio";
    public static final String TAB_NAME_RF              = "rf";
    public static final String TAB_NAME_CONFIG          = "config";
    public static final String TAB_NAME_SUITE           = "suite";
    public static final String TAB_NAME_SETUP           = "setup";
    public static final String TAB_NAME_CHAT            = "chat"; // legacy alias -> radio

    public static final String FDROID_REPO_URL          = "https://keptlive.github.io/iwear-fdroid/";
    private static final String[] CHANNEL_PRESETS       = {"croton", "town", "field"};

    private static final int REQ_BT_PERMS   = 501;
    private static final int REQ_NOTIF_PERM = 502;

    // iWear Studio AMOLED Palette
    private static final int C_BG       = 0xFF000000;
    private static final int C_CARD     = 0xFF121821;
    private static final int C_CARD_HI  = 0xFF1C2736;
    private static final int C_LINE     = 0xFF263547;
    private static final int C_WHITE    = 0xFFF2F6FA;
    private static final int C_MUTED    = 0xFF8EA1B5;
    private static final int C_DIM      = 0xFF5D7187;
    private static final int C_CYAN     = 0xFF38BDF8;
    private static final int C_EMERALD  = 0xFF34D399;
    private static final int C_AMBER    = 0xFFF59E0B;
    private static final int C_CORAL    = 0xFFEF4444;
    private static final int C_INK      = 0xFF061018;

    private static final int TAB_RADIO  = 0;
    private static final int TAB_CONFIG = 1;
    private static final int TAB_SUITE  = 2;

    private OffGridLoraEngine engine;
    private int activeTab = TAB_RADIO;
    private boolean activityResumed = false;
    private boolean pendingScanAfterPerm = false;
    private boolean pendingReconnectAfterPerm = false;
    private boolean pendingServiceAfterPerm = false;
    private String suiteReferrer = "";
    private final SimpleDateFormat hhmmFmt = new SimpleDateFormat("HH:mm", Locale.US);

    // Top chrome
    private final Button[] tabBtns = new Button[3];
    private TextView linkPill;
    private View radioPane, configPane, suitePane;

    // Tab 1: Radio pane views
    private TextView radioModeTxt, radioRoleTxt, radioPhyTxt, radioMetricsTxt;
    private Button radioMessagesCtaBtn;
    private TextView radioMessagesHintTxt;
    private Button scanBtn, reconnectBtn, pingBtn, disconnectBtn, demoBtn;
    private LinearLayout scannedNodesContainer, peersContainer;

    // Tab 2: RF Config pane views
    private EditText callsignEdit;
    private final Button[] channelPresetBtns = new Button[CHANNEL_PRESETS.length];
    private EditText channelEdit;
    private TextView fccDetailTxt;
    private Button applyDtsBtn;
    private TextView savedRadioInfoTxt;
    private Button bgServiceBtn, forgetRadioBtn;
    private LinearLayout rfLogContainer;

    // Tab 3: Suite pane views
    private TextView messagesSuiteStatusTxt;
    private Button messagesSuiteActionBtn;
    private TextView proSuiteStatusTxt;
    private Button proSuiteActionBtn;

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = OffGridLoraEngine.get(this);
        setContentView(buildRootLayout());
        selectTab(TAB_RADIO);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String fromSuite = intent.getStringExtra(EXTRA_FROM_SUITE);
        if (fromSuite != null && !fromSuite.trim().isEmpty()) {
            suiteReferrer = fromSuite.trim();
            if (OFFGRID_MESSAGES_PACKAGE.equals(suiteReferrer)) {
                toast("Opened from OffGrid Messages");
            } else if (IWEAR_PRO_PACKAGE.equals(suiteReferrer)) {
                toast("Opened from iWear Link Pro");
            } else {
                toast("Opened from iWear Link Suite");
            }
        }
        String openTab = intent.getStringExtra(EXTRA_OPEN_TAB);
        if (TAB_NAME_RF.equalsIgnoreCase(openTab) || TAB_NAME_CONFIG.equalsIgnoreCase(openTab)) {
            selectTab(TAB_CONFIG);
        } else if (TAB_NAME_SUITE.equalsIgnoreCase(openTab) || TAB_NAME_SETUP.equalsIgnoreCase(openTab)) {
            selectTab(TAB_SUITE);
        } else if (TAB_NAME_RADIO.equalsIgnoreCase(openTab) || TAB_NAME_CHAT.equalsIgnoreCase(openTab)) {
            selectTab(TAB_RADIO);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        updateUiForegroundFlag();
        engine.addListener(this);
        refreshUi();
        focusActivePane();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        updateUiForegroundFlag();
        engine.removeListener(this);
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (engine.isScanning()) {
            engine.stopScan();
        }
        super.onStop();
    }

    private void updateUiForegroundFlag() {
        engine.uiInForeground = activityResumed;
    }

    private View getActivePane() {
        if (activeTab == TAB_CONFIG) return configPane;
        if (activeTab == TAB_SUITE) return suitePane;
        return radioPane;
    }

    private void focusActivePane() {
        View pane = getActivePane();
        if (pane != null) {
            pane.requestFocus();
        }
    }

    // ------------------------------------------------------------------ Root Layout

    private View buildRootLayout() {
        int sidePad = dp(18);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(sidePad, dp(16), sidePad, dp(10));

        // 1. Top circular-safe nav tabs: Radio | RF Config | Suite
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        String[] labels = {"Radio", "RF Config", "Suite"};
        float[] weights = {0.95f, 1.25f, 0.85f};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = makePillButton(labels[i], C_CARD, C_MUTED, 10f);
            b.setSingleLine(true);
            b.setEllipsize(TextUtils.TruncateAt.END);
            b.setPadding(dp(4), dp(5), dp(4), dp(5));
            b.setOnClickListener(v -> selectTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]);
            lp.setMargins(dp(2), 0, dp(2), 0);
            nav.addView(b, lp);
            tabBtns[i] = b;
        }
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.setMargins(dp(10), 0, dp(10), dp(6));
        root.addView(nav, navLp);

        // 2. Live RSSI/SNR link pill
        linkPill = new TextView(this);
        linkPill.setTextColor(C_WHITE);
        linkPill.setTextSize(10.2f);
        linkPill.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        linkPill.setGravity(Gravity.CENTER);
        linkPill.setSingleLine(true);
        linkPill.setEllipsize(TextUtils.TruncateAt.END);
        linkPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        styleRounded(linkPill, C_CARD, dp(12), C_LINE);
        linkPill.setOnClickListener(v -> selectTab(TAB_RADIO));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.setMargins(dp(8), 0, dp(8), dp(6));
        root.addView(linkPill, pillLp);

        // 3. Content host
        FrameLayout contentHost = new FrameLayout(this);
        radioPane  = buildRadioPane();
        configPane = buildConfigPane();
        suitePane  = buildSuitePane();
        contentHost.addView(radioPane);
        contentHost.addView(configPane);
        contentHost.addView(suitePane);
        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ------------------------------------------------------------------ Tab 1: Radio (Home)

    private View buildRadioPane() {
        ScrollView sv = makeRoundScrollView();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(2), 0, dp(38));

        // 1. Live Heltec V4 Connection Card
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(11), dp(9), dp(11), dp(9));
        styleRounded(statusCard, C_CARD, dp(14), C_LINE);

        radioModeTxt = new TextView(this);
        radioModeTxt.setTextColor(C_WHITE);
        radioModeTxt.setTextSize(12.2f);
        radioModeTxt.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        radioModeTxt.setSingleLine(true);
        radioModeTxt.setEllipsize(TextUtils.TruncateAt.END);
        statusCard.addView(radioModeTxt);

        radioRoleTxt = new TextView(this);
        radioRoleTxt.setTextColor(C_CYAN);
        radioRoleTxt.setTextSize(10.2f);
        radioRoleTxt.setSingleLine(true);
        radioRoleTxt.setEllipsize(TextUtils.TruncateAt.END);
        radioRoleTxt.setPadding(0, dp(2), 0, 0);
        statusCard.addView(radioRoleTxt);

        radioPhyTxt = new TextView(this);
        radioPhyTxt.setTextColor(C_AMBER);
        radioPhyTxt.setTextSize(9.8f);
        radioPhyTxt.setSingleLine(true);
        radioPhyTxt.setEllipsize(TextUtils.TruncateAt.END);
        radioPhyTxt.setPadding(0, dp(1), 0, dp(5));
        statusCard.addView(radioPhyTxt);

        radioMetricsTxt = new TextView(this);
        radioMetricsTxt.setTextColor(C_MUTED);
        radioMetricsTxt.setTextSize(9.8f);
        radioMetricsTxt.setTypeface(Typeface.MONOSPACE);
        radioMetricsTxt.setPadding(dp(7), dp(5), dp(7), dp(5));
        styleRounded(radioMetricsTxt, C_CARD_HI, dp(10), C_LINE);
        statusCard.addView(radioMetricsTxt, fullWidthLp(0));

        col.addView(statusCard, fullWidthLp(dp(7)));

        // 2. Prominent Emerald CTA — Handoff to OffGrid Messages (cleanly releases BLE!)
        radioMessagesCtaBtn = makePillButton("Open OffGrid Messages", C_EMERALD, C_INK, 11.2f);
        radioMessagesCtaBtn.setPadding(dp(10), dp(9), dp(10), dp(9));
        radioMessagesCtaBtn.setOnClickListener(v -> openOrInstallOffGridMessages());
        col.addView(radioMessagesCtaBtn, fullWidthLp(dp(2)));

        radioMessagesHintTxt = new TextView(this);
        radioMessagesHintTxt.setTextColor(C_DIM);
        radioMessagesHintTxt.setTextSize(9.2f);
        radioMessagesHintTxt.setGravity(Gravity.CENTER);
        radioMessagesHintTxt.setPadding(dp(4), 0, dp(4), dp(6));
        col.addView(radioMessagesHintTxt, fullWidthLp(0));

        // 3. Quick Radio Controls Card
        LinearLayout ctrlCard = new LinearLayout(this);
        ctrlCard.setOrientation(LinearLayout.VERTICAL);
        ctrlCard.setPadding(dp(9), dp(8), dp(9), dp(8));
        styleRounded(ctrlCard, C_CARD, dp(14), C_LINE);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        scanBtn = makePillButton("Scan V4", C_EMERALD, C_INK, 10.6f);
        scanBtn.setSingleLine(true);
        scanBtn.setEllipsize(TextUtils.TruncateAt.END);
        scanBtn.setOnClickListener(v -> {
            if (engine.isScanning()) engine.stopScan();
            else requestBtPermissionsAndScan();
        });
        demoBtn = makePillButton("Demo Mode", C_CARD_HI, C_AMBER, 10.6f);
        demoBtn.setSingleLine(true);
        demoBtn.setEllipsize(TextUtils.TruncateAt.END);
        demoBtn.setOnClickListener(v -> {
            boolean turnOn = (engine.mode != OffGridLoraEngine.LinkMode.DEMO);
            engine.enableDemoMode(turnOn);
            toast(turnOn ? "Demo Loopback active" : "Demo stopped");
        });
        row1.addView(scanBtn, weightMarginLp(1f, dp(2)));
        row1.addView(demoBtn, weightMarginLp(1f, dp(2)));
        ctrlCard.addView(row1, fullWidthLp(dp(5)));

        reconnectBtn = makePillButton("Reconnect Saved", C_CARD_HI, C_CYAN, 10.6f);
        reconnectBtn.setSingleLine(true);
        reconnectBtn.setEllipsize(TextUtils.TruncateAt.END);
        reconnectBtn.setOnClickListener(v -> requestBtPermissionsAndReconnectSaved());
        ctrlCard.addView(reconnectBtn, fullWidthLp(dp(5)));

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        pingBtn = makePillButton("Send RF Ping", C_CARD_HI, C_EMERALD, 10.2f);
        pingBtn.setSingleLine(true);
        pingBtn.setEllipsize(TextUtils.TruncateAt.END);
        pingBtn.setOnClickListener(v -> {
            if (!engine.isConnected()) {
                toast("Link a Heltec V4 or enable Demo Mode");
                return;
            }
            if (engine.sendPing()) {
                toast("RF Ping sent");
            }
        });
        disconnectBtn = makePillButton("Disconnect", C_CARD_HI, C_CORAL, 10.2f);
        disconnectBtn.setSingleLine(true);
        disconnectBtn.setEllipsize(TextUtils.TruncateAt.END);
        disconnectBtn.setOnClickListener(v -> {
            engine.disconnect();
            toast("Radio disconnected");
        });
        row3.addView(pingBtn, weightMarginLp(1.12f, dp(2)));
        row3.addView(disconnectBtn, weightMarginLp(0.95f, dp(2)));
        ctrlCard.addView(row3, fullWidthLp(0));

        col.addView(ctrlCard, fullWidthLp(dp(8)));

        // 4. Discovered BLE LoRa Nodes (tap to pair & save as default radio)
        col.addView(makeSectionHeader("Nearby BLE LoRa Nodes"));
        scannedNodesContainer = new LinearLayout(this);
        scannedNodesContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(scannedNodesContainer, fullWidthLp(dp(8)));

        // 5. Heard Mesh Peers
        col.addView(makeSectionHeader("Heard Mesh Peers"));
        peersContainer = new LinearLayout(this);
        peersContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(peersContainer, fullWidthLp(0));

        sv.addView(col);
        return sv;
    }

    // ------------------------------------------------------------------ Tab 2: RF Config

    private View buildConfigPane() {
        ScrollView sv = makeRoundScrollView();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(2), 0, dp(40));

        // 1. Callsign editor card
        col.addView(makeSectionHeader("Radio Callsign"));
        LinearLayout csCard = new LinearLayout(this);
        csCard.setOrientation(LinearLayout.HORIZONTAL);
        csCard.setGravity(Gravity.CENTER_VERTICAL);
        csCard.setPadding(dp(8), dp(7), dp(8), dp(7));
        styleRounded(csCard, C_CARD, dp(14), C_LINE);

        callsignEdit = new EditText(this);
        callsignEdit.setText(engine.getCallsign());
        callsignEdit.setHint("WATCH");
        callsignEdit.setHintTextColor(C_DIM);
        callsignEdit.setTextColor(C_WHITE);
        callsignEdit.setTextSize(12f);
        callsignEdit.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        callsignEdit.setSingleLine(true);
        callsignEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        callsignEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        callsignEdit.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(16) });
        callsignEdit.setBackgroundColor(0x00000000);
        callsignEdit.setPadding(dp(4), dp(4), dp(4), dp(4));
        callsignEdit.setOnEditorActionListener((tv, actionId, event) -> {
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) saveCallsign();
                return true;
            }
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                saveCallsign();
                return true;
            }
            return false;
        });

        Button saveCsBtn = makePillButton("Save", C_EMERALD, C_INK, 10.5f);
        saveCsBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        saveCsBtn.setOnClickListener(v -> saveCallsign());

        csCard.addView(callsignEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        csCard.addView(saveCsBtn);
        col.addView(csCard, fullWidthLp(dp(8)));

        // 2. Active Channel editor & presets (croton, town, field, custom)
        col.addView(makeSectionHeader("Active Mesh Channel"));
        LinearLayout chCard = new LinearLayout(this);
        chCard.setOrientation(LinearLayout.VERTICAL);
        chCard.setPadding(dp(9), dp(8), dp(9), dp(8));
        styleRounded(chCard, C_CARD, dp(14), C_LINE);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < CHANNEL_PRESETS.length; i++) {
            final String preset = CHANNEL_PRESETS[i];
            Button pb = makePillButton("#" + preset, C_CARD_HI, C_MUTED, 10f);
            pb.setSingleLine(true);
            pb.setEllipsize(TextUtils.TruncateAt.END);
            pb.setPadding(dp(4), dp(5), dp(4), dp(5));
            pb.setOnClickListener(v -> {
                engine.setActiveChannel(preset);
                channelEdit.setText(engine.getActiveChannel());
                hideImeAndRestoreScrollFocus(channelEdit);
                toast("Channel set to #" + engine.getActiveChannel());
            });
            presetRow.addView(pb, weightMarginLp(1f, dp(2)));
            channelPresetBtns[i] = pb;
        }
        chCard.addView(presetRow, fullWidthLp(dp(6)));

        LinearLayout chEditRow = new LinearLayout(this);
        chEditRow.setOrientation(LinearLayout.HORIZONTAL);
        chEditRow.setGravity(Gravity.CENTER_VERTICAL);

        channelEdit = new EditText(this);
        channelEdit.setText(engine.getActiveChannel());
        channelEdit.setHint("custom channel");
        channelEdit.setHintTextColor(C_DIM);
        channelEdit.setTextColor(C_WHITE);
        channelEdit.setTextSize(11.5f);
        channelEdit.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        channelEdit.setSingleLine(true);
        channelEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        channelEdit.setImeOptions(EditorInfo.IME_ACTION_DONE);
        channelEdit.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(24) });
        channelEdit.setPadding(dp(8), dp(6), dp(8), dp(6));
        styleRounded(channelEdit, C_CARD_HI, dp(12), C_LINE);
        channelEdit.setOnEditorActionListener((tv, actionId, event) -> {
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) saveChannel();
                return true;
            }
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                saveChannel();
                return true;
            }
            return false;
        });

        Button saveChBtn = makePillButton("Set", C_CYAN, C_INK, 10.5f);
        saveChBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        saveChBtn.setOnClickListener(v -> saveChannel());

        chEditRow.addView(channelEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams chBtnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chBtnLp.setMargins(dp(5), 0, 0, 0);
        chEditRow.addView(saveChBtn, chBtnLp);
        chCard.addView(chEditRow, fullWidthLp(0));

        col.addView(chCard, fullWidthLp(dp(8)));

        // 3. FCC Part 15.247 DTS Card
        col.addView(makeSectionHeader("FCC Part 15.247 DTS Radio"));
        LinearLayout fccCard = new LinearLayout(this);
        fccCard.setOrientation(LinearLayout.VERTICAL);
        fccCard.setPadding(dp(11), dp(9), dp(11), dp(10));
        styleRounded(fccCard, C_CARD, dp(14), C_AMBER);

        TextView fccTitle = new TextView(this);
        fccTitle.setText(LoraKissCodec.FCC_DTS_PRESET_LABEL);
        fccTitle.setTextColor(C_AMBER);
        fccTitle.setTextSize(11.2f);
        fccTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        fccCard.addView(fccTitle);

        fccDetailTxt = new TextView(this);
        fccDetailTxt.setTextColor(C_MUTED);
        fccDetailTxt.setTextSize(10.1f);
        fccDetailTxt.setPadding(0, dp(4), 0, dp(8));
        fccCard.addView(fccDetailTxt);

        applyDtsBtn = makePillButton("Apply FCC DTS to V4", C_CARD_HI, C_AMBER, 10.5f);
        applyDtsBtn.setOnClickListener(v -> {
            if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE && engine.isPhyLockedRole()) {
                engine.applyFccDtsPreset();
                toast("PHY locked on " + engine.boardRole + " node");
            } else if (engine.applyFccDtsPreset()) {
                toast("Sent 918.5 MHz DTS preset");
            } else {
                toast("Link a Heltec V4 RNode first");
            }
        });
        fccCard.addView(applyDtsBtn, fullWidthLp(0));
        col.addView(fccCard, fullWidthLp(dp(8)));

        // 4. Background Link & Saved Radio Card
        col.addView(makeSectionHeader("Link & Saved Radio"));
        LinearLayout linkCard = new LinearLayout(this);
        linkCard.setOrientation(LinearLayout.VERTICAL);
        linkCard.setPadding(dp(10), dp(8), dp(10), dp(9));
        styleRounded(linkCard, C_CARD, dp(14), C_LINE);

        savedRadioInfoTxt = new TextView(this);
        savedRadioInfoTxt.setTextColor(C_MUTED);
        savedRadioInfoTxt.setTextSize(10f);
        savedRadioInfoTxt.setPadding(0, 0, 0, dp(7));
        linkCard.addView(savedRadioInfoTxt);

        bgServiceBtn = makePillButton("Bg Link: Off", C_CARD_HI, C_MUTED, 10.5f);
        bgServiceBtn.setOnClickListener(v -> toggleBackgroundService());
        linkCard.addView(bgServiceBtn, fullWidthLp(dp(5)));

        forgetRadioBtn = makePillButton("Forget Saved Radio", C_CARD_HI, C_CORAL, 10.5f);
        forgetRadioBtn.setOnClickListener(v -> {
            if (!engine.hasSavedRadio()) {
                toast("No saved radio to forget");
                return;
            }
            engine.forgetSavedRadio();
            toast("Saved radio forgotten");
        });
        linkCard.addView(forgetRadioBtn, fullWidthLp(0));
        col.addView(linkCard, fullWidthLp(dp(8)));

        // 5. Compact RF Activity Log (last 10 pings/frames for diagnostics)
        col.addView(makeSectionHeader("RF Activity Log (Last 10)"));
        rfLogContainer = new LinearLayout(this);
        rfLogContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(rfLogContainer, fullWidthLp(0));

        sv.addView(col);
        return sv;
    }

    // ------------------------------------------------------------------ Tab 3: Suite

    private View buildSuitePane() {
        ScrollView sv = makeRoundScrollView();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(2), 0, dp(40));

        col.addView(makeSectionHeader("iWear Watch Suite"));

        // 1. Companion Card: OffGrid Messages (com.iwearlink.messages)
        LinearLayout msgCard = new LinearLayout(this);
        msgCard.setOrientation(LinearLayout.VERTICAL);
        msgCard.setPadding(dp(11), dp(10), dp(11), dp(10));
        styleRounded(msgCard, C_CARD, dp(14), C_EMERALD);

        TextView msgTitle = new TextView(this);
        msgTitle.setText("OffGrid Messages");
        msgTitle.setTextColor(C_WHITE);
        msgTitle.setTextSize(12f);
        msgTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        msgCard.addView(msgTitle);

        messagesSuiteStatusTxt = new TextView(this);
        messagesSuiteStatusTxt.setTextColor(C_MUTED);
        messagesSuiteStatusTxt.setTextSize(10.2f);
        messagesSuiteStatusTxt.setPadding(0, dp(3), 0, dp(8));
        msgCard.addView(messagesSuiteStatusTxt);

        messagesSuiteActionBtn = makePillButton("Open OffGrid Messages", C_EMERALD, C_INK, 11.2f);
        messagesSuiteActionBtn.setOnClickListener(v -> openOrInstallOffGridMessages());
        msgCard.addView(messagesSuiteActionBtn, fullWidthLp(0));
        col.addView(msgCard, fullWidthLp(dp(8)));

        // 2. Companion Card: iWear Link Pro (com.iwearlink.watch)
        LinearLayout proCard = new LinearLayout(this);
        proCard.setOrientation(LinearLayout.VERTICAL);
        proCard.setPadding(dp(11), dp(10), dp(11), dp(10));
        styleRounded(proCard, C_CARD, dp(14), C_CYAN);

        TextView proTitle = new TextView(this);
        proTitle.setText("iWear Link Pro");
        proTitle.setTextColor(C_WHITE);
        proTitle.setTextSize(12f);
        proTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        proCard.addView(proTitle);

        proSuiteStatusTxt = new TextView(this);
        proSuiteStatusTxt.setTextColor(C_MUTED);
        proSuiteStatusTxt.setTextSize(10.2f);
        proSuiteStatusTxt.setPadding(0, dp(3), 0, dp(8));
        proCard.addView(proSuiteStatusTxt);

        proSuiteActionBtn = makePillButton("Open iWear Link Pro", C_CYAN, C_INK, 11.2f);
        proSuiteActionBtn.setOnClickListener(v -> openOrInstallIWearPro());
        proCard.addView(proSuiteActionBtn, fullWidthLp(0));
        col.addView(proCard, fullWidthLp(dp(8)));

        // 3. About OffGrid Radio v2.0.0 Card
        LinearLayout aboutCard = new LinearLayout(this);
        aboutCard.setOrientation(LinearLayout.VERTICAL);
        aboutCard.setPadding(dp(10), dp(8), dp(10), dp(8));
        styleRounded(aboutCard, C_CARD, dp(12), C_LINE);

        TextView aboutTitle = new TextView(this);
        aboutTitle.setText("OffGrid Radio v2.0.0");
        aboutTitle.setTextColor(C_WHITE);
        aboutTitle.setTextSize(11f);
        aboutTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        aboutTitle.setGravity(Gravity.CENTER);
        aboutCard.addView(aboutTitle);

        TextView aboutSub = new TextView(this);
        aboutSub.setText("Heltec V4 / RNode BLE Manager & RF Diagnostics\nZero Internet · Zero Trackers · 100% Local BLE");
        aboutSub.setTextColor(C_DIM);
        aboutSub.setTextSize(9.4f);
        aboutSub.setGravity(Gravity.CENTER);
        aboutSub.setPadding(0, dp(3), 0, 0);
        aboutCard.addView(aboutSub);

        col.addView(aboutCard, fullWidthLp(0));

        sv.addView(col);
        return sv;
    }

    // ------------------------------------------------------------------ Editor Actions

    private void saveCallsign() {
        engine.setCallsign(callsignEdit.getText().toString());
        callsignEdit.setText(engine.getCallsign());
        hideImeAndRestoreScrollFocus(callsignEdit);
        toast("Callsign set to " + engine.getCallsign());
    }

    private void saveChannel() {
        engine.setActiveChannel(channelEdit.getText().toString());
        channelEdit.setText(engine.getActiveChannel());
        hideImeAndRestoreScrollFocus(channelEdit);
        toast("Channel set to #" + engine.getActiveChannel());
    }

    private void hideImeAndRestoreScrollFocus(View editor) {
        if (editor != null) {
            editor.clearFocus();
            try {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(editor.getWindowToken(), 0);
            } catch (Exception ignored) {}
        }
        focusActivePane();
    }

    // ------------------------------------------------------------------ Cross-App Handoff & Suite Bridge

    private boolean isOffGridMessagesInstalled() {
        try {
            return getPackageManager().getLaunchIntentForPackage(OFFGRID_MESSAGES_PACKAGE) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isIWearProInstalled() {
        try {
            return getPackageManager().getLaunchIntentForPackage(IWEAR_PRO_PACKAGE) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Exact Cross-App Handoff to OffGrid Messages (`com.iwearlink.messages`):
     *  1. Captures current/saved radioAddr, radioName, callsign, activeChannel.
     *  2. Cleanly disconnects BLE & stops LoraLinkService so the Heltec V4 BLE slot is 100% free.
     *  3. Launches com.iwearlink.messages with all 5 handoff string extras.
     *  4. If not installed, opens the iWear F-Droid repo (with Play market:// fallback).
     */
    private void openOrInstallOffGridMessages() {
        Intent launch = null;
        try {
            launch = getPackageManager().getLaunchIntentForPackage(OFFGRID_MESSAGES_PACKAGE);
        } catch (Throwable ignored) {}

        if (launch != null) {
            // 1. Capture active/saved radio metadata BEFORE disconnecting
            String radioAddr = "";
            String radioName = "";
            if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE
                    && engine.connectedAddress != null && !engine.connectedAddress.isEmpty()) {
                radioAddr = engine.connectedAddress;
                radioName = (engine.deviceName != null) ? engine.deviceName : "";
            } else if (engine.hasSavedRadio()) {
                radioAddr = engine.getSavedRadioAddr();
                radioName = engine.getSavedRadioName();
            }
            String callsign = engine.getCallsign();
            String channel = engine.getActiveChannel();

            // 2. Release Heltec V4 BLE connection & background service cleanly (zero BLE contention!)
            if (engine.backgroundServiceActive) {
                LoraLinkService.stop(this);
            }
            engine.disconnect();

            // 3. Launch OffGrid Messages with the exact handoff extras
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            launch.putExtra(MSG_EXTRA_RADIO_ADDR, radioAddr);
            launch.putExtra(MSG_EXTRA_RADIO_NAME, radioName);
            launch.putExtra(MSG_EXTRA_CALLSIGN, callsign);
            launch.putExtra(MSG_EXTRA_CHANNEL, channel);
            launch.putExtra(MSG_EXTRA_FROM_SUITE, getPackageName());
            try {
                startActivity(launch);
                return;
            } catch (Throwable e) {
                toast("Unable to launch OffGrid Messages");
                return;
            }
        }

        // 4. Not installed yet -> open iWear F-Droid repo, fallback to market://details
        try {
            Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse(FDROID_REPO_URL));
            web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(web);
        } catch (Throwable e) {
            try {
                Intent market = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("market://details?id=" + OFFGRID_MESSAGES_PACKAGE));
                market.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(market);
            } catch (Throwable ignored) {
                toast("Install OffGrid Messages at keptlive.github.io/iwear-fdroid");
            }
        }
    }

    private void openOrInstallIWearPro() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(IWEAR_PRO_PACKAGE);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                launch.putExtra(IWEAR_PRO_FROM_SUITE, getPackageName());
                startActivity(launch);
                return;
            }
        } catch (Throwable ignored) {}

        try {
            Intent market = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + IWEAR_PRO_PACKAGE));
            market.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(market);
        } catch (Throwable e) {
            try {
                Intent web = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + IWEAR_PRO_PACKAGE));
                web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(web);
            } catch (Throwable ignored) {
                toast("Store unavailable on this watch");
            }
        }
    }

    // ------------------------------------------------------------------ Tab Selection & UI Refresh

    private void selectTab(int idx) {
        activeTab = idx;
        updateUiForegroundFlag();
        radioPane.setVisibility(idx == TAB_RADIO ? View.VISIBLE : View.GONE);
        configPane.setVisibility(idx == TAB_CONFIG ? View.VISIBLE : View.GONE);
        suitePane.setVisibility(idx == TAB_SUITE ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 3; i++) {
            boolean active = (i == idx);
            int accent = (i == TAB_RADIO) ? C_EMERALD : (i == TAB_CONFIG ? C_AMBER : C_CYAN);
            styleRounded(tabBtns[i], active ? C_CARD_HI : C_CARD, dp(12), active ? accent : C_LINE);
            tabBtns[i].setTextColor(active ? C_WHITE : C_MUTED);
        }
        refreshUi();
        focusActivePane();
    }

    private void refreshUi() {
        // Live RSSI/SNR link pill
        int strokeCol;
        String pillText;
        if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE) {
            strokeCol = C_EMERALD;
            pillText = (engine.lastRssi != 0)
                    ? String.format(Locale.US, "● V4 · %d dBm · %+.1f dB · %dp",
                            engine.lastRssi, engine.lastSnr, engine.getPeerCount())
                    : String.format(Locale.US, "● %s · #%s · %dp",
                            engine.deviceName, engine.getActiveChannel(), engine.getPeerCount());
        } else if (engine.mode == OffGridLoraEngine.LinkMode.DEMO) {
            strokeCol = C_AMBER;
            pillText = String.format(Locale.US, "● Demo · %d dBm · %+.1f dB · %dp",
                    engine.lastRssi, engine.lastSnr, engine.getPeerCount());
        } else if (engine.mode == OffGridLoraEngine.LinkMode.BLE_MESHTASTIC) {
            strokeCol = C_CYAN;
            pillText = String.format(Locale.US, "● Mesh BLE · %d dBm", engine.bleRssi);
        } else if (engine.mode == OffGridLoraEngine.LinkMode.SCANNING
                || engine.mode == OffGridLoraEngine.LinkMode.CONNECTING) {
            strokeCol = C_CYAN;
            pillText = "◌ " + engine.mode.label;
        } else if (engine.hasSavedRadio()) {
            strokeCol = C_LINE;
            String savedLabel = engine.getSavedRadioName().isEmpty()
                    ? engine.getSavedRadioAddr() : engine.getSavedRadioName();
            pillText = "○ Saved: " + savedLabel;
        } else {
            strokeCol = C_DIM;
            pillText = "○ No Radio · Tap Scan V4";
        }
        linkPill.setText(pillText);
        linkPill.setTextColor((strokeCol == C_DIM || strokeCol == C_LINE) ? C_MUTED : C_WHITE);
        styleRounded(linkPill, C_CARD, dp(12), strokeCol);

        if (activeTab == TAB_RADIO) refreshRadioPane();
        else if (activeTab == TAB_CONFIG) refreshConfigPane();
        else refreshSuitePane();
    }

    private void refreshRadioPane() {
        boolean connected = engine.isConnected();
        boolean hasSaved = engine.hasSavedRadio();
        String savedName = engine.getSavedRadioName();
        String savedAddr = engine.getSavedRadioAddr();
        String savedDisplay = !savedName.isEmpty() ? savedName : savedAddr;

        // Connection status header
        if (connected || engine.mode == OffGridLoraEngine.LinkMode.CONNECTING
                || engine.mode == OffGridLoraEngine.LinkMode.SCANNING) {
            radioModeTxt.setText(engine.mode.label + " · " + engine.deviceName);
        } else if (hasSaved) {
            radioModeTxt.setText("Ready · " + savedDisplay);
        } else {
            radioModeTxt.setText("Disconnected · No LoRa Node");
        }

        // Firmware / board role / channel readout
        if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE
                || engine.mode == OffGridLoraEngine.LinkMode.DEMO) {
            String fw = engine.firmwareVersion.isEmpty() ? "RNode" : ("v" + engine.firmwareVersion);
            String role = engine.boardRole.isEmpty() ? "node" : engine.boardRole;
            radioRoleTxt.setText(String.format(Locale.US, "%s · role: %s · #%s",
                    fw, role, engine.getActiveChannel()));
        } else if (engine.mode == OffGridLoraEngine.LinkMode.BLE_MESHTASTIC) {
            radioRoleTxt.setText("Meshtastic BLE · detect-only");
        } else if (hasSaved) {
            radioRoleTxt.setText(String.format(Locale.US, "Saved V4 · #%s · %s",
                    engine.getActiveChannel(), engine.getCallsign()));
        } else {
            radioRoleTxt.setText(String.format(Locale.US, "%s · #%s",
                    engine.statusText, engine.getActiveChannel()));
        }

        radioPhyTxt.setText(engine.activePhyLabel);

        // Live RF RSSI / SNR / BLE RSSI / Peers readout
        String rfRssiStr = (engine.lastRssi != 0) ? (engine.lastRssi + " dBm") : "--";
        String snrStr = (engine.lastRssi != 0) ? String.format(Locale.US, "%+.1f dB", engine.lastSnr) : "--";
        String bleRssiStr = (engine.bleRssi != 0) ? (engine.bleRssi + " dBm") : "--";
        radioMetricsTxt.setText(String.format(Locale.US,
                "RF %s | SNR %s\nBLE %s | Peers %d",
                rfRssiStr, snrStr, bleRssiStr, engine.getPeerCount()));

        // Prominent OffGrid Messages Handoff CTA
        boolean msgsInstalled = isOffGridMessagesInstalled();
        if (msgsInstalled) {
            radioMessagesCtaBtn.setText("Open OffGrid Messages");
            styleRounded(radioMessagesCtaBtn, C_EMERALD, dp(16), C_EMERALD);
            radioMessagesCtaBtn.setTextColor(C_INK);
            if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE) {
                radioMessagesHintTxt.setText("Releases V4 BLE cleanly & hands off #" + engine.getActiveChannel());
            } else if (hasSaved) {
                radioMessagesHintTxt.setText("Hands off saved " + savedDisplay + " · #" + engine.getActiveChannel());
            } else {
                radioMessagesHintTxt.setText("Jump to standalone LoRa messenger");
            }
        } else {
            radioMessagesCtaBtn.setText("Get OffGrid Messages");
            styleRounded(radioMessagesCtaBtn, C_CARD_HI, dp(16), C_EMERALD);
            radioMessagesCtaBtn.setTextColor(C_EMERALD);
            radioMessagesHintTxt.setText("Install standalone LoRa chat from iWear F-Droid");
        }

        // Quick Controls state
        scanBtn.setText(engine.isScanning() ? "Stop Scan" : "Scan V4");
        demoBtn.setText(engine.mode == OffGridLoraEngine.LinkMode.DEMO ? "Exit Demo" : "Demo Mode");

        boolean canReconnect = hasSaved
                && engine.mode != OffGridLoraEngine.LinkMode.BLE_RNODE
                && engine.mode != OffGridLoraEngine.LinkMode.CONNECTING;
        reconnectBtn.setEnabled(canReconnect);
        reconnectBtn.setAlpha(canReconnect ? 1f : 0.42f);
        reconnectBtn.setText(hasSaved ? ("Reconnect Saved (" + savedDisplay + ")") : "Reconnect Saved");

        pingBtn.setEnabled(connected);
        pingBtn.setAlpha(connected ? 1f : 0.45f);

        boolean canDisconnect = connected || engine.isScanning()
                || engine.mode == OffGridLoraEngine.LinkMode.CONNECTING;
        disconnectBtn.setEnabled(canDisconnect);
        disconnectBtn.setAlpha(canDisconnect ? 1f : 0.45f);

        // Discovered BLE LoRa Nodes
        scannedNodesContainer.removeAllViews();
        List<OffGridLoraEngine.ScannedNode> nodes = engine.getScannedNodesSnapshot();
        if (nodes.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(engine.isScanning()
                    ? "Listening for Heltec V4 / RNode / Meshtastic BLE…"
                    : "Tap Scan V4 to pair & save a nearby Heltec V4 radio.");
            empty.setTextColor(C_DIM);
            empty.setTextSize(10.1f);
            empty.setPadding(dp(4), dp(2), dp(4), dp(4));
            scannedNodesContainer.addView(empty);
        } else {
            for (final OffGridLoraEngine.ScannedNode node : nodes) {
                boolean isCurrent = !engine.connectedAddress.isEmpty()
                        && engine.connectedAddress.equalsIgnoreCase(node.address);
                boolean isSaved = hasSaved && savedAddr.equalsIgnoreCase(node.address);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                int accent = node.isRNode ? C_EMERALD : (node.isMeshtastic ? C_AMBER : C_CYAN);
                styleRounded(row, C_CARD, dp(12), accent);

                LinearLayout infoCol = new LinearLayout(this);
                infoCol.setOrientation(LinearLayout.VERTICAL);

                TextView name = new TextView(this);
                name.setText(isSaved ? (node.name + " ★") : node.name);
                name.setTextColor(C_WHITE);
                name.setTextSize(11.3f);
                name.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                infoCol.addView(name);

                TextView sub = new TextView(this);
                String proto = node.isRNode ? "RNode NUS" : (node.isMeshtastic ? "Meshtastic" : "LoRa BLE");
                sub.setText(proto + " · " + node.rssi + " dBm");
                sub.setTextColor(accent);
                sub.setTextSize(9.7f);
                infoCol.addView(sub);

                TextView tap = new TextView(this);
                tap.setText(isCurrent ? "Linked" : "Pair ›");
                tap.setTextColor(isCurrent ? C_EMERALD : C_WHITE);
                tap.setTextSize(10.3f);
                tap.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);

                row.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(tap);
                row.setOnClickListener(v -> {
                    engine.connect(node);
                    toast("Pairing " + node.name + "…");
                });
                scannedNodesContainer.addView(row, fullWidthLp(dp(5)));
            }
        }

        // Heard Mesh Peers
        peersContainer.removeAllViews();
        List<LoraKissCodec.PeerInfo> peers = engine.getPeersSnapshot();
        if (peers.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No mesh peers heard yet. Tap Send RF Ping once linked.");
            empty.setTextColor(C_DIM);
            empty.setTextSize(10.1f);
            empty.setPadding(dp(4), dp(2), dp(4), dp(4));
            peersContainer.addView(empty);
        } else {
            long now = System.currentTimeMillis();
            for (LoraKissCodec.PeerInfo p : peers) {
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(dp(10), dp(7), dp(10), dp(7));
                styleRounded(card, C_CARD, dp(12), C_LINE);

                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                TextView cs = new TextView(this);
                cs.setText(p.callsign + " · " + p.tag);
                cs.setTextColor(C_WHITE);
                cs.setTextSize(11.1f);
                cs.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                cs.setSingleLine(true);
                cs.setEllipsize(TextUtils.TruncateAt.END);

                TextView age = new TextView(this);
                age.setText(formatAge(now - p.lastSeenMs));
                age.setTextColor(C_DIM);
                age.setTextSize(9.5f);

                LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                csLp.setMargins(0, 0, dp(6), 0);
                top.addView(cs, csLp);
                top.addView(age);
                card.addView(top);

                TextView rf = new TextView(this);
                rf.setText(String.format(Locale.US, "RSSI %d dBm · SNR %+.1f dB", p.rssi, p.snr));
                rf.setTextColor(p.rssi > -95 ? C_EMERALD : (p.rssi > -110 ? C_AMBER : C_CORAL));
                rf.setTextSize(9.7f);
                rf.setTypeface(Typeface.MONOSPACE);
                card.addView(rf);

                peersContainer.addView(card, fullWidthLp(dp(5)));
            }
        }
    }

    private void refreshConfigPane() {
        // Keep editors synced without interrupting active typing
        if (!callsignEdit.hasFocus() && !callsignEdit.getText().toString().equals(engine.getCallsign())) {
            callsignEdit.setText(engine.getCallsign());
        }
        String activeCh = engine.getActiveChannel();
        if (!channelEdit.hasFocus() && !channelEdit.getText().toString().equals(activeCh)) {
            channelEdit.setText(activeCh);
        }

        // Highlight active channel preset pill
        for (int i = 0; i < CHANNEL_PRESETS.length; i++) {
            boolean match = CHANNEL_PRESETS[i].equalsIgnoreCase(activeCh);
            styleRounded(channelPresetBtns[i], match ? C_CARD_HI : C_BG, dp(12), match ? C_EMERALD : C_LINE);
            channelPresetBtns[i].setTextColor(match ? C_EMERALD : C_MUTED);
        }

        // FCC Part 15.247 DTS details & lock warning
        if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE && engine.isPhyLockedRole()) {
            fccDetailTxt.setText("Active node role is '" + engine.boardRole
                    + "' — PHY is firmware-locked on base/relay nodes to protect mesh uptime.");
            applyDtsBtn.setText("PHY Locked (" + engine.boardRole + ")");
        } else {
            fccDetailTxt.setText("US 915 MHz unlicensed DTS (≥500 kHz BW). Sends RNode KISS frequency, bandwidth, SF12 & CR 4/6 config directly to Heltec V4.");
            applyDtsBtn.setText("Apply FCC DTS to V4");
        }
        boolean canApply = (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE
                || engine.mode == OffGridLoraEngine.LinkMode.DEMO);
        applyDtsBtn.setEnabled(canApply);
        applyDtsBtn.setAlpha(canApply ? 1f : 0.45f);

        // Saved Radio & Background Link controls
        if (engine.hasSavedRadio()) {
            String sName = engine.getSavedRadioName();
            String sAddr = engine.getSavedRadioAddr();
            savedRadioInfoTxt.setText(sName.equals(sAddr)
                    ? ("Saved default radio: " + sAddr)
                    : ("Saved default: " + sName + "\n" + sAddr));
        } else {
            savedRadioInfoTxt.setText("No default radio saved yet. Pair a Heltec V4 in Radio tab.");
        }

        bgServiceBtn.setText("Bg Link: " + (engine.backgroundServiceActive ? "On" : "Off"));
        bgServiceBtn.setTextColor(engine.backgroundServiceActive ? C_EMERALD : C_MUTED);
        styleRounded(bgServiceBtn, C_CARD_HI, dp(16), engine.backgroundServiceActive ? C_EMERALD : C_LINE);

        forgetRadioBtn.setEnabled(engine.hasSavedRadio());
        forgetRadioBtn.setAlpha(engine.hasSavedRadio() ? 1f : 0.42f);

        // Compact RF Activity Log (last 10 pings/frames for diagnostics)
        rfLogContainer.removeAllViews();
        List<OffGridLoraEngine.RadioMsg> msgs = engine.getMessagesSnapshot();
        if (msgs.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No RF frames logged yet. Link V4 or tap Send RF Ping.");
            empty.setTextColor(C_DIM);
            empty.setTextSize(10.1f);
            empty.setPadding(dp(4), dp(2), dp(4), dp(4));
            rfLogContainer.addView(empty);
            return;
        }
        int limit = Math.min(10, msgs.size());
        for (int i = 0; i < limit; i++) {
            rfLogContainer.addView(buildRfLogRow(msgs.get(i)), fullWidthLp(dp(4)));
        }
    }

    private View buildRfLogRow(OffGridLoraEngine.RadioMsg m) {
        int accent = (m.direction == OffGridLoraEngine.RadioMsg.Direction.TX) ? C_CYAN
                : (m.direction == OffGridLoraEngine.RadioMsg.Direction.RX ? C_EMERALD : C_AMBER);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(9), dp(6), dp(9), dp(6));
        styleRounded(card, C_CARD, dp(11), C_LINE);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);

        TextView tag = new TextView(this);
        String dir = (m.direction == OffGridLoraEngine.RadioMsg.Direction.TX) ? "↑ "
                : (m.direction == OffGridLoraEngine.RadioMsg.Direction.RX ? "↓ " : "• ");
        tag.setText(dir + m.sender + (m.isPing ? " [PING]" : ""));
        tag.setTextColor(accent);
        tag.setTextSize(10f);
        tag.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tag.setSingleLine(true);
        tag.setEllipsize(TextUtils.TruncateAt.END);

        TextView time = new TextView(this);
        time.setText(hhmmFmt.format(new Date(m.timeMs)));
        time.setTextColor(C_DIM);
        time.setTextSize(9.2f);
        time.setGravity(Gravity.END);

        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tagLp.setMargins(0, 0, dp(6), 0);
        hdr.addView(tag, tagLp);
        hdr.addView(time);
        card.addView(hdr);

        TextView body = new TextView(this);
        body.setText(m.text);
        body.setTextColor(C_WHITE);
        body.setTextSize(10.3f);
        body.setMaxLines(2);
        body.setEllipsize(TextUtils.TruncateAt.END);
        body.setPadding(0, dp(2), 0, 0);
        card.addView(body);

        if (m.rssi != 0) {
            TextView rf = new TextView(this);
            String rfStr = (m.direction == OffGridLoraEngine.RadioMsg.Direction.RX)
                    ? String.format(Locale.US, "RSSI %d dBm · SNR %+.1f dB", m.rssi, m.snr)
                    : String.format(Locale.US, "RSSI %d dBm", m.rssi);
            rf.setText(rfStr);
            rf.setTextColor(C_MUTED);
            rf.setTextSize(9f);
            rf.setTypeface(Typeface.MONOSPACE);
            rf.setPadding(0, dp(2), 0, 0);
            card.addView(rf);
        }
        return card;
    }

    private void refreshSuitePane() {
        boolean msgsInstalled = isOffGridMessagesInstalled();
        if (msgsInstalled) {
            String radioSummary = engine.hasSavedRadio()
                    ? (engine.getSavedRadioName().isEmpty() ? engine.getSavedRadioAddr() : engine.getSavedRadioName())
                    : "your V4";
            messagesSuiteStatusTxt.setText("Installed — 1-tap handoff releases BLE and opens chat on "
                    + radioSummary + " (#" + engine.getActiveChannel() + ").");
            messagesSuiteActionBtn.setText("Open OffGrid Messages");
            styleRounded(messagesSuiteActionBtn, C_EMERALD, dp(16), C_EMERALD);
            messagesSuiteActionBtn.setTextColor(C_INK);
        } else {
            messagesSuiteStatusTxt.setText("Dedicated Wear OS LoRa messenger companion for Heltec V4 — zero cloud, zero cell.");
            messagesSuiteActionBtn.setText("Get OffGrid Messages");
            styleRounded(messagesSuiteActionBtn, C_CARD_HI, dp(16), C_EMERALD);
            messagesSuiteActionBtn.setTextColor(C_EMERALD);
        }

        boolean proInstalled = isIWearProInstalled();
        if (proInstalled) {
            proSuiteStatusTxt.setText(IWEAR_PRO_PACKAGE.equals(suiteReferrer)
                    ? "Suite linked! Jump straight back to iWear Link Pro on your wrist."
                    : "Installed — jump directly to iPhone ANCS notifications, calls & media.");
            proSuiteActionBtn.setText("Open iWear Link Pro");
            styleRounded(proSuiteActionBtn, C_CYAN, dp(16), C_CYAN);
            proSuiteActionBtn.setTextColor(C_INK);
        } else {
            proSuiteStatusTxt.setText("Pair your Wear OS watch with an iPhone for ANCS alerts, calls & media — zero cloud.");
            proSuiteActionBtn.setText("Get iWear Link Pro");
            styleRounded(proSuiteActionBtn, C_CARD_HI, dp(16), C_CYAN);
            proSuiteActionBtn.setTextColor(C_CYAN);
        }
    }

    private static String formatAge(long deltaMs) {
        long sec = Math.max(0L, deltaMs / 1000L);
        if (sec < 15) return "now";
        if (sec < 60) return sec + "s";
        long min = sec / 60L;
        if (min < 60) return min + "m";
        return (min / 60L) + "h";
    }

    // ------------------------------------------------------------------ Permissions & Service

    private String[] requiredBtPermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN);
            perms.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return perms.toArray(new String[0]);
    }

    private boolean hasScanPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasConnectPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void requestBtPermissionsAndScan() {
        if (hasScanPermissions()) {
            engine.startScan();
            return;
        }
        pendingScanAfterPerm = true;
        requestPermissions(requiredBtPermissions(), REQ_BT_PERMS);
    }

    private void requestBtPermissionsAndReconnectSaved() {
        if (!engine.hasSavedRadio()) {
            toast("No saved radio yet — tap Scan V4");
            return;
        }
        if (hasConnectPermission()) {
            if (engine.connectSavedRadio()) {
                String label = engine.getSavedRadioName().isEmpty()
                        ? engine.getSavedRadioAddr() : engine.getSavedRadioName();
                toast("Reconnecting " + label + "…");
            } else {
                toast(engine.statusText);
            }
            return;
        }
        pendingReconnectAfterPerm = true;
        requestPermissions(requiredBtPermissions(), REQ_BT_PERMS);
    }

    private void toggleBackgroundService() {
        if (engine.backgroundServiceActive) {
            LoraLinkService.stop(this);
            toast("Background link stopped");
            refreshUi();
            return;
        }
        if (!hasConnectPermission()) {
            pendingServiceAfterPerm = true;
            requestPermissions(requiredBtPermissions(), REQ_BT_PERMS);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{ Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIF_PERM);
        }
        if (LoraLinkService.start(this)) {
            toast("Background LoRa link active");
        } else {
            toast("Unable to start background link");
        }
        refreshUi();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT_PERMS) {
            boolean scanOk = hasScanPermissions();
            boolean connOk = hasConnectPermission();
            if (pendingScanAfterPerm) {
                pendingScanAfterPerm = false;
                if (scanOk) {
                    engine.startScan();
                } else {
                    toast(Build.VERSION.SDK_INT >= 31
                            ? "Grant Bluetooth permission to scan Heltec V4"
                            : "Grant Location permission (Wear OS 3.0 BLE scan)");
                }
            }
            if (pendingReconnectAfterPerm) {
                pendingReconnectAfterPerm = false;
                if (connOk) {
                    if (engine.connectSavedRadio()) {
                        toast("Reconnecting saved V4…");
                    } else {
                        toast(engine.statusText);
                    }
                } else {
                    toast("Grant Bluetooth permission to reconnect V4");
                }
            }
            if (pendingServiceAfterPerm) {
                pendingServiceAfterPerm = false;
                if (connOk) {
                    if (LoraLinkService.start(this)) {
                        toast("Background LoRa link active");
                    } else {
                        toast("Unable to start background link");
                    }
                } else {
                    toast("Grant Bluetooth permission for background link");
                }
            }
            refreshUi();
        }
    }

    // ------------------------------------------------------------------ Engine Listener

    @Override
    public void onLoraStateChanged() {
        runOnUiThread(this::refreshUi);
    }

    // ------------------------------------------------------------------ Widget Helpers

    private ScrollView makeRoundScrollView() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        sv.setFocusable(true);
        sv.setFocusableInTouchMode(true);
        sv.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        sv.setOnGenericMotionListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_SCROLL
                    && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
                float delta = -ev.getAxisValue(MotionEvent.AXIS_SCROLL)
                        * ViewConfiguration.get(this).getScaledVerticalScrollFactor();
                sv.scrollBy(0, Math.round(delta));
                return true;
            }
            return false;
        });
        return sv;
    }

    private TextView makeSectionHeader(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(C_MUTED);
        tv.setTextSize(10.3f);
        tv.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        tv.setPadding(dp(4), dp(2), dp(4), dp(4));
        return tv;
    }

    private Button makePillButton(String text, int bg, int fg, float textSp) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(textSp);
        b.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(9), dp(8), dp(9), dp(8));
        styleRounded(b, bg, dp(16), C_LINE);
        return b;
    }

    private void styleRounded(View v, int fill, int radiusPx, int strokeCol) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokeCol != fill) d.setStroke(dp(1), strokeCol);
        v.setBackground(d);
    }

    private LinearLayout.LayoutParams fullWidthLp(int bottomMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, bottomMarginPx);
        return lp;
    }

    private LinearLayout.LayoutParams weightMarginLp(float w, int sidePx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.setMargins(sidePx, 0, sidePx, 0);
        return lp;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
