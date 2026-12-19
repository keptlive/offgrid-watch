package com.iwearlink.offgrid;

import androidx.annotation.NonNull;
import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.Locale;

/**
 * Jetpack Wear OS Tile for OffGrid Radio — live Heltec V4 RSSI/node status and 1-tap access to
 * Radio, RF Config, and Suite.
 */
public final class OffGridTileService extends TileService {

    private static final String RESOURCES_VERSION = "2";

    private static final int COL_BG      = 0xFF000000;
    private static final int COL_CARD    = 0xFF121821;
    private static final int COL_CARD_HI = 0xFF1C2736;
    private static final int COL_WHITE   = 0xFFF2F6FA;
    private static final int COL_MUTED   = 0xFF8EA1B5;
    private static final int COL_EMERALD = 0xFF34D399;
    private static final int COL_CYAN    = 0xFF38BDF8;
    private static final int COL_AMBER   = 0xFFF59E0B;
    private static final int COL_INK     = 0xFF061018;

    @NonNull
    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(@NonNull RequestBuilders.TileRequest requestParams) {
        return CallbackToFutureAdapter.getFuture(completer -> {
            TileBuilders.Tile tile = new TileBuilders.Tile.Builder()
                    .setResourcesVersion(RESOURCES_VERSION)
                    .setFreshnessIntervalMillis(15L * 60L * 1000L)
                    .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(buildLayout()))
                    .build();
            completer.set(tile);
            return "offgrid_watch_tile_request";
        });
    }

    @NonNull
    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(
            @NonNull RequestBuilders.ResourcesRequest requestParams) {
        return CallbackToFutureAdapter.getFuture(completer -> {
            completer.set(new ResourceBuilders.Resources.Builder()
                    .setVersion(RESOURCES_VERSION)
                    .build());
            return "offgrid_watch_tile_resources";
        });
    }

    private LayoutElementBuilders.LayoutElement buildLayout() {
        OffGridLoraEngine engine = OffGridLoraEngine.get(this);
        String statusLine;
        int statusColor;
        if (engine.mode == OffGridLoraEngine.LinkMode.BLE_RNODE) {
            statusLine = (engine.lastRssi != 0)
                    ? String.format(Locale.US, "V4 · %d dBm · %dp", engine.lastRssi, engine.getPeerCount())
                    : String.format(Locale.US, "%s · %dp", engine.deviceName, engine.getPeerCount());
            statusColor = COL_EMERALD;
        } else if (engine.mode == OffGridLoraEngine.LinkMode.BLE_MESHTASTIC) {
            statusLine = (engine.bleRssi != 0)
                    ? String.format(Locale.US, "Mesh BLE · %d dBm", engine.bleRssi)
                    : "Mesh BLE Linked";
            statusColor = COL_CYAN;
        } else if (engine.mode == OffGridLoraEngine.LinkMode.DEMO) {
            statusLine = String.format(Locale.US, "Demo · %d dBm · %dp", engine.lastRssi, engine.getPeerCount());
            statusColor = COL_AMBER;
        } else if (engine.hasSavedRadio()) {
            String saved = engine.getSavedRadioName().isEmpty()
                    ? engine.getSavedRadioAddr() : engine.getSavedRadioName();
            statusLine = "Saved: " + saved;
            statusColor = COL_CYAN;
        } else {
            statusLine = "918.5 MHz LoRa Radio";
            statusColor = COL_CYAN;
        }

        LayoutElementBuilders.Column content = new LayoutElementBuilders.Column.Builder()
                .setWidth(DimensionBuilders.wrap())
                .setHeight(DimensionBuilders.wrap())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(text("OffGrid Radio", 15f, COL_WHITE, LayoutElementBuilders.FONT_WEIGHT_BOLD))
                .addContent(vSpacer(3f))
                .addContent(text(statusLine, 10.5f, statusColor, LayoutElementBuilders.FONT_WEIGHT_MEDIUM))
                .addContent(vSpacer(10f))
                .addContent(actionPill("Radio", 144f, 38f, 19f, COL_EMERALD, COL_INK, 12.5f,
                        "tile_radio", MainActivity.TAB_NAME_RADIO))
                .addContent(vSpacer(7f))
                .addContent(new LayoutElementBuilders.Row.Builder()
                        .setWidth(DimensionBuilders.wrap())
                        .setHeight(DimensionBuilders.wrap())
                        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                        .addContent(actionPill("RF Config", 76f, 34f, 17f, COL_CARD_HI, COL_WHITE, 10.5f,
                                "tile_config", MainActivity.TAB_NAME_CONFIG))
                        .addContent(hSpacer(6f))
                        .addContent(actionPill("Suite", 62f, 34f, 17f, COL_CARD, COL_MUTED, 10.5f,
                                "tile_suite", MainActivity.TAB_NAME_SUITE))
                        .build())
                .build();

        return new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHeight(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(COL_BG))
                                .build())
                        .build())
                .addContent(content)
                .build();
    }

    private LayoutElementBuilders.LayoutElement actionPill(
            String label, float widthDp, float heightDp, float radiusDp,
            int fillColor, int textColor, float textSp,
            String clickId, String tabName) {
        ModifiersBuilders.Modifiers mods = new ModifiersBuilders.Modifiers.Builder()
                .setBackground(new ModifiersBuilders.Background.Builder()
                        .setColor(ColorBuilders.argb(fillColor))
                        .setCorner(new ModifiersBuilders.Corner.Builder()
                                .setRadius(DimensionBuilders.dp(radiusDp))
                                .build())
                        .build())
                .setClickable(new ModifiersBuilders.Clickable.Builder()
                        .setId(clickId)
                        .setOnClick(launchTabAction(tabName))
                        .build())
                .build();

        return new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.dp(widthDp))
                .setHeight(DimensionBuilders.dp(heightDp))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(mods)
                .addContent(text(label, textSp, textColor, LayoutElementBuilders.FONT_WEIGHT_BOLD))
                .build();
    }

    private ActionBuilders.Action launchTabAction(String tabName) {
        ActionBuilders.AndroidActivity activity = new ActionBuilders.AndroidActivity.Builder()
                .setPackageName(getPackageName())
                .setClassName(MainActivity.class.getName())
                .addKeyToExtraMapping(MainActivity.EXTRA_OPEN_TAB,
                        new ActionBuilders.AndroidStringExtra.Builder()
                                .setValue(tabName)
                                .build())
                .build();
        return new ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(activity)
                .build();
    }

    private static LayoutElementBuilders.LayoutElement text(String s, float sp, int color, int weight) {
        return new LayoutElementBuilders.Text.Builder()
                .setText(s)
                .setMaxLines(1)
                .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                        .setSize(DimensionBuilders.sp(sp))
                        .setColor(ColorBuilders.argb(color))
                        .setWeight(weight)
                        .build())
                .build();
    }

    private static LayoutElementBuilders.LayoutElement vSpacer(float dp) {
        return new LayoutElementBuilders.Spacer.Builder()
                .setWidth(DimensionBuilders.dp(1f))
                .setHeight(DimensionBuilders.dp(dp))
                .build();
    }

    private static LayoutElementBuilders.LayoutElement hSpacer(float dp) {
        return new LayoutElementBuilders.Spacer.Builder()
                .setWidth(DimensionBuilders.dp(dp))
                .setHeight(DimensionBuilders.dp(1f))
                .build();
    }
}
