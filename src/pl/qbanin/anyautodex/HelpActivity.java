package pl.qbanin.anyautodex;

import android.app.ActionBar;
import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Help: set-up, what happens while in the car, the limits. */
public final class HelpActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Help");
        ActionBar ab = getActionBar();
        if (ab != null) ab.setDisplayHomeAsUpEnabled(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(8), dp(16), dp(16));

        heading(col, "Set up");
        para(col, "1. Install Shizuku, or a Shizuku fork such as Shevery, and start it (Wireless debugging, then Start). It has to be started again after every reboot.");
        para(col, "2. For a car, install AnyAutoDex with UnknownAuto: Android Auto only runs apps installed from Google Play. The desktop head unit doesn't check.");
        para(col, "3. Choose the apps for the car. Try shows an app at car size on this phone.");
        para(col, "4. In the car, open AnyAutoDex and pick an app. AnyAutoDex's navigation bar runs down the left of the car screen: Back, Apps, Keyboard, Close and Hide. To have it on the right, choose Settings → In the car → Advanced → Navigation bar side.");

        heading(col, "While an app is on the car screen");
        para(col, "On many phones the car screen runs on its own and the phone is left alone: lock it or use it as usual. Where the car screen would sleep with the phone (Android 17 on a Pixel, for example), the phone stays awake with its screen off. The power button still puts it to sleep; the car screen then pauses until you tap it. When Android Auto stops showing AnyAutoDex, the phone goes back to how it was.");
        para(col, "To use the phone at the same time, turn on Settings → Keep the phone's screen on.");
        para(col, "If your phone turns its screen straight back on, or goes to sleep, when AnyAutoDex turns it off, AnyAutoDex stops doing that so the screen doesn't flicker, and turns on Keep the phone's screen on for later drives.");
        para(col, "Tap a text field and the keyboard opens on the car screen. The Keyboard button opens it for the selected text field, or closes it. To type on the phone instead, choose Settings → In the car → Keyboard → On the phone; the phone's screen then stays on.");
        para(col, "Back is the app's own Back. Apps goes to the apps grid. Close closes the app, like swiping it away in Recents. Hide gives the app the whole width; Android Auto's round bar button at the top of the car screen brings the bar back.");
        para(col, "That bar button is Android Auto's own: it floats over the app until it hides, and a tap on the screen shows it again. Beside a media card (Android Auto's split screen) the app also fills the band under that button. To keep it out of the app's way, turn off Settings → In the car → Full screen in the car.");
        if (Stretch.available()) {
            para(col, "Apps made only for portrait, such as Amap or Bilibili, are stretched to fill the car screen. If one looks wrong that way, turn off Settings → In the car → Stretch portrait apps: they then stand upright in a column in the middle.");
            if (Stretch.byApp()) {
                para(col, "On Android 15 this is set app by app and counts from the app's next start: if an app that was already open still stands in a column, or stays stretched after you turn the setting off, tap Close on the car screen and open it again.");
            }
        } else {
            para(col, "Apps made only for portrait stand upright in a column in the middle of the car screen. Android 15 and newer can stretch them to fill it.");
        }

        heading(col, "Cars without a touch screen");
        para(col, "With a rotary knob or a touchpad, select Android Auto's pan button (✥) at the bottom right and press: a ring, AnyAutoDex's pointer, appears. Push the knob to move it; quick pushes go further. Press the knob to click where the ring is, and press the pan button again for the next click.");
        para(col, "Push past the top or bottom edge to scroll. Push the ring into the navigation bar and it lands on a button; up and down go from button to button. The car's Back button is the app's Back, and once you have used the pointer, Android Auto's buttons include Apps too.");
        para(col, "After 10 seconds without the knob, Android Auto hides its buttons and the ring goes away. The next press of the pan button then clicks nothing; press it again to bring the ring back.");
        para(col, "No pan button? Some wireless adapters tell Android Auto that the car has a touch screen. Turn on Settings → In the car → Advanced → Pointer buttons (knob): Android Auto's buttons get Pointer (push the knob up to reach them), which turns them into Tap, Done and four arrows. Press an arrow to move the ring (quick presses go further), then Tap to click there. An arrow at the edge scrolls, and Done brings the usual buttons back. After 10 seconds without the knob, the focus goes back to Tap.");

        heading(col, "Updates");
        para(col, "When you open AnyAutoDex, it looks for a new version on GitHub. When one is ready, tap Update on the Home screen, then Install in UnknownAuto, so Android Auto keeps accepting AnyAutoDex. Nothing runs in the background. Turn it off with Settings → Updates → Check for updates automatically.");

        heading(col, "Limits");
        para(col, "Apps that protect their windows (banking, DRM video, incognito tabs) show black.");
        para(col, "The Keyboard button needs Android 11 or newer.");
        para(col, "Apps on the car screen skip the phone's lock.");
        para(col, "There is one car display, so Try is unavailable while AnyAutoDex is on the car screen.");

        Button ua = Ui.textButton(this, MainActivity.unknownAutoLabel(this));
        ua.setOnClickListener(v -> MainActivity.openUnknownAuto(this));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        col.addView(ua, lp);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(col);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars()).top
                    : insets.getSystemWindowInsetTop();
            int bottom = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars()).bottom
                    : insets.getSystemWindowInsetBottom();
            v.setPadding(0, top, 0, bottom);
            return insets;
        });
        setContentView(scroll);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void heading(LinearLayout col, String s) {
        TextView t = Ui.text(this, s, 16, true, Ui.text(this));
        t.setPadding(0, dp(20), 0, dp(4));
        col.addView(t);
    }

    private void para(LinearLayout col, String s) {
        TextView t = Ui.text(this, s, 14, false, Ui.text2(this));
        t.setPadding(0, dp(4), 0, dp(4));
        t.setLineSpacing(0, 1.15f);
        col.addView(t);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
