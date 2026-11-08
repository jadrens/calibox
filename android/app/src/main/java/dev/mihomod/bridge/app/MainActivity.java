package dev.mihomod.bridge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.PanelActivity;
import dev.mihomod.bridge.R;
import dev.mihomod.bridge.VpnCoreService;

/** Native replacement for the web dashboard, plus root deployment of mihomod or VPN mode. */
public final class MainActivity extends Activity {
    interface Work<T> {
        T run() throws Exception;
    }

    interface Done<T> {
        void accept(T value);
    }

    /** Opens the app and starts VPN mode, asking for the VPN permission first if needed. */
    public static final String ACTION_START_VPN = "dev.mihomod.bridge.action.START_VPN";
    static final int REQUEST_PROFILE = 41;
    static final int REQUEST_VPN = 42;
    private static final String STATE_TAB = "tab";

    final ExecutorService io = Executors.newCachedThreadPool();
    final Handler main = new Handler(Looper.getMainLooper());
    private volatile Endpoint endpoint;
    private Page[] pages;
    private int current = -1;
    private boolean resumed;
    private boolean destroyed;
    /** Keeps the header's connection state current on every tab, not just the home page. */
    private final Runnable statusPoll = this::pollStatus;

    private TextView titleView;
    private TextView subtitleView;
    private LinearLayout actions;
    private FrameLayout content;
    private LinearLayout header;
    private LinearLayout nav;
    private final ImageView[] navIcons = new ImageView[5];
    private final TextView[] navLabels = new TextView[5];
    SettingsPage settings;
    private HomePage home;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        endpoint = Endpoint.resolve(this);
        settings = new SettingsPage(this);
        home = new HomePage(this);
        pages = new Page[]{home, new ProxiesPage(this), new ConnectionsPage(this),
                new LogsPage(this), settings};
        setContentView(buildShell());
        edgeToEdge();
        select(state == null ? 0 : state.getInt(STATE_TAB, 0));
        refreshEndpoint(null);
        if (state == null) handleIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null || !ACTION_START_VPN.equals(intent.getAction())) return;
        select(0);
        if (startVpn()) home.onVpnStarting();
    }

    /**
     * Starts VPN mode, or asks for the VPN permission and starts it once granted. Returns
     * whether it started right away.
     */
    @SuppressWarnings("deprecation")
    boolean startVpn() {
        Intent consent = VpnService.prepare(this);
        if (consent == null) {
            VpnCoreService.start(this);
            return true;
        }
        try {
            startActivityForResult(consent, REQUEST_VPN);
        } catch (android.content.ActivityNotFoundException e) {
            toast(getString(R.string.vpn_permission_denied));
        }
        return false;
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (current >= 0) pages[current].onShow();
        main.removeCallbacks(statusPoll);
        main.post(statusPoll);
    }

    @Override protected void onPause() {
        resumed = false;
        main.removeCallbacks(statusPoll);
        if (current >= 0) pages[current].onHide();
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        io.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(STATE_TAB, current);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (current != 0) select(0);
        else super.onBackPressed();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_PROFILE && result == RESULT_OK && data != null && data.getData() != null)
            settings.importProfile(data.getData());
        if (request == REQUEST_VPN) {
            if (result == RESULT_OK) {
                VpnCoreService.start(this);
                home.onVpnStarting();
            } else {
                toast(getString(R.string.vpn_permission_denied));
            }
        }
    }

    Endpoint endpoint() { return endpoint; }

    Controller api() { return endpoint.controller(); }

    boolean isActive(Page page) { return resumed && current >= 0 && pages[current] == page; }

    void select(int index) {
        if (index < 0 || index >= pages.length) index = 0;
        if (index == current) return;
        if (current >= 0 && resumed) pages[current].onHide();
        if (current >= 0) pages[current].shown = false;
        current = index;
        Page page = pages[index];
        content.removeAllViews();
        View view = page.view();
        if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
        content.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        titleView.setText(page.title());
        actions.removeAllViews();
        page.addActions(actions);
        for (int i = 0; i < navIcons.length; i++) {
            boolean active = i == index;
            int color = Ui.color(this, active ? R.color.app_primary : R.color.app_on_surface_variant);
            navIcons[i].setImageTintList(android.content.res.ColorStateList.valueOf(color));
            navIcons[i].setBackground(active ? Ui.rounded(Ui.color(this,
                    R.color.app_primary_container), Ui.dp(this, 16)) : null);
            navLabels[i].setTextColor(color);
            navLabels[i].setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        page.shown = true;
        if (resumed) page.onShow();
    }

    void openSettings() { select(4); }

    void openWebPanel() {
        startActivity(new Intent(this, PanelActivity.class)
                .putExtra(PanelActivity.EXTRA_URL, endpoint.webPanelUrl()));
    }

    /** For the launcher shortcut, which opens the panel without going through this activity. */
    public static String webPanelUrl(Context context) {
        return Endpoint.resolve(context).webPanelUrl();
    }

    /** Re-reads panel.json (or the profile) and tells every page. */
    void refreshEndpoint(Runnable after) {
        async(() -> Endpoint.resolve(this), value -> {
            boolean changed = !value.controller().describe().equals(api().describe())
                    || !value.secret.equals(endpoint.secret);
            endpoint = value;
            if (changed) for (Page page : pages) page.onEndpointChanged();
            if (after != null) after.run();
        });
    }

    void setSubtitle(String value) { subtitleView.setText(value); }

    private void pollStatus() {
        if (!resumed || destroyed) return;
        Controller api = api();
        async(() -> api.json("/version").optString("version",
                        getString(R.string.home_unknown_version)),
                core -> setSubtitle(getString(R.string.home_subtitle_connected, core)),
                e -> setSubtitle(getString(R.string.home_subtitle_disconnected)));
        main.postDelayed(statusPoll, 5000);
    }

    void toast(String message) {
        if (!destroyed) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** Runs work on the IO pool; errors become a toast unless the activity is gone. */
    <T> void async(Work<T> work, Done<T> done) { async(work, done, null); }

    <T> void async(Work<T> work, Done<T> done, Done<Exception> failed) {
        if (destroyed) return;
        try {
            io.execute(() -> {
                try {
                    T value = work.run();
                    main.post(() -> {
                        if (!destroyed && done != null) done.accept(value);
                    });
                } catch (Exception e) {
                    main.post(() -> {
                        if (destroyed) return;
                        if (failed != null) failed.accept(e);
                        else toast(message(e));
                    });
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    static String message(Exception e) {
        String text = e.getMessage();
        return text == null || text.isEmpty() ? e.getClass().getSimpleName() : text;
    }

    private View buildShell() {
        LinearLayout root = Ui.vertical(this);
        root.setBackgroundColor(Ui.color(this, R.color.app_background));

        header = Ui.horizontal(this);
        header.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        LinearLayout titles = Ui.vertical(this);
        titleView = Ui.text(this, "", 24, R.color.app_on_surface);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        subtitleView = Ui.single(Ui.text(this, "", 12, R.color.app_on_surface_variant));
        titles.addView(titleView);
        titles.addView(subtitleView);
        header.addView(titles, Ui.weight(1));
        actions = Ui.horizontal(this);
        header.addView(actions, Ui.wrap());
        root.addView(header, Ui.matchWidth());

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        nav = Ui.horizontal(this);
        nav.setBackgroundColor(Ui.color(this, R.color.app_surface));
        nav.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        for (int i = 0; i < pages.length; i++) {
            final int index = i;
            LinearLayout item = Ui.vertical(this);
            item.setGravity(Gravity.CENTER);
            ImageView icon = Ui.icon(this, pages[i].icon(), R.color.app_on_surface_variant, 24);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                    Ui.dp(this, 56), Ui.dp(this, 30));
            int pad = Ui.dp(this, 4);
            icon.setPadding(pad, pad, pad, pad);
            item.addView(icon, iconParams);
            TextView label = Ui.text(this, pages[i].title(), 12, R.color.app_on_surface_variant);
            label.setPadding(0, Ui.dp(this, 2), 0, 0);
            item.addView(label, Ui.wrap());
            item.setOnClickListener(v -> select(index));
            item.setContentDescription(pages[i].title());
            navIcons[i] = icon;
            navLabels[i] = label;
            nav.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(nav, Ui.matchWidth());
        root.setOnApplyWindowInsetsListener(this::applyInsets);
        return root;
    }

    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @SuppressWarnings("deprecation")
    private WindowInsets applyInsets(View view, WindowInsets insets) {
        int left;
        int top;
        int right;
        int bottom;
        int ime = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            left = bars.left;
            top = bars.top;
            right = bars.right;
            bottom = bars.bottom;
            ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
        } else {
            left = insets.getSystemWindowInsetLeft();
            top = insets.getStableInsetTop();
            right = insets.getSystemWindowInsetRight();
            bottom = insets.getStableInsetBottom();
            ime = Math.max(0, insets.getSystemWindowInsetBottom() - bottom);
        }
        view.setPadding(left, 0, right, 0);
        header.setPadding(Ui.dp(this, 20), top + Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        // The keyboard covers the navigation bar, so it replaces that padding instead of adding.
        boolean typing = ime > bottom;
        nav.setVisibility(typing ? View.GONE : View.VISIBLE);
        nav.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6) + bottom);
        content.setPadding(0, 0, 0, typing ? ime : 0);
        return insets;
    }
}
