package pl.qbanin.anyautodex;

import android.app.Activity;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;

/**
 * The phone UI's colour and type tokens and the few building
 * blocks every screen uses. Colours are Material You system colours on Android 12+, with
 * fixed fallbacks for Android 10 and 11; text colours come from the DayNight theme.
 */
final class Ui {
    private Ui() {
    }

    static boolean night(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int sys(Context c, int id, int fallback) {
        return Build.VERSION.SDK_INT >= 31 ? c.getColor(id) : fallback;
    }

    static int accent(Context c) {
        return night(c) ? 0xFFADC6FF : 0xFF1F5FBF; // blue, not the device's Material You accent
    }

    static int onAccent(Context c) {
        return night(c) ? 0xFF002F67 : 0xFFFFFFFF;
    }

    static int accentContainer(Context c) {
        return night(c) ? 0xFF274A80 : 0xFFD8E3FF;
    }

    static int onAccentContainer(Context c) {
        return night(c) ? 0xFFD8E3FF : 0xFF0B2D6B;
    }

    static int card(Context c) {
        return night(c) ? sys(c, android.R.color.system_neutral1_800, 0xFF1E2024)
                : sys(c, android.R.color.system_neutral1_50, 0xFFEEF0F6);
    }

    static int errorContainer(Context c) {
        return night(c) ? sys(c, android.R.color.system_error_container_dark, 0xFF601410)
                : sys(c, android.R.color.system_error_container_light, 0xFFF9DEDC);
    }

    static int onErrorContainer(Context c) {
        return night(c) ? sys(c, android.R.color.system_on_error_container_dark, 0xFFFFB4AB)
                : sys(c, android.R.color.system_on_error_container_light, 0xFFBA1A1A);
    }

    static int outline(Context c) {
        return night(c) ? sys(c, android.R.color.system_neutral2_700, 0xFF44474F)
                : sys(c, android.R.color.system_neutral2_200, 0xFFC5C6CC);
    }

    static int text(Context c) {
        return attrColor(c, android.R.attr.textColorPrimary);
    }

    static int text2(Context c) {
        return attrColor(c, android.R.attr.textColorSecondary);
    }

    // ---- Material 3 role aliases over the system colours above (no new AAR) ----
    static int primary(Context c) { return accent(c); }
    static int onPrimary(Context c) { return onAccent(c); }
    static int primaryContainer(Context c) { return accentContainer(c); }
    static int onPrimaryContainer(Context c) { return onAccentContainer(c); }
    static int surface(Context c) { return card(c); }
    static int onSurface(Context c) { return text(c); }
    static int onSurfaceVariant(Context c) { return text2(c); }
    static int error(Context c) {
        return night(c) ? sys(c, android.R.color.system_error_100, 0xFFFFB4AB)
                : sys(c, android.R.color.system_error_700, 0xFFBA1A1A);
    }

    static int surfaceContainer(Context c) {
        return night(c) ? sys(c, android.R.color.system_neutral1_900, 0xFF24272E)
                : sys(c, android.R.color.system_neutral1_100, 0xFFE6E9F0);
    }

    static int outlineVariant(Context c) {
        return night(c) ? sys(c, android.R.color.system_neutral2_600, 0xFF8E9099)
                : sys(c, android.R.color.system_neutral2_400, 0xFFC9CBD2);
    }

    /** 20 sp medium: screen headlines. */
    static TextView headline(Context c, CharSequence s) { return text(c, s, 20, true, onSurface(c)); }

    /** 17 sp medium: card / group titles. */
    static TextView title(Context c, CharSequence s) { return text(c, s, 17, true, onSurface(c)); }

    /** 16 sp regular: primary body copy. */
    static TextView bodyLarge(Context c, CharSequence s) { return text(c, s, 16, false, onSurface(c)); }

    /** 14 sp regular: body copy. */
    static TextView body(Context c, CharSequence s) { return text(c, s, 14, false, onSurface(c)); }

    /** 14 sp medium: buttons and segment labels. */
    static TextView label(Context c, CharSequence s) { return text(c, s, 14, true, onSurface(c)); }

    /** 13 sp regular: hints and captions (minimum secondary-text size). */
    static TextView caption(Context c, CharSequence s) { return text(c, s, 13, false, onSurfaceVariant(c)); }

    /** Secondary action: outlined pill, primary text, 48 dp minimum height. */
    static Button outlined(Context c, String label) {
        Button b = baseButton(c, label, primary(c));
        GradientDrawable g = round(0x00000000, dp(c, 24));
        g.setStroke(dp(c, 1), outlineVariant(c));
        b.setBackground(statefulBackground(c, new RippleDrawable(ColorStateList.valueOf(primary(c) & 0x33FFFFFF), g, null)));
        return b;
    }

    /** System animations off (Settings.Global animator / transition scale == 0). */
    static boolean reducedMotion(Context c) {
        try {
            if (android.provider.Settings.Global.getInt(c.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE) == 0) return true;
        } catch (Exception ignored) {
        }
        try {
            if (android.provider.Settings.Global.getInt(c.getContentResolver(),
                    android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE) == 0) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    /** 200 ms fade between activities; a no-op under reduced motion. */
    static void fade(Activity a) {
        if (!reducedMotion(a)) a.overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private static int attrColor(Context c, int attr) {
        TypedArray a = c.obtainStyledAttributes(new int[]{attr});
        try {
            ColorStateList l = a.getColorStateList(0);
            return l != null ? l.getDefaultColor() : 0xFF000000;
        } finally {
            a.recycle();
        }
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context c, CharSequence s, int sp, boolean medium, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** The one filled (accent) button of a screen or card: a 48 dp pill. */
    static Button filled(Context c, String label) {
        Button b = baseButton(c, label, onAccent(c));
        b.setBackground(statefulBackground(c, new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                round(accent(c), dp(c, 24)), null)));
        return b;
    }

    /** A secondary action: accent text, no fill. */
    static Button textButton(Context c, String label) {
        Button b = baseButton(c, label, accent(c));
        b.setBackground(statefulBackground(c, new RippleDrawable(ColorStateList.valueOf(accent(c) & 0x33FFFFFF),
                null, round(0xFFFFFFFF, dp(c, 24)))));
        b.setMinimumHeight(dp(c, 48)); // a finger-reachable tap target, not just the text height
        return b;
    }

    private static Button baseButton(Context c, String label, int textColor) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        // Disabled = 38% of the text colour (was: identical to enabled). Focus is
        // shown by the RippleDrawable backgrounds set by the callers.
        int disabledColor = (textColor & 0x00FFFFFF) | 0x61000000;
        b.setTextColor(new ColorStateList(
                new int[][]{{-8}, {}}, // -8 = -View.ENABLED_MASK (disabled)
                new int[]{disabledColor, textColor}));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(c, 48));
        b.setMinimumHeight(dp(c, 48));
        b.setPadding(dp(c, 20), 0, dp(c, 20), 0);
        b.setGravity(Gravity.CENTER);
        return b;
    }

    /** StateListDrawable background set AFTER the factory's RippleDrawable (so it is
     *  not overwritten): disabled = 38 % alpha surface, focused = 2 dp primary ring,
     *  otherwise the factory's default drawable. */
    static Drawable statefulBackground(Context c, Drawable def) {
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.RECTANGLE);
        ring.setStroke(dp(c, 2), primary(c));
        ring.setCornerRadius(dp(c, 24));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{-8}, new ColorDrawable((surface(c) & 0x00FFFFFF) | 0x61000000));
        bg.addState(new int[]{1}, ring); // 1 = View.FOCUSED
        bg.addState(new int[]{}, def);
        return bg;
    }

    static Drawable icon(Context c, int res, int tint) {
        Drawable d = c.getDrawable(res).mutate();
        d.setTint(tint);
        return d;
    }
}
