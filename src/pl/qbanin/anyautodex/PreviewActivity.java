package pl.qbanin.anyautodex;

import android.app.Activity;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.widget.TextView;
import java.net.DatagramSocket;

/**
 * The car screen simulated on the phone, in landscape: the
 * same virtual display, launch and input path as the car ({@link Mirror}). The picture takes the
 * last car's shape (letterboxed), and the controls sit in a rail at the right edge so nothing
 * covers it: Close at the top, the Direct and Card toggles in the middle, Back at the bottom
 * right. Touches go through the car's gesture model by default (tap / scroll distances / fling /
 * pinch, synthesised back into touches by {@link Touch}); Direct passes real touches through.
 * Card simulates the dashboard's map card. Density: the picture counts as 480 dp tall.
 */
public final class PreviewActivity extends Activity implements SurfaceHolder.Callback, Mirror.Listener {
    static final String EXTRA_APP = "app";
    private static final int RAIL_BG = 0xFF1A1B1E;

    private Mirror mirror;
    private SurfaceView view;
    private TextView title, line;
    private View direct, card;
    private boolean directOn, cardOn;
    private int viewW, viewH;
    private GestureDetector gestures;
    private ScaleGestureDetector scales;
    // AnyAuto is on the car screen: the display is the car's, the preview only says so
    private boolean blocked;

    // Item 9: in DeX mode the area can also show the DeX desktop, decoded from the session's
    // video stream; when the session is off, an empty state tells the user what to start
    private SurfaceView dexView;
    private DexStream dexStream;
    private boolean dexMode;
    // Set in onDestroy when the preview's mirror release stopped a live session: the next
    // preview re-starts it instead of showing a dead socket's black screen.
    private static boolean restoreDexOnOpen;
    // held in fields so onDestroy can detach them: both registries live as long as the process
    private final Runnable dexStateListener = this::updateDexPreview; // DexSession.set() posts to main already
    private final Runnable carShowingListener = this::onCarShowingChanged;
    private FrameLayout area; // the black picture area, re-fitted when the car size changes
    private SharedPreferences.OnSharedPreferenceChangeListener carSizeListener;
    // Preview-only DeX stats overlay (never on the car screen): FPS + last-frame latency.
    private TextView dexStats;
    private final Handler dexStatsHandler = new Handler(Looper.getMainLooper());
    private final Runnable dexStatsTick = this::updateDexStats;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Log.i("AnyAuto", "preview: onCreate start");
        Shell.init(this);
        mirror = new Mirror(this, this, false);

        // the picture: black area left of the rail, the surface centred in the car's shape
        area = new FrameLayout(this);
        area.setBackgroundColor(Color.BLACK);
        TextView carFrame = Ui.text(this, getString(R.string.preview_car_frame), 13, true, 0x99FFFFFF);
        carFrame.setPadding(dp(12), dp(12), dp(12), dp(12));
        carFrame.setBackgroundColor(0x66000000);
        area.addView(carFrame, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));
        view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        area.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        // Letterbox the picture to the car's shape, read fresh on every layout change: a
        // surface recorded while the preview is open must resize it without a restart.
        // No saved car size yet: the picture fills the whole area, as before.
        area.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> applyCarFit());
        carSizeListener = (sp, key) -> {
            if (Prefs.CAR_W.equals(key) || Prefs.CAR_H.equals(key)) area.post(this::applyCarFit);
        };
        Prefs.shared(this).registerOnSharedPreferenceChangeListener(carSizeListener);

        blocked = Mirror.carShowing(); // before the listeners register (review m3)
        Log.i("AnyAuto", "preview: onCreate state dexMode=" + dexMode + " blocked=" + blocked);
        dexMode = Prefs.displayModeIsDex(this);
        if (dexMode) {
            // item 9: the second surface, the DeX desktop, beside the virtual display's picture
            dexView = new SurfaceView(this);
            dexView.getHolder().addCallback(new SurfaceHolder.Callback() {
                @Override
                public void surfaceCreated(SurfaceHolder h) { updateDexPreview(); }
                @Override
                public void surfaceChanged(SurfaceHolder h, int f, int w, int hh) { updateDexPreview(); }
                @Override
                public void surfaceDestroyed(SurfaceHolder h) { stopDexPreview(); }
            });
            area.addView(dexView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            // R3: touch the DeX desktop — map this view's coordinates to the DeX display's
            // and inject through the existing path (the service routes them to the DeX display
            // while its session is active).
            dexView.setOnTouchListener((v, e) -> {
                try {
                    IDisplayService svc = Shell.service();
                    if (svc == null) return true;
                    int[] ds = svc.inputSize(); // the DeX display's size (or -1 if none)
                    if (ds[0] <= 0 || ds[1] <= 0) return true;
                    // The stream fills the whole view (stretch), but inside the
                    // stream the desktop letterboxes (fit): undo both stages.
                    // The live stream size wins over Prefs.dexW/H: on One UI 7
                    // the WFD display stays at its 1920x1080 default even when
                    // the pref asks for 1280x800, so mapping from the pref
                    // invents a letterbox that is not on screen. Prefs are only
                    // the fallback when the service reports no size yet (<= 0).
                    int[] live = svc.streamSize();
                    int streamW = live != null && live.length >= 2 && live[0] > 0 ? live[0] : Prefs.dexW(this);
                    int streamH = live != null && live.length >= 2 && live[1] > 0 ? live[1] : Prefs.dexH(this);
                    int vw = v.getWidth(), vh = v.getHeight();
                    if (vw <= 0 || vh <= 0) return true;
                    MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[e.getPointerCount()];
                    MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[e.getPointerCount()];
                    for (int i = 0; i < e.getPointerCount(); i++) {
                        // build the event like Touch.java / `input tap` do: pointer
                        // properties carry the tool type (the PointerCoords-only
                        // form defaults it to UNKNOWN and the DeX launcher drops it)
                        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
                        p.id = i;
                        p.toolType = MotionEvent.TOOL_TYPE_FINGER;
                        props[i] = p;
                        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
                        c.x = FitMap.mapX(e.getX(i), vw, vh, streamW, streamH, ds[0], ds[1]);
                        c.y = FitMap.mapY(e.getY(i), vw, vh, streamW, streamH, ds[0], ds[1]);
                        c.pressure = 1;
                        c.size = 1;
                        coords[i] = c;
                        if (e.getAction() == MotionEvent.ACTION_DOWN) {
                            Log.i("AnyAuto", "dex touch: view=" + vw + "x" + vh + " stream=" + streamW + "x" + streamH + " target=" + ds[0] + "x" + ds[1]
                                    + " tap=(" + e.getX(i) + "," + e.getY(i) + ") -> mapped=(" + c.x + "," + c.y + ")"
                                    + " xPrec=" + e.getXPrecision() + " yPrec=" + e.getYPrecision()
                                    + " btn=" + e.getButtonState() + " flags=" + e.getFlags()
                                    + " tool=" + e.getToolType(i));
                        }
                    }
                    MotionEvent m = MotionEvent.obtain(e.getDownTime(), e.getEventTime(), e.getAction(),
                            e.getPointerCount(), props, coords,
                            e.getMetaState(), 0, e.getXPrecision(), e.getYPrecision(),
                            0, e.getEdgeFlags(), InputDevice.SOURCE_TOUCHSCREEN, 0);
                    svc.touch(m);
                    m.recycle();
                } catch (Throwable t) {
                    Log.w("AnyAuto", "dex touch: " + t);
                }
                return true;
            });
            DexSession.get().addListener(dexStateListener);
            Mirror.addCarListener(carShowingListener);
        }
        LinearLayout msg = new LinearLayout(this);
        msg.setOrientation(LinearLayout.VERTICAL);
        msg.setGravity(Gravity.CENTER);
        title = Ui.text(this, "", 20, true, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        line = Ui.text(this, "", 16, false, 0x99FFFFFF);
        line.setGravity(Gravity.CENTER);
        line.setPadding(0, dp(6), 0, 0);
        msg.addView(title);
        msg.addView(line);
        msg.setPadding(dp(24), 0, dp(24), 0);
        area.addView(msg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        // DeX stats overlay: top-left of the picture area, only in DeX mode (see updateDexStats).
        dexStats = Ui.text(this, "", 13, true, 0xCCFFFFFF);
        dexStats.setVisibility(View.GONE);
        dexStats.setPadding(dp(12), dp(12), dp(12), dp(12));
        dexStats.setBackgroundColor(0x66000000);
        FrameLayout.LayoutParams statsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        area.addView(dexStats, statsLp);
        showMessage(null, null);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(Color.BLACK);
        root.addView(area, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        root.addView(rail(), new LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        hideSystemBars();

        gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            // a long-press must not also fire as a tap on release
            private boolean longPressed;

            @Override
            public boolean onDown(MotionEvent e) {
                longPressed = false;
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                longPressed = true;
                mirror.longClick(e.getX(), e.getY());
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (longPressed) {
                    longPressed = false;
                    return true;
                }
                mirror.click(e.getX(), e.getY());
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                if (!scales.isInProgress()) mirror.scroll(dx, dy, e1.getX(), e1.getY());
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (!scales.isInProgress()) mirror.fling(vx, vy, e1.getX(), e1.getY());
                return true;
            }
        });
        scales = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                mirror.scale(d.getFocusX(), d.getFocusY(), d.getScaleFactor());
                return true;
            }
        });
        view.setOnTouchListener((v, e) -> {
            if (blocked) return true;
            if (directOn) {
                mirror.raw(e);
                return true;
            }
            scales.onTouchEvent(e);
            gestures.onTouchEvent(e);
            return true;
        });

        blocked = Mirror.carShowing();
        if (blocked) {
            showMessage(getString(R.string.preview_on_car_screen), getString(R.string.preview_try_hint));
            return;
        }
        ComponentName app = getIntent().getParcelableExtra(EXTRA_APP);
        if (app != null) mirror.open(app);
        Log.i("AnyAuto", "preview: final dexMode=" + dexMode + " blocked=" + blocked + " dexSupported=" + DexSession.dexSupported());
        if (dexMode && !blocked) updateDexPreview();
    }


    /**
     * Letterboxes the simulated car picture to the current saved car size, read fresh each
     * time (a new surface recorded by MirrorScreen while the preview is open resizes it
     * without a restart). No saved size: the picture fills the whole area, as before.
     * The DeX view is not touched — it fills its view by design.
     */
    private void applyCarFit() {
        if (area == null || view == null) return;
        int aw = area.getWidth(), ah = area.getHeight();
        if (aw <= 0 || ah <= 0) return;
        // "Car" frame: leave 1/8 of the width as the nav-bar margin, so the preview
        // does not promise a full-width picture the car never shows.
        int margin = aw / 8;
        if (area.getPaddingLeft() != margin) area.setPadding(margin, dp(8), margin, dp(8));
        int[] car = Prefs.carSize(this);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (lp == null) return;
        if (car == null || car[0] <= 0 || car[1] <= 0) {
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                    || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                view.post(() -> view.setLayoutParams(lp));
            }
            return;
        }
        float aspect = car[0] / (float) car[1];
        float aspect = car[0] / (float) car[1];
        // area has 1/8-width padding on both sides: fit inside what remains,
        // not inside aw (which would push the preview under both margins).
        int availW = Math.max(1, aw - 2 * margin);
        int availH = Math.max(1, ah - 2 * dp(8));
        int w = availW, h = Math.max(1, Math.round(availW / aspect));
        if (h > availH) {
            h = availH;
            w = Math.max(1, Math.round(availH * aspect));
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            view.post(() -> view.setLayoutParams(lp));
        }
    }
    /** Close (rare) at the top, the two toggles in the middle, Back (all the time) at the bottom. */
    private View rail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        // a 1 dp hairline on the left edge
        LayerDrawable bg = new LayerDrawable(new Drawable[]{new ColorDrawable(0x33FFFFFF), new ColorDrawable(RAIL_BG)});
        bg.setLayerInset(1, dp(1), 0, 0, 0);
        rail.setBackground(bg);
        rail.setPadding(0, dp(12), 0, dp(12));

        rail.addView(railButton(R.drawable.ic_close, getString(R.string.common_close), v -> finish()));
        rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        direct = railButton(R.drawable.ic_touch, getString(R.string.preview_rail_direct), v -> {
            directOn = !directOn;
            styleToggle(direct, directOn);
        });
        rail.addView(direct);
        card = railButton(R.drawable.ic_card, getString(R.string.preview_rail_card), v -> {
            cardOn = !cardOn;
            styleToggle(card, cardOn);
            mirror.forceContent(cardOn ? cardRect(viewW, viewH) : null);
        });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(72), dp(64));
        cp.topMargin = dp(8);
        rail.addView(card, cp);
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(dp(72), dp(64));
        kp.topMargin = dp(8);
        rail.addView(railButton(R.drawable.ic_keyboard, getString(R.string.common_keyboard), v -> mirror.toggleKeyboard(r -> {
            String m = Mirror.keyboardMessage(this, r);
            if (m != null) Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
        })), kp);
        rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));

        // Back: filled accent, under the right thumb
        LinearLayout back = (LinearLayout) railButton(R.drawable.ic_back, getString(R.string.common_back), v -> mirror.back());
        back.setBackground(Ui.round(Ui.accent(this), dp(32)));
        ((ImageView) back.getChildAt(0)).setImageDrawable(Ui.icon(this, R.drawable.ic_back, Ui.onAccent(this)));
        ((TextView) back.getChildAt(1)).setTextColor(Ui.onAccent(this));
        rail.addView(back, new LinearLayout.LayoutParams(dp(64), dp(64)));
        return rail;
    }

    private View railButton(int icon, String label, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Ui.icon(this, icon, Color.WHITE));
        b.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView t = Ui.text(this, label, 12, false, 0xCCFFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(4), 0, 0);
        b.addView(t);
        b.setContentDescription(label);
        b.setClickable(true);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(72), dp(64)));
        return b;
    }

    private void styleToggle(View b, boolean on) {
        b.setBackground(on ? Ui.round(Ui.accentContainer(this), dp(16)) : null);
        int fg = on ? Ui.onAccentContainer(this) : Color.WHITE;
        LinearLayout l = (LinearLayout) b;
        ((ImageView) l.getChildAt(0)).getDrawable().setTint(fg);
        ((TextView) l.getChildAt(1)).setTextColor(on ? fg : 0xCCFFFFFF);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The mode may have changed in Settings while this preview was open:
        // re-assert where its events belong, or input keeps going to the
        // display of the previous mode.
        dexMode = Prefs.displayModeIsDex(this);
        assertInputDisplay();
        // Returning from another app destroys the DeX surface: surfaceDestroyed()
        // -> stopDexPreview() sets the view GONE and hands the socket back. A GONE
        // view gets no surfaceCreated, and the session state did not change, so the
        // DexSession listener does not fire either — the stream was never re-attached
        // and the preview stayed black. Re-ask here: updateDexPreview() makes the
        // view VISIBLE again, surfaceCreated() then re-enters it and the stream
        // attaches. (In non-DeX mode the Mirror view recovers on its own via
        // surfaceChanged, so this is DeX-only.)
        if (dexMode && dexView != null) {
            Log.i("AnyAuto", "preview: onResume dexMode=" + dexMode + " blocked=" + blocked
                    + " dexStream=" + (dexStream != null));
            updateDexPreview();
        }
    }

    @Override
    protected void onDestroy() {
        dexStatsHandler.removeCallbacks(dexStatsTick);
        if (dexStats != null) dexStats.setVisibility(View.GONE);
        if (dexStream != null) {
            // the session outlives the activity: hand the socket back, the drain keeps it alive
            DatagramSocket s = dexStream.stopKeepingSocket();
            dexStream = null;
            DexSession.get().putBackVideoSocket(s);
        }
        if (dexMode && !blocked) {
            // mirror.release() below calls DisplayService.close(), which stops the DeX
            // session itself — but DexSession still reports ACTIVE and keeps the socket,
            // so the next preview would attach to a sender that no longer exists (rx=0).
            // Stop the session properly and let the next preview re-start it.
            int st = DexSession.get().state();
            if (st == DexSession.ACTIVE || st == DexSession.STARTING) {
                restoreDexOnOpen = true;
                DexSession.get().stop();
            }
        }
        if (blocked) mirror.releaseQuietly();
        else mirror.release();
        DexSession.get().removeListener(dexStateListener);
        Mirror.removeCarListener(carShowingListener);
        if (carSizeListener != null) Prefs.shared(this).unregisterOnSharedPreferenceChangeListener(carSizeListener);
        super.onDestroy();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        if (blocked) return;
        viewW = w;
        viewH = h;
        mirror.surface(holder.getSurface(), w, h, Math.max(160, h * 160 / 480));
        assertInputDisplay();
        if (cardOn) mirror.forceContent(cardRect(w, h));
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (blocked) return;
        mirror.surfaceGone();
    }

    @Override
    public void onMirrorChanged() {
        // problems are drawn on the picture by the compositor, like on the car
    }

    private void showMessage(String t, String l) {
        title.setText(t);
        title.setVisibility(t == null ? View.GONE : View.VISIBLE);
        line.setText(l);
        line.setVisibility(l == null ? View.GONE : View.VISIBLE);
    }

    /**
     * Item 9: in DeX mode the area shows the DeX desktop while the session runs, and an
     * empty state otherwise. The phone's virtual display stays behind, untouched.
     */
    private void updateDexPreview() {
        if (!dexMode || blocked) return;
        int state = DexSession.get().state();
        if (restoreDexOnOpen) {
            if (state == DexSession.OFF) {
                // The preview that left stopped the session via DisplayService.close();
                // re-start it with a fresh socket instead of attaching to the dead sender.
                restoreDexOnOpen = false;
                DexSession.get().start(this);
                return;
            }
            if (state == DexSession.STARTING) restoreDexOnOpen = false; // started elsewhere
            else return; // still stopping: wait for OFF, don't attach to the dying sender
        }
        if (state == DexSession.ACTIVE && dexStream == null) {
            if (!DexSession.dexSupported()) {
                // the AOSP fallback: the desktop is on the virtual display, which Mirror
                // already shows on the picture; there is no stream to decode here
                dexView.setVisibility(View.GONE);
                showMessage(null, null);
                return;
            }
            // Make the view visible before checking the surface: while it is GONE its
            // SurfaceHolder surface is destroyed, so after a session end the view could
            // never attach the stream again on the next ACTIVE (the preview stays stuck
            // on the old message). Once visible, surfaceCreated() re-invokes this method
            // and the attach happens then.
            if (dexView != null) dexView.setVisibility(View.VISIBLE);
            boolean surfaceOk = dexView != null && dexView.getHolder().getSurface() != null
                    && dexView.getHolder().getSurface().isValid();
            if (surfaceOk) {
                DatagramSocket sock = DexSession.get().takeVideoSocket();
                if (sock != null) {
                    dexStream = new DexStream(sock, dexView.getHolder().getSurface(),
                            Prefs.dexW(this), Prefs.dexH(this), (ok, detail) -> runOnUiThread(
                                    () -> showMessage(ok ? null : getString(R.string.preview_dex_video_failed), ok ? null : detail)));
                    dexStream.start();
                    startDexStats();
                    dexView.setVisibility(View.VISIBLE);
                    showMessage(null, null);
                } else {
                    // ACTIVE without a socket: the session outlived a process restart and still
                    // streams to the dead port of the old process — re-point it at ours (~30 s)
                    DexSession.get().ensureRunning(this);
                }
            }
        }
        else if (dexStream != null && state != DexSession.ACTIVE) {
            // the session ended: give the socket back so the session can own it again
            DatagramSocket s = dexStream.stopKeepingSocket();
            dexStream = null;
            DexSession.get().putBackVideoSocket(s);
            dexView.setVisibility(View.GONE);
            dexMessage(state);
        } else if (dexStream == null && state != DexSession.ACTIVE) {
            dexMessage(state);
        }
    }


    /** Starts the 500 ms stats poll; the tick hides itself when the stream goes away. */
    private void startDexStats() {
        if (!dexMode || dexStats == null) return;
        dexStatsHandler.removeCallbacks(dexStatsTick);
        dexStatsHandler.post(dexStatsTick);
    }

    private void updateDexStats() {
        if (dexStats == null || !dexMode || dexStream == null) {
            if (dexStats != null) dexStats.setVisibility(View.GONE);
            return;
        }
        long ago = dexStream.lastFrameAgoMs();
        String latency = ago < 0 ? "no frame yet"
                : ago < 1000 ? ago + " ms since last frame"
                : (ago / 1000) + " s since last frame";
        // No frame for over a second (still desktop): the last published fps is stale.
        long shownFps = ago < 0 || ago > 1000 ? 0 : dexStream.fps();
        dexStats.setText("DeX preview: " + shownFps + " fps · " + latency
                + " · " + dexStream.presentedFrames() + " frames");
        dexStats.setVisibility(View.VISIBLE);
        dexStatsHandler.postDelayed(dexStatsTick, 500);
    }
    /** The empty states of a DeX-mode preview: what to start before getting in the car. */
    private void dexMessage(int state) {
        if (state == DexSession.STARTING)
            showMessage(getString(R.string.preview_dex_starting), getString(R.string.preview_dex_starting_body));
        else if (state == DexSession.ERROR)
            showMessage(getString(R.string.preview_dex_failed), getString(R.string.preview_dex_failed_body));
        else
            showMessage(getString(R.string.preview_dex_off), getString(R.string.preview_dex_off_body));
    }

    /** Releases the decoder and gives the socket back to the session (the drain keeps it alive). */
    private void stopDexPreview() {
        if (dexStream == null) return;
        DatagramSocket s = dexStream.stopKeepingSocket();
        dexStream = null;
        DexSession.get().putBackVideoSocket(s);
        dexView.setVisibility(View.GONE);
    }

    private void onCarShowingChanged() {
        blocked = Mirror.carShowing();
        if (blocked) {
            stopDexPreview(); // the car's decoder wants the socket
            showMessage(getString(R.string.preview_on_car_screen), getString(R.string.preview_try_hint));
        } else {
            assertInputDisplay();
            updateDexPreview();
        }
    }

    // Tell the service where this preview's events belong. "Apps" mode shows the virtual
    // display's own content, so its events stay on that display even while a DeX session is
    // active (they are in the virtual display's coordinates). "dex" mode leaves the decision
    // to the service: its stream view is on top then, routed by the session's state.
    private void assertInputDisplay() {
        try {
            IDisplayService svc = Shell.service();
            if (svc != null) svc.inputDisplay(dexMode ? -1 : 0);
        } catch (Throwable t) {
            Log.w("AnyAuto", "inputDisplay: " + t);
        }
    }

    /** Like the DHU's map card: x 792–1178, y 96–688 of 1190×700. */
    private static Rect cardRect(int w, int h) {
        return new Rect(w * 792 / 1190, h * 96 / 700, w * 1178 / 1190, h * 688 / 700);
    }

    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
