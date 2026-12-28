package pl.qbanin.anyautodex;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Spike-only: {@code am broadcast --receiver-foreground -n pl.qbanin.anyautodex/.DexSpikeReceiver -a …DEX_SPIKE_SET_TEXT --es text 'zażółć'}. */
public final class DexSpikeReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !DexSpikeAccessibilityService.ACTION_SET_TEXT.equals(intent.getAction())) return;
        DexSpikeAccessibilityService svc = DexSpikeAccessibilityService.instance();
        if (svc != null) svc.setFocusedField(intent.getStringExtra("text"));
    }
}
