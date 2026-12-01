package com.mag.anyauto;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * The phone rebooted with DeX as the display mode: Shizuku starts on boot (when its setting
 * says so) but only seconds after the system settles, so a session started at boot time would
 * fail with "Shizuku isn't running". We therefore tell the user once; DexSession retries by
 * itself when Shell reports Shizuku READY (DexSession.onShizukuChanged).
 */
public final class ShizukuBoot extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        Context app = context.getApplicationContext();
        if (!Prefs.displayModeIsDex(app)) return; // DeX is not the mode: nothing to retry
        Log.i("AnyAuto.dex", "boot completed with DeX mode: notifying about Shizuku");
        DexNotice.showBoot(app);
    }
}
