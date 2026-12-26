package dev.calibox.android.app

import android.view.View
import android.view.View.OnScrollChangeListener
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView

/** A navigation destination or a part of one. Views are built the first time they are shown.  */
internal abstract class Page(val activity: MainActivity) {
    private var view: View? = null
    var shown: Boolean = false

    abstract fun title(): String?

    /** Label under the navigation icon.  */
    open fun navTitle(): String? {
        return title()
    }

    /** Whether this page, or a part shown inside it, is the given page.  */
    open fun contains(page: Page?): Boolean {
        return page === this
    }

    abstract fun icon(): Int

    /** Whether horizontal swipes can move between parts inside this page.  */
    open fun hasInnerLevels(): Boolean = false

    /** Moves one part forward (1) or back (-1); false when already at that end.  */
    open fun swipeInside(direction: Int): Boolean = false

    abstract fun build(): View

    fun view(): View = view ?: build().also { view = it }

    /** Toolbar icons on the right of the title; rebuilt each time the tab is selected.  */
    open fun addActions(bar: LinearLayout) {}

    /** The tab became visible, including when the activity resumes on it.  */
    /** A round button floating above the navigation while this page shows, or null.  */
    open fun floatingAction(): View? {
        return null
    }

    open fun onShow() {}

    /** The tab was left or the activity paused.  */
    open fun onHide() {}

    /** The controller address may have changed.  */
    open fun onEndpointChanged() {}

    /** Set by [.scroll]: its cards rise in one after another when the page appears.  */
    var cards: LinearLayout? = null

    /** Entrance when the page is switched to; direction as in [Ui.enter].  */
    open fun animateIn(direction: Int) {
        if (cards == null) {
            Ui.enter(view(), direction)
            return
        }
        val page = view()
        page!!.animate().cancel()
        page.setAlpha(1f)
        page.setTranslationY(0f)
        page.setTranslationX((direction * Ui.dp(activity, 16f)).toFloat())
        page.animate().translationX(0f).setDuration(300)
            .setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        Ui.stagger(checkNotNull(cards))
    }

    /** Standard scrolling column with page padding.  */
    fun scroll(column: LinearLayout): ScrollView {
        cards = column
        val pad = Ui.dp(activity, 16f)
        column.setPadding(pad, Ui.dp(activity, 4f), pad, pad)
        val scroll = ScrollView(activity)
        scroll.setClipToPadding(false)
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS)
        scroll.setOnScrollChangeListener(OnScrollChangeListener { v: View?, x: Int, y: Int, oldX: Int, oldY: Int ->
            activity.contentScrolled(this, y > 0)
            activity.navScrolled(y - oldY, y <= 0)
        })
        scroll.setFillViewport(true)
        activity.floatAbove(scroll)
        scroll.addView(
            column, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return scroll
    }
}
