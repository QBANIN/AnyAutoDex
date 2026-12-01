package com.mag.anyauto;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * The app's notifications: the persistent "DeX running" line with a Stop action, and the
 * post-boot notice that the session waits for Shizuku. One low-importance channel: the
 * notifications are status, not interruptions.
 */
public final class DexNotice {
    static final String CHANNEL = "anyauto";
    static final int SESSION_ID = 1;
    static final int BOOT_ID = 2;
    static final String ACTION_STOP_DEX = "com.mag.anyauto.action.STOP_DEX";

    private DexNotice() {
    }

    private static NotificationManager nm(Context c) {
        Context app = c.getApplicationContext();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "AnyAuto",
                NotificationManager.IMPORTANCE_LOW));
        return nm;
    }

    /** The session is running: one persistent line with a Stop action. */
    public static void showSession(Context c) {
        Context app = c.getApplicationContext();
        PendingIntent stop = PendingIntent.getBroadcast(app, 0,
                new Intent(ACTION_STOP_DEX).setPackage(app.getPackageName())
                        .setClass(app, DexActions.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm(c).notify(SESSION_ID, new Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_car)
                .setContentTitle("AnyAuto: DeX running")
                .setContentText("The DeX desktop is on the car screen")
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build());
    }

    public static void cancelSession(Context c) {
        c.getApplicationContext().getSystemService(NotificationManager.class).cancel(SESSION_ID);
    }

    /** The phone just booted with DeX as the mode: the session starts when Shizuku is up. */
    public static void showBoot(Context c) {
        Context app = c.getApplicationContext();
        nm(c).notify(BOOT_ID, new Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_car)
                .setContentTitle("AnyAuto: waiting for Shizuku")
                .setContentText("DeX will start automatically once Shizuku is running")
                .setAutoCancel(true)
                .build());
    }
}
