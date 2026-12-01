package pl.qbanin.anyautodex;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The notification's "Stop" action: stops the DeX session. */
public final class DexActions extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (DexNotice.ACTION_STOP_DEX.equals(intent.getAction())) DexSession.get().stop();
    }
}
