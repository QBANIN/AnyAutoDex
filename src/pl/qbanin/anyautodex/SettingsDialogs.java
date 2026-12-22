package pl.qbanin.anyautodex;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import java.util.function.IntConsumer;

/** The segmented display-mode control and the one choice dialog every picker uses. */
final class SettingsDialogs {
    private SettingsDialogs() {}

    static Button segment(Context c, String label, String mode, View.OnClickListener onTap) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setMinHeight(Ui.dp(c, 48));
        b.setMinimumHeight(Ui.dp(c, 48));
        b.setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0);
        b.setOnClickListener(onTap);
        return b;
    }

    static void styleSegment(Context c, Button b, boolean selected, boolean disabled) {
        b.setEnabled(!disabled);
        b.setAlpha(disabled ? 0.38f : 1f);
        if (selected && !disabled) {
            b.setTextColor(Ui.onPrimary(c));
            b.setBackground(Ui.round(Ui.primary(c), Ui.dp(c, 8)));
        } else {
            b.setTextColor(Ui.onSurfaceVariant(c));
            b.setBackground(Ui.round(Ui.surfaceContainer(c), Ui.dp(c, 8)));
        }
    }

    static void choose(Context c, String title, String current, String[] items, IntConsumer onPick) {
        int currentIndex = -1;
        for (int i = 0; i < items.length; i++) {
            if (items[i].equals(current)) {
                currentIndex = i;
                break;
            }
        }
        // Custom view, not setMessage + setSingleChoiceItems: on One UI the
        // presence of a message makes the choice list vanish, whatever the
        // builder call order. "Current: ..." as a plain TextView plus a
        // RadioGroup does not depend on that quirk.
        LinearLayout view = new LinearLayout(c);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(Ui.dp(c, 24), Ui.dp(c, 8), Ui.dp(c, 24), Ui.dp(c, 8));
        view.addView(Ui.text(c,
                        c.getString(R.string.common_current_pick, current),
                        14, false, Ui.text2(c)),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        RadioGroup group = new RadioGroup(c);
        group.setOrientation(RadioGroup.VERTICAL);
        for (int i = 0; i < items.length; i++) {
            RadioButton button = new RadioButton(c);
            button.setText(items[i]);
            button.setId(View.generateViewId());
            group.addView(button, new RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i == currentIndex) group.check(button.getId());
        }
        view.addView(group, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(c)
                .setTitle(title)
                .setView(view)
                .setNegativeButton(c.getString(R.string.common_close), null)
                .show();
        for (int i = 0; i < group.getChildCount(); i++) {
            final int index = i;
            group.getChildAt(i).setOnClickListener(v -> {
                dialog.dismiss();
                onPick.accept(index);
            });
        }
    }
}
