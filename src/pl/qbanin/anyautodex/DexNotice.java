package pl.qbanin.anyautodex;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * The app's notifications: the persistent "DeX running" line with a Stop action.
 * One low-importance channel: the
 * notifications are status, not interruptions.
 */
public final class DexNotice {
    static final String CHANNEL = "anyauto";
    static final int SESSION_ID = 1;
    static final String ACTION_STOP_DEX = "pl.qbanin.anyautodex.action.STOP_DEX";

    private DexNotice() {
    }

    private static NotificationManager nm(Context c) {
        Context app = c.getApplicationContext();
        NotificationManager nm = app.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, app.getString(R.string.common_anyauto),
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
                .setContentTitle(app.getString(R.string.notice_dex_running))
                .setContentText(app.getString(R.string.notice_dex_running_body))
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, app.getString(R.string.common_stop), stop).build())
                .build());
    }

    public static void cancelSession(Context c) {
        c.getApplicationContext().getSystemService(NotificationManager.class).cancel(SESSION_ID);
    }

}
