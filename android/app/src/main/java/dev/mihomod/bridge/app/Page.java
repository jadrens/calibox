package dev.mihomod.bridge.app;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** One bottom-navigation tab. Views are built lazily the first time the tab is shown. */
abstract class Page {
    final MainActivity activity;
    private View view;
    boolean shown;

    Page(MainActivity activity) { this.activity = activity; }

    abstract String title();

    abstract int icon();

    abstract View build();

    final View view() {
        if (view == null) view = build();
        return view;
    }

    /** Toolbar icons on the right of the title; rebuilt each time the tab is selected. */
    void addActions(LinearLayout bar) {}

    /** The tab became visible, including when the activity resumes on it. */
    void onShow() {}

    /** The tab was left or the activity paused. */
    void onHide() {}

    /** The controller address may have changed. */
    void onEndpointChanged() {}

    /** Standard scrolling column with page padding. */
    ScrollView scroll(LinearLayout column) {
        int pad = Ui.dp(activity, 16);
        column.setPadding(pad, Ui.dp(activity, 4), pad, pad);
        ScrollView scroll = new ScrollView(activity);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        scroll.addView(column, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }
}
