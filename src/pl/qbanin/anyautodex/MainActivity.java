package pl.qbanin.anyautodex;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

/**
 * Home: status cards only when something needs doing (the car
 * has the display, Shizuku isn't ready, not installed for the car), then the apps in the car with
 * Try, a bottom bar (Settings | Help | pinned Choose apps), and a DeX session card
 * in DeX mode. The overflow menu still offers Settings too.
 */
public final class MainActivity extends Activity implements Shell.Listener {
    static final String UNKNOWNAUTO = "com.mag.unknownauto";
    static final String UNKNOWNAUTO_RELEASES = "https://github.com/GitMag/UnknownAuto/releases/latest";
    private static final int MENU_SETTINGS = 1;

    private LinearLayout cards;
    private TextView section, sectionCount;
    private View empty;
    private ListView list;
    private final AppAdapter adapter = new AppAdapter();
    private List<Apps.App> chosen = new ArrayList<>();
    private int lastDexState = -1; // for the session card crossfade, on state change only
    private final Runnable carChanged = this::refresh;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Shell.init(this);
        setTitle(R.string.app_name);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.VERTICAL);
        header.addView(cards);

        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.HORIZONTAL);
        sec.setPadding(dp(16), dp(16), dp(16), dp(4));
        sec.addView(iconBox(R.drawable.ic_car, Ui.primaryContainer(this), Ui.onPrimaryContainer(this), 32, 8),
                new LinearLayout.LayoutParams(dp(32), dp(32)));
        section = Ui.text(this, getString(R.string.home_section_in_car), 14, true, Ui.onSurface(this));
        section.setPadding(dp(12), 0, 0, 0);
        sec.addView(section, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sectionCount = Ui.text(this, "", 14, false, Ui.text2(this));
        sec.addView(sectionCount);
        Button preview = Ui.textButton(this, getString(R.string.home_preview));
        preview.setOnClickListener(v -> { startActivity(new Intent(this, PreviewActivity.class)); Ui.fade(this); });
        sec.addView(preview);
        header.addView(sec);

        empty = emptyState();
        // Reserve room for the overlay bottom bar (48 dp + gaps) below this
        // state: internal padding does not lift it when the notice cards
        // above make the header taller than the screen.
        LinearLayout.LayoutParams emptyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        emptyLp.bottomMargin = dp(88); // 64 dp floating bar + its 12 dp margins + 12 dp gap
        header.addView(empty, emptyLp);

        list = new ListView(this);
        list.addHeaderView(header, null, false);
        list.setAdapter(adapter);
        list.setDivider(new android.graphics.drawable.InsetDrawable(
                new android.graphics.drawable.ColorDrawable(Ui.outlineVariant(this)),
                dp(72), 0, dp(16), 0));
        list.setDividerHeight(dp(1));
        list.setClipToPadding(false);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            Apps.App a = (Apps.App) parent.getItemAtPosition(pos);
            if (a != null) tryApp(a);
        });

        // Bottom bar (48 dp): Settings | Help, then the pinned Choose apps. The overflow
        // menu still offers Settings too.
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackground(Ui.round(Ui.surface(this), dp(24)));
        bottomBar.setPadding(dp(8), dp(8), dp(8), dp(8));
        Button settingsB = Ui.textButton(this, getString(R.string.common_settings));
        settingsB.setOnClickListener(v -> { startActivity(new Intent(this, SettingsActivity.class)); Ui.fade(this); });
        bottomBar.addView(settingsB, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        Button helpB = Ui.textButton(this, getString(R.string.common_help));
        helpB.setOnClickListener(v -> { startActivity(new Intent(this, HelpActivity.class)); Ui.fade(this); });
        bottomBar.addView(helpB, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        Button choose = Ui.filled(this, getString(R.string.home_choose_apps));
        choose.setOnClickListener(v -> { startActivity(new Intent(this, PickerActivity.class)); Ui.fade(this); });
        LinearLayout.LayoutParams chooseLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        chooseLp.setMargins(dp(8), 0, 0, 0);
        bottomBar.addView(choose, chooseLp);

        FrameLayout root = new FrameLayout(this);
        root.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64), Gravity.BOTTOM);
        root.addView(bottomBar, bp);
        // the bar sits 12 dp above the navigation bar; the list can scroll its last row clear of it
        // the button sits 12 dp above the navigation bar; the list can scroll its last row clear of it
        // edge-to-edge (Android 15+): the top inset covers the status bar and the action bar
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars());
                top = i.top;
                bottom = i.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            bp.setMargins(dp(16), 0, dp(16), bottom + dp(12));
            bottomBar.setLayoutParams(bp);
            list.setPadding(0, top, 0, bottom + dp(12 + 64 + 12));
            return insets;
        });
        setContentView(root);
    }

    /**
     * A Bluetooth (or other hardware) keyboard: the keys go to the car's display, not to this
     * screen — BtInputBridge decides, and only when a display is there to type into.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (BtInputBridge.key(e, this)) return true;
        return super.dispatchKeyEvent(e);
    }

    /** A Bluetooth (or other hardware) mouse: the pointer goes to the car's display. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (BtInputBridge.mouse(e, this)) return true;
        return super.dispatchTouchEvent(e);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Shell.addListener(this);
        Mirror.addCarListener(carChanged);
        Shell.connect();
        DexSession.get().addListener(this::refresh);
        DexSession.get().sync();
        FloatingDexService.sync(this);
        new Thread(() -> {
            List<Apps.App> apps = Apps.chosen(this);
            runOnUiThread(() -> {
                chosen = apps;
                refresh();
            });
        }, "anyauto-apps").start();
        refresh();
        // only here, while AnyAuto is open; skipped when turned off or checked within the hour
        Updater.check(this, false, r -> refresh());
    }

    @Override
    protected void onPause() {
        Shell.removeListener(this);
        Mirror.removeCarListener(carChanged);
        DexSession.get().removeListener(this::refresh);
        super.onPause();
    }

    @Override
    public void onShellChanged() {
        refresh();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        // the settings moved to the Settings screen (docs/ui-dex-mode.md §2)
        menu.add(0, MENU_SETTINGS, 0, R.string.common_settings);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == MENU_SETTINGS) {
            startActivity(new Intent(this, SettingsActivity.class));
            Ui.fade(this);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }


    // ------------------------------------------------------------------ status cards

    private void refresh() {
        cards.removeAllViews();
        boolean onCar = Mirror.carShowing();
        boolean checklistExpanded = false;
        if (!onCar && !"skipped".equals(Prefs.onboardingState(this))) {
            List<CheckItem> checklist = evaluateChecklist();
            boolean allReady = true;
            for (CheckItem item : checklist) {
                if (item.state != ChecklistState.OK && item.state != ChecklistState.RESOLVED) {
                    allReady = false;
                    break;
                }
            }
            if (allReady) {
                if (!"done".equals(Prefs.onboardingState(this))) Prefs.setOnboardingDone(this);
            } else {
                checklistExpanded = true;
                cards.addView(buildChecklist(checklist));
            }
        } else if (!onCar) {
            cards.addView(skippedChecklistRow());
        }
        if (onCar) {
            cards.addView(card(R.drawable.ic_car, getString(R.string.home_on_car_screen),
                    Prefs.phoneGroup(this) == 0 || Prefs.keepPhoneOn(this)
                            ? getString(R.string.home_on_car_body_blocked)
                            : getString(R.string.home_on_car_body_phone_awake)));
        }
        Shell.State st = Shell.state();
        // "Shizuku", or the fork the phone has instead ("Shevery")
        String shizuku = Shell.managerLabel();
        if (!checklistExpanded) switch (st) {
            case READY:
                if (Shell.rootOnOldAndroid()) {
                    cards.addView(card(R.drawable.ic_shell, getString(R.string.home_shizuku_running_fmt, shizuku),
                            getString(R.string.home_root_old_android, shizuku),
                            Ui.filled(this, getString(R.string.common_open, shizuku)), v -> openShizuku()));
                    break;
                }
                cards.addView(slim(Ui.icon(this, R.drawable.ic_check, Ui.accent(this)), null, getString(R.string.home_shizuku_running_fmt, shizuku)));
                break;
            case CONNECTING:
                ProgressBar p = new ProgressBar(this);
                p.setIndeterminate(true);
                cards.addView(slim(null, p, getString(R.string.home_connecting_fmt, shizuku)));
                break;
            case NO_SHIZUKU:
                cards.addView(card(R.drawable.ic_shell, getString(R.string.home_shizuku_not_installed),
                        getString(R.string.home_shizuku_not_installed_body),
                        Ui.filled(this, getString(R.string.common_get_shizuku)), v -> openStore()));
                break;
            case NOT_RUNNING:
                cards.addView(card(R.drawable.ic_shell, getString(R.string.home_shizuku_not_running_fmt, shizuku),
                        getString(R.string.home_shizuku_not_running_body_fmt, shizuku),
                        Ui.filled(this, getString(R.string.common_open, shizuku)), v -> openShizuku()));
                break;
            case OLD_SHIZUKU:
                cards.addView(card(R.drawable.ic_shell, getString(R.string.home_shizuku_too_old),
                        getString(R.string.home_shizuku_too_old_body),
                        Ui.filled(this, getString(R.string.common_update_shizuku)), v -> openStore()));
                break;
            case NO_PERMISSION:
                cards.addView(card(R.drawable.ic_shell, getString(R.string.home_allow_in_fmt, shizuku),
                        getString(R.string.home_allow_body_fmt, shizuku),
                        Ui.filled(this, getString(R.string.common_allow)), v -> Shell.requestPermission()));
                break;
        }

        // DeX mode: the home card only while the session needs attention (spec §5)
        int dexReason = DexSession.get().attentionReason(this);
        if (dexReason != 0) {
            String action = DexSession.actionLabel(this, DexSession.ERROR, dexReason);
            Button dbtn = null;
            View.OnClickListener dact = null;
            if (getString(R.string.dex_action_open_shizuku).equals(action)) {
                dbtn = Ui.filled(this, getString(R.string.common_open, shizuku));
                dact = v -> openShizuku();
            } else if (getString(R.string.dex_not_allowed).equals(action)) {
                dbtn = Ui.filled(this, getString(R.string.common_allow));
                dact = v -> Shell.requestPermission();
            } else if (getString(R.string.dex_action_retry).equals(action)) {
                dbtn = Ui.filled(this, getString(R.string.common_retry));
                dact = v -> DexSession.get().start(this);
            }
            String body;
            if (dexReason == DexSession.ERR_DEX_UNSUPPORTED) {
                // variant B (spec §5): no button, the hint says where the switch is
                body = getString(R.string.dex_enable_hint);
            } else if (DexSession.get().state() == DexSession.ERROR) {
                body = "";
            } else {
                body = getString(R.string.home_dex_on_fix_shizuku);
            }
            cards.addView(card(R.drawable.ic_phone_alert, DexSession.label(this, DexSession.ERROR, dexReason),
                    body, dbtn, dact));
        }
        String update = Updater.readyVersion(this);
        if (update != null) {
            boolean ua = isUnknownAutoInstalled(this);
            View c = card(R.drawable.ic_check, getString(R.string.home_update_ready_fmt, update),
                    ua ? getString(R.string.home_update_ready_ua)
                            : getString(R.string.home_update_ready_no_ua),
                    Ui.filled(this, ua ? getString(R.string.common_update) : getString(R.string.home_unknownauto_get)),
                    v -> {
                        if (ua) Updater.install(this);
                        else openUnknownAuto(this);
                    });
            Button news = Ui.textButton(this, getString(R.string.home_whats_new));
            news.setOnClickListener(v -> Updater.openReleasePage(this));
            ((LinearLayout) c.findViewWithTag("buttons")).addView(news, 0);
            cards.addView(c);
        }
        // Last update check (from QBANIN/AnyAutoDex): date + OK / error, not just the log.
        // A ready update already has its own card above; this row covers the up-to-date and
        // failed cases, which otherwise left no trace on Home.
        if (update == null && Prefs.lastUpdateCheck(this) > 0) {
            String err = Prefs.updateCheckError(this);
            String when = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(new Date(Prefs.lastUpdateCheck(this)));
            cards.addView(slim(Ui.icon(this, R.drawable.ic_check, Ui.text2(this)), null,
                    err != null && !err.isEmpty()
                            ? getString(R.string.home_update_checked_error_fmt, when, err)
                            : getString(R.string.home_update_checked_ok_fmt, when)));
        }
        long version = versionCode();
        if (!checklistExpanded && !installedForCar(this) && !Prefs.installCardHidden(this, version)) {
            View c = card(R.drawable.ic_car, getString(R.string.home_not_installed_for_car), getString(R.string.home_install_body),
                    Ui.filled(this, unknownAutoLabel(this)), v -> openUnknownAuto(this));
            Button hide = Ui.textButton(this, getString(R.string.common_hide));
            hide.setOnClickListener(v -> {
                Prefs.hideInstallCard(this, version);
                refresh();
            });
            LinearLayout buttons = c.findViewWithTag("buttons");
            buttons.addView(hide, 0);
            cards.addView(c);
        }

        // before the first drives: a black phone is on purpose, not a crash
        int group = Prefs.phoneGroup(this);
        if (!onCar && group != 0 && !Prefs.keepPhoneOn(this) && !Prefs.darkNoteHidden(this)) {
            View c = card(R.drawable.ic_phone_sleep,
                    group == 1 ? getString(R.string.home_dark_title_certain) : getString(R.string.home_dark_title_maybe),
                    (group == 1 ? getString(R.string.home_dark_body_certain_prefix)
                            : getString(R.string.home_dark_body_maybe_prefix))
                            + " " + getString(R.string.home_dark_body_common),
                    Ui.textButton(this, getString(R.string.home_got_it)), v -> {
                        Prefs.hideDarkNote(this);
                        refresh();
                    });
            cards.addView(c);
        }
        // DeX session card (spec PRIV-80 section 3): in DeX mode, before the app list.
        // DeX session card (spec PRIV-80 section 3): in DeX mode, before the app list.
        if (Prefs.displayModeIsDex(this)) {
            View sessionCard = dexSessionCard();
            cards.addView(sessionCard);
            // The overlay bottom bar covers the card's action row when it rests
            // half-scrolled: bring a partially covered card clear of the bar.
            sessionCard.post(() -> scrollSessionCardClear(sessionCard));
        }
        boolean none = chosen.isEmpty();
        section.setVisibility(none ? View.GONE : View.VISIBLE);
        sectionCount.setVisibility(none ? View.GONE : View.VISIBLE);
        sectionCount.setText(getResources().getQuantityString(R.plurals.home_section_count, chosen.size(), chosen.size()));
        if (none && empty.getVisibility() != View.VISIBLE) {
            empty.setVisibility(View.VISIBLE);
            // The notice cards above can push the empty state below the
            // fold (and under the overlay bottom bar); scroll it into view.
            empty.post(() -> {
                int[] emptyLoc = new int[2];
                int[] listLoc = new int[2];
                empty.getLocationOnScreen(emptyLoc);
                list.getLocationOnScreen(listLoc);
                int dy = emptyLoc[1] + empty.getHeight()
                        - (listLoc[1] + list.getHeight() - dp(72));
                if (dy > 0) list.scrollBy(0, dy);
            });
        } else {
            empty.setVisibility(none ? View.VISIBLE : View.GONE);
        }
        adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------ first-drive checklist

    private enum ChecklistState { OK, ACTION, WAITING, LOADING, RESOLVED }

    private static final class CheckItem {
        final int icon;
        final String title;
        final String hint;
        final ChecklistState state;
        final String buttonLabel;
        final View.OnClickListener action;
        final String secondaryLabel;
        final View.OnClickListener secondaryAction;

        CheckItem(int icon, String title, String hint, ChecklistState state,
                  String buttonLabel, View.OnClickListener action,
                  String secondaryLabel, View.OnClickListener secondaryAction) {
            this.icon = icon;
            this.title = title;
            this.hint = hint;
            this.state = state;
            this.buttonLabel = buttonLabel;
            this.action = action;
            this.secondaryLabel = secondaryLabel;
            this.secondaryAction = secondaryAction;
        }
    }

    private static CheckItem okItem(int icon, String title) {
        return new CheckItem(icon, title, null, ChecklistState.OK, null, null, null, null);
    }

    private static CheckItem actionItem(int icon, String title, String hint,
                                        String buttonLabel, View.OnClickListener action) {
        return new CheckItem(icon, title, hint, ChecklistState.ACTION, buttonLabel, action, null, null);
    }

    private static CheckItem waitingItem(int icon, String title, String hint) {
        return new CheckItem(icon, title, hint, ChecklistState.WAITING, null, null, null, null);
    }

    private static CheckItem loadingItem(int icon, String title, String hint) {
        return new CheckItem(icon, title, hint, ChecklistState.LOADING, null, null, null, null);
    }

    private static CheckItem resolvedItem(int icon, String title, String hint,
                                          String secondaryLabel, View.OnClickListener secondaryAction) {
        return new CheckItem(icon, title, hint, ChecklistState.RESOLVED, null, null,
                secondaryLabel, secondaryAction);
    }

    /** The checklist in repair order (spec §2.1); DeX only in DeX mode. */
    private List<CheckItem> evaluateChecklist() {
        List<CheckItem> items = new ArrayList<>();
        Shell.State st = Shell.state();
        String shizuku = Shell.managerLabel();

        // 1. Shizuku is working. NO_PERMISSION counts: the manager is up, permission is point 2.
        boolean shizukuOk = false;
        CheckItem shizukuItem;
        switch (st) {
            case READY:
                if (Shell.rootOnOldAndroid()) {
                    shizukuItem = actionItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working),
                            getString(R.string.home_root_old_android, shizuku),
                            getString(R.string.common_open, shizuku), v -> openShizuku());
                } else {
                    shizukuItem = okItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working));
                    shizukuOk = true;
                }
                break;
            case NO_PERMISSION:
                shizukuItem = okItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working));
                shizukuOk = true;
                break;
            case CONNECTING:
                shizukuItem = loadingItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working),
                        getString(R.string.home_connecting_fmt, shizuku));
                break;
            case NO_SHIZUKU:
                shizukuItem = actionItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working),
                        getString(R.string.home_shizuku_not_installed_body),
                        getString(R.string.common_get_shizuku), v -> openStore());
                break;
            case NOT_RUNNING:
                shizukuItem = actionItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working),
                        getString(R.string.home_shizuku_not_running_body_fmt, shizuku),
                        getString(R.string.common_open, shizuku), v -> openShizuku());
                break;
            default: // OLD_SHIZUKU
                shizukuItem = actionItem(R.drawable.ic_shell, getString(R.string.home_checklist_shizuku_working),
                        getString(R.string.home_shizuku_too_old_body), getString(R.string.common_update_shizuku), v -> openStore());
                break;
        }
        items.add(shizukuItem);

        // 2. AnyAuto has permission.
        if (st == Shell.State.READY && shizukuOk) {
            items.add(okItem(R.drawable.ic_shell, getString(R.string.home_checklist_permission)));
        } else if (st == Shell.State.NO_PERMISSION && shizukuOk) {
            items.add(actionItem(R.drawable.ic_shell, getString(R.string.home_checklist_permission),
                    getString(R.string.home_allow_body_fmt, shizuku), getString(R.string.common_allow),
                    v -> Shell.requestPermission()));
        } else {
            items.add(waitingItem(R.drawable.ic_shell, getString(R.string.home_checklist_permission),
                    getString(R.string.home_checklist_first_shizuku)));
        }

        // 3. UnknownAuto is installed.
        boolean unknownOk = isUnknownAutoInstalled(this);
        if (unknownOk) {
            items.add(okItem(R.drawable.ic_car, getString(R.string.home_checklist_unknownauto)));
        } else {
            items.add(actionItem(R.drawable.ic_car, getString(R.string.home_checklist_unknownauto),
                    getString(R.string.home_checklist_unknownauto_body),
                    unknownAutoLabel(this), v -> openUnknownAuto(this)));
        }

        // 4. AnyAuto is installed for the car.
        if (installedForCar(this)) {
            items.add(okItem(R.drawable.ic_car, getString(R.string.home_checklist_installed_for_car)));
        } else if (!unknownOk) {
            items.add(waitingItem(R.drawable.ic_car, getString(R.string.home_checklist_installed_for_car),
                    getString(R.string.home_checklist_first_unknownauto)));
        } else {
            items.add(actionItem(R.drawable.ic_car, getString(R.string.home_checklist_installed_for_car),
                    getString(R.string.home_install_body), unknownAutoLabel(this), v -> openUnknownAuto(this)));
        }

        // 5. This phone supports DeX, in DeX mode only.
        if (Prefs.displayModeIsDex(this)) {
            DexSession dex = DexSession.get();
            int dexState = dex.state();
            if (dexState == DexSession.ACTIVE) {
                items.add(okItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported)));
            } else if (dexState == DexSession.STARTING) {
                items.add(loadingItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported),
                        DexSession.label(this, DexSession.STARTING, 0)));
            } else if (dexState == DexSession.OFF) {
                items.add(actionItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported),
                        getString(R.string.home_checklist_dex_start_check), getString(R.string.common_start_dex),
                        v -> DexSession.get().start(this)));
            } else { // ERROR
                int reason = dex.errorReason();
                if (reason == DexSession.ERR_DEX_UNSUPPORTED) {
                    items.add(resolvedItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported),
                            getString(R.string.dex_enable_hint),
                            getString(R.string.home_checklist_switch_to_apps), v -> {
                                Prefs.setDisplayMode(this, "apps");
                                refresh();
                            }));
                } else if (reason == DexSession.ERR_SHIZUKU_NOT_ALLOWED) {
                    items.add(actionItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported),
                            DexSession.label(this, DexSession.ERROR, reason), getString(R.string.common_allow),
                            v -> Shell.requestPermission()));
                } else if (reason == DexSession.ERR_NO_SHIZUKU) {
                    items.add(actionItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported),
                            DexSession.label(this, DexSession.ERROR, reason),
                                    Shell.manager() == null ? getString(R.string.common_get_shizuku) : getString(R.string.common_open, shizuku),
                            v -> openShizuku()));
                } else {
                    items.add(actionItem(R.drawable.ic_phone_alert, getString(R.string.home_checklist_dex_supported),
                            DexSession.label(this, DexSession.ERROR, reason), getString(R.string.common_retry),
                            v -> DexSession.get().start(this)));
                }
            }
        }
        return items;
    }

    /** One container on top of {@code cards} (spec §2): header with the count and Skip, then rows. */
    private View buildChecklist(List<CheckItem> items) {
        int done = 0;
        for (CheckItem item : items) {
            if (item.state == ChecklistState.OK || item.state == ChecklistState.RESOLVED) done++;
        }
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(16), dp(16), dp(16), dp(16));
        container.setBackground(Ui.round(Ui.card(this), dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(12), dp(16), 0);
        container.setLayoutParams(lp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setContentDescription(
                getString(R.string.home_checklist_content_desc_fmt, done, items.size()));
        LinearLayout headerText = new LinearLayout(this);
        headerText.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(this, getString(R.string.home_get_ready), 16, true, Ui.text(this));
        headerText.addView(title);
        TextView subtitle = Ui.text(this,
                getString(R.string.home_checklist_subtitle_fmt, done, items.size()),
                14, false, Ui.text2(this));
        subtitle.setLineSpacing(0, 1.15f);
        subtitle.setPadding(0, dp(4), 0, 0);
        headerText.addView(subtitle);
        header.addView(headerText, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button skip = Ui.textButton(this, getString(R.string.home_skip_for_now));
        skip.setContentDescription(getString(R.string.home_skip_checklist_desc));
        skip.setOnClickListener(v -> {
            Prefs.setOnboardingSkipped(this);
            refresh();
        });
        header.addView(skip);
        container.addView(header);

        for (CheckItem item : items) container.addView(checklistRow(item));
        return container;
    }

    /** A checklist row: icon + title/hint, a Done/Waiting status, and the fix button below. */
    private View checklistRow(CheckItem item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        row.setMinimumHeight(dp(48));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        int tint = item.state == ChecklistState.OK || item.state == ChecklistState.RESOLVED
                ? Ui.accent(this)
                : item.state == ChecklistState.WAITING ? Ui.text2(this) : Ui.text(this);
        top.addView(iconBox(item.icon,
                item.state == ChecklistState.OK || item.state == ChecklistState.RESOLVED
                        ? Ui.primaryContainer(this) : Ui.surfaceContainer(this),
                item.state == ChecklistState.OK || item.state == ChecklistState.RESOLVED
                        ? Ui.onPrimaryContainer(this) : Ui.onSurfaceVariant(this), 40, 12),
                new LinearLayout.LayoutParams(dp(40), dp(40)));
        if (item.state == ChecklistState.LOADING) {
            ProgressBar p = new ProgressBar(this);
            p.setIndeterminate(true);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(20), dp(20));
            plp.setMargins(dp(8), 0, 0, 0);
            top.addView(p, plp);
        }
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setPadding(dp(12), 0, 0, 0);
        text.addView(Ui.text(this, item.title, 14, true, Ui.text(this)));
        if (item.hint != null && !item.hint.isEmpty()) {
            TextView hint = Ui.text(this, item.hint, 14, false, Ui.text2(this));
            hint.setMaxLines(2);
            hint.setPadding(0, dp(2), 0, 0);
            text.addView(hint);
        }
        top.addView(text, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (item.state == ChecklistState.OK || item.state == ChecklistState.WAITING) {
            TextView status = Ui.text(this,
                    item.state == ChecklistState.OK ? getString(R.string.common_done) : getString(R.string.common_waiting),
                    14, false, Ui.text2(this));
            status.setPadding(dp(12), 0, 0, 0);
            top.addView(status);
        }
        row.addView(top);

        if (item.buttonLabel != null || item.secondaryLabel != null) {
            LinearLayout bottom = new LinearLayout(this);
            bottom.setGravity(Gravity.END);
            bottom.setPadding(0, dp(8), 0, 0);
            if (item.buttonLabel != null) {
                Button b = Ui.filled(this, item.buttonLabel);
                b.setContentDescription(getString(R.string.home_fix_fmt, item.title));
                b.setOnClickListener(item.action);
                bottom.addView(b);
            }
            if (item.secondaryLabel != null) {
                Button b = Ui.textButton(this, item.secondaryLabel);
                b.setOnClickListener(item.secondaryAction);
                bottom.addView(b);
            }
            row.addView(bottom);
        }
        return row;
    }

    /** The slim row for a skipped checklist: a way back in, nothing else. */
    private View skippedChecklistRow() {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(8), dp(16), 0);
        r.setMinimumHeight(dp(40));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Ui.icon(this, R.drawable.ic_check, Ui.text2(this)));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = Ui.text(this, getString(R.string.home_checklist_skipped), 14, false, Ui.text2(this));
        t.setPadding(dp(12), 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button b = Ui.textButton(this, getString(R.string.home_show_checklist_again));
        b.setOnClickListener(v -> {
            Prefs.resetOnboarding(this);
            refresh();
        });
        r.addView(b);
        return r;
    }

    /** DeX session card on Home (PRIV-80 section 3): state + filled Start/Stop + mode switch. */
    private View dexSessionCard() {
        int state = DexSession.get().state();
        int reason = DexSession.get().errorReason();
        boolean changed = state != lastDexState;
        lastDexState = state;
        boolean error = state == DexSession.ERROR;
        int bg = error ? Ui.errorContainer(this) : Ui.surface(this);
        int fg = error ? Ui.onErrorContainer(this) : Ui.onSurface(this);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(8));
        c.setBackground(Ui.round(bg, dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(12), dp(16), 0);
        c.setLayoutParams(lp);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(iconBox(state == DexSession.ACTIVE ? R.drawable.ic_car
                        : error ? R.drawable.ic_phone_alert : R.drawable.ic_shell,
                error ? Ui.errorContainer(this) : Ui.primaryContainer(this),
                error ? Ui.onErrorContainer(this) : Ui.onPrimaryContainer(this), 40, 12),
                new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView t = Ui.text(this, DexSession.label(this, state, reason), 16, true, fg);
        t.setPadding(dp(12), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(top);
        LinearLayout actions = new LinearLayout(this);
        // Stacked: the primary action takes the card's full inner width, so it
        // stays fully touchable on narrow screens (320 dp) instead of being
        // squeezed next to the mode switch and resting under the overlay bar.
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, dp(8), 0, 0);
        Button primary = null;
        if (state == DexSession.OFF) {
            primary = Ui.filled(this, getString(R.string.common_start_dex));
            primary.setOnClickListener(v -> DexSession.get().start(this));
        } else if (state == DexSession.ACTIVE) {
            primary = Ui.filled(this, getString(R.string.common_stop_dex));
            primary.setOnClickListener(v -> DexSession.get().stop());
        } else if (state == DexSession.STARTING) {
            primary = Ui.filled(this, getString(R.string.home_dex_starting));
            primary.setEnabled(false); // full-width placeholder keeps the layout from shifting
        } else { // ERROR: retry, like the attention card above
            primary = Ui.filled(this, getString(R.string.common_retry));
            primary.setOnClickListener(v -> DexSession.get().start(this));
        }
        if (primary != null) {
            LinearLayout.LayoutParams primaryLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            primaryLp.setMargins(0, 0, 0, dp(4));
            primary.setLayoutParams(primaryLp);
            actions.addView(primary);
        }
        Button switchMode = Ui.textButton(this, getString(R.string.home_switch_mode));
        switchMode.setEnabled(!DexSession.get().busy());
        switchMode.setOnClickListener(v -> switchMode());
        actions.addView(switchMode);
        c.addView(actions);
        if (changed && !Ui.reducedMotion(this)) {
            c.setAlpha(0f);
            c.animate().alpha(1f).setDuration(150).start();
        }
        return c;
    }

    /** Scrolls a session card resting half under the overlay bottom bar clear of it. */
    private void scrollSessionCardClear(View card) {
        int[] cardLoc = new int[2];
        int[] listLoc = new int[2];
        card.getLocationOnScreen(cardLoc);
        list.getLocationOnScreen(listLoc);
        int reserve = list.getPaddingBottom() > 0 ? list.getPaddingBottom() : dp(72);
        int clearBottom = list.getHeight() - reserve; // in list coordinates
        int cardTop = cardLoc[1] - listLoc[1];
        int cardBottom = cardLoc[1] + card.getHeight() - listLoc[1];
        if (cardBottom > clearBottom && cardTop < clearBottom) {
            list.scrollBy(0, cardBottom - clearBottom + dp(8));
        }
    }

    /** One-tap Apps <-> DeX switch from Home; mirrors SettingsActivity.selectMode. */
    private void switchMode() {
        if (DexSession.get().busy()) return;
        boolean toDex = !Prefs.displayModeIsDex(this);
        if (toDex && !DexSession.dexUsable()) return;
        Prefs.setDisplayMode(this, toDex ? "dex" : "apps");
        if (!toDex) DexSession.get().stop();
        refresh();
    }

    private View card(int icon, String title, String body) {
        return card(icon, title, body, null, null);
    }

    /** A card: icon + title, body, buttons right-aligned (the fixing one filled). */
    private View card(int icon, String title, String body, Button button, View.OnClickListener action) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(button != null ? 8 : 16));
        c.setBackground(Ui.round(Ui.card(this), dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(12), dp(16), 0);
        c.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(iconBox(icon, Ui.primaryContainer(this), Ui.onPrimaryContainer(this), 40, 12),
                new LinearLayout.LayoutParams(dp(40), dp(40)));
        TextView t = Ui.text(this, title, 16, true, Ui.text(this));
        t.setPadding(dp(12), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(top);
        TextView bt = Ui.text(this, body, 14, false, Ui.text2(this));
        bt.setPadding(0, dp(8), 0, 0);
        c.addView(bt);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setTag("buttons");
        buttons.setGravity(Gravity.END);
        if (button != null) {
            button.setOnClickListener(action);
            buttons.addView(button);
            buttons.setPadding(0, dp(8), 0, 0);
            c.addView(buttons);
        }
        return c;
    }

    /** A slim status row without a card: ready, connecting. */
    private View slim(android.graphics.drawable.Drawable icon, View leading, String text) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(8), dp(16), 0);
        r.setMinimumHeight(dp(40));
        if (leading != null) {
            r.addView(leading, new LinearLayout.LayoutParams(dp(20), dp(20)));
        } else {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon);
            r.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));
        }
        TextView t = Ui.text(this, text, 14, false, Ui.text2(this));
        t.setPadding(dp(12), 0, 0, 0);
        r.addView(t);
        return r;
    }

    private View emptyState() {
        LinearLayout e = new LinearLayout(this);
        e.setOrientation(LinearLayout.VERTICAL);
        e.setGravity(Gravity.CENTER_HORIZONTAL);
        // Keep the text clear of the floating bottom bar: 16 dp above the section header
        // (the old 72 dp pushed the text under the bar on a fresh install), and reserve
        // the bar's height (48 dp + its 12 dp margins) below, like the list padding
        // does for the last row, so the state can also be scrolled clear of it.
        e.setPadding(dp(32), dp(16), dp(32), dp(24 + 12 + 48 + 12));
        e.addView(iconBox(R.drawable.ic_car, Ui.primaryContainer(this), Ui.onPrimaryContainer(this), 64, 16),
                new LinearLayout.LayoutParams(dp(64), dp(64)));
        TextView t = Ui.text(this, getString(R.string.home_no_apps_yet), 18, true, Ui.text(this));
        t.setPadding(0, dp(16), 0, dp(8));
        t.setGravity(Gravity.CENTER);
        e.addView(t);
        TextView b = Ui.text(this, getString(R.string.home_no_apps_body), 14, false, Ui.text2(this));
        b.setGravity(Gravity.CENTER);
        e.addView(b);
        return e;
    }

    // ------------------------------------------------------------------ actions

    private void tryApp(Apps.App a) {
        if (Mirror.carShowing()) return;
        startActivity(new Intent(this, PreviewActivity.class).putExtra(PreviewActivity.EXTRA_APP, a.component));
        Ui.fade(this);
    }

    private void openStore() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + Shell.SHIZUKU_PACKAGE)));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")));
        }
    }

    private void openShizuku() {
        String pkg = Shell.manager();
        Intent i = pkg == null ? null : getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) startActivity(i);
        else openStore();
    }

    static boolean isUnknownAutoInstalled(Context c) {
        return c.getPackageManager().getLaunchIntentForPackage(UNKNOWNAUTO) != null;
    }

    static String unknownAutoLabel(Context c) {
        return c.getPackageManager().getLaunchIntentForPackage(UNKNOWNAUTO) != null ? c.getString(R.string.home_unknownauto_open) : c.getString(R.string.home_unknownauto_get);
    }

    static void openUnknownAuto(Context c) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(UNKNOWNAUTO);
        if (i == null) i = new Intent(Intent.ACTION_VIEW, Uri.parse(UNKNOWNAUTO_RELEASES));
        c.startActivity(i);
    }

    /** Installed as if from Google Play (UnknownAuto): the only install Android Auto runs in a car. */
    static boolean installedForCar(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            String installer = Build.VERSION.SDK_INT >= 30
                    ? pm.getInstallSourceInfo(c.getPackageName()).getInstallingPackageName()
                    : pm.getInstallerPackageName(c.getPackageName());
            return "com.android.vending".equals(installer);
        } catch (Exception e) {
            return false;
        }
    }

    private long versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ chosen apps

    private final class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return chosen.size();
        }

        @Override
        public Apps.App getItem(int i) {
            return chosen.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public boolean isEnabled(int i) {
            return !Mirror.carShowing();
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            Row r;
            if (v == null) {
                r = new Row();
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(56));
                row.setPadding(dp(16), dp(8), dp(8), dp(8));
                row.setBackground(new android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(Ui.primary(MainActivity.this) & 0x1AFFFFFF),
                        null, Ui.round(0x00000000, 0)));
                r.icon = new ImageView(MainActivity.this);
                row.addView(r.icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
                r.label = Ui.text(MainActivity.this, "", 16, false, Ui.text(MainActivity.this));
                r.label.setPadding(dp(16), 0, dp(8), 0);
                row.addView(r.label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                // the whole row is the target; the button only names it
                r.tryIt = Ui.textButton(MainActivity.this, getString(R.string.common_try));
                r.tryIt.setClickable(false);
                r.tryIt.setFocusable(false);
                row.addView(r.tryIt);
                row.setTag(r);
                v = row;
            } else {
                r = (Row) v.getTag();
            }
            Apps.App a = chosen.get(i);
            r.icon.setImageDrawable(a.icon(getPackageManager()));
            r.label.setText(a.label);
            r.tryIt.setAlpha(Mirror.carShowing() ? 0.38f : 1f);
            return v;
        }
    }

    private static final class Row {
        ImageView icon;
        TextView label;
        Button tryIt;
    }

    /** A rounded icon container (hub language): tinted icon centred in a coloured box. */
    private LinearLayout iconBox(int iconRes, int bg, int tint, int sizeDp, int radiusDp) {
        LinearLayout box = new LinearLayout(this);
        box.setBackground(Ui.round(bg, dp(radiusDp)));
        box.setGravity(Gravity.CENTER);
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(Ui.icon(this, iconRes, tint));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        return box;
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }
}
