package dev.mihomod.bridge.app;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** A navigation destination or a part of one. Views are built the first time they are shown. */
abstract class Page {
    final MainActivity activity;
    private View view;
    boolean shown;

    Page(MainActivity activity) { this.activity = activity; }

    abstract String title();

    /** Label under the navigation icon. */
    String navTitle() { return title(); }

    /** Whether this page, or a part shown inside it, is the given page. */
    boolean contains(Page page) { return page == this; }

    abstract int icon();

    abstract View build();

    final View view() {
        if (view == null) view = build();
        return view;
    }

    /** Toolbar icons on the right of the title; rebuilt each time the tab is selected. */
    void addActions(LinearLayout bar) {}

    /** The tab became visible, including when the activity resumes on it. */
    /** A round button floating above the navigation while this page shows, or null. */
    View floatingAction() { return null; }

    void onShow() {}

    /** The tab was left or the activity paused. */
    void onHide() {}

    /** The controller address may have changed. */
    void onEndpointChanged() {}

    /** Set by {@link #scroll}: its cards rise in one after another when the page appears. */
    LinearLayout cards;

    /** Entrance when the page is switched to; direction as in {@link Ui#enter(View, int)}. */
    void animateIn(int direction) {
        if (cards == null) {
            Ui.enter(view(), direction);
            return;
        }
        View page = view();
        page.animate().cancel();
        page.setAlpha(1f);
        page.setTranslationY(0);
        page.setTranslationX(direction * Ui.dp(activity, 16));
        page.animate().translationX(0).setDuration(300)
                .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start();
        Ui.stagger(cards);
    }

    /** Standard scrolling column with page padding. */
    ScrollView scroll(LinearLayout column) {
        cards = column;
        int pad = Ui.dp(activity, 16);
        column.setPadding(pad, Ui.dp(activity, 4), pad, pad);
        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            activity.contentScrolled(this, y > 0);
            activity.navScrolled(y - oldY, y <= 0);
        });
        scroll.setFillViewport(true);
        activity.floatAbove(scroll);
        scroll.addView(column, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }
}
