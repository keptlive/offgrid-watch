package com.iwearlink.offgrid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.Locale;

/**
 * Optional `connectedDevice` foreground service keeping the Heltec V4 / RNode BLE link alive
 * while the watch display sleeps, and posting Wear OS notifications when LoRa messages arrive.
 */
public final class LoraLinkService extends Service implements OffGridLoraEngine.Listener {

    public static final String CH_SERVICE  = "offgrid_link_service";
    public static final String CH_MESSAGES = "offgrid_lora_messages";

    public static final String ACTION_START = "com.iwearlink.offgrid.SERVICE_START";
    public static final String ACTION_STOP  = "com.iwearlink.offgrid.SERVICE_STOP";

    private static final int SERVICE_NOTIF_ID = 3101;
    private static final int MSG_NOTIF_BASE   = 3200;

    private OffGridLoraEngine engine;
    private NotificationManager nm;
    private Vibrator vibrator;
    private int msgSeq = 0;

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, LoraLinkService.class);
        i.setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    public static void stop(Context ctx) {
        Intent i = new Intent(ctx, LoraLinkService.class);
        i.setAction(ACTION_STOP);
        ctx.startService(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        engine = OffGridLoraEngine.get(this);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        ensureChannels();
        engine.addListener(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null && intent.getAction() != null) ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            engine.backgroundServiceActive = false;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        engine.backgroundServiceActive = true;
        Notification ongoing = buildOngoingNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(SERVICE_NOTIF_ID, ongoing, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(SERVICE_NOTIF_ID, ongoing);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (engine != null) {
            engine.backgroundServiceActive = false;
            engine.removeListener(this);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onLoraStateChanged() {
        if (nm != null && engine.backgroundServiceActive) {
            try { nm.notify(SERVICE_NOTIF_ID, buildOngoingNotification()); } catch (Exception ignored) {}
        }
    }

    @Override
    public void onIncomingRadioMessage(OffGridLoraEngine.RadioMsg msg) {
        if (msg == null || msg.direction != OffGridLoraEngine.RadioMsg.Direction.RX) return;
        vibrateCrisp();
        postIncomingMessageNotification(msg);
    }

    private void ensureChannels() {
        if (nm == null || Build.VERSION.SDK_INT < 26) return;
        NotificationChannel svc = new NotificationChannel(
                CH_SERVICE, "LoRa Radio Link", NotificationManager.IMPORTANCE_MIN);
        svc.setShowBadge(false);
        nm.createNotificationChannel(svc);

        NotificationChannel msgs = new NotificationChannel(
                CH_MESSAGES, "Incoming LoRa Messages", NotificationManager.IMPORTANCE_HIGH);
        msgs.enableVibration(false);
        nm.createNotificationChannel(msgs);
    }

    private Notification buildOngoingNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        open.putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_NAME_RADIO);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String title = "OffGrid Watch · " + engine.mode.label;
        String detail = engine.isConnected()
                ? String.format(Locale.US, "%s · %d peers", engine.deviceName, engine.getPeerCount())
                : engine.statusText;

        return new Notification.Builder(this, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(detail)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void postIncomingMessageNotification(OffGridLoraEngine.RadioMsg msg) {
        if (nm == null) return;
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        open.putExtra(MainActivity.EXTRA_OPEN_TAB, MainActivity.TAB_NAME_CHAT);
        PendingIntent pi = PendingIntent.getActivity(
                this, 10 + (msgSeq % 20), open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String rfMeta = (msg.rssi != 0)
                ? String.format(Locale.US, " (%d dBm · %+.1f dB)", msg.rssi, msg.snr)
                : "";
        Notification n = new Notification.Builder(this, CH_MESSAGES)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(msg.sender + rfMeta)
                .setContentText(msg.text)
                .setStyle(new Notification.BigTextStyle().bigText(msg.text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(MSG_NOTIF_BASE + (msgSeq++ % 8), n);
        } catch (Exception ignored) {}
    }

    private void vibrateCrisp() {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 45, 55, 70}, -1));
            } else {
                vibrator.vibrate(new long[]{0, 45, 55, 70}, -1);
            }
        } catch (Exception ignored) {}
    }
}
