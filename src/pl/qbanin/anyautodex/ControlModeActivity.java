package pl.qbanin.anyautodex;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The phone's control surface for the car screen (spec PRIV-9): while AnyAuto is on the car,
 * the phone shows nothing of the app itself — the top 55% is a touchpad (a finger's distance
 * moves the pointer on the car screen, a tap clicks where it is) and the bottom 45% is a
 * keyboard that types into the focused field. The phone's screen stays on and rotation is
 * locked to portrait (the car screen is untouched by that); the system back exits and the
 * cursor's position on the car screen is kept.
 *
 * <p>States (spec §6): ready (the screen shows something), connecting (the car has the display
 * but it is not showing yet), no screen (no car display at all) and focus lost (another app
 * was in front when we came back — a touch brings the mode back).
 */
public final class ControlModeActivity extends Activity {
    // gesture thresholds, in the spec's dp (converted to px in the views)
    private static final float TAP_SLOP_DP = 10;    // a tap moves less than this
    private static final float DEADZONE_DP = 4;     // finger tremor this small does not move the cursor
    private static final long TAP_MAX_MS = 300;     // longer = not a tap
    private static final long LONG_PRESS_MS = 500;  // held this long = right click
    private static final long DOT_HIDE_MS = 1000;   // the cursor dot fades after this without a move
    private static final long STATE_POLL_MS = 2000; // how often to re-check the car screen's state

    // the keyboard rows (letters layer, PL has Ś in the first row, EN does not)
    private static final String[][] PL_ROWS = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "ś"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"shift", "z", "x", "c", "v", "b", "n", "m", "del"},
    };
    private static final String[][] EN_ROWS = {
            {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"},
            {"a", "s", "d", "f", "g", "h", "j", "k", "l"},
            {"shift", "z", "x", "c", "v", "b", "n", "m", "del"},
    };
    // the symbols layer (#): digits with Ó top-right of them, punctuation, Ó is a Polish letter
    private static final String[][] SYM_ROWS = {
            {"0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "Ó"},
            {".", ",", ";", ":", "!", "?", "'", "\"", "(", ")", "&"},
            {"%", "$", "#", "@", "/", "+", "-", "=", "<", ">", "del"},
    };

    private final Handler h = new Handler(Looper.getMainLooper());
    private Mirror mirror;             // the car's Mirror, or null (re-read on every state update)
    private boolean keysEnabled;
    private boolean focusLost;         // another app was in front when we last paused
    private int shift;                 // 0 = off, 1 = one next letter, 2 = locked (spec §4.1)
    private boolean langPl = true;     // the keyboard's language (PL default, spec §4.1)
    private TouchpadView pad;
    private TextView langKey, chip;
    private Key shiftKey; // Key (not just TextView): it has locked/repaint()
    private LinearLayout lettersRoot, symbolsRoot;
    private LinearLayout connectingBox, emptyBox;
    private FrameLayout focusBox;
    private final List<Key> keys = new ArrayList<>();
    private final Runnable stateChanged = this::updateState;
    private final Runnable hideDot = () -> pad.setDot(-1, -1);
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            updateState();
            h.postDelayed(this, STATE_POLL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Shell.init(this);
        setTitle("");
        // the user is touching the phone: its screen stays on while this mode is open
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buildUi();
        updateState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Shell.connect();
        Mirror.addCarListener(stateChanged);
        DexSession.get().addListener(stateChanged);
        h.postDelayed(poll, STATE_POLL_MS);
    }

    @Override
    protected void onPause() {
        Mirror.removeCarListener(stateChanged);
        DexSession.get().removeListener(stateChanged);
        h.removeCallbacks(poll);
        h.removeCallbacks(hideDot);
        // coming back after another app was in front: tell the user a touch brings the mode back
        focusLost = true;
        super.onPause();
    }

    // ------------------------------------------------------------------ layout

    private void buildUi() {
        int accent = Ui.accent(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        // edge-to-edge: the zones fill between the status and the navigation bar
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars());
                top = i.top;
                bottom = i.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            root.setPadding(0, top, 0, bottom);
            return insets;
        });

        FrameLayout padZone = new FrameLayout(this);
        padZone.setBackgroundColor(Ui.card(this)); // the touchpad zone (spec §8)
        root.addView(padZone, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 55));

        View divider = new View(this);
        divider.setBackgroundColor(Ui.outline(this));
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)));

        // AppBar: Done while the keyboard is open (this screen is keyboard-only).
        LinearLayout appBar = new LinearLayout(this);
        appBar.setOrientation(LinearLayout.HORIZONTAL);
        appBar.setGravity(Gravity.CENTER_VERTICAL);
        appBar.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        TextView title = Ui.headline(this, getString(R.string.control_keyboard_title));
        appBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button done = Ui.textButton(this, getString(R.string.common_done));
        done.setOnClickListener(v -> finish());
        appBar.addView(done);
        root.addView(appBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout kbZone = new FrameLayout(this);
        kbZone.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        kbZone.addView(buildKeyboard(), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(kbZone, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 45));
        setContentView(root);

        pad = new TouchpadView(accent);
        padZone.addView(pad, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // the active input source (the touchpad now; Bluetooth arrives with the next sub-issue)
        chip = Ui.text(this, "\u2316 " + getString(R.string.control_touchpad), 12, false, Ui.text2(this));
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(Ui.dp(this, 999));
        pill.setColor(Ui.card(this));
        pill.setStroke(Ui.dp(this, 1), Ui.outline(this));
        chip.setBackground(pill);
        chip.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4));
        FrameLayout.LayoutParams chipLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        chipLp.setMargins(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), 0);
        padZone.addView(chip, chipLp);

        // state overlays, centered on the touchpad (spec §6)
        FrameLayout stateBox = new FrameLayout(this);
        stateBox.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        padZone.addView(stateBox);

        connectingBox = new LinearLayout(this);
        connectingBox.setOrientation(LinearLayout.VERTICAL);
        connectingBox.setGravity(Gravity.CENTER);
        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(accent);
        dot.setBackground(dotBg);
        connectingBox.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 12), Ui.dp(this, 12)));
        TextView connecting = Ui.text(this, getString(R.string.control_connecting), 14, true, Ui.text(this));
        connecting.setPadding(0, Ui.dp(this, 12), 0, 0);
        connectingBox.addView(connecting);
        stateBox.addView(connectingBox, centered());

        emptyBox = new LinearLayout(this);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        ImageView monitor = new ImageView(this);
        monitor.setImageDrawable(Ui.icon(this, R.drawable.ic_car, Ui.text2(this)));
        monitor.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        emptyBox.addView(monitor, new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32)));
        TextView noScreen = Ui.text(this, getString(R.string.control_no_active_screen), 14, true, Ui.text(this));
        noScreen.setPadding(0, Ui.dp(this, 12), 0, 0);
        emptyBox.addView(noScreen);
        TextView hint = Ui.text(this,
                getString(R.string.control_no_active_screen_body), 14, false, Ui.text2(this));
        hint.setGravity(Gravity.CENTER);
        emptyBox.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stateBox.addView(emptyBox, centered());

        focusBox = new FrameLayout(this);
        TextView lost = Ui.text(this, getString(R.string.control_lost_focus), 14, true, Ui.text(this));
        lost.setGravity(Gravity.CENTER);
        focusBox.addView(lost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        stateBox.addView(focusBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private FrameLayout.LayoutParams centered() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        return lp;
    }

    // ------------------------------------------------------------------ keyboard

    private View buildKeyboard() {
        FrameLayout container = new FrameLayout(this);
        lettersRoot = buildLettersLayer();
        symbolsRoot = buildSymbolsLayer();
        symbolsRoot.setVisibility(View.GONE);
        container.addView(lettersRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        container.addView(symbolsRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return container;
    }

    private LinearLayout buildLettersLayer() {
        LinearLayout layer = new LinearLayout(this);
        layer.setOrientation(LinearLayout.VERTICAL);
        layer.addView(keyRow(langPl ? PL_ROWS[0] : EN_ROWS[0]), rowLp());
        layer.addView(keyRow(langPl ? PL_ROWS[1] : EN_ROWS[1]), rowLp());
        layer.addView(keyRow(langPl ? PL_ROWS[2] : EN_ROWS[2]), rowLp());
        // the bottom row: layer switch, language, space (wide), enter
        layer.addView(bottomRow("#"), rowLp());
        return layer;
    }

    private LinearLayout buildSymbolsLayer() {
        LinearLayout layer = new LinearLayout(this);
        layer.setOrientation(LinearLayout.VERTICAL);
        layer.addView(keyRow(SYM_ROWS[0]), rowLp());
        layer.addView(keyRow(SYM_ROWS[1]), rowLp());
        layer.addView(keyRow(SYM_ROWS[2]), rowLp());
        layer.addView(bottomRow("ABC"), rowLp()); // back to the letters
        return layer;
    }

    /** One keyboard row: equal keys, 6 dp apart (3 dp margin each side). */
    private LinearLayout keyRow(String[] labels) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (String l : labels) {
            Key k = new Key(l);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, ("shift".equals(l) || "del".equals(l)) ? 1.5f : 1);
            int m = Ui.dp(this, 3);
            lp.setMargins(m, m, m, m);
            row.addView(k, lp);
            keys.add(k);
            if ("shift".equals(l)) shiftKey = k;
        }
        return row;
    }

    /** A keyboard row: full width, one quarter of the keyboard zone's height. */
    private LinearLayout.LayoutParams rowLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
    }
    /** One key: a rounded, filled label that reacts to presses (spec §4.2). */
    private final class Key extends TextView {
        String base;                 // what the key is ("q", "shift", "del", "#", …)
        int baseBg, labelColor;
        boolean locked;                // shift-locked or the active layer switch

        Key(String label) {
            super(ControlModeActivity.this);
            base = label;
            baseBg = Ui.card(ControlModeActivity.this);
            labelColor = Ui.text(ControlModeActivity.this);
            setText(label);
            setTextColor(labelColor);
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16); // bodyLarge, spec §8
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            setGravity(Gravity.CENTER);
            setBackground(Ui.round(baseBg, Ui.dp(ControlModeActivity.this, 12)));
            setAllCaps(false);
            setMinHeight(Ui.dp(ControlModeActivity.this, 56)); // 48x56 dp touch target
            setMinimumHeight(Ui.dp(ControlModeActivity.this, 56));
            setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        v.setBackground(Ui.round(pressedBg(), Ui.dp(ControlModeActivity.this, 12)));
                        return true;
                    case MotionEvent.ACTION_UP:
                        repaint();
                        if (keysEnabled) press(base);
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        repaint();
                        return true;
                }
                return false;
            });
        }

        /** The key's fill with the spec's 12% onSurface press overlay. */
        private int pressedBg() {
            return blend(baseBg, labelColor, 0.12f);
        }

        void repaint() {
            if (locked) {
                setBackground(Ui.round(Ui.accentContainer(ControlModeActivity.this), Ui.dp(ControlModeActivity.this, 12)));
                setTextColor(Ui.onAccentContainer(ControlModeActivity.this));
            } else {
                setBackground(Ui.round(baseBg, Ui.dp(ControlModeActivity.this, 12)));
                setTextColor(labelColor);
            }
        }
    }

    private static int blend(int base, int over, float a) {
        int r = Math.round(((base >> 16) & 0xFF) * (1 - a) + ((over >> 16) & 0xFF) * a);
        int g = Math.round(((base >> 8) & 0xFF) * (1 - a) + ((over >> 8) & 0xFF) * a);
        int b = Math.round((base & 0xFF) * (1 - a) + (over & 0xFF) * a);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void press(String k) {
        Mirror m = mirror();
        switch (k) {
            case "shift":
                shift = (shift + 1) % 3; // off → one letter → locked → off (spec §4.1)
                updateLetterLabels();
                if (shiftKey != null) shiftKey.locked = (shift == 2);
                if (shiftKey != null) shiftKey.repaint();
                return;
            case "del":
                if (m != null) m.typeKey(KeyEvent.KEYCODE_DEL);
                return;
            case "space":
                if (m != null) m.typeKey(KeyEvent.KEYCODE_SPACE);
                return;
            case "enter":
                if (m != null) m.typeKey(KeyEvent.KEYCODE_ENTER);
                return;
            case "layer":
                showSymbols(!symbolsOn());
                return;
            case "lang":
                langPl = !langPl;
                rebuildLetters();
                if (langKey != null) langKey.setText(langPl ? "PL" : "EN");
                return;
            default: {
                char c = k.charAt(0);
                if (!symbolsOn()) {
                    if (shift != 0) c = shifted(c);
                    if (shift == 1) {
                        shift = 0;
                        updateLetterLabels();
                        if (shiftKey != null) shiftKey.locked = false;
                        if (shiftKey != null) shiftKey.repaint();
                    }
                }
                if (m != null) m.typeChar(c);
            }
        }
    }

    /** What a letter key types while shift is on: PL puts the diacritics on the letters, EN the capitals. */
    private char shifted(char c) {
        if (langPl) {
            switch (c) {
                case 'a': return 'Ą';
                case 'e': return 'Ę';
                case 'l': return 'Ł';
                case 'n': return 'Ń';
                case 'z': return 'Ź';
                case 'm': return 'Ż';
                case 'c': return 'Ć';
                default: return Character.toUpperCase(c);
            }
        }
        return Character.toUpperCase(c);
    }

    private boolean symbolsOn() {
        return symbolsRoot != null && symbolsRoot.getVisibility() == View.VISIBLE;
    }

    private void showSymbols(boolean on) {
        symbolsRoot.setVisibility(on ? View.VISIBLE : View.GONE);
        lettersRoot.setVisibility(on ? View.GONE : View.VISIBLE);
    }

    /** The letters layer's rows 1–3 again with the current language (PL has Ś, EN does not). */
    private void rebuildLetters() {
        // the detached old letter keys leave the bookkeeping list (keyRow re-adds the new ones)
        for (int i = 0; i < lettersRoot.getChildCount(); i++) {
            LinearLayout oldRow = (LinearLayout) lettersRoot.getChildAt(i);
            for (int j = 0; j < oldRow.getChildCount(); j++) keys.remove(oldRow.getChildAt(j));
        }
        lettersRoot.removeAllViews();
        lettersRoot.addView(keyRow(langPl ? PL_ROWS[0] : EN_ROWS[0]), rowLp());
        lettersRoot.addView(keyRow(langPl ? PL_ROWS[1] : EN_ROWS[1]), rowLp());
        lettersRoot.addView(keyRow(langPl ? PL_ROWS[2] : EN_ROWS[2]), rowLp());
        lettersRoot.addView(bottomRow("#"), rowLp());
        // keyRow created a new shift key: restore the CapsLock highlight from the shift state
        if (shiftKey != null) {
            shiftKey.locked = (shift == 2);
            shiftKey.repaint();
        }
        updateLetterLabels();
    }

    /** The bottom row: layer switch (label "#"/"ABC"), language, space (wide), enter. */
    private LinearLayout bottomRow(String layerKeyLabel) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int m = Ui.dp(this, 3);
        Key first = new Key(layerKeyLabel);
        first.base = "layer";
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.setMargins(m, m, m, m);
        row.addView(first, lp);
        keys.add(first);

        Key lang = new Key(langPl ? "PL" : "EN");
        lang.base = "lang";
        row.addView(lang, lp);
        keys.add(lang);
        langKey = lang;
        Key space = new Key("space");
        space.setText("Space");
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 4);
        wide.setMargins(m, m, m, m);
        row.addView(space, wide);
        keys.add(space);

        Key enter = new Key("enter");
        enter.setText("\u23CE");
        row.addView(enter, lp);
        keys.add(enter);
        return row;
    }

    /** Letter labels follow the shift mode (spec §4.1: small by default, shifted after Shift). */
    private void updateLetterLabels() {
        String letters = "";
        String[][] rows = langPl ? PL_ROWS : EN_ROWS;
        for (int i = 0; i < 3; i++) {
            for (String l : rows[i]) letters += l;
        }
        for (Key k : keys) {
            String b = k.base;
            if (b.length() != 1 || letters.indexOf(b) < 0) continue;
            char c = b.charAt(0);
            k.setText(shift != 0 ? String.valueOf(shifted(c)) : String.valueOf(c));
        }
    }

    // ------------------------------------------------------------------ touchpad

    /** The car's Mirror right now, or null (re-read so a closed session is noticed at once). */
    private Mirror mirror() {
        Mirror m = Mirror.carMirror();
        if (m != mirror) {
            mirror = m;
        }
        return m;
    }

    private void onPadMove(float dxFrac, float dyFrac) {
        Mirror m = mirror();
        if (m != null) m.touchpadMove(dxFrac, dyFrac);
        h.removeCallbacks(hideDot);
        refreshDot();
        h.postDelayed(hideDot, DOT_HIDE_MS);
    }

    private void refreshDot() {
        Mirror m = mirror();
        if (m == null) return;
        float[] f = m.pointerFrac();
        if (f != null) pad.setDot(f[0], f[1]);
    }

    private void onPadTap() {
        Mirror m = mirror();
        if (m != null) {
            m.touchpadClick();
            pad.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    private void onPadRightClick() {
        Mirror m = mirror();
        if (m != null) {
            m.touchpadLongClick();
            pad.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    private void onPadCenter() {
        Mirror m = mirror();
        if (m != null) m.touchpadCenter();
        refreshDot();
    }

    private void onPadScroll(float dx, float dy) {
        Mirror m = mirror();
        if (m != null) m.touchpadScroll(dx, dy);
    }

    /** The touchpad view: a finger's distances become the car pointer's distances. */
    private final class TouchpadView extends View {
        private final Paint dotFill, dotRing;
        private float slopPx, deadzonePx; // set in the constructor (final would clash with the field-initializer lambda above)
        private float lastX, lastY;           // the finger's last reported position
        private float pendX, pendY;           // movement not yet past the deadzone
        private float moved;                  // the total since the touch began
        private float lastCentroidX, lastCentroidY;
        private long downTime;
        private boolean fingerDown, longFired, threeFinger;
        private float dotFracX = -1, dotFracY; // the car cursor, as fractions of this view
        private final Handler h = new Handler(Looper.getMainLooper());
        private final Runnable longPress = () -> {
            if (fingerDown && moved < slopPx) {
                longFired = true;
                onPadRightClick();
            }
        };

        TouchpadView(int accent) {
            super(ControlModeActivity.this);
            dotFill = new Paint(Paint.ANTI_ALIAS_FLAG);
            dotFill.setColor(accent);
            dotRing = new Paint(Paint.ANTI_ALIAS_FLAG);
            dotRing.setColor(0x59000000 | (accent & 0x00FFFFFF)); // the spec's 35% ring
            dotRing.setStyle(Paint.Style.STROKE);
            dotRing.setStrokeWidth(Ui.dp(ControlModeActivity.this, 6));
            slopPx = Ui.dp(ControlModeActivity.this, TAP_SLOP_DP);
            deadzonePx = Ui.dp(ControlModeActivity.this, DEADZONE_DP);
            setContentDescription(getString(R.string.control_touchpad_desc));
        }

        /** The cursor dot, as fractions of this view (spec §3.1). */
        void setDot(float fx, float fy) {
            dotFracX = fx;
            dotFracY = fy;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (dotFracX < 0) return;
            float cx = dotFracX * getWidth();
            float cy = dotFracY * getHeight();
            float r = Ui.dp(ControlModeActivity.this, 9); // the spec's 18 dp circle
            canvas.drawCircle(cx, cy, r + Ui.dp(ControlModeActivity.this, 4), dotRing);
            canvas.drawCircle(cx, cy, r, dotFill);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    fingerDown = true;
                    longFired = false;
                    lastX = e.getX();
                    lastY = e.getY();
                    downTime = SystemClock.uptimeMillis();
                    moved = 0;
                    pendX = pendY = 0;
                    h.postDelayed(longPress, LONG_PRESS_MS);
                    ControlModeActivity.this.onFirstTouch();
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    h.removeCallbacks(longPress);
                    if (e.getPointerCount() == 3) {
                        threeFinger = true;
                        onPadCenter();
                    } else if (e.getPointerCount() == 2) {
                        lastCentroidX = centroidX(e);
                        lastCentroidY = centroidY(e);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (e.getPointerCount() == 1) {
                        float dx = e.getX() - lastX;
                        float dy = e.getY() - lastY;
                        lastX = e.getX();
                        lastY = e.getY();
                        moved += (float) Math.hypot(dx, dy);
                        if (moved > slopPx) h.removeCallbacks(longPress);
                        if (!threeFinger) {
                            // the deadzone: micro-tremor accumulates, and the first 4 dp are
                            // only passed on once the finger has really moved
                            pendX += dx;
                            pendY += dy;
                            if (Math.hypot(pendX, pendY) >= deadzonePx) {
                                onPadMove(pendX / Math.max(1, getWidth()), pendY / Math.max(1, getHeight()));
                                pendX = pendY = 0;
                            }
                        }
                    } else if (e.getPointerCount() >= 2) {
                        float x = centroidX(e);
                        float y = centroidY(e);
                        if (lastCentroidX > 0 || lastCentroidY > 0) {
                            onPadScroll(x - lastCentroidX, y - lastCentroidY);
                        }
                        lastCentroidX = x;
                        lastCentroidY = y;
                    }
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    lastCentroidX = -1;
                    lastCentroidY = -1;
                    if (e.getPointerCount() == 1) {
                        lastX = e.getX();
                        lastY = e.getY();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    h.removeCallbacks(longPress);
                    fingerDown = false;
                    long ms = SystemClock.uptimeMillis() - downTime;
                    if (!longFired && !threeFinger && moved < slopPx && ms < TAP_MAX_MS) {
                        // a double tap is just two taps close together: the app sees two
                        // quick clicks
                        onPadTap();
                    }
                    threeFinger = false;
                    pendX = pendY = 0;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(longPress);
                    fingerDown = false;
                    threeFinger = false;
                    return true;
            }
            return false;
        }

        private float centroidX(MotionEvent e) {
            return (e.getX(0) + e.getX(1)) / 2f;
        }

        private float centroidY(MotionEvent e) {
            return (e.getY(0) + e.getY(1)) / 2f;
        }
    }

    // ------------------------------------------------------------------ states

    /** A first touch (anywhere on the touchpad) brings a focus-lost mode back (spec §6). */
    void onFirstTouch() {
        if (focusLost) {
            focusLost = false;
            updateState();
        }
    }

    /** What the car screen can be right now, and what the phone shows for each (spec §6). */
    private void updateState() {
        Mirror m = mirror();
        boolean empty = m == null;
        boolean ready = !empty && m.problem() == null;
        connectingBox.setVisibility(!empty && !ready ? View.VISIBLE : View.GONE);
        emptyBox.setVisibility(empty ? View.VISIBLE : View.GONE);
        focusBox.setVisibility(!empty && ready && focusLost ? View.VISIBLE : View.GONE);
        keysEnabled = !empty && ready && !focusLost;
        for (Key k : keys) k.setAlpha(keysEnabled ? 1f : 0.38f);
        if (!empty) refreshDot();
        else pad.setDot(-1, -1);
    }
}
