package dev.calibox.android.app

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.calibox.android.R
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.TabStrip
import java.util.*
import kotlin.math.max

/**
 * Everything about using the proxy, under one navigation button: node selection, the profile,
 * live connections and logs. Each part is its own page, shown below a segment bar.
 */
internal class DashboardPage(activity: MainActivity) : Page(activity) {
    val profile: ProfilePage
    val connections: ConnectionsPage
    val capture: CapturePage
    val stats: StatsPage
    private val children: Array<Page>
    private var selected: Int
    private var bar: TabStrip? = null
    private var content: FrameLayout? = null

    init {
        profile = ProfilePage(activity)
        connections = ConnectionsPage(activity)
        capture = CapturePage(activity)
        stats = StatsPage(activity)
        children = arrayOf<Page>(
            ProxiesPage(activity), profile, DialersPage(activity), RulesPage(activity), connections,
            stats, capture, UsersPage(activity), LogsPage(activity)
        )
        val saved = Arrays.asList<String?>(*TABS).indexOf(
            Prefs.get(activity).getString(Prefs.DASHBOARD_TAB, PROXIES)
        )
        selected = max(0, saved)
    }

    /** The header names the part on screen; the navigation bar says Dashboard.  */
    override fun title(): String? {
        return children[selected].title()
    }

    override fun navTitle(): String? {
        return activity.getString(R.string.nav_dashboard)
    }

    override fun icon(): Int {
        return R.drawable.ic_nav_dashboard
    }

    override fun hasInnerLevels(): Boolean = true

    override fun swipeInside(direction: Int): Boolean {
        val next = selected + direction
        if (next !in TABS.indices) return false
        show(TABS[next])
        return true
    }

    override fun build(): View {
        val a = activity
        bar = TabStrip(a).options(
            TABS, arrayOf<String?>(
                a.getString(R.string.nav_proxies), a.getString(R.string.settings_profile),
                a.getString(R.string.nav_dialers), a.getString(R.string.nav_rules),
                a.getString(R.string.nav_connections), a.getString(R.string.nav_stats),
                a.getString(R.string.nav_capture), a.getString(R.string.nav_users),
                a.getString(R.string.nav_logs)
            ),
            intArrayOf(
                R.drawable.ic_nav_proxies, R.drawable.ic_cloud_download, R.drawable.ic_link,
                R.drawable.ic_rule, R.drawable.ic_nav_connections, R.drawable.ic_stats,
                R.drawable.ic_capture, R.drawable.ic_users, R.drawable.ic_nav_logs
            )
        ).listener(SegmentListener { tab: String? -> this.show(tab) })
        bar!!.setPadding(Ui.dp(a, 16f), 0, Ui.dp(a, 16f), 0)
        bar!!.select(TABS[selected])
        content = FrameLayout(a)
        val page = Ui.vertical(a)
        page.addView(bar, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 8f))
        page.addView(
            content, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        attach(children[selected], 0)
        children[selected].shown = true
        return page
    }

    override fun contains(page: Page?): Boolean {
        return page === this || page === children[selected]
    }

    /** Switches to a part by name; builds this page first if needed.  */
    fun show(tab: String?) {
        val index = Arrays.asList<String?>(*TABS).indexOf(tab)
        if (index < 0) return
        view()
        bar!!.select(tab)
        if (index == selected) return
        val old = children[selected]
        val active = activity.isActive(this)
        if (active) old.onHide()
        old.shown = false
        val direction = Integer.signum(index - selected)
        selected = index
        Prefs.get(activity).edit().putString(Prefs.DASHBOARD_TAB, tab).apply()
        val page = children[index]
        attach(page, direction)
        page.shown = true
        activity.refreshChrome(this)
        if (active) page.onShow()
    }

    private fun attach(page: Page, direction: Int) {
        content!!.removeAllViews()
        val view = page.view()
        if (view.getParent() != null) (view.getParent() as ViewGroup).removeView(view)
        content!!.addView(
            view, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        if (direction != 0) page.animateIn(direction)
    }

    override fun animateIn(direction: Int) {
        val page = view()
        page.setAlpha(1f)
        page.setTranslationX(0f)
        page.setTranslationY(0f)
        Ui.enter(checkNotNull(bar), 0)
        children[selected].animateIn(direction)
    }

    override fun addActions(actions: LinearLayout) {
        children[selected].addActions(actions)
    }

    override fun onShow() {
        children[selected].onShow()
    }

    override fun onHide() {
        children[selected].onHide()
    }

    override fun onEndpointChanged() {
        for (page in children) page.onEndpointChanged()
    }

    companion object {
        const val PROXIES: String = "proxies"
        const val PROFILE: String = "profile"
        const val CONNECTIONS: String = "connections"
        const val CAPTURE: String = "capture"
        const val STATS: String = "stats"
        const val LOGS: String = "logs"
        const val RULES: String = "rules"
        const val DIALERS: String = "dialers"
        const val USERS: String = "users"

        // The order of the dashboard's sidebar; the profile is the app's own.
        private val TABS =
            arrayOf<String?>(PROXIES, PROFILE, DIALERS, RULES, CONNECTIONS, STATS, CAPTURE, USERS, LOGS)
    }
}
