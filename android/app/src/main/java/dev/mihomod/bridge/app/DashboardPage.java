package dev.mihomod.bridge.app;

import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import java.util.Arrays;

import dev.mihomod.bridge.R;

/**
 * Everything about using the proxy, under one navigation button: node selection, the profile,
 * live connections and logs. Each part is its own page, shown below a segment bar.
 */
final class DashboardPage extends Page {
    static final String PROXIES = "proxies";
    static final String PROFILE = "profile";
    static final String CONNECTIONS = "connections";
    static final String LOGS = "logs";
    private static final String[] TABS = {PROXIES, PROFILE, CONNECTIONS, LOGS};

    final ProfilePage profile;
    private final Page[] children;
    private int selected;
    private Ui.Segmented bar;
    private FrameLayout content;

    DashboardPage(MainActivity activity) {
        super(activity);
        profile = new ProfilePage(activity);
        children = new Page[]{new ProxiesPage(activity), profile, new ConnectionsPage(activity),
                new LogsPage(activity)};
        int saved = Arrays.asList(TABS).indexOf(
                Prefs.get(activity).getString(Prefs.DASHBOARD_TAB, PROXIES));
        selected = Math.max(0, saved);
    }

    /** The header names the part on screen; the navigation bar says Dashboard. */
    @Override String title() { return children[selected].title(); }

    @Override String navTitle() { return activity.getString(R.string.nav_dashboard); }

    @Override int icon() { return R.drawable.ic_nav_dashboard; }

    @Override View build() {
        MainActivity a = activity;
        bar = new Ui.Segmented(a).options(TABS, new String[]{
                a.getString(R.string.nav_proxies), a.getString(R.string.settings_profile),
                a.getString(R.string.nav_connections), a.getString(R.string.nav_logs)})
                .listener(this::show);
        bar.select(TABS[selected]);
        content = new FrameLayout(a);
        LinearLayout page = Ui.vertical(a);
        page.addView(bar, Ui.margins(Ui.matchWidth(), a, 16, 4, 16, 8));
        page.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        attach(children[selected], 0);
        children[selected].shown = true;
        return page;
    }

    @Override boolean contains(Page page) {
        return page == this || page == children[selected];
    }

    /** Switches to a part by name; builds this page first if needed. */
    void show(String tab) {
        int index = Arrays.asList(TABS).indexOf(tab);
        if (index < 0) return;
        view();
        bar.select(tab);
        if (index == selected) return;
        Page old = children[selected];
        boolean active = activity.isActive(this);
        if (active) old.onHide();
        old.shown = false;
        int direction = Integer.signum(index - selected);
        selected = index;
        Prefs.get(activity).edit().putString(Prefs.DASHBOARD_TAB, tab).apply();
        Page page = children[index];
        attach(page, direction);
        page.shown = true;
        activity.refreshChrome(this);
        if (active) page.onShow();
    }

    private void attach(Page page, int direction) {
        content.removeAllViews();
        View view = page.view();
        if (view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view);
        content.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (direction != 0) page.animateIn(direction);
    }

    @Override void animateIn(int direction) {
        View page = view();
        page.setAlpha(1f);
        page.setTranslationX(0);
        page.setTranslationY(0);
        Ui.enter(bar, 0);
        children[selected].animateIn(direction);
    }

    @Override void addActions(LinearLayout actions) { children[selected].addActions(actions); }

    @Override void onShow() { children[selected].onShow(); }

    @Override void onHide() { children[selected].onHide(); }

    @Override void onEndpointChanged() {
        for (Page page : children) page.onEndpointChanged();
    }
}
