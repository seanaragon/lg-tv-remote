package com.tvremote.lg;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Lightweight foreground service that keeps the TV WebSocket alive even when the phone screen is off
 * or the app is in the background, preventing Android Doze / App Freezer and LG webOS idle timeouts.
 */
public class KeepAliveService extends Service {
    public static final String ACTION_START = "com.tvremote.lg.KEEP_ALIVE_START";
    public static final String ACTION_STOP = "com.tvremote.lg.KEEP_ALIVE_STOP";
    public static final String EXTRA_TV_NAME = "tv_name";

    private static final String CHANNEL_ID = "tv_remote_keep_alive";
    private static final int NOTIF_ID = 1001;
    private static final long TICK_MS = 25000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WifiManager.WifiLock wifiLock;
    private boolean running;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            MainActivity.nativeKeepAliveTick();
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            MainActivity.onUserDisconnect();
            stopSelf();
            return START_NOT_STICKY;
        }
        String tvName = intent != null ? intent.getStringExtra(EXTRA_TV_NAME) : null;
        if (tvName == null || tvName.isEmpty()) tvName = "LG TV";

        ensureChannel();
        Notification notif = buildNotification(tvName);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }

        acquireWifiLock();
        if (!running) {
            running = true;
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, TICK_MS);
        }
        return START_STICKY;
    }

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "TV Connection", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Keeps the remote connected to your LG TV");
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String tvName) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stop = new Intent(this, KeepAliveService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_remote)
                .setContentTitle("TV Remote")
                .setContentText("Connected to " + tvName)
                .setContentIntent(openPi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "Disconnect", stopPi).build());
        return b.build();
    }

    @SuppressWarnings("deprecation")
    private void acquireWifiLock() {
        if (wifiLock != null && wifiLock.isHeld()) return;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "tvremote:keepalive");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        } catch (Exception ignored) { }
    }

    private void releaseWifiLock() {
        if (wifiLock != null) {
            try { if (wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) { }
            wifiLock = null;
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(tick);
        releaseWifiLock();
        super.onDestroy();
    }
}
