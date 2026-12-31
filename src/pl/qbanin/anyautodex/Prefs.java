package pl.qbanin.anyautodex;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The apps chosen for the car and the one shown last. */
public final class Prefs {
    private static final String CAR_APPS = "car_apps";
    private static final String LAST = "last";
    private static final String KEYBOARD_ON_CAR = "keyboard_on_car";
    private static final String TOUCHPAD_SENSITIVITY = "touchpad_sensitivity";
    private static final String FULL_SCREEN = "full_screen";
    private static final String STRETCH_PORTRAIT = "stretch_portrait";
    private static final String STRETCHED_APPS = "stretched_apps";
    private static final String KEEP_PHONE_ON = "keep_phone_on";
    private static final String AUTO_UPDATE = "auto_update";
    private static final String UPDATE_CHECKED = "update_checked";
    private static final String UPDATE_VERSION = "update_version";
    private static final String UPDATE_CHECK_ERROR = "update_check_error";
    private static final String NAV_BAR = "nav_bar";
    private static final String NAV_RIGHT = "nav_right";
    private static final String PHONE_GROUP = "phone_group";
    private static final String DARK_NOTE_HIDDEN = "dark_note_hidden";
    private static final String DARK_TOLD = "dark_told";
    private static final String CAR_KNOB = "car_knob";
    private static final String POINTER_TOLD = "pointer_told";
    private static final String POINTER_BUTTONS = "pointer_buttons";
    private static final String VIRTUAL_HEIGHT = "virtual_height";

    private Prefs() {
    }

    private static volatile SharedPreferences cachedPrefs;
    private static volatile Context cachedCtx;

    private static SharedPreferences p(Context c) {
        Context app = c.getApplicationContext();
        SharedPreferences sp = cachedPrefs;
        if (sp == null || cachedCtx != app) {
            synchronized (Prefs.class) {
                if (cachedPrefs == null || cachedCtx != app) {
                    cachedPrefs = app.getSharedPreferences("anyauto", Context.MODE_PRIVATE);
                    cachedCtx = app;
                    sp = cachedPrefs;
                } else {
                    sp = cachedPrefs;
                }
            }
        }
        return sp;
    }

    /** The app's preferences, for listeners that react to a change (e.g. the car size). */
    static SharedPreferences shared(Context c) {
        return p(c);
    }

    static Set<String> carApps(Context c) {
        return new HashSet<>(p(c).getStringSet(CAR_APPS, new HashSet<>()));
    }

    static boolean isCarApp(Context c, ComponentName cn) {
        return carApps(c).contains(cn.flattenToString());
    }

    static void setCarApp(Context c, ComponentName cn, boolean on) {
        Set<String> s = carApps(c);
        if (on) s.add(cn.flattenToString());
        else s.remove(cn.flattenToString());
        p(c).edit().putStringSet(CAR_APPS, s).apply();
    }

    static List<ComponentName> carAppComponents(Context c) {
        List<ComponentName> out = new ArrayList<>();
        for (String f : carApps(c)) {
            ComponentName cn = ComponentName.unflattenFromString(f);
            if (cn != null) out.add(cn);
        }
        return out;
    }

    // the last car surface size: the phone preview takes the car's shape
    static final String CAR_W = "car_w";
    static final String CAR_H = "car_h";

    public static void setCarSize(Context c, int w, int h) {
        if (w > 0 && h > 0) p(c).edit().putInt(CAR_W, w).putInt(CAR_H, h).apply();
    }

    /** {width, height} of the last car surface, or null before the first car. */
    static int[] carSize(Context c) {
        int w = p(c).getInt(CAR_W, 0), h = p(c).getInt(CAR_H, 0);
        return w > 0 && h > 0 ? new int[]{w, h} : null;
    }

    // the install-for-the-car card was hidden for this version
    static boolean installCardHidden(Context c, long versionCode) {
        return p(c).getLong("install_card_hidden", -1) == versionCode;
    }

    static void hideInstallCard(Context c, long versionCode) {
        p(c).edit().putLong("install_card_hidden", versionCode).apply();
    }

    // the first-drive readiness checklist on Home: "pending" (default), "done" or "skipped"
    static String onboardingState(Context c) {
        String s = p(c).getString("onboarding_state", "pending");
        return "done".equals(s) || "skipped".equals(s) ? s : "pending";
    }

    static void setOnboardingDone(Context c) {
        p(c).edit().putString("onboarding_state", "done").apply();
    }

    static void setOnboardingSkipped(Context c) {
        p(c).edit().putString("onboarding_state", "skipped").apply();
    }

    static void resetOnboarding(Context c) {
        p(c).edit().putString("onboarding_state", "pending").apply();
    }

    public static ComponentName last(Context c) {
        String f = p(c).getString(LAST, null);
        return f == null ? null : ComponentName.unflattenFromString(f);
    }

    public static void setLast(Context c, ComponentName cn) {
        p(c).edit().putString(LAST, cn.flattenToString()).apply();
    }

    /** The app was closed on the car screen: the next drive starts at the apps grid. */
    public static void clearLast(Context c) {
        p(c).edit().remove(LAST).apply();
    }

    /** AnyAuto's navigation bar on the car screen (Back, Apps, Keyboard, Close, Hide); default shown. */
    public static boolean navBar(Context c) {
        return p(c).getBoolean(NAV_BAR, true);
    }

    public static void setNavBar(Context c, boolean on) {
        p(c).edit().putBoolean(NAV_BAR, on).apply();
    }

    /** Sun / high-contrast navigation bar in the car (light bar, 14 px labels); default off. */
    public static boolean sunContrast(Context c) {
        return p(c).getBoolean("sun_contrast", false);
    }

    public static void setSunContrast(Context c, boolean on) {
        p(c).edit().putBoolean("sun_contrast", on).apply();
    }

    /** The navigation bar on the car screen's right edge instead of the left (default left). */
    public static boolean navRight(Context c) {
        return p(c).getBoolean(NAV_RIGHT, false);
    }

    public static void setNavRight(Context c, boolean right) {
        p(c).edit().putBoolean(NAV_RIGHT, right).apply();
    }

    /**
     * What the last display told about this phone ({@code IDisplayService.phoneGroup}): 1 = the car
     * display shares the phone's display group, so the phone's screen goes dark while the car shows
     * AnyAuto; 0 = it has its own, the phone is left alone; -1 = not known yet.
     */
    static int phoneGroup(Context c) {
        return p(c).getInt(PHONE_GROUP, -1);
    }

    static void setPhoneGroup(Context c, int g) {
        if (g >= 0 && g != phoneGroup(c)) p(c).edit().putInt(PHONE_GROUP, g).apply();
    }

    /** The Home card "The phone's screen turns off in the car" was dismissed. */
    static boolean darkNoteHidden(Context c) {
        return p(c).getBoolean(DARK_NOTE_HIDDEN, false);
    }

    static void hideDarkNote(Context c) {
        p(c).edit().putBoolean(DARK_NOTE_HIDDEN, true).apply();
    }

    /** How many drives the car screen said that the phone's dark screen is on purpose. */
    static int darkTold(Context c) {
        return p(c).getInt(DARK_TOLD, 0);
    }

    static void addDarkTold(Context c) {
        p(c).edit().putInt(DARK_TOLD, darkTold(c) + 1).apply();
    }

    /**
     * The car has a rotary knob or a touchpad: Android Auto showed it the pan button (which touch
     * screens don't get) and the user pressed it. Its action strip then has Apps too.
     */
    public static boolean carKnob(Context c) {
        return p(c).getBoolean(CAR_KNOB, false);
    }

    static void setCarKnob(Context c) {
        if (!carKnob(c)) p(c).edit().putBoolean(CAR_KNOB, true).apply();
    }

    /** Forgets the knob car and the pointer hints (tests: the headless car's {@code --ez knob false}). */
    static void forgetCarKnob(Context c) {
        p(c).edit().remove(CAR_KNOB).remove(POINTER_TOLD).apply();
    }

    /**
     * The setting "Pointer buttons": Android Auto's buttons get Pointer, which turns them into
     * arrows, Tap and Done that move and click AnyAuto's pointer. For cars with a knob that
     * Android Auto takes for a touch screen (some wireless boxes), where the pan button never shows.
     */
    public static boolean pointerButtons(Context c) {
        return p(c).getBoolean(POINTER_BUTTONS, false);
    }

    public static void setPointerButtons(Context c, boolean on) {
        p(c).edit().putBoolean(POINTER_BUTTONS, on).apply();
    }


    /** How many drives the car explained the pointer (knob and touchpad cars). */
    static int pointerTold(Context c) {
        return p(c).getInt(POINTER_TOLD, 0);
    }

    static void addPointerTold(Context c) {
        p(c).edit().putInt(POINTER_TOLD, pointerTold(c) + 1).apply();
    }

    /** Where the keyboard opens while the car shows an app: on the car screen (default) or the phone. */
    public static boolean keyboardOnCar(Context c) {
        return p(c).getBoolean(KEYBOARD_ON_CAR, true);
    }

    public static void setKeyboardOnCar(Context c, boolean onCar) {
        p(c).edit().putBoolean(KEYBOARD_ON_CAR, onCar).apply();
    }

    /** How fast the phone's touchpad moves the cursor on the car screen (0.5–2.0, step 0.25; default 1.0). */
    public static float touchpadSensitivity(Context c) {
        return p(c).getFloat(TOUCHPAD_SENSITIVITY, 1.0f);
    }

    public static void setTouchpadSensitivity(Context c, float v) {
        p(c).edit().putFloat(TOUCHPAD_SENSITIVITY, v).apply();
    }

    /** The app also uses the band Android Auto keeps for Apps and Back (default on). */
    public static boolean fullScreen(Context c) {
        return p(c).getBoolean(FULL_SCREEN, true);
    }

    public static void setFullScreen(Context c, boolean on) {
        p(c).edit().putBoolean(FULL_SCREEN, on).apply();
    }

    /**
     * Portrait-only apps fill the car screen instead of standing upright in a column in the
     * middle (default on). Android 15+ only (Stretch): older Android can't do it.
     */
    public static boolean stretchPortrait(Context c) {
        return p(c).getBoolean(STRETCH_PORTRAIT, true);
    }

    public static void setStretchPortrait(Context c, boolean on) {
        p(c).edit().putBoolean(STRETCH_PORTRAIT, on).apply();
    }

    /** Packages AnyAuto put Android 15's stretch override on (Stretch), to take it off again. */
    static Set<String> stretchedApps(Context c) {
        return new HashSet<>(p(c).getStringSet(STRETCHED_APPS, new HashSet<>()));
    }

    static void setStretchedApps(Context c, Set<String> packages) {
        p(c).edit().putStringSet(STRETCHED_APPS, new HashSet<>(packages)).apply();
    }

    /** The phone stays awake with its screen on while the car shows AnyAuto (default off). */
    public static boolean keepPhoneOn(Context c) {
        return p(c).getBoolean(KEEP_PHONE_ON, false);
    }

    public static void setKeepPhoneOn(Context c, boolean on) {
        p(c).edit().putBoolean(KEEP_PHONE_ON, on).apply();
    }

    /** Check GitHub for a new version when AnyAuto is opened (default on). */
    public static boolean autoUpdate(Context c) {
        return p(c).getBoolean(AUTO_UPDATE, true);
    }

    public static void setAutoUpdate(Context c, boolean on) {
        p(c).edit().putBoolean(AUTO_UPDATE, on).apply();
    }

    static long lastUpdateCheck(Context c) {
        return p(c).getLong(UPDATE_CHECKED, 0);
    }
    /** Error of the last check, "" if it was OK, null if never checked (Home shows the date too). */
    static String updateCheckError(Context c) {
        return p(c).getString(UPDATE_CHECK_ERROR, null);
    }

    static void setUpdateCheckError(Context c, String error) {
        p(c).edit().putString(UPDATE_CHECK_ERROR, error == null ? "" : error).apply();
    }

    static void setLastUpdateCheck(Context c, long when) {
        p(c).edit().putLong(UPDATE_CHECKED, when).apply();
    }

    /** The downloaded update's version name (Updater), or null. */
    static String updateVersion(Context c) {
        return p(c).getString(UPDATE_VERSION, null);
    }

    static void setUpdateVersion(Context c, String v) {
        p(c).edit().putString(UPDATE_VERSION, v).apply();
    }

    /** Target virtual display height for the AnyAuto display (not DeX; see {@link #dexH}):
     *  0 = the car's native size, else 360/480/720/1080/1440. */
    public static int virtualHeight(Context c) {
        return p(c).getInt(VIRTUAL_HEIGHT, 0);
    }

    public static void setVirtualHeight(Context c, int h) {
        p(c).edit().putInt(VIRTUAL_HEIGHT, h == 0 || h == 360 || h == 480 || h == 720 || h == 1080 || h == 1440 ? h : 0).apply();
    }

    // ---- DeX mode (spec: docs/ui-dex-mode.md) ----

    private static final String DISPLAY_MODE = "display_mode";
    private static final String DEX_W = "dex_w";
    private static final String DEX_H = "dex_h";
    private static final String DEX_DPI = "dex_dpi";
    private static final String DEX_AUTO_START = "dex_auto_start";

    /** "apps" (the current mode, default) or "dex" (Samsung DeX on the car screen). */
    public static String displayMode(Context c) {
        return p(c).getString(DISPLAY_MODE, "apps");
    }

    public static void setDisplayMode(Context c, String mode) {
        p(c).edit().putString(DISPLAY_MODE, "dex".equals(mode) ? "dex" : "apps").apply();
    }

    public static boolean displayModeIsDex(Context c) {
        return "dex".equals(displayMode(c));
    }

    /** The DeX display size (default 1280 × 800) and dpi (default 240): startDeX(width, height, dpi). */
    public static int dexW(Context c) {
        return p(c).getInt(DEX_W, 1280);
    }

    public static int dexH(Context c) {
        return p(c).getInt(DEX_H, 800);
    }

    public static void setDexSize(Context c, int w, int h) {
        p(c).edit().putInt(DEX_W, w).putInt(DEX_H, h).apply();
    }

    public static int dexDpi(Context c) {
        return p(c).getInt(DEX_DPI, 240);
    }

    public static void setDexDpi(Context c, int dpi) {
        p(c).edit().putInt(DEX_DPI, dpi).apply();
    }

    /** The resolution dialog chose "Custom": the custom width/height rows show (spec §4). */
    public static boolean dexCustom(Context c) {
        return p(c).getBoolean("dex_custom", false);
    }

    public static void setDexCustom(Context c, boolean on) {
        p(c).edit().putBoolean("dex_custom", on).apply();
    }

    /** "Start DeX with Android Auto" (default on): the session starts when the car session does. */
    public static boolean dexAutoStart(Context c) {
        return p(c).getBoolean(DEX_AUTO_START, true);
    }

    public static void setDexAutoStart(Context c, boolean on) {
        p(c).edit().putBoolean(DEX_AUTO_START, on).apply();
    }

    /** "Stop DeX when Android Auto ends" (default on = the fix m4 behavior): off keeps DeX active after leaving the car. */
    public static boolean dexStopOnDisconnect(Context c) {
        return p(c).getBoolean("dex_stop_on_disconnect", true);
    }

    public static void setDexStopOnDisconnect(Context c, boolean on) {
        p(c).edit().putBoolean("dex_stop_on_disconnect", on).apply();
    }

    /** The floating DeX button (PRIV-87): off by default, it needs the manual overlay permission. */
    public static boolean floatingButtonEnabled(Context c) {
        return p(c).getBoolean("floating_button_enabled", false);
    }

    public static void setFloatingButtonEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("floating_button_enabled", on).apply();
    }

    /** The button's last snapped position as screen fractions (0..1, sentinel -1 = no save yet). */
    public static float[] floatingButtonPosition(Context c) {
        SharedPreferences sp = p(c);
        return new float[]{sp.getFloat("floating_button_x", -1f), sp.getFloat("floating_button_y", -1f)};
    }

    public static void setFloatingButtonPosition(Context c, float xFraction, float yFraction) {
        p(c).edit().putFloat("floating_button_x", xFraction).putFloat("floating_button_y", yFraction).apply();
    }

    /** Window snapping to the sides (PRIV-293): off by default. */
    public static boolean dexSnapEnabled(Context c) {
        return p(c).getBoolean("dex_snap_enabled", false);
    }

    public static void setDexSnapEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("dex_snap_enabled", on).apply();
    }

    /** Stored snap ratio key (default "1:1"), always one of DexSnap.Ratio's keys. */
    public static String dexSnapRatio(Context c) {
        return DexSnap.Ratio.fromKey(p(c).getString("dex_snap_ratio", DexSnap.Ratio.ONE_ONE.key())).key();
    }

    public static void setDexSnapRatio(Context c, String ratio) {
        p(c).edit().putString("dex_snap_ratio", DexSnap.Ratio.fromKey(ratio).key()).apply();
    }

    /** Last snap attempt used mechanism (c) resizing (default false: unproven until a snap succeeds). */
    public static boolean dexSnapResizeProven(Context c) {
        return p(c).getBoolean("dex_snap_resize_proven", false);
    }

    public static void setDexSnapResizeProven(Context c, boolean proven) {
        p(c).edit().putBoolean("dex_snap_resize_proven", proven).apply();
    }

    /** PRIV-298: Hermes home bridge (STT/TTS/action). */
    public static String dexVoiceUrl(Context c) {
        return p(c).getString("dex_voice_url", "http://192.168.10.100:8080");
    }

    public static void setDexVoiceUrl(Context c, String url) {
        p(c).edit().putString("dex_voice_url", url).apply();
    }

    public static String dexVoiceToken(Context c) {
        return p(c).getString("dex_voice_token", "");
    }

    public static void setDexVoiceToken(Context c, String token) {
        p(c).edit().putString("dex_voice_token", token).apply();
    }

    /** PRIV-298: ask "tak?" before close / close_all. Default on. */
    public static boolean dexVoiceConfirmDestructive(Context c) {
        return p(c).getBoolean("dex_voice_confirm_destructive", true);
    }

    public static void setDexVoiceConfirmDestructive(Context c, boolean on) {
        p(c).edit().putBoolean("dex_voice_confirm_destructive", on).apply();
    }

    /** Editable Hermes paths (defaults: /stt, /dex/act, /tts). */
    public static String dexVoiceSttPath(Context c) {
        return p(c).getString("dex_voice_stt_path", "/stt");
    }

    public static String dexVoiceActPath(Context c) {
        return p(c).getString("dex_voice_act_path", "/dex/act");
    }

    public static String dexVoiceTtsPath(Context c) {
        return p(c).getString("dex_voice_tts_path", "/tts");
    }

    public static String dexVoiceHealthPath(Context c) {
        return p(c).getString("dex_voice_health_path", "/health");
    }

    public static void setDexVoicePaths(Context c, String stt, String act, String tts, String health) {
        p(c).edit()
                .putString("dex_voice_stt_path", normPath(stt, "/stt"))
                .putString("dex_voice_act_path", normPath(act, "/dex/act"))
                .putString("dex_voice_tts_path", normPath(tts, "/tts"))
                .putString("dex_voice_health_path", normPath(health, "/health"))
                .apply();
    }

    /** Empty -> default; missing leading slash -> add it. */
    private static String normPath(String s, String def) {
        if (s == null) return def;
        s = s.trim();
        if (s.isEmpty()) return def;
        return s.startsWith("/") ? s : "/" + s;
    }

    /** Resolution "Auto": at DeX start the display is sized to the current car screen (scaled
     * by {@link #dexAutoScale}); a changed surface refits it, and the values are remembered in
     * Prefs. Default on a fresh install (no resolution preference stored yet); an existing
     * install keeps its stored choice. */
    public static boolean dexResolutionAuto(Context c) {
        SharedPreferences sp = p(c);
        String stored = sp.getString("dex_quality_profile", null);
        if (isQualityProfile(stored)) return QUALITY_AUTO.equals(stored);
        if (DexQualityDefaults.freshInstall(sp.contains("dex_quality_profile"),
                sp.contains("dex_resolution_auto"), sp.contains("dex_custom"),
                sp.contains(DEX_W), sp.contains(DEX_H))) return true;
        return sp.getBoolean("dex_resolution_auto", false);
    }

    public static void setDexResolutionAuto(Context c, boolean on) {
        p(c).edit().putBoolean("dex_resolution_auto", on).apply();
    }

    /** Auto scale (default 1.0): multiplies the detected car-screen size in Auto mode only. */
    public static double dexAutoScale(Context c) {
        return DexAutoScale.normalize(p(c).getFloat("dex_auto_scale", (float) DexAutoScale.DEFAULT));
    }

    public static void setDexAutoScale(Context c, double scale) {
        p(c).edit().putFloat("dex_auto_scale", (float) DexAutoScale.normalize(scale)).apply();
    }

    // ---- DeX session diagnostics (PRIV-73): written on state transitions only, never per frame.
    private static final String DEX_LAST_ERROR = "dex_last_error";
    private static final String DEX_LAST_ERROR_AT = "dex_last_error_at";
    private static final String DEX_LAST_SUCCESS_AT = "dex_last_success_at";
    private static final String DEX_STARTS = "dex_starts";
    private static final String DEX_SUCCESSES = "dex_successes";
    private static final String DEX_ERRORS = "dex_errors";

    /** The last DeX session error's text, or null if the session never failed. */
    static String lastDexError(Context c) {
        return p(c).getString(DEX_LAST_ERROR, null);
    }

    /** When the last DeX session error happened, 0 if never. */
    static long lastDexErrorAt(Context c) {
        return p(c).getLong(DEX_LAST_ERROR_AT, 0);
    }

    /** When the last DeX session reached ACTIVE, 0 if never. */
    static long lastDexSuccessAt(Context c) {
        return p(c).getLong(DEX_LAST_SUCCESS_AT, 0);
    }

    static int dexStarts(Context c) {
        return p(c).getInt(DEX_STARTS, 0);
    }

    static int dexSuccesses(Context c) {
        return p(c).getInt(DEX_SUCCESSES, 0);
    }

    static int dexErrors(Context c) {
        return p(c).getInt(DEX_ERRORS, 0);
    }

    static void recordDexStart(Context c) {
        p(c).edit().putInt(DEX_STARTS, dexStarts(c) + 1).apply();
    }

    static void recordDexSuccess(Context c) {
        p(c).edit().putInt(DEX_SUCCESSES, dexSuccesses(c) + 1)
                .putLong(DEX_LAST_SUCCESS_AT, System.currentTimeMillis()).apply();
    }

    static void recordDexError(Context c, String text) {
        p(c).edit().putString(DEX_LAST_ERROR, text)
                .putLong(DEX_LAST_ERROR_AT, System.currentTimeMillis())
                .putInt(DEX_ERRORS, dexErrors(c) + 1).apply();
    }

    /** Debug dump of the raw DeX datagrams (default off): no dexdump_*.bin file is written. */
    public static boolean dexDumpEnabled(Context c) {
        return p(c).getBoolean("dex_dump", false);
    }

    public static void setDexDumpEnabled(Context c, boolean on) {
        p(c).edit().putBoolean("dex_dump", on).apply();
        DexSession.get().setDexDumpEnabled(on); // cache for the per-datagram dump path
    }

    // Quality profile: resolution + auto-resolution only (DPI stays a separate setting).
    // Quality profile: resolution + auto-resolution only (DPI stays a separate setting).
    // A fresh install (no resolution preference stored) defaults to Auto; any stored
    // choice — including a pre-profile dex_w/dex_h — derives back to its profile, so
    // existing installs do not migrate.
    public static final String QUALITY_AUTO = "auto";
    public static final String QUALITY_PERFORMANCE = "performance";
    public static final String QUALITY_QUALITY = "quality";
    public static final String QUALITY_CUSTOM = "custom";

    /** The fixed size a profile sets, or null for Auto (car screen) and Custom. */
    static int[] dexQualitySize(String profile) {
        if (QUALITY_PERFORMANCE.equals(profile)) return new int[]{1280, 800};
        if (QUALITY_QUALITY.equals(profile)) return new int[]{1920, 1080};
        return null;
    }

    private static boolean isQualityProfile(String profile) {
        return QUALITY_AUTO.equals(profile) || QUALITY_PERFORMANCE.equals(profile)
                || QUALITY_QUALITY.equals(profile) || QUALITY_CUSTOM.equals(profile);
    }

    public static String dexQualityProfile(Context c) {
        String stored = p(c).getString("dex_quality_profile", null);
        if (isQualityProfile(stored)) return stored;
        return deriveDexQualityProfile(c);
    }

    private static String deriveDexQualityProfile(Context c) {
        if (dexResolutionAuto(c)) return QUALITY_AUTO;
        if (dexCustom(c)) return QUALITY_CUSTOM;
        int w = dexW(c), h = dexH(c);
        for (String profile : new String[]{QUALITY_PERFORMANCE, QUALITY_QUALITY}) {
            int[] size = dexQualitySize(profile);
            if (size != null && size[0] == w && size[1] == h) return profile;
        }
        return QUALITY_CUSTOM;
    }

    /** Applies a profile (Auto / Performance / Quality); the caller restarts a live session. */
    public static void setDexQualityProfile(Context c, String profile) {
        if (!QUALITY_AUTO.equals(profile) && !QUALITY_PERFORMANCE.equals(profile)
                && !QUALITY_QUALITY.equals(profile)) return;
        int[] size = dexQualitySize(profile);
        // One edit, one apply: the profile and the size it implies land together, so a
        // process killed mid-write can't leave Quality pointing at 1280 x 800.
        SharedPreferences.Editor e = p(c).edit();
        e.putString("dex_quality_profile", profile);
        if (size == null) { // Auto: sized to the car screen at DeX start
            e.putBoolean("dex_resolution_auto", true);
            e.putBoolean("dex_custom", false);
        } else {
            e.putBoolean("dex_resolution_auto", false);
            e.putBoolean("dex_custom", false);
            e.putInt(DEX_W, size[0]);
            e.putInt(DEX_H, size[1]);
        }
        e.apply();
    }

    /** Stores the profile implied by the current resolution settings (after a manual pick). */
    static void noteDexResolution(Context c) {
        p(c).edit().putString("dex_quality_profile", deriveDexQualityProfile(c)).apply();
    }
}
