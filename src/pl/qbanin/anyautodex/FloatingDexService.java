package pl.qbanin.anyautodex;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;

/**
 * The floating DeX button (PRIV-87): a 56 dp overlay button over other apps, expanded by a
 * panel with exactly two actions (DeX start/stop, touchpad + keyboard). A foreground service,
 * so the button survives minimising the app; started/stopped from {@code MainActivity} and
 * {@code SettingsActivity} by {@link #sync(Context)}. Session state comes only from
 * {@link DexSession} + its listener, like {@link DexTileService}.
 */
public final class FloatingDexService extends Service {
    static final int NOTIFICATION_ID = 2; // DexNotice.SESSION_ID is 1
    private static final int BUTTON_DP = 56;
    private static final int PANEL_MAX_DP = 320;
    private static final int EDGE_DP = 8;
    private static final int DEFAULT_ABOVE_BOTTOM_DP = 96;
    private static final int ANIM_MS = 150;
    static final String ACTION_STOP = "pl.qbanin.anyautodex.FLOATING_STOP";
    static void start(Context c) {
        Intent i = new Intent(c, FloatingDexService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, FloatingDexService.class));
    }

    /** Start when the switch is on and the overlay permission is granted, stop otherwise. */
    static void sync(Context c) {
        if (Prefs.floatingButtonEnabled(c) && Settings.canDrawOverlays(c)) start(c);
        else stop(c);
    }

    private final Runnable refresh = this::refreshState;

    private WindowManager wm;
    private FrameLayout buttonRoot;
    private ImageView buttonIcon;
    private RingView ring;
    private WindowManager.LayoutParams buttonParams;
    private boolean buttonAdded;

    private LinearLayout panelRoot;
    private TextView panelStatus;
    private LinearLayout dexRow;
    private TextView dexLabel, dexCaption;
    private TextView touchLabel, touchCaption;
    private LinearLayout offRow;
    private TextView offLabel, offCaption;
    private ImageView panelClose;
    private boolean panelAdded, panelOpen;

    private ValueAnimator snapAnimator;
    private boolean dragging;
    private float downRawX, downRawY;
    private int downParamsX, downParamsY;
    private String lastAnnounced;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            // From the notification action: turn the switch off without opening the app.
            Prefs.setFloatingButtonEnabled(this, false);
            removeOverlay();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!Prefs.floatingButtonEnabled(this) || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(DexNotice.CHANNEL,
                getString(R.string.common_anyauto), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, FloatingDexService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, DexNotice.CHANNEL)
                .setSmallIcon(R.drawable.ic_car)
                .setContentTitle(getString(R.string.floating_button_notification))
                .setContentIntent(open)
                .addAction(0, getString(R.string.floating_button_notification_stop), stop)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIFICATION_ID, n);
        addOverlay();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        removeOverlay();
        super.onDestroy();
    }

    // ---- overlay lifecycle ----

    private void addOverlay() {
        if (buttonAdded) return;
        wm = getSystemService(WindowManager.class);
        if (buttonRoot == null) buildButton();
        int[] pos = initialPosition();
        buttonParams = new WindowManager.LayoutParams(
                Ui.dp(this, BUTTON_DP), Ui.dp(this, BUTTON_DP),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        buttonParams.gravity = Gravity.TOP | Gravity.LEFT;
        buttonParams.x = pos[0];
        buttonParams.y = pos[1];
        wm.addView(buttonRoot, buttonParams);
        buttonAdded = true;
        DexSession.get().addListener(refresh);
        refreshState();
    }

    private void removeOverlay() {
        if (snapAnimator != null) snapAnimator.cancel();
        if (panelAdded) {
            try { wm.removeView(panelRoot); } catch (Exception ignored) { }
            panelAdded = false;
        }
        panelOpen = false;
        if (buttonAdded) {
            try { wm.removeView(buttonRoot); } catch (Exception ignored) { }
            buttonAdded = false;
        }
        DexSession.get().removeListener(refresh);
    }

    private void buildButton() {
        buttonRoot = new FrameLayout(this);
        buttonRoot.setElevation(Ui.dp(this, 8));
        buttonRoot.setFocusable(true);
        buttonRoot.setOnTouchListener(this::onButtonTouch);
        buttonIcon = new ImageView(this);
        buttonIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        buttonIcon.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        buttonIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        buttonRoot.addView(buttonIcon, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ring = new RingView(this);
        ring.setVisibility(View.GONE);
        ring.setOnTouchListener((v, e) -> false);
        buttonRoot.addView(ring, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refreshButton();
    }

    // ---- state ----

    private void refreshState() {
        if (!buttonAdded) return;
        if (!Settings.canDrawOverlays(this)) {
            removeOverlay();
            stopSelf();
            return;
        }
        refreshButton();
        if (panelOpen) updatePanel();
    }

    private void refreshButton() {
        int state = DexSession.get().state();
        int reason = DexSession.get().errorReason();
        boolean starting = FloatingDexLogic.starting(state, DexSession.get().busy());
        int bg, tint, icon;
        if (starting) {
            bg = Ui.accentContainer(this); tint = Ui.onAccentContainer(this); icon = R.drawable.ic_car;
        } else if (state == DexSession.ACTIVE) {
            bg = Ui.accent(this); tint = Ui.onAccent(this); icon = R.drawable.ic_car;
        } else if (state == DexSession.ERROR) {
            bg = Ui.errorContainer(this); tint = Ui.onErrorContainer(this); icon = R.drawable.ic_phone_alert;
        } else {
            bg = Ui.surfaceContainer(this); tint = Ui.onSurfaceVariant(this); icon = R.drawable.ic_shell;
        }
        buttonIcon.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(tint & 0x33FFFFFF), Ui.round(bg, Ui.dp(this, 28)), null));
        buttonIcon.setImageDrawable(Ui.icon(this, icon, tint));
        if (ring != null) {
            ring.setVisibility(starting ? View.VISIBLE : View.GONE);
            ring.setAnimating(starting && !Ui.reducedMotion(this));
        }
        String label = DexSession.label(this, state, reason);
        buttonRoot.setContentDescription(getString(
                panelOpen ? R.string.floating_button_cd_collapse : R.string.floating_button_cd, label));
        if (!label.equals(lastAnnounced)) {
            lastAnnounced = label;
            buttonRoot.announceForAccessibility(label);
        }
    }

    // ---- drag / snap ----

    private boolean onButtonTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (snapAnimator != null) snapAnimator.cancel();
                dragging = false;
                downRawX = e.getRawX();
                downRawY = e.getRawY();
                downParamsX = buttonParams.x;
                downParamsY = buttonParams.y;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                if (!dragging && (Math.abs(e.getRawX() - downRawX) > slop
                        || Math.abs(e.getRawY() - downRawY) > slop)) dragging = true;
                if (dragging) {
                    buttonParams.x = clampX(downParamsX + Math.round(e.getRawX() - downRawX));
                    buttonParams.y = clampY(downParamsY + Math.round(e.getRawY() - downRawY));
                    wm.updateViewLayout(buttonRoot, buttonParams);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) snapAndSave();
                else togglePanel();
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    private void snapAndSave() {
        int[] size = screenSize();
        float centreFraction = (buttonParams.x + Ui.dp(this, BUTTON_DP) / 2f) / Math.max(1, size[0]);
        int targetX = FloatingDexLogic.snapToLeft(centreFraction)
                ? Ui.dp(this, EDGE_DP)
                : size[0] - Ui.dp(this, EDGE_DP) - Ui.dp(this, BUTTON_DP);
        if (targetX == buttonParams.x) {
            savePosition();
            return;
        }
        if (Ui.reducedMotion(this)) {
            buttonParams.x = targetX;
            wm.updateViewLayout(buttonRoot, buttonParams);
            savePosition();
            return;
        }
        int fromX = buttonParams.x;
        snapAnimator = ValueAnimator.ofFloat(fromX, targetX);
        snapAnimator.setDuration(ANIM_MS);
        snapAnimator.addUpdateListener(a -> {
            buttonParams.x = Math.round((Float) a.getAnimatedValue());
            wm.updateViewLayout(buttonRoot, buttonParams);
        });
        snapAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                snapAnimator = null;
                buttonParams.x = targetX;
                wm.updateViewLayout(buttonRoot, buttonParams);
                savePosition();
            }
        });
        snapAnimator.start();
    }

    private void savePosition() {
        int[] size = screenSize();
        Prefs.setFloatingButtonPosition(this,
                FloatingDexLogic.clampFraction((float) buttonParams.x / Math.max(1, size[0])),
                FloatingDexLogic.clampFraction((float) buttonParams.y / Math.max(1, size[1])));
    }

    private int[] initialPosition() {
        int[] size = screenSize();
        Insets insets = systemBarsInsets();
        int[] saved = null;
        float[] pos = Prefs.floatingButtonPosition(this);
        if (FloatingDexLogic.hasSavedPosition(pos[0], pos[1])) {
            int x = Math.round(pos[0] * size[0]);
            int y = clampY(Math.round(pos[1] * size[1]));
            float centreFraction = (x + Ui.dp(this, BUTTON_DP) / 2f) / Math.max(1, size[0]);
            x = FloatingDexLogic.snapToLeft(centreFraction)
                    ? Ui.dp(this, EDGE_DP)
                    : size[0] - Ui.dp(this, EDGE_DP) - Ui.dp(this, BUTTON_DP);
            saved = new int[]{x, y};
        }
        if (saved != null) return saved;
        // First run: right edge, button bottom 96 dp above the bottom inset.
        int x = size[0] - Ui.dp(this, EDGE_DP) - Ui.dp(this, BUTTON_DP);
        int y = clampY(size[1] - insets.bottom - Ui.dp(this, DEFAULT_ABOVE_BOTTOM_DP)
                - Ui.dp(this, BUTTON_DP));
        return new int[]{x, y};
    }

    private int clampX(int x) {
        int[] size = screenSize();
        return Math.max(0, Math.min(x, Math.max(0, size[0] - Ui.dp(this, BUTTON_DP))));
    }

    private int clampY(int y) {
        int[] size = screenSize();
        Insets insets = systemBarsInsets();
        int top = insets.top + Ui.dp(this, EDGE_DP);
        int maxY = size[1] - insets.bottom - Ui.dp(this, EDGE_DP) - Ui.dp(this, BUTTON_DP);
        return maxY < top ? top : Math.max(top, Math.min(y, maxY));
    }

    private int[] screenSize() {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect b = wm.getCurrentWindowMetrics().getBounds();
            return new int[]{b.width(), b.height()};
        }
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    private Insets systemBarsInsets() {
        if (Build.VERSION.SDK_INT >= 30) {
            return wm.getCurrentWindowMetrics().getWindowInsets()
                    .getInsets(WindowInsets.Type.systemBars());
        }
        // Pre-API 30 has no window insets: reserve the real system-bar heights instead of
        // letting the button / panel slide under the status / navigation bar.
        return Insets.of(0, statusBarHeight(), 0, navigationBarHeight());
    }

    private int statusBarHeight() {
        return systemBarHeight("status_bar_height");
    }

    private int navigationBarHeight() {
        return systemBarHeight("navigation_bar_height");
    }

    private int systemBarHeight(String name) {
        int resId = getResources().getIdentifier(name, "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
    }

    // ---- panel ----

    private void togglePanel() {
        if (panelOpen) collapsePanel();
        else expandPanel();
    }

    private void expandPanel() {
        // Rebuild every time: Ui colours are evaluated once at build, so a cached panel
        // kept black-on-dark (or light-on-light) text after a day/night switch.
        if (panelRoot != null && panelAdded) {
            try { wm.removeView(panelRoot); } catch (Exception ignored) { }
            panelAdded = false;
        }
        panelRoot = null;
        buildPanel();
        updatePanel();
        int[] size = screenSize();
        int panelWidth = Math.min(Ui.dp(this, PANEL_MAX_DP), Math.max(0, size[0] - Ui.dp(this, 32)));
        panelRoot.measure(View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int panelHeight = panelRoot.getMeasuredHeight();
        int x = buttonParams.x <= size[0] / 2
                ? buttonParams.x + Ui.dp(this, BUTTON_DP) + Ui.dp(this, EDGE_DP)
                : buttonParams.x - Ui.dp(this, EDGE_DP) - panelWidth;
        x = Math.max(0, Math.min(x, Math.max(0, size[0] - panelWidth)));
        int y = buttonParams.y + Ui.dp(this, BUTTON_DP) / 2 - panelHeight / 2;
        Insets insets = systemBarsInsets();
        int top = insets.top + Ui.dp(this, EDGE_DP);
        int maxY = size[1] - insets.bottom - Ui.dp(this, EDGE_DP) - panelHeight;
        y = maxY < top ? top : Math.max(top, Math.min(y, maxY));
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                panelWidth, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = x;
        params.y = y;
        wm.addView(panelRoot, params);
        panelAdded = true;
        panelOpen = true;
        if (!Ui.reducedMotion(this)) {
            panelRoot.setScaleX(0.9f);
            panelRoot.setScaleY(0.9f);
            panelRoot.animate().scaleX(1f).scaleY(1f).setDuration(ANIM_MS).start();
        }
        refreshButton();
        panelRoot.post(() -> (dexRow.isEnabled() ? dexRow : panelClose).requestFocus());
    }

    private void collapsePanel() {
        if (!panelAdded) {
            panelOpen = false;
            return;
        }
        wm.removeView(panelRoot);
        panelAdded = false;
        panelOpen = false;
        refreshButton();
        buttonRoot.requestFocus();
    }

    private void buildPanel() {
        panelRoot = new LinearLayout(this);
        panelRoot.setOrientation(LinearLayout.VERTICAL);
        panelRoot.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        panelRoot.setElevation(Ui.dp(this, 8));
        panelRoot.setBackground(Ui.round(Ui.surface(this), Ui.dp(this, 16)));
        panelRoot.setContentDescription(getString(R.string.floating_button_panel_cd));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(Ui.dp(this, 48));
        panelStatus = Ui.label(this, "");
        panelStatus.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(panelStatus);
        ImageView close = new ImageView(this);
        panelClose = close;
        close.setImageDrawable(Ui.icon(this, R.drawable.ic_close, Ui.onSurfaceVariant(this)));
        close.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        close.setMinimumWidth(Ui.dp(this, 48));
        close.setMinimumHeight(Ui.dp(this, 48));
        close.setContentDescription(getString(R.string.common_close));
        close.setClickable(true);
        close.setFocusable(true);
        close.setOnClickListener(v -> collapsePanel());
        header.addView(close);
        panelRoot.addView(header);

        dexRow = buildRow(0, R.drawable.ic_car, v -> {
            DexSession s = DexSession.get();
            if (s.state() == DexSession.ACTIVE) s.stop();
            else s.start(this);
            collapsePanel();
        });
        panelRoot.addView(dexRow);
        LinearLayout touchRow = buildRow(1, R.drawable.ic_touch, v -> {
            collapsePanel();
            startActivity(new Intent(this, ControlModeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
        panelRoot.addView(touchRow);
        offRow = buildRow(2, R.drawable.ic_close, v -> {
            // Turn the switch off and stop the service (onDestroy removes the overlay).
            Prefs.setFloatingButtonEnabled(this, false);
            stopSelf();
        });
        panelRoot.addView(offRow);
        offLabel.setText(R.string.floating_button_notification_stop);
        offCaption.setText(R.string.floating_button_off_desc);
        offRow.setContentDescription(getString(R.string.floating_button_notification_stop));
        touchLabel.setText(R.string.floating_button_touchpad);
        touchCaption.setText(R.string.floating_button_touchpad_desc);
        // Ui.label/caption resolve textColorPrimary via the Service theme, which stays a
        // day-theme grey in dark mode; set explicit night-aware colours instead.
        int primary = Ui.night(this) ? 0xFFECEFF3 : 0xFF111418;
        int secondary = Ui.night(this) ? 0xFFB9BEC7 : 0xFF5F6368;
        panelStatus.setTextColor(primary);
        dexLabel.setTextColor(primary);
        dexCaption.setTextColor(secondary);
        touchLabel.setTextColor(primary);
        touchCaption.setTextColor(secondary);
        offLabel.setTextColor(primary);
        offCaption.setTextColor(secondary);
        touchRow.setContentDescription(getString(R.string.floating_button_touchpad));
    }

    /** A 56 dp-min row: 24 dp icon, label (14 sp medium) + caption (12 sp), ripple. */
    private LinearLayout buildRow(int kind, int iconRes, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(this, 56));
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        row.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(Ui.accent(this) & 0x33FFFFFF),
                Ui.round(0x00000000, Ui.dp(this, 12)), null));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(onClick);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(Ui.icon(this, iconRes, Ui.onSurfaceVariant(this)));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 24), Ui.dp(this, 24));
        iconLp.setMarginEnd(Ui.dp(this, 12));
        row.addView(icon, iconLp);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView label = Ui.label(this, "");
        TextView caption = Ui.caption(this, "");
        texts.addView(label);
        texts.addView(caption);
        row.addView(texts);
        switch (kind) {
            case 0:
                dexLabel = label;
                dexCaption = caption;
                break;
            case 1:
                touchLabel = label;
                touchCaption = caption;
                break;
            default:
                offLabel = label;
                offCaption = caption;
                break;
        }
        return row;
    }

    private void updatePanel() {
        int state = DexSession.get().state();
        int reason = DexSession.get().errorReason();
        boolean starting = FloatingDexLogic.starting(state, DexSession.get().busy());
        panelStatus.setText(DexSession.label(this, state, reason));
        int kind = FloatingDexLogic.dexRowLabelKind(state, reason);
        String label;
        if (kind == FloatingDexLogic.LABEL_STOP) {
            label = getString(R.string.common_stop_dex);
        } else if (kind == FloatingDexLogic.LABEL_ACTION) {
            label = DexSession.actionLabel(this, state, reason);
        } else if (kind == FloatingDexLogic.LABEL_UNSUPPORTED) {
            label = DexSession.label(this, state, reason);
        } else {
            label = getString(R.string.common_start_dex);
        }
        dexLabel.setText(label);
        if (starting) dexCaption.setText(R.string.dex_starting);
        else if (kind == FloatingDexLogic.LABEL_UNSUPPORTED) dexCaption.setText(R.string.dex_enable_hint);
        else dexCaption.setText(DexSession.label(this, state, reason));
        boolean enabled = FloatingDexLogic.dexRowEnabled(state, reason, DexSession.get().busy());
        dexRow.setEnabled(enabled);
        dexRow.setContentDescription(label);
        dexRow.setAlpha(enabled ? 1f : 0.6f);
    }

    /** Indeterminate ring around the button while STARTING; static under reduced motion. */
    private static final class RingView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private ValueAnimator animator;
        private float rotation;

        RingView(Context c) {
            super(c);
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
        }

        void setAnimating(boolean animating) {
            if (animating && animator == null) {
                animator = ValueAnimator.ofFloat(0f, 360f);
                animator.setDuration(1000);
                animator.setRepeatCount(ValueAnimator.INFINITE);
                animator.addUpdateListener(a -> {
                    rotation = (Float) a.getAnimatedValue();
                    invalidate();
                });
                animator.start();
            } else if (!animating && animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setColor(Ui.onAccentContainer(getContext()));
            paint.setStrokeWidth(Ui.dp(getContext(), 3));
            float inset = Ui.dp(getContext(), 2);
            float r = Math.min(getWidth(), getHeight()) / 2f - inset - paint.getStrokeWidth();
            if (r <= 0) return;
            canvas.save();
            canvas.rotate(rotation, getWidth() / 2f, getHeight() / 2f);
            canvas.drawArc(getWidth() / 2f - r, getHeight() / 2f - r, getWidth() / 2f + r,
                    getHeight() / 2f + r, -90f, 270f, false, paint);
            canvas.restore();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }
    }
}
