package com.filedrop.app;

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
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;

import com.filedrop.app.core.Transfer;

/** Keeps the process, CPU and Wi-Fi alive while receiving is on or a transfer is running. */
public class TransferService extends Service {
    private static final String CH = "transfers", ALERT = "incoming";
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private WifiManager.MulticastLock multicast;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        public void run() {
            Engine e = Engine.get(TransferService.this);
            if (!e.needsService()) { stopSelf(); return; }
            manager(TransferService.this).notify(1, build());
            handler.postDelayed(this, 1000);
        }
    };

    static NotificationManager manager(Context c) {
        NotificationManager m = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        m.createNotificationChannel(new NotificationChannel(CH, "Transfers", NotificationManager.IMPORTANCE_LOW));
        m.createNotificationChannel(new NotificationChannel(ALERT, "Incoming requests", NotificationManager.IMPORTANCE_HIGH));
        return m;
    }

    private static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    }

    static void alertIncoming(Context c, String peer) {
        manager(c).notify(2, new NotificationCompat.Builder(c, ALERT)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Incoming files")
                .setContentText(peer + " wants to send you files. Tap to review.")
                .setContentIntent(open(c)).setAutoCancel(true).build());
    }

    static void clearAlert(Context c) { manager(c).cancel(2); }

    private Notification build() {
        Transfer t = Engine.get(this).current();
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("FILEDROP").setContentIntent(open(this))
                .setOngoing(true).setOnlyAlertOnce(true);
        if (t != null && !t.finished()) {
            int pct = t.total > 0 ? (int) (t.done * 100 / t.total) : 0;
            b.setContentText((t.sending ? "Sending " : "Receiving ") + pct + "%").setProgress(100, pct, false);
        } else b.setContentText("Ready to receive files");
        return b.build();
    }

    @Override public void onCreate() {
        super.onCreate();
        manager(this);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "filedrop:transfer");
        wake.acquire(6 * 60 * 60 * 1000L);
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "filedrop:wifi");
            wifi.acquire();
            multicast = wm.createMulticastLock("filedrop:discovery");
            multicast.acquire();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, build());
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 1000);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(tick);
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        if (multicast != null && multicast.isHeld()) multicast.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
