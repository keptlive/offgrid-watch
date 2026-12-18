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
 * OffGrid Watch — Standalone Round-AMOLED Wear OS LoRa BLE Messenger.
 *
 * Pure black (#000000) circular-safe UI matching the iWear studio visual language:
 *  - Chat  : Live RSSI/SNR pill, quick wrist send pills, voice-dictation compose box, message feed
 *  - Radio : Scan nearby Heltec V4 / RNode / Meshtastic BLE nodes, heard Peers list, Demo Mode
 *  - Setup : Callsign editor, FCC Part 15.247 DTS preset card, and 1-tap iWear Link Pro suite bridge
 */
public final class MainActivity extends Activity implements OffGridLoraEngine.Listener {

    // Cross-App Suite Contract (shared with iWear Link Pro)
    public static final String IWEAR_PRO_PACKAGE      = "com.iwearlink.watch";
    public static final String EXTRA_FROM_SUITE       = "com.iwearlink.offgrid.EXTRA_FROM_SUITE";
    public static final String IWEAR_PRO_FROM_SUITE   = "com.iwearlink.watch.EXTRA_FROM_SUITE";
    public static final String EXTRA_OPEN_TAB         = "com.iwearlink.offgrid.EXTRA_OPEN_TAB";
    public static final String TAB_NAME_CHAT          = "chat";
    public static final String TAB_NAME_RADIO         = "radio";
    public static final String TAB_NAME_SETUP         = "setup";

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

    private static final int TAB_CHAT  = 0;
    private static final int TAB_RADIO = 1;
    private static final int TAB_SETUP = 2;

    private OffGridLoraEngine engine;
    private int activeTab = TAB_CHAT;
    private boolean activityResumed = false;
    private boolean pendingScanAfterPerm = false;
    private boolean pendingServiceAfterPerm = false;
    private String suiteReferrer = "";
    private final SimpleDateFormat hhmmFmt = new SimpleDateFormat("HH:mm", Locale.US);

    // Top chrome
    private final Button[] tabBtns = new Button[3];
    private TextView linkPill;
    private View chatPane, radioPane, setupPane;

    // Chat pane views
    private LinearLayout chatOnboardingHost;
    private EditText composeEdit;
    private LinearLayout chatFeedContainer;

    // Radio pane views
    private TextView radioModeTxt, radioBoardTxt, radioMetricsTxt;
    private Button scanBtn, disconnectBtn, demoBtn, bgServiceBtn;
    private LinearLayout scannedNodesContainer, peersContainer;

    // Setup pane views
    private EditText callsignEdit;
    private TextView fccDetailTxt;
    private Button applyDtsBtn;
    private TextView suiteStatusTxt;
    private Button suiteActionBtn;

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = OffGridLoraEngine.get(this);
        setContentView(buildRootLayout());
        selectTab(TAB_CHAT);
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
            toast("Opened from iWear Link Suite");
        }
        String openTab = intent.getStringExtra(EXTRA_OPEN_TAB);
        if (TAB_NAME_RADIO.equalsIgnoreCase(openTab)) {
            selectTab(TAB_RADIO);
        } else if (TAB_NAME_SETUP.equalsIgnoreCase(openTab)) {
            selectTab(TAB_SETUP);
        } else if (TAB_NAME_CHAT.equalsIgnoreCase(openTab)) {
            selectTab(TAB_CHAT);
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
        engine.uiInForeground = activityResumed && (activeTab == TAB_CHAT);
    }

    private View getActivePane() {
        if (activeTab == TAB_RADIO) return radioPane;
        if (activeTab == TAB_SETUP) return setupPane;
        return chatPane;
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

        // 1. Top circular-safe nav tabs: Chat | Radio | Setup
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        String[] labels = {"Chat", "Radio", "Setup"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = makePillButton(labels[i], C_CARD, C_MUTED, 10.5f);
            b.setPadding(dp(6), dp(5), dp(6), dp(5));
            b.setOnClickListener(v -> selectTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            nav.addView(b, lp);
            tabBtns[i] = b;
        }
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.setMargins(dp(12), 0, dp(12), dp(6));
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
        chatPane  = buildChatPane();
        radioPane = buildRadioPane();
        setupPane = buildSetupPane();
        contentHost.addView(chatPane);
        contentHost.addView(radioPane);
        contentHost.addView(setupPane);
        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    // ------------------------------------------------------------------ Tab 1: Chat

    private View buildChatPane() {
        ScrollView sv = makeRoundScrollView();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(2), 0, dp(36));

        // Optional onboarding card when disconnected & empty
        chatOnboardingHost = new LinearLayout(this);
        chatOnboardingHost.setOrientation(LinearLayout.VERTICAL);
        col.addView(chatOnboardingHost, fullWidthLp(0));

        // Quick wrist send pills: Row 1 (Ping | OK | Check in), Row 2 (On my way | Need help)
        LinearLayout qRow1 = new LinearLayout(this);
        qRow1.setOrientation(LinearLayout.HORIZONTAL);
        qRow1.addView(makeQuickSendBtn("Ping", C_CARD_HI, C_EMERALD, true, null), weightMarginLp(1f, dp(2)));
        qRow1.addView(makeQuickSendBtn("OK", C_CARD_HI, C_CYAN, false, "OK"), weightMarginLp(0.8f, dp(2)));
        qRow1.addView(makeQuickSendBtn("Check in", C_CARD_HI, C_WHITE, false, "Check in"), weightMarginLp(1.2f, dp(2)));
        col.addView(qRow1, fullWidthLp(dp(4)));

        LinearLayout qRow2 = new LinearLayout(this);
        qRow2.setOrientation(LinearLayout.HORIZONTAL);
        qRow2.addView(makeQuickSendBtn("On my way", C_CARD_HI, C_WHITE, false, "On my way"), weightMarginLp(1.1f, dp(2)));
        qRow2.addView(makeQuickSendBtn("Need help", C_CARD_HI, C_CORAL, false, "Need help"), weightMarginLp(1f, dp(2)));
        col.addView(qRow2, fullWidthLp(dp(6)));

        // Compact Wear OS voice-dictation EditText + Send button
        LinearLayout composeRow = new LinearLayout(this);
        composeRow.setOrientation(LinearLayout.HORIZONTAL);
        composeRow.setGravity(Gravity.CENTER_VERTICAL);

        composeEdit = new EditText(this);
        composeEdit.setHint("Say or type…");
        composeEdit.setHintTextColor(C_DIM);
        composeEdit.setTextColor(C_WHITE);
        composeEdit.setTextSize(11.5f);
        composeEdit.setSingleLine(true);
        composeEdit.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(LoraKissCodec.MAX_TEXT_BYTES) });
        composeEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composeEdit.setImeOptions(EditorInfo.IME_ACTION_SEND);
        composeEdit.setPadding(dp(10), dp(7), dp(10), dp(7));
        styleRounded(composeEdit, C_CARD, dp(14), C_LINE);
        composeEdit.setOnEditorActionListener((tv, actionId, event) -> {
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    submitComposeText();
                }
                return true;
            }
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_NULL) {
                submitComposeText();
                return true;
            }
            return false;
        });

        Button sendBtn = makePillButton("Send", C_EMERALD, C_INK, 11f);
        sendBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        sendBtn.setOnClickListener(v -> submitComposeText());

        composeRow.addView(composeEdit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendLp.setMargins(dp(5), 0, 0, 0);
        composeRow.addView(sendBtn, sendLp);
        col.addView(composeRow, fullWidthLp(dp(8)));

        // Live message feed (newest first, up to 20 messages)
        chatFeedContainer = new LinearLayout(this);
        chatFeedContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(chatFeedContainer, fullWidthLp(0));

        sv.addView(col);
        return sv;
    }

    private Button makeQuickSendBtn(String label, int bg, int fg, boolean isPing, String msgText) {
        Button b = makePillButton(label, bg, fg, 10.2f);
        b.setPadding(dp(5), dp(6), dp(5), dp(6));
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setOnClickListener(v -> {
            if (!engine.isConnected()) {
                toast("Connect V4 or enable Demo in Radio");
                selectTab(TAB_RADIO);
                return;
            }
            if (isPing) {
                engine.sendPing();
                toast("Ping sent");
            } else {
                engine.sendMessage(msgText);
            }
        });
        return b;
    }

    private void submitComposeText() {
        String txt = composeEdit.getText().toString().trim();
        if (txt.isEmpty()) {
            hideImeAndRestoreScrollFocus(composeEdit);
            return;
        }
        if (!engine.isConnected()) {
            hideImeAndRestoreScrollFocus(composeEdit);
            toast("Connect Heltec V4 or tap Demo first");
            selectTab(TAB_RADIO);
            return;
        }
        if (engine.sendMessage(txt)) {
            composeEdit.setText("");
        }
        hideImeAndRestoreScrollFocus(composeEdit);
    }

    private void saveCallsign() {
        engine.setCallsign(callsignEdit.getText().toString());
        callsignEdit.setText(engine.getCallsign());
        hideImeAndRestoreScrollFocus(callsignEdit);
        toast("Callsign set to " + engine.getCallsign());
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

    // ------------------------------------------------------------------ Tab 2: Radio

    private View buildRadioPane() {
        ScrollView sv = makeRoundScrollView();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(2), 0, dp(36));

        // Status Card
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(11), dp(9), dp(11), dp(10));
        styleRounded(statusCard, C_CARD, dp(14), C_LINE);

        radioModeTxt = new TextView(this);
        radioModeTxt.setTextColor(C_WHITE);
        radioModeTxt.setTextSize(12.5f);
        radioModeTxt.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        statusCard.addView(radioModeTxt);

        radioBoardTxt = new TextView(this);
        radioBoardTxt.setTextColor(C_CYAN);
        radioBoardTxt.setTextSize(10.2f);
        radioBoardTxt.setPadding(0, dp(2), 0, dp(4));
        statusCard.addView(radioBoardTxt);

        radioMetricsTxt = new TextView(this);
        radioMetricsTxt.setTextColor(C_MUTED);
        radioMetricsTxt.setTextSize(10f);
        radioMetricsTxt.setTypeface(Typeface.MONOSPACE);
        radioMetricsTxt.setPadding(0, 0, 0, dp(8));
        statusCard.addView(radioMetricsTxt);

        LinearLayout btnRow1 = new LinearLayout(this);
        btnRow1.setOrientation(LinearLayout.HORIZONTAL);
        scanBtn = makePillButton("Scan V4", C_EMERALD, C_INK, 11f);
        scanBtn.setOnClickListener(v -> {
            if (engine.isScanning()) engine.stopScan();
            else requestBtPermissionsAndScan();
        });
        demoBtn = makePillButton("Demo", C_CARD_HI, C_AMBER, 11f);
        demoBtn.setOnClickListener(v -> {
            boolean turnOn = (engine.mode != OffGridLoraEngine.LinkMode.DEMO);
            engine.enableDemoMode(turnOn);
            toast(turnOn ? "Demo Loopback active" : "Demo stopped");
        });
        btnRow1.addView(scanBtn, weightMarginLp(1.2f, dp(2)));
        btnRow1.addView(demoBtn, weightMarginLp(1f, dp(2)));
        statusCard.addView(btnRow1, fullWidthLp(dp(5)));

        LinearLayout btnRow2 = new LinearLayout(this);
        btnRow2.setOrientation(LinearLayout.HORIZONTAL);
        disconnectBtn = makePillButton("Disconnect", C_CARD_HI, C_CORAL, 10.5f);
        disconnectBtn.setOnClickListener(v -> {
            engine.disconnect();
            toast("Radio disconnected");
        });
        bgServiceBtn = makePillButton("Bg Link: Off", C_CARD_HI, C_MUTED, 10.5f);
        bgServiceBtn.setOnClickListener(v -> toggleBackgroundService());
        btnRow2.addView(disconnectBtn, weightMarginLp(1f, dp(2)));
        btnRow2.addView(bgServiceBtn, weightMarginLp(1.1f, dp(2)));
        statusCard.addView(btnRow2, fullWidthLp(0));

        col.addView(statusCard, fullWidthLp(dp(8)));

        // Discovered BLE LoRa Nodes
        col.addView(makeSectionHeader("Nearby BLE LoRa Nodes"));
        scannedNodesContainer = new LinearLayout(this);
        scannedNodesContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(scannedNodesContainer, fullWidthLp(dp(8)));

        // Heard Peers
        col.addView(makeSectionHeader("Heard Off-Grid Peers"));
        peersContainer = new LinearLayout(this);
        peersContainer.setOrientation(LinearLayout.VERTICAL);
        col.addView(peersContainer, fullWidthLp(0));

        sv.addView(col);
        return sv;
    }

    // ------------------------------------------------------------------ Tab 3: Setup

    private View buildSetupPane() {
        ScrollView sv = makeRoundScrollView();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, dp(2), 0, dp(38));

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
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    saveCallsign();
                }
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

        // 2. FCC Part 15.247 Info Card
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
        fccDetailTxt.setText("US 915 MHz unlicensed DTS (≥500 kHz BW). Connects directly over BLE Nordic UART to Heltec V4 (0.4.1-mesh) & RNode KISS radios — zero cell service or phone needed.");
        fccDetailTxt.setTextColor(C_MUTED);
        fccDetailTxt.setTextSize(10.2f);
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
        col.addView(fccCard, fullWidthLp(dp(10)));

        // 3. Prominent "iWear Link Pro (iPhone Bridge)" Suite Card
        col.addView(makeSectionHeader("iWear Watch Suite"));
        LinearLayout suiteCard = new LinearLayout(this);
        suiteCard.setOrientation(LinearLayout.VERTICAL);
        suiteCard.setPadding(dp(11), dp(10), dp(11), dp(10));
        styleRounded(suiteCard, C_CARD, dp(14), C_CYAN);

        TextView suiteTitle = new TextView(this);
        suiteTitle.setText("iWear Link Pro (iPhone Bridge)");
        suiteTitle.setTextColor(C_WHITE);
        suiteTitle.setTextSize(12f);
        suiteTitle.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        suiteCard.addView(suiteTitle);

        suiteStatusTxt = new TextView(this);
        suiteStatusTxt.setTextColor(C_MUTED);
        suiteStatusTxt.setTextSize(10.3f);
        suiteStatusTxt.setPadding(0, dp(3), 0, dp(8));
        suiteCard.addView(suiteStatusTxt);

        suiteActionBtn = makePillButton("Open iWear Link Pro", C_CYAN, C_INK, 11.5f);
        suiteActionBtn.setOnClickListener(v -> openOrInstallIWearPro());
        suiteCard.addView(suiteActionBtn, fullWidthLp(0));
        col.addView(suiteCard, fullWidthLp(dp(8)));

        // 4. Footer
        TextView foot = new TextView(this);
        foot.setText("OffGrid Watch v1.1.0 · Zero Internet · 100% Local BLE");
        foot.setTextColor(C_DIM);
        foot.setTextSize(9.5f);
        foot.setGravity(Gravity.CENTER);
        col.addView(foot, fullWidthLp(0));

        sv.addView(col);
        return sv;
    }

    // ------------------------------------------------------------------ Cross-App Suite Bridge

    private boolean isIWearProInstalled() {
        try {
            return getPackageManager().getLaunchIntentForPackage(IWEAR_PRO_PACKAGE) != null;
        } catch (Throwable ignored) {
            return false;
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

        // Not installed -> open Google Play Store listing on watch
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
                toast("Play Store unavailable on this watch");
            }
        }
    }

    // ------------------------------------------------------------------ UI Refresh

    private void selectTab(int idx) {
        activeTab = idx;
        updateUiForegroundFlag();
        chatPane.setVisibility(idx == TAB_CHAT ? View.VISIBLE : View.GONE);
        radioPane.setVisibility(idx == TAB_RADIO ? View.VISIBLE : View.GONE);
        setupPane.setVisibility(idx == TAB_SETUP ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 3; i++) {
            boolean active = (i == idx);
            int accent = (i == TAB_CHAT) ? C_EMERALD : (i == TAB_RADIO ? C_AMBER : C_CYAN);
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
                    : String.format(Locale.US, "● %s · %d peers", engine.deviceName, engine.getPeerCount());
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
        } else {
            strokeCol = C_DIM;
            pillText = "○ Disconnected · Tap Radio";
        }
        linkPill.setText(pillText);
        linkPill.setTextColor(strokeCol == C_DIM ? C_MUTED : C_WHITE);
        styleRounded(linkPill, C_CARD, dp(12), strokeCol);

        if (activeTab == TAB_CHAT) refreshChatPane();
        else if (activeTab == TAB_RADIO) refreshRadioPane();
        else refreshSetupPane();
    }

    private void refreshChatPane() {
        chatOnboardingHost.removeAllViews();
        List<OffGridLoraEngine.RadioMsg> msgs = engine.getMessagesSnapshot();

        if (!engine.isConnected() && msgs.isEmpty()) {
            LinearLayout hero = new LinearLayout(this);
            hero.setOrientation(LinearLayout.VERTICAL);
            hero.setPadding(dp(10), dp(9), dp(10), dp(10));
            styleRounded(hero, C_CARD, dp(14), C_EMERALD);

            TextView t = new TextView(this);
            t.setText("Off-Grid LoRa Ready");
            t.setTextColor(C_WHITE);
            t.setTextSize(12.2f);
            t.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
            t.setGravity(Gravity.CENTER);
            hero.addView(t);

            TextView sub = new TextView(this);
            sub.setText("Pair a Heltec V4 over BLE or try Demo Mode now.");
            sub.setTextColor(C_MUTED);
            sub.setTextSize(10.3f);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(3), 0, dp(7));
            hero.addView(sub);

            LinearLayout ctaRow = new LinearLayout(this);
            ctaRow.setOrientation(LinearLayout.HORIZONTAL);
            Button scanCta = makePillButton("Scan V4", C_EMERALD, C_INK, 10.8f);
            scanCta.setOnClickListener(v -> {
                selectTab(TAB_RADIO);
                requestBtPermissionsAndScan();
            });
            Button demoCta = makePillButton("Try Demo", C_CARD_HI, C_AMBER, 10.8f);
            demoCta.setOnClickListener(v -> {
                engine.enableDemoMode(true);
                toast("Demo Loopback active!");
            });
            ctaRow.addView(scanCta, weightMarginLp(1f, dp(2)));
            ctaRow.addView(demoCta, weightMarginLp(1f, dp(2)));
            hero.addView(ctaRow);

            chatOnboardingHost.addView(hero, fullWidthLp(dp(6)));
        }

        chatFeedContainer.removeAllViews();
        if (msgs.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No LoRa messages yet. Tap Ping or speak a message above.");
            empty.setTextColor(C_DIM);
            empty.setTextSize(10.5f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(6), dp(8), dp(6), dp(8));
            chatFeedContainer.addView(empty);
            return;
        }

        int limit = Math.min(20, msgs.size());
        for (int i = 0; i < limit; i++) {
            OffGridLoraEngine.RadioMsg m = msgs.get(i);
            chatFeedContainer.addView(buildMessageCard(m), fullWidthLp(dp(5)));
        }
    }

    private View buildMessageCard(OffGridLoraEngine.RadioMsg m) {
        int accent = (m.direction == OffGridLoraEngine.RadioMsg.Direction.TX) ? C_CYAN
                : (m.direction == OffGridLoraEngine.RadioMsg.Direction.RX ? C_EMERALD : C_AMBER);
        int border = (accent & 0x55FFFFFF) | 0x22000000;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(10), dp(7), dp(10), dp(7));
        styleRounded(card, C_CARD, dp(12), border);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);

        TextView sender = new TextView(this);
        String dirTag = (m.direction == OffGridLoraEngine.RadioMsg.Direction.TX) ? ("↑ " + m.sender)
                : (m.direction == OffGridLoraEngine.RadioMsg.Direction.RX ? ("↓ " + m.sender) : m.sender);
        sender.setText(dirTag);
        sender.setTextColor(accent);
        sender.setTextSize(10.5f);
        sender.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        sender.setSingleLine(true);
        sender.setEllipsize(TextUtils.TruncateAt.END);

        TextView time = new TextView(this);
        time.setText(hhmmFmt.format(new Date(m.timeMs)));
        time.setTextColor(C_DIM);
        time.setTextSize(9.5f);
        time.setGravity(Gravity.END);

        LinearLayout.LayoutParams senderLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        senderLp.setMargins(0, 0, dp(6), 0);
        hdr.addView(sender, senderLp);
        hdr.addView(time);
        card.addView(hdr);

        TextView body = new TextView(this);
        body.setText(m.text);
        body.setTextColor(C_WHITE);
        body.setTextSize(11.5f);
        body.setPadding(0, dp(2), 0, 0);
        card.addView(body);

        if (m.rssi != 0) {
            TextView rf = new TextView(this);
            String rfStr = (m.direction == OffGridLoraEngine.RadioMsg.Direction.RX)
                    ? String.format(Locale.US, "RSSI %d dBm · SNR %+.1f dB", m.rssi, m.snr)
                    : String.format(Locale.US, "RSSI %d dBm", m.rssi);
            rf.setText(rfStr);
            rf.setTextColor(C_MUTED);
            rf.setTextSize(9.3f);
            rf.setTypeface(Typeface.MONOSPACE);
            rf.setPadding(dp(6), dp(2), dp(6), dp(2));
            styleRounded(rf, C_CARD_HI, dp(8), C_LINE);
            LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rfLp.setMargins(0, dp(4), 0, 0);
            card.addView(rf, rfLp);
        }
        return card;
    }

    private void refreshRadioPane() {
        radioModeTxt.setText(engine.mode.label + " · " + engine.deviceName);
        radioBoardTxt.setText(engine.activePhyLabel);

        String rssiStr = (engine.lastRssi != 0) ? (engine.lastRssi + " dBm") : "--";
        String snrStr = (engine.lastRssi != 0) ? String.format(Locale.US, "%+.1f dB", engine.lastSnr) : "--";
        radioMetricsTxt.setText(String.format(Locale.US,
                "RSSI %s  |  SNR %s\nTX %d  ·  RX %d  ·  Peers %d",
                rssiStr, snrStr, engine.txCount, engine.rxCount, engine.getPeerCount()));

        scanBtn.setText(engine.isScanning() ? "Stop Scan" : "Scan V4");
        demoBtn.setText(engine.mode == OffGridLoraEngine.LinkMode.DEMO ? "Exit Demo" : "Demo");
        disconnectBtn.setEnabled(engine.isConnected() || engine.isScanning()
                || engine.mode == OffGridLoraEngine.LinkMode.CONNECTING);
        disconnectBtn.setAlpha(disconnectBtn.isEnabled() ? 1f : 0.45f);
        bgServiceBtn.setText("Bg Link: " + (engine.backgroundServiceActive ? "On" : "Off"));
        bgServiceBtn.setTextColor(engine.backgroundServiceActive ? C_EMERALD : C_MUTED);

        // Nearby BLE LoRa Nodes
        scannedNodesContainer.removeAllViews();
        List<OffGridLoraEngine.ScannedNode> nodes = engine.getScannedNodesSnapshot();
        if (nodes.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(engine.isScanning()
                    ? "Listening for Heltec V4 / RNode / Meshtastic BLE…"
                    : "Tap Scan V4 to find nearby Nordic UART or Meshtastic nodes.");
            empty.setTextColor(C_DIM);
            empty.setTextSize(10.2f);
            empty.setPadding(dp(4), dp(2), dp(4), dp(4));
            scannedNodesContainer.addView(empty);
        } else {
            for (final OffGridLoraEngine.ScannedNode node : nodes) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                int accent = node.isRNode ? C_EMERALD : (node.isMeshtastic ? C_AMBER : C_CYAN);
                styleRounded(row, C_CARD, dp(12), accent);

                LinearLayout infoCol = new LinearLayout(this);
                infoCol.setOrientation(LinearLayout.VERTICAL);
                TextView name = new TextView(this);
                name.setText(node.name);
                name.setTextColor(C_WHITE);
                name.setTextSize(11.5f);
                name.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                infoCol.addView(name);

                TextView sub = new TextView(this);
                String proto = node.isRNode ? "RNode NUS" : (node.isMeshtastic ? "Meshtastic" : "LoRa BLE");
                sub.setText(proto + " · " + node.rssi + " dBm");
                sub.setTextColor(accent);
                sub.setTextSize(9.8f);
                infoCol.addView(sub);

                TextView tap = new TextView(this);
                tap.setText("Link ›");
                tap.setTextColor(C_WHITE);
                tap.setTextSize(10.5f);
                tap.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);

                row.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(tap);
                row.setOnClickListener(v -> {
                    engine.connect(node);
                    toast("Connecting to " + node.name + "…");
                });
                scannedNodesContainer.addView(row, fullWidthLp(dp(5)));
            }
        }

        // Heard Peers
        peersContainer.removeAllViews();
        List<LoraKissCodec.PeerInfo> peers = engine.getPeersSnapshot();
        if (peers.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No peers heard yet. Send a Ping once linked.");
            empty.setTextColor(C_DIM);
            empty.setTextSize(10.2f);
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
                cs.setTextSize(11.2f);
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
                rf.setTextSize(9.8f);
                rf.setTypeface(Typeface.MONOSPACE);
                card.addView(rf);

                peersContainer.addView(card, fullWidthLp(dp(5)));
            }
        }
    }

    private void refreshSetupPane() {
        applyDtsBtn.setEnabled(engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE
                || engine.mode == OffGridLoraEngine.LinkMode.DEMO);
        applyDtsBtn.setAlpha(applyDtsBtn.isEnabled() ? 1f : 0.45f);

        boolean proInstalled = isIWearProInstalled();
        if (proInstalled) {
            suiteStatusTxt.setText(suiteReferrer.isEmpty()
                    ? "Installed on this watch — jump directly to iPhone notifications, calls & media."
                    : "Suite linked! Jump straight back to iWear Link Pro on your wrist.");
            suiteActionBtn.setText("Open iWear Link Pro");
            styleRounded(suiteActionBtn, C_EMERALD, dp(16), C_EMERALD);
            suiteActionBtn.setTextColor(C_INK);
        } else {
            suiteStatusTxt.setText("Pair your Wear OS watch with an iPhone for ANCS alerts, calls & media — zero cloud.");
            suiteActionBtn.setText("Get iWear Link Pro");
            styleRounded(suiteActionBtn, C_CYAN, dp(16), C_CYAN);
            suiteActionBtn.setTextColor(C_INK);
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
        tv.setTextSize(10.5f);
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
