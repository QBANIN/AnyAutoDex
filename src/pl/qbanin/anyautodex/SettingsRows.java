package pl.qbanin.anyautodex;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** The building blocks every settings screen is made of: cards, rows, icons and headers. */
final class SettingsRows {
    private SettingsRows() {}

    static LinearLayout iconContainer(Context c, int iconRes, int bg, int tint) {
        LinearLayout box = new LinearLayout(c);
        box.setBackground(Ui.round(bg, Ui.dp(c, 12)));
        box.setGravity(Gravity.CENTER);
        box.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(Ui.icon(c, iconRes, tint));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(iv, new LinearLayout.LayoutParams(Ui.dp(c, 24), Ui.dp(c, 24)));
        return box;
    }

    static ImageView chevron(Context c, int tint) {
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(Ui.icon(c, R.drawable.ic_chevron_right, tint));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        iv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, 24), Ui.dp(c, 24)));
        return iv;
    }

    static void sectionLabel(Context c, LinearLayout target, String label) {
        TextView h = Ui.label(c, label);
        h.setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 8));
        target.addView(h);
    }

    static TextView groupHeader(Context c, String label) {
        TextView h = Ui.title(c, label);
        // One line on narrow screens: current titles fit at 288 dp, so c
        // only keeps a future (or large-font) title from wrapping, not cutting.
        h.setSingleLine(true);
        h.setEllipsize(TextUtils.TruncateAt.END);
        h.setPadding(0, Ui.dp(c, 24), 0, Ui.dp(c, 8));
        return h;
    }

    static LinearLayout labelWithSubtitle(Context c, String label, String subtitle) {
        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView l = Ui.text(c, label, 14, false, Ui.text(c));
        left.addView(l, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (subtitle != null) {
            TextView s = Ui.text(c, subtitle, 13, false, Ui.text2(c));
            s.setPadding(0, Ui.dp(c, 2), 0, 0);
            left.addView(s, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return left;
    }

    static LinearLayout optionRow(Context c, String label, String subtitle, String value, View.OnClickListener tap) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c, 56));
        row.setPadding(Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8));
        row.setTag("row");
        if (tap != null) {
            row.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Ui.primary(c) & 0x1AFFFFFF),
                    null, Ui.round(0x00000000, 0)));
        }
        row.addView(labelWithSubtitle(c, label, subtitle),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (value != null) {
            TextView v = Ui.text(c, value, 12, false, Ui.text2(c));
            row.addView(v);
        }
        if (tap != null) {
            row.setContentDescription(label);
            row.setOnClickListener(tap);
        }
        return row;
    }

    static LinearLayout switchRow(Context c, String label, String subtitle, boolean on, Switch.OnCheckedChangeListener l) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(c, 56));
        row.setPadding(Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8));
        row.setTag("row");
        row.addView(labelWithSubtitle(c, label, subtitle),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(c);
        sw.setContentDescription(label);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener(l);
        row.addView(sw);
        // The whole row is the target, not just the switch thumb.
        row.setOnClickListener(v -> sw.toggle());
        return row;
    }

    static LinearLayout card(Context c) {
        return new RowCard(c);
    }

    static LinearLayout.LayoutParams margins(Context c, int h, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(h, top, h, 0);
        return lp;
    }

private static final class RowCard extends LinearLayout {
    RowCard(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setPadding(Ui.dp(c, 16), Ui.dp(c, 4), Ui.dp(c, 16), Ui.dp(c, 4));
        setBackground(Ui.round(Ui.surface(c), Ui.dp(c, 16)));
        setLayoutParams(margins(c, Ui.dp(c, 16), Ui.dp(c, 8)));
    }

    @Override
    public void addView(View child) {
        if (child.getTag() == "row" && getChildCount() > 0
                && getChildAt(getChildCount() - 1).getTag() == "row") {
            View divider = new View(getContext());
            divider.setBackgroundColor(Ui.outlineVariant(getContext()));
            divider.setLayoutParams(new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(getContext(), 1)));
            addView(divider, getChildCount());
        }
        super.addView(child);
    }
}

    static String cap(String s) {
        return s == null || s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
