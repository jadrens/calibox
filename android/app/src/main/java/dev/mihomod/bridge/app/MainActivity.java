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
    public static final String ACTION_START_VPN = "com.calimoe.calibox.action.START_VPN";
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
    private final java.util.Set<android.app.Dialog> dialogs = new java.util.HashSet<>();
    /** Keeps the header's connection state current on every tab, not just the home page. */
    private final Runnable statusPoll = this::pollStatus;

    private TextView titleView;
    private TextView subtitleView;
    private LinearLayout actions;
    private PagePager content;
    private LinearLayout header;
    private FrameLayout nav;
    private ImageView[] navIcons;
    private View[] navButtons;
    private View navIndicator;
    private final android.animation.ArgbEvaluator navColors = new android.animation.ArgbEvaluator();
    SettingsPage settings;
    DashboardPage dashboard;
    private HomePage home;
    private boolean night;
    private final java.util.List<View> underNav = new java.util.ArrayList<>();
    private int navSpace;
    private int navTravel;
    private FrameLayout fabSlot;
    private boolean navHidden;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(Theme.wrap(Lang.wrap(base)));
    }

    // uiMode is handled here so a system dark-mode switch only rebuilds when the app follows it.
    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (Theme.mode(this).equals(Theme.MODE_SYSTEM) && night != Theme.night(this)) recreate();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        night = Theme.night(this);
        getWindow().getDecorView().setAlpha(1f);
        endpoint = Endpoint.resolve(this);
        settings = new SettingsPage(this);
        home = new HomePage(this);
        dashboard = new DashboardPage(this);
        pages = new Page[]{home, dashboard, settings};
        setContentView(buildShell());
        edgeToEdge();
        select(state == null ? 0 : state.getInt(STATE_TAB, 0));
        refreshEndpoint(null);
        ServiceWidget.refresh(this);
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
        content.cancelAnimation();
        // Recreated for a language change, for example: open dialogs would leak the window.
        for (android.app.Dialog dialog : new java.util.ArrayList<>(dialogs)) dialog.dismiss();
        dialogs.clear();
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
        if (request == REQUEST_PROFILE && result == RESULT_OK && data != null && data.getData() != null) {
            openDashboard(DashboardPage.PROFILE);
            dashboard.profile.importProfile(data.getData());
        }
        if (request == REQUEST_VPN) {
            if (result == RESULT_OK) {
                VpnCoreService.start(this);
                home.onVpnStarting();
            } else {
                toast(getString(R.string.vpn_permission_denied));
            }
        }
    }

    /** Rebuilds the activity for a new theme, fading out first so the switch isn't a flash. */
    void restyle() {
        // Only the content fades: recreate() keeps the window and its decor view, so an alpha
        // left on the decor would hide the new activity.
        View root = findViewById(android.R.id.content);
        root.animate().alpha(0f).setDuration(140).withEndAction(this::recreate).start();
    }

    Endpoint endpoint() { return endpoint; }

    Controller api() { return endpoint.controller(); }

    /** Dismissed with the activity; forgotten once it closes by itself. */
    void track(android.app.Dialog dialog, Runnable closed) {
        dialogs.add(dialog);
        dialog.setOnDismissListener(d -> {
            dialogs.remove(dialog);
            if (closed != null) closed.run();
        });
    }

    boolean isActive(Page page) { return resumed && current >= 0 && pages[current].contains(page); }

    void select(int index) {
        content.select(index, current >= 0);
    }

    /** Commit lifecycle/chrome once settling ends; previews do not start polling. */
    private void activatePage(int index) {
        if (index == current) return;
        if (current >= 0 && resumed) pages[current].onHide();
        if (current >= 0) pages[current].shown = false;
        current = index;
        Page page = pages[index];
        setHeaderLifted(false);
        navTravel = 0;
        setNavHidden(false);
        showFloatingAction(page.floatingAction());
        refreshChrome(page);
        for (int i = 0; i < navButtons.length; i++) navButtons[i].setSelected(i == index);
        page.shown = true;
        if (resumed) page.onShow();
    }

    /** The same fractional position renders the page and the floating navigation pill. */
    private void updateNavigation(float position) {
        if (navIndicator == null) return;
        navIndicator.setTranslationX(Ui.dp(this, 72) * position);
        int inactive = Ui.color(this, R.color.app_on_surface_variant);
        int active = Ui.color(this, R.color.app_on_primary_container);
        for (int i = 0; i < navIcons.length; i++) {
            float weight = PagerMotion.weight(position, i);
            int color = (Integer) navColors.evaluate(weight, inactive, active);
            navIcons[i].setImageTintList(android.content.res.ColorStateList.valueOf(color));
            navIcons[i].setScaleX(.94f + .06f * weight);
            navIcons[i].setScaleY(.94f + .06f * weight);
        }
        if (content.isMoving()) setNavHidden(false);
    }

    /** Header title and toolbar actions of the page on screen; a page calls it when its part changes. */
    void refreshChrome(Page page) {
        if (current < 0 || pages[current] != page) return;
        setTitleAnimated(page.title());
        actions.removeAllViews();
        page.addActions(actions);
    }

    /** LibChecker-style text switch: the old title slides up and out, the new one rises in. */
    private void setTitleAnimated(String title) {
        if (title.contentEquals(titleView.getText())) return;
        if (titleView.getText().length() == 0) {
            titleView.setText(title);
            return;
        }
        float shift = Ui.dp(this, 10);
        titleView.animate().cancel();
        titleView.animate().alpha(0f).translationY(-shift).setDuration(110).withEndAction(() -> {
            titleView.setText(title);
            titleView.setTranslationY(shift);
            titleView.animate().alpha(1f).translationY(0).setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2f)).start();
        }).start();
    }

    private boolean headerLifted;

    /** The header takes the surface colour and a hairline shadow once content scrolls under it. */
    void contentScrolled(Page page, boolean scrolled) {
        if (current >= 0 && pages[current].contains(page)) setHeaderLifted(scrolled);
    }

    /**
     * Content moved by dy pixels (positive towards the end). Reading on hides the navigation,
     * any scroll back brings it straight back, and so does reaching the top.
     */
    void navScrolled(int dy, boolean atTop) {
        if (content.isMoving()) return;
        if (atTop) {
            navTravel = 0;
            setNavHidden(false);
            return;
        }
        // Small jitters in either direction are ignored until they add up.
        if (dy > 0 != navTravel > 0) navTravel = 0;
        navTravel += dy;
        int threshold = Ui.dp(this, 24);
        if (navTravel > threshold) setNavHidden(true);
        else if (navTravel < -threshold / 3) setNavHidden(false);
    }

    private void setNavHidden(boolean hidden) {
        if (hidden == navHidden) return;
        navHidden = hidden;
        float distance = nav.getHeight() + ((FrameLayout.LayoutParams) nav.getLayoutParams()).bottomMargin;
        nav.animate().cancel();
        nav.animate().translationY(hidden ? distance : 0f).alpha(hidden ? 0f : 1f)
                .setDuration(hidden ? 200 : 260)
                .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                .start();
        // The floating action stays, dropping into the space the navigation leaves.
        fabSlot.animate().cancel();
        fabSlot.animate().translationY(hidden ? nav.getHeight() + Ui.dp(this, 12) : 0f)
                .setDuration(hidden ? 200 : 260)
                .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                .start();
    }

    private void setHeaderLifted(boolean lifted) {
        if (lifted == headerLifted) return;
        headerLifted = lifted;
        int from = Ui.color(this, lifted ? R.color.app_background : R.color.app_surface);
        int to = Ui.color(this, lifted ? R.color.app_surface : R.color.app_background);
        android.animation.ValueAnimator fade = android.animation.ValueAnimator.ofArgb(from, to);
        fade.setDuration(200);
        fade.addUpdateListener(a -> header.setBackgroundColor((int) a.getAnimatedValue()));
        fade.start();
        header.animate().translationZ(lifted ? Ui.dp(this, 3) : 0).setDuration(200).start();
    }

    void openSettings() { select(2); }

    void openDashboard(String tab) {
        select(1);
        dashboard.show(tab);
    }

    void coreChanged() {
        for (Page page : pages) page.onEndpointChanged();
    }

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

    void setSubtitle(String value) {
        subtitleView.setCompoundDrawablesRelative(null, null, null, null);
        subtitleView.setText(value);
    }

    /** The controller state as a small coloured icon before the text. */
    void setControllerSubtitle(boolean connected, String value) {
        android.graphics.drawable.Drawable icon = getDrawable(connected
                ? R.drawable.ic_check_circle : R.drawable.ic_error).mutate();
        icon.setTint(Ui.color(this, connected ? R.color.app_good : R.color.app_error));
        int size = Ui.dp(this, 13);
        icon.setBounds(0, 0, size, size);
        subtitleView.setCompoundDrawablesRelative(icon, null, null, null);
        subtitleView.setCompoundDrawablePadding(Ui.dp(this, 5));
        subtitleView.setText(value);
    }

    private void pollStatus() {
        if (!resumed || destroyed) return;
        refreshEndpoint(() -> {
            Controller api = api();
            async(() -> api.json("/version").optString("version",
                        getString(R.string.home_unknown_version)),
                core -> setControllerSubtitle(true, getString(R.string.home_subtitle_connected, core)),
                e -> setControllerSubtitle(false, getString(R.string.home_subtitle_disconnected)));
        });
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
        header.setBackgroundColor(Ui.color(this, R.color.app_background));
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

        // The navigation floats over the content, which scrolls on underneath it.
        FrameLayout body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        content = new PagePager(this, pages.length, new PagePager.Listener() {
            @Override public View createPage(int index) { return pages[index].view(); }
            @Override public void onProgress(float position) { updateNavigation(position); }
            @Override public void onSelected(int index) { activatePage(index); }
        });
        body.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        nav = new FrameLayout(this);
        nav.setBackground(Ui.rounded(Ui.color(this, R.color.app_surface_variant), Ui.dp(this, 32)));
        Ui.elevate(nav, 2);
        int navPad = Ui.dp(this, 6);
        nav.setPadding(navPad, navPad, navPad, navPad);
        nav.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateNavSpace());
        navIcons = new ImageView[pages.length];
        navButtons = new View[pages.length];
        navIndicator = new View(this);
        navIndicator.setBackground(Ui.rounded(Ui.color(this, R.color.app_primary_container),
                Ui.dp(this, 20)));
        FrameLayout.LayoutParams pill = new FrameLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 40));
        pill.leftMargin = Ui.dp(this, 4);
        pill.topMargin = Ui.dp(this, 4);
        nav.addView(navIndicator, pill);
        LinearLayout navRow = Ui.horizontal(this);
        for (int i = 0; i < pages.length; i++) {
            final int index = i;
            LinearLayout item = Ui.vertical(this);
            item.setGravity(Gravity.CENTER);
            FrameLayout iconBox = new FrameLayout(this);
            ImageView icon = Ui.icon(this, pages[i].icon(), R.color.app_on_surface_variant, 24);
            iconBox.addView(icon, new FrameLayout.LayoutParams(Ui.dp(this, 24), Ui.dp(this, 24),
                    Gravity.CENTER));
            // Icons only: the names stay as the description and the long-press tooltip.
            item.addView(iconBox, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 40)));
            item.setMinimumHeight(Ui.dp(this, 48));
            item.setOnClickListener(v -> select(index));
            Ui.press(item);
            item.setContentDescription(pages[i].navTitle());
            item.setTooltipText(pages[i].navTitle());
            navIcons[i] = icon;
            navButtons[i] = item;
            navRow.addView(item, new LinearLayout.LayoutParams(Ui.dp(this, 72),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        nav.addView(navRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(nav, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        fabSlot = new FrameLayout(this);
        fabSlot.setClipChildren(false);
        fabSlot.setClipToPadding(false);
        body.addView(fabSlot, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));
        fabSlot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateNavSpace());
        root.setOnApplyWindowInsetsListener(this::applyInsets);
        return root;
    }

    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            // Set explicitly: a forced light/dark mode may differ from what the system assumed.
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            android.view.WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) controller.setSystemBarsAppearance(night ? 0 : light, light);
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
        ((FrameLayout.LayoutParams) nav.getLayoutParams()).bottomMargin = bottom + Ui.dp(this, 12);
        nav.requestLayout();
        content.setPadding(0, 0, 0, typing ? ime : 0);
        updateNavSpace();
        return insets;
    }

    /**
     * Gives a scrolling view room at the bottom so its last item can scroll clear of the
     * floating navigation. Its own bottom padding is kept and added to.
     */
    void floatAbove(ViewGroup scroller) {
        scroller.setTag(R.id.ui_nav_base, scroller.getPaddingBottom());
        scroller.setClipToPadding(false);
        underNav.add(scroller);
        padUnderNav(scroller);
        if (scroller instanceof android.widget.AbsListView) watchList((android.widget.AbsListView) scroller);
    }

    /** Lists report positions, not offsets, so the movement is measured on the first visible row. */
    private void watchList(android.widget.AbsListView list) {
        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            private int lastPosition = -1;
            private int lastTop;

            @Override public void onScrollStateChanged(android.widget.AbsListView view, int state) {}

            @Override public void onScroll(android.widget.AbsListView view, int first, int visible, int total) {
                View child = view.getChildAt(0);
                if (child == null) return;
                int top = child.getTop();
                boolean atTop = first == 0 && top >= view.getPaddingTop();
                if (lastPosition >= 0) {
                    int dy = first == lastPosition ? lastTop - top
                            : first > lastPosition ? Ui.dp(MainActivity.this, 48) : -Ui.dp(MainActivity.this, 48);
                    if (dy != 0 || atTop) navScrolled(dy, atTop);
                }
                lastPosition = first;
                lastTop = top;
            }
        });
    }

    private void showFloatingAction(View action) {
        if (fabSlot.getChildCount() > 0 && fabSlot.getChildAt(0) == action) return;
        fabSlot.removeAllViews();
        if (action == null) {
            updateNavSpace();
            return;
        }
        if (action.getParent() != null) ((ViewGroup) action.getParent()).removeView(action);
        fabSlot.addView(action);
        action.setScaleX(0.5f);
        action.setScaleY(0.5f);
        action.setAlpha(0f);
        action.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.8f)).start();
    }

    /** The floating action sits above the navigation, at its end. */
    private void placeFloatingAction() {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) fabSlot.getLayoutParams();
        int navBottom = ((FrameLayout.LayoutParams) nav.getLayoutParams()).bottomMargin;
        int bottom = nav.getVisibility() == View.VISIBLE
                ? navBottom + nav.getHeight() + Ui.dp(this, 12) : navBottom;
        if (params.bottomMargin == bottom && params.rightMargin == Ui.dp(this, 16)) return;
        params.bottomMargin = bottom;
        params.rightMargin = Ui.dp(this, 16);
        fabSlot.setLayoutParams(params);
    }

    private void updateNavSpace() {
        placeFloatingAction();
        int space = 0;
        if (nav.getVisibility() == View.VISIBLE && nav.getHeight() > 0) {
            space = nav.getHeight() + ((FrameLayout.LayoutParams) nav.getLayoutParams()).bottomMargin
                    + Ui.dp(this, 8);
        }
        if (fabSlot.getChildCount() > 0 && fabSlot.getHeight() > 0) {
            space = Math.max(space, fabSlot.getHeight()
                    + ((FrameLayout.LayoutParams) fabSlot.getLayoutParams()).bottomMargin + Ui.dp(this, 8));
        }
        if (space == navSpace) return;
        navSpace = space;
        for (View view : underNav) padUnderNav(view);
    }

    private void padUnderNav(View view) {
        Object base = view.getTag(R.id.ui_nav_base);
        view.setPadding(view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(),
                (base instanceof Integer ? (Integer) base : 0) + navSpace);
    }
}
