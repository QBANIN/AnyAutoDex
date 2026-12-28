package pl.qbanin.anyautodex;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Spike-only (PRIV-298): proves {@code AccessibilityNodeInfo.ACTION_SET_TEXT}
 * can fill a focused text field on a DeX display without touch.
 * Enable it in Settings &gt; Accessibility, focus a field on DeX, then
 * {@link #setFocusedField(String)} (e.g. from a test shell intent).
 */
public final class DexSpikeAccessibilityService extends AccessibilityService {
    private static final String TAG = "DexSpikeA11y";
    /** Last result: "ok" or "no field" / "set failed". */
    public static volatile String lastResult = "";

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // No-op: the spike only needs the node tree on demand.
    }

    @Override
    public void onInterrupt() {
    }

    /** Sets the focused EditText's text. Returns true on success. */
    public boolean setFocusedField(String text) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            lastResult = "no root";
            return false;
        }
        AccessibilityNodeInfo field = findFocusedEditText(root);
        if (field == null) {
            lastResult = "no field";
            Log.i(TAG, "no focused EditText");
            return false;
        }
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
            AccessibilityNodeInfo found = findFocusedEditText(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }
}
