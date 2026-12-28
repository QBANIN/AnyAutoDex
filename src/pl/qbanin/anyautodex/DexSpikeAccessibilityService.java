package pl.qbanin.anyautodex;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

/**
 * Spike-only (PRIV-298): proves {@code AccessibilityNodeInfo.ACTION_SET_TEXT}
 * can fill a focused text field on a DeX display without touch.
 * Enable it in Settings &gt; Accessibility, focus a field on DeX, then:
 * <pre>am broadcast --receiver-foreground -n pl.qbanin.anyautodex/.DexSpikeReceiver -a pl.qbanin.anyautodex.DEX_SPIKE_SET_TEXT --es text 'zażółć'</pre>
 * ({@link DexSpikeReceiver} calls {@link #setFocusedField(String)} on the
 * live instance; the result is in {@link #lastResult} / logcat).
 * Prefers a non-default display (DeX) over the phone's display 0.
 */
public final class DexSpikeAccessibilityService extends AccessibilityService {
    private static final String TAG = "DexSpikeA11y";
    public static final String ACTION_SET_TEXT = "pl.qbanin.anyautodex.DEX_SPIKE_SET_TEXT";
    /** Last result: "ok" or "no field" / "set failed". */
    public static volatile String lastResult = "";
    private static volatile DexSpikeAccessibilityService instance;

    public static DexSpikeAccessibilityService instance() { return instance; }

    @Override
    protected void onServiceConnected() { instance = this; }

    @Override
    public void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // No-op: the spike only needs the node tree on demand.
    }

    @Override
    public void onInterrupt() {
    }

    /** Sets the focused EditText's text on a DeX (non-default) window first. */
    public boolean setFocusedField(String text) {
        for (AccessibilityWindowInfo w : getWindows()) {
            if (w.getDisplayId() == 0) continue; // phone display, not DeX
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            AccessibilityNodeInfo field = findFocusedEditText(root);
            if (field != null) {
                boolean ok = apply(field, text);
                field.recycle();
                root.recycle();
                return ok;
            }
            root.recycle();
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            lastResult = "no root";
            Log.i(TAG, "no root");
            return false;
        }
        AccessibilityNodeInfo field = findFocusedEditText(root);
        if (field == null) {
            lastResult = "no field";
            Log.i(TAG, "no focused EditText");
            root.recycle();
            return false;
        }
        boolean ok = apply(field, text);
        field.recycle();
        root.recycle();
        return ok;
    }

    private boolean apply(AccessibilityNodeInfo field, String text) {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        lastResult = ok ? "ok" : "set failed";
        Log.i(TAG, "ACTION_SET_TEXT -> " + lastResult);
        return ok;
    }

    private static AccessibilityNodeInfo findFocusedEditText(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isFocused() && node.isEditable()) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findFocusedEditText(child);
            if (found != null) return found;
            child.recycle();
        }
        return null;
    }
}
