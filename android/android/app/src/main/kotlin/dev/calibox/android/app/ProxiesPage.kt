package dev.calibox.android.app

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.*
import android.view.View.OnLongClickListener
import android.widget.*
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Proxy groups, the nodes in them, and proxy providers, as in the web dashboard.  */
internal class ProxiesPage(activity: MainActivity) : Page(activity) {
    internal class Proxy {
        var name: String? = null
        var type: String? = null
        var now = ""
        var fixed: String = ""
        var testUrl: String = ""
        var provider: String? = ""

        // Empty unless the node dials out through another proxy.
        var dialer: String = ""
        var switchBehavior: String = ""
        var all: MutableList<String>? = null
        var transport: String = ""
        var layer: String = ""
        var hidden: Boolean = false
        var history: Int = -1
        val extra: MutableMap<String?, Int?> = HashMap<String?, Int?>()
    }

    internal class Provider {
        var name: String? = null
        var vehicle: String? = null
        var updatedAt: String? = null
        val proxies: MutableList<String> = ArrayList<String>()
        var upload: Long = 0
        var download: Long = 0
        var total: Long = 0
        var expire: Long = 0
    }

    private class Row(val kind: Int, val key: String?) {
        var label: String? = null
        var group: String? = null
        var nodes: Array<String>? = null

        // Base node to the explicitly tagged relay variants folded into it.
        var variants: MutableMap<String?, MutableList<String?>?>? = null
        var depth: Int = 0
        var count: Int = 0
        var open: Boolean = false
        var provider: Provider? = null
    }

    private val proxies: MutableMap<String?, Proxy> = HashMap<String?, Proxy>()
    private val groups: MutableList<String?> = ArrayList<String?>()
    private val providers: MutableList<Provider> = ArrayList<Provider>()
    private val landingNodes: MutableSet<String?> = HashSet<String?>()
    private val tested: MutableMap<String?, Int?> = HashMap<String?, Int?>()
    private val testing: MutableSet<String?> = HashSet<String?>()

    // When each single-node result arrived, so its cells can animate it in.
    private val revealed: MutableMap<String?, Long?> = HashMap<String?, Long?>()
    private val selections: MutableMap<String?, SelectionQueue> = HashMap<String?, SelectionQueue>()
    private val groupTestNodes: MutableMap<String?, MutableSet<String?>> = HashMap<String?, MutableSet<String?>>()
    private val nodeHealth: MutableMap<String, NodeHealth.Summary> = HashMap()
    private var currentFingerprint: String = "offline"

    @Volatile
    private var contextVersion = 0
    private var loadVersion = 0
    private val expanded: MutableSet<String> = HashSet<String>()

    /** The group that was just opened or closed, and since when, for what moves with it.  */
    private var toggledKey: String? = null
    private var toggledAt = 0L

    // Search expands matches temporarily, without overwriting the saved fold state.
    private val searchCollapsed: MutableSet<String?> = HashSet<String?>()
    private val rows: MutableList<Row> = ArrayList<Row>()
    private val adapter: Adapter = Adapter()
    private var filter = ""
    private var message: String? = null

    /** The message says why nothing could be read.  */
    private var failed = false
    private var columns = 2
    private var loading = false
    private var pullToRefresh: PullToRefresh? = null
    private var list: ListView? = null
    private var located = -1
    private var sortButton: ImageView? = null
    private var hideButton: ImageView? = null
    private var menu: PopupWindow? = null
    private var menuBinder: Runnable? = null

    override fun title(): String? {
        return activity.getString(R.string.nav_proxies)
    }

    override fun icon(): Int {
        return R.drawable.ic_nav_proxies
    }

    override fun build(): View {
        val column = Ui.vertical(activity)
        val pad = Ui.dp(activity, 16f)
        val search = SearchBar(activity, activity.getString(R.string.proxies_search))
            .listener(QueryListener { text: String ->
                filter = text
                searchCollapsed.clear()
                rebuild()
            })
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16f, 6f, 16f, 8f))
        val list = ListView(activity)
        list.setDivider(null)
        list.setSelector(android.R.color.transparent)
        list.setClipToPadding(false)
        list.setPadding(pad, 0, pad, pad)
        activity.floatAbove(list)
        list.setAdapter(adapter)
        this.list = list
        pullToRefresh = PullToRefresh(list)
        column.addView(
            pullToRefresh, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        return column
    }

    private inner class PullToRefresh(private val list: ListView) : FrameLayout(activity) {
        private val indicator: ProgressBar
        private val touchSlop: Int
        private val threshold: Int
        private var downX = 0f
        private var downY = 0f
        private var distance = 0f
        private var canPull = false
        private var dragging = false
        private var refreshing = false

        init {
            touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop()
            threshold = Ui.dp(activity, 72f)
            addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            indicator = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall)
            indicator.setIndeterminateTintList(
                ColorStateList.valueOf(
                    Ui.color(activity, R.color.app_primary)
                )
            )
            val size = Ui.dp(activity, 36f)
            indicator.setBackground(Ui.rounded(Ui.color(activity, R.color.app_surface), size / 2f))
            val pad = Ui.dp(activity, 8f)
            indicator.setPadding(pad, pad, pad, pad)
            Ui.elevate(indicator, 3f)
            indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
            indicator.setVisibility(INVISIBLE)
            addView(indicator, LayoutParams(size, size, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.getActionMasked()) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.getX()
                    downY = event.getY()
                    dragging = false
                    canPull = !loading && !list.canScrollVertically(-1)
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!canPull) return false
                    val dx = abs(event.getX() - downX)
                    val dy = event.getY() - downY
                    if (max(dx, abs(dy)) <= touchSlop) return false
                    // Decide once the gesture has a direction so sideways swipes reach the pager.
                    canPull = false
                    if (dy > dx && !loading && !list.canScrollVertically(-1)) {
                        dragging = true
                        updatePull(event.getY())
                        return true
                    }
                }

                MotionEvent.ACTION_POINTER_DOWN -> canPull = false
                else -> {}
            }
            return false
        }

        // This view consumes a drag only. The toolbar button provides the accessible action.
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!dragging) return false
            when (event.getActionMasked()) {
                MotionEvent.ACTION_MOVE -> {
                    updatePull(event.getY())
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    updatePull(event.getY())
                    endPull(distance >= threshold)
                    return true
                }

                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                    endPull(false)
                    return true
                }

                else -> return true
            }
        }

        fun updatePull(y: Float) {
            distance = max(0f, y - downY - touchSlop)
            val progress = min(1f, distance / threshold)
            indicator.setTranslationY(progress * Ui.dp(activity, 14f))
            indicator.setAlpha(progress)
            indicator.setVisibility(if (distance > 0) VISIBLE else INVISIBLE)
        }

        fun endPull(refresh: Boolean) {
            dragging = false
            if (refresh) refreshProxies()
            if (!refreshing) indicator.setVisibility(INVISIBLE)
        }

        fun setRefreshing(refreshing: Boolean) {
            if (this.refreshing == refreshing) return
            this.refreshing = refreshing
            indicator.setTranslationY(Ui.dp(activity, 14f).toFloat())
            indicator.setAlpha(1f)
            indicator.setVisibility(if (refreshing) VISIBLE else INVISIBLE)
        }
    }

    override fun addActions(bar: LinearLayout) {
        sortButton = Ui.iconButton(
            activity, R.drawable.ic_sort,
            activity.getString(R.string.proxies_sort)
        )
        sortButton!!.setOnClickListener(View.OnClickListener { v: View? -> cycleSort() })
        hideButton = Ui.iconButton(
            activity, R.drawable.ic_visibility_off,
            activity.getString(R.string.proxies_hide_dead)
        )
        hideButton!!.setOnClickListener(View.OnClickListener { v: View? ->
            val prefs = Prefs.get(activity)
            val hide = !prefs.getBoolean(Prefs.HIDE_DEAD, false)
            prefs.edit().putBoolean(Prefs.HIDE_DEAD, hide).apply()
            activity.toast(activity.getString(if (hide) R.string.proxies_hidden else R.string.proxies_show_all))
            tintToolbar()
            rebuild()
        })
        val refresh = Ui.iconButton(
            activity, R.drawable.ic_refresh,
            activity.getString(R.string.refresh)
        )
        refresh.setOnClickListener(View.OnClickListener { v: View? -> refreshProxies() })
        val locate = Ui.iconButton(activity, R.drawable.ic_my_location, activity.getString(R.string.proxies_locate))
        locate.setOnClickListener(View.OnClickListener { v: View? -> locate() })
        bar.addView(locate)
        bar.addView(sortButton)
        bar.addView(hideButton)
        bar.addView(refresh)
        tintToolbar()
    }

    private fun tintToolbar() {
        if (hideButton == null) return
        val hide = Prefs.get(activity).getBoolean(Prefs.HIDE_DEAD, false)
        hideButton!!.setImageTintList(
            ColorStateList.valueOf(
                Ui.color(
                    activity,
                    if (hide) R.color.app_primary else R.color.app_on_surface_variant
                )
            )
        )
        val sorted = sort() != "natural"
        sortButton!!.setImageTintList(
            ColorStateList.valueOf(
                Ui.color(
                    activity,
                    if (sorted) R.color.app_primary else R.color.app_on_surface_variant
                )
            )
        )
    }

    private fun sort(): String {
        return Prefs.get(activity).getString(Prefs.PROXY_SORT, "natural")!!
    }

    private fun cycleSort() {
        val next: String
        val label: Int
        when (sort()) {
            "natural" -> {
                next = "name"
                label = R.string.proxies_sort_name
            }

            "name" -> {
                next = "latency"
                label = R.string.proxies_sort_latency
            }

            else -> {
                next = "natural"
                label = R.string.proxies_sort_natural
            }
        }
        Prefs.get(activity).edit().putString(Prefs.PROXY_SORT, next).apply()
        activity.toast(activity.getString(label))
        tintToolbar()
        rebuild()
    }

    override fun onShow() {
        // Display preferences can change while this page's views are kept alive.
        located = -1
        rebuild()
        load()
    }

    override fun onHide() {
        if (menu != null) menu!!.dismiss()
    }

    private fun refreshProxies() {
        if (loading || switching() || !activity.isActive(this)) return
        onEndpointChanged()
        if (loading && pullToRefresh != null) pullToRefresh!!.setRefreshing(true)
    }

    override fun onEndpointChanged() {
        contextVersion++
        loadVersion++
        finishLoading()
        tested.clear()
        testing.clear()
        groupTestNodes.clear()
        revealed.clear()
        selections.clear()
        proxies.clear()
        groups.clear()
        providers.clear()
        landingNodes.clear()
        if (menu != null) menu!!.dismiss()
        message = activity.getString(R.string.loading)
        if (activity.isActive(this)) load()
    }

    internal class ParsedProxies(
        val proxies: MutableMap<String?, Proxy>,
        val groups: MutableList<String?>,
        val providers: MutableList<Provider>,
        val landingNodes: MutableSet<String?>,
        val configs: JSONObject,
        val fingerprint: String = "offline",
        val health: Map<String, NodeHealth.Summary> = emptyMap()
    )

    private fun load() {
        if (loading || switching()) return
        loading = true
        if (failed) {
            failed = false
            message = activity.getString(R.string.loading)
            rebuild()
        }
        val version = ++loadVersion
        val api = activity.api()
        activity.async<ParsedProxies>(
            Work {
                val base = parseSnapshot(api.json("/proxies"), providersOrEmpty(api), configsOrEmpty(api))
                val env = NetworkRuntime.detectEnvironment(activity)
                val summaries = NodeHealth.loadSummaries(NetworkRuntime.healthFile(activity), env.fingerprint)
                ParsedProxies(
                    base.proxies,
                    base.groups,
                    base.providers,
                    base.landingNodes,
                    base.configs,
                    env.fingerprint,
                    summaries
                )
            },
            Done { parsed: ParsedProxies ->
                if (version != loadVersion) return@Done
                finishLoading()
                if (parsed.configs.has("unified-delay")) {
                    Prefs.get(activity).edit()
                        .putBoolean(Prefs.UNIFIED_DELAY, parsed.configs.optBoolean("unified-delay"))
                        .apply()
                }
                proxies.clear()
                proxies.putAll(parsed.proxies)
                groups.clear()
                groups.addAll(parsed.groups)
                providers.clear()
                providers.addAll(parsed.providers)
                landingNodes.clear()
                landingNodes.addAll(parsed.landingNodes)
                currentFingerprint = parsed.fingerprint
                nodeHealth.clear()
                nodeHealth.putAll(parsed.health)
                message = if (groups.isEmpty()) activity.getString(R.string.proxies_none) else null
                rebuild()
            }, Done { e: Exception ->
                if (version != loadVersion) return@Done
                finishLoading()
                message = activity.getString(R.string.proxies_read_failed, MainActivity.message(e))
                failed = true
                rebuild()
            })
    }

    private fun finishLoading() {
        loading = false
        if (pullToRefresh != null) pullToRefresh!!.setRefreshing(false)
    }

    /** -1 unknown, 0 failed, otherwise milliseconds; groups show their selected member.  */
    private fun delay(group: String?, name: String?, depth: Int): Int {
        if (depth > 8) return -1
        val prefs = Prefs.get(activity)
        val defaultUrl = prefs.getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL)!!
        val unified = prefs.getBoolean(Prefs.UNIFIED_DELAY, false)
        return delayWithPrefs(group, name, defaultUrl, unified)
    }

    private fun effectiveTestUrl(group: String?, name: String?, defaultUrl: String): String {
        var current = name
        val groupProxy = if (group == null) null else proxies.get(group)
        var url = if (groupProxy != null && !groupProxy.testUrl.isEmpty()) groupProxy.testUrl else defaultUrl
        for (i in 0..7) {
            val proxy = proxies.get(current)
            if (proxy == null || proxy.now.isEmpty()) break
            if (!proxy.testUrl.isEmpty()) url = proxy.testUrl
            current = proxy.now
        }
        return url
    }

    private fun delayWithPrefs(group: String?, name: String?, defaultUrl: String, unified: Boolean): Int {
        val url = effectiveTestUrl(group, name, defaultUrl)
        val leaf = leafOf(name)
        val scopedUrl = if (unified) "u|" + url else url
        val value = tested.get(LatencyResults.key(scopedUrl, leaf))
        if (value != null) return value
        val proxy = proxies.get(leaf)
        if (proxy == null) return -1
        val extra = proxy.extra.get(url)
        if (extra != null && extra >= 0) return extra
        return if (proxy.extra.isEmpty()) proxy.history else -1
    }

    private fun isLeaf(name: String?): Boolean {
        val proxy = proxies.get(name)
        return proxy != null && proxy.all == null && !BUILTIN.contains(proxy.type)
    }

    private fun segments(): Array<String?> {
        val out: MutableList<String?> = ArrayList<String?>()
        for (part in filter.lowercase().split(" ".toRegex()).dropLastWhile { it.isEmpty() }
            .toTypedArray()) if (!part.trim { it <= ' ' }.isEmpty()) out.add(part.trim { it <= ' ' })
        return out.toTypedArray<String?>()
    }

    private fun members(
        group: String?, source: MutableList<String>?, filterNodes: Boolean,
        segments: Array<String?>
    ): MutableList<String> {
        val out: MutableList<String> = ArrayList<String>()
        val prefs = Prefs.get(activity)
        val hideDead = prefs.getBoolean(Prefs.HIDE_DEAD, false)
        val defaultUrl = prefs.getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL)!!
        val unified = prefs.getBoolean(Prefs.UNIFIED_DELAY, false)
        val direct = allowDirectLanding()
        val sort = sort()
        val owner = proxies.get(group)
        val needDelays = hideDead || sort == "latency"
        val delays = if (needDelays) HashMap<String, Int>(source!!.size * 2) else null
        for (name in source!!) {
            if (filterNodes && !matches(name, segments)) continue
            val d = if (delays != null) {
                val computed = delayWithPrefs(group, name, defaultUrl, unified)
                delays[name] = computed
                computed
            } else -1
            // A hidden landing node stays in the list only to fold its relays, so its own
            // (direct) latency must not drop it.
            if (hideDead && isLeaf(name) && d == 0 && (owner == null || name != owner.now)
                && (direct || !isLanding(name))
            ) continue
            out.add(name)
        }
        if (sort == "name") {
            Collections.sort<String?>(
                out,
                Comparator { obj: String?, str: String? -> obj!!.compareTo(str!!, ignoreCase = true) })
        } else if (sort == "latency" && delays != null) {
            Collections.sort<String?>(out, Comparator { a: String?, b: String? ->
                val x = delays[a] ?: -1
                val y = delays[b] ?: -1
                Integer.compare(if (x <= 0) Int.MAX_VALUE else x, if (y <= 0) Int.MAX_VALUE else y)
            })
        }
        return out
    }

    private fun rebuild() {
        val width = activity.getResources().getConfiguration().screenWidthDp.toFloat()
        val layout: String = Prefs.get(activity).getString(Prefs.PROXY_LAYOUT, "auto")!!
        columns = if (layout == "list") 1 else if (layout == "grid")
            2
        else
            if (width >= 900) 4 else if (width >= 600) 3 else 2
        rows.clear()
        if (message != null && proxies.isEmpty()) {
            val row = Row(MESSAGE_ROW, "message")
            row.label = message
            rows.add(row)
            refresh()
            return
        }
        val segments = segments()
        val filtering = segments.size > 0
        val foldGroups = Prefs.get(activity).getBoolean(Prefs.FOLD_GROUPS, true)
        val drawers: MutableMap<String?, MutableList<Array<String?>?>> =
            LinkedHashMap<String?, MutableList<Array<String?>?>>()
        val entries: MutableList<Array<String?>?> = ArrayList<Array<String?>?>()
        for (group in groups) {
            val matcher: Matcher = DRAWER.matcher(group)
            if (foldGroups && matcher.matches() && !matcher.group(2).trim { it <= ' ' }.isEmpty()) {
                val drawer = matcher.group(2).trim { it <= ' ' }
                var list = drawers.get(drawer)
                if (list == null) {
                    list = ArrayList<Array<String?>?>()
                    drawers.put(drawer, list)
                    entries.add(arrayOf<String?>("drawer", drawer))
                }
                list.add(arrayOf<String?>(group, matcher.group(1)))
            } else {
                entries.add(arrayOf<String?>("group", group))
            }
        }
        for (value in entries) {
            if (value!![0] == "group") {
                addGroup(value[1], value[1], 0, segments)
                continue
            }
            val members: MutableList<Array<String?>?> = drawers.get(value[1])!!
            val visible: MutableList<Array<String?>?> = ArrayList<Array<String?>?>()
            for (member in members) if (groupVisible(member!![0], segments)) visible.add(member)
            if (visible.isEmpty()) continue
            val drawer = Row(DRAWER_ROW, "drawer:" + value[1])
            drawer.label = value[1]
            drawer.count = visible.size
            drawer.open = isOpen(drawer.key, filtering)
            rows.add(drawer)
            if (drawer.open) for (member in visible) addGroup(member!![0], member[1], 1, segments)
        }
        if (!providers.isEmpty()) {
            var sectionAdded = false
            for (provider in providers) {
                val nodes = members(
                    null, provider.proxies,
                    !matches(provider.name, segments), segments
                )
                if (filtering && nodes.isEmpty() && !matches(provider.name, segments)) continue
                if (!sectionAdded) {
                    rows.add(Row(SECTION_ROW, "section:providers"))
                    sectionAdded = true
                }
                val row = Row(PROVIDER_ROW, "provider:" + provider.name)
                row.provider = provider
                row.open = isOpen(row.key, filtering)
                rows.add(row)
                if (row.open) addNodes(null, nodes, 0)
            }
        }
        if (rows.isEmpty()) {
            val row = Row(MESSAGE_ROW, "message")
            row.label = activity.getString(
                if (filtering)
                    R.string.proxies_no_matches
                else
                    R.string.proxies_none
            )
            rows.add(row)
        }
        refresh()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        if (menuBinder != null) menuBinder!!.run()
    }

    private fun groupVisible(group: String?, segments: Array<String?>): Boolean {
        if (matches(group, segments)) return true
        val proxy = proxies.get(group)
        if (proxy == null || proxy.all == null) return false
        for (name in proxy.all) if (matches(name, segments)) return true
        return false
    }

    private fun addGroup(name: String?, label: String?, depth: Int, segments: Array<String?>) {
        val group = proxies.get(name)
        if (group == null || group.all == null) return
        val nameMatched = matches(name, segments)
        val nodes = members(name, group.all, !nameMatched, segments)
        if (!nameMatched && nodes.isEmpty()) return
        val row = Row(GROUP_ROW, name)
        row.label = label
        row.depth = depth
        row.count = group.all!!.size
        row.open = isOpen(name, segments.size > 0)
        rows.add(row)
        if (row.open) addNodes(name, nodes, depth)
    }

    private fun addNodes(group: String?, nodes: MutableList<String>, depth: Int) {
        var nodes = nodes
        val variants = if (Prefs.get(activity).getBoolean(Prefs.FOLD_RELAYS, true))
            RelayNames.group(nodes)
        else mutableMapOf<String?, MutableList<String?>?>()
        if (!variants.isEmpty()) {
            val present: MutableSet<String?> = HashSet<String?>(nodes)
            val insertedBases: MutableSet<String?> = HashSet<String?>()
            val folded: MutableSet<String?> = HashSet<String?>()
            for (list in variants.values) folded.addAll(list!!)
            val kept = ArrayList<String>()
            for (name in nodes) {
                if (!folded.contains(name)) {
                    kept.add(name)
                    continue
                }
                val base = RelayNames.base(name)
                if (base != null && !present.contains(base) && insertedBases.add(base)) {
                    kept.add(base)
                }
            }
            nodes = kept
        }
        if (!allowDirectLanding()) {
            val kept = ArrayList<String>()
            for (name in nodes) if (variants.containsKey(name) || !hiddenLanding(group, name)) kept.add(name)
            nodes = kept
        }
        var i = 0
        while (i < nodes.size) {
            val row = Row(NODES_ROW, (if (group == null) "" else group) + "#" + i)
            row.group = group
            row.variants = variants
            row.depth = depth
            row.nodes = nodes.subList(i, min(nodes.size, i + columns)).toTypedArray()
            rows.add(row)
            i += columns
        }
    }

    /** A landing node is one that server-side relay nodes forward to, i.e. base of a relay.  */
    private fun isLanding(name: String?): Boolean {
        return landingNodes.contains(name)
    }

    private fun allowDirectLanding(): Boolean {
        return Prefs.get(activity).getBoolean(Prefs.ALLOW_DIRECT_LANDING, false)
    }

    /** A landing node reached without a relay is hidden unless the group currently uses it.  */
    private fun hiddenLanding(groupName: String?, name: String): Boolean {
        if (allowDirectLanding() || !isLanding(name)) return false
        val group = if (groupName == null) null else proxies.get(groupName)
        return group == null || name != group.now
    }

    /** Rows showing the node a group currently uses, in list order.  */
    private fun currentRows(): List<Int> {
        return rows.indices.filter { i ->
            val row = rows[i]
            val now = proxies[row.group]?.now
            row.kind == NODES_ROW && !now.isNullOrEmpty()
                    && row.nodes!!.any { it == now || it == RelayNames.base(now) }
        }
    }

    /**
     * Scrolls to the node in use. Each tap moves on to the next open group below; when no open
     * group shows one, the first selectable group (and its drawer) is opened.
     */
    private fun locate() {
        var found = currentRows()
        if (found.isEmpty()) {
            val group = groups.firstOrNull { val p = proxies[it]; p != null && SELECTABLE.contains(p.type) && p.now.isNotEmpty() }
            if (group != null) {
                val keys = mutableListOf<String>(group)
                val matcher = DRAWER.matcher(group)
                if (Prefs.get(activity).getBoolean(Prefs.FOLD_GROUPS, true) && matcher.matches()
                    && matcher.group(2).isNotBlank()
                ) keys.add("drawer:" + matcher.group(2).trim())
                if (segments().isNotEmpty()) searchCollapsed.removeAll(keys.toSet())
                else {
                    expanded.addAll(keys)
                    Prefs.get(activity).edit().putStringSet(Prefs.EXPANDED, HashSet<String?>(expanded)).apply()
                }
                rebuild()
                found = currentRows()
            }
        }
        val view = list
        if (found.isEmpty() || view == null) {
            activity.toast(activity.getString(R.string.proxies_locate_none))
            return
        }
        val target = found.firstOrNull { it > located } ?: found[0]
        located = target
        view.post { view.smoothScrollToPositionFromTop(target, Ui.dp(activity, 48f), 250) }
    }

    private fun toggle(key: String?) {
        toggledKey = key
        toggledAt = SystemClock.uptimeMillis()
        if (segments().isNotEmpty()) {
            if (!searchCollapsed.remove(key)) searchCollapsed.add(key)
        } else {
            if (!expanded.remove(key)) expanded.add(key!!)
            Prefs.get(activity).edit().putStringSet(Prefs.EXPANDED, HashSet<String?>(expanded)).apply()
        }
        rebuild()
    }

    private fun isOpen(key: String?, filtering: Boolean): Boolean {
        return if (filtering) !searchCollapsed.contains(key) else expanded.contains(key)
    }

    private fun testUrl(group: String?): String {
        val proxy = if (group == null) null else proxies.get(group)
        if (proxy != null && !proxy.testUrl.isEmpty()) return proxy.testUrl
        return Prefs.get(activity).getString(Prefs.TEST_URL, Prefs.DEFAULT_TEST_URL)!!
    }

    private fun effectiveTestUrl(group: String?, name: String?): String {
        var name = name
        var url = testUrl(group)
        for (i in 0..7) {
            val proxy = proxies.get(name)
            if (proxy == null || proxy.now.isEmpty()) break
            if (!proxy.testUrl.isEmpty()) url = proxy.testUrl
            name = proxy.now
        }
        return url
    }

    private fun unifiedDelay(): Boolean {
        return Prefs.get(activity).getBoolean(Prefs.UNIFIED_DELAY, false)
    }

    private fun delayCacheKey(url: String, target: String?): String {
        val scopedUrl = if (unifiedDelay()) "u|" + url else url
        return LatencyResults.key(scopedUrl, target)
    }

    private fun nodeTestKey(group: String?, name: String?): String {
        return delayCacheKey(effectiveTestUrl(group, name), leafOf(name))
    }

    private fun testTimeout(): Int {
        return Prefs.get(activity).getInt(Prefs.TEST_TIMEOUT, 5000)
    }

    private fun testNode(group: String?, name: String?) {
        val url = effectiveTestUrl(group, name)
        val target = testTarget(name)
        if (target == null) return
        val key = delayCacheKey(url, target)
        if (isTesting(key)) return
        if (!testing.add("node:" + key)) return
        val version = contextVersion
        refresh()
        val api = activity.api()
        val timeout = testTimeout()
        val path = ("/proxies/" + Controller.encode(target) + "/delay?url="
                + Controller.encode(url) + "&timeout=" + timeout)
        class NodeProbeResult(
            val delay: Int,
            val fingerprint: String,
            val summaries: Map<String, NodeHealth.Summary>
        )
        activity.async<NodeProbeResult>(Work {
            val result = api.call("GET", path, null, timeout + 5000)
            val delayVal = if (!result.ok()) {
                if (LatencyResults.probeFailed(result.code, result.json().optString("message"))) {
                    0
                } else {
                    throw IOException(result.error())
                }
            } else {
                LatencyResults.value(result.json().opt("delay"))
                    ?: throw IOException(activity.getString(R.string.proxies_invalid_delay))
            }
            val fp = NetworkRuntime.detectEnvironment(activity).fingerprint
            val summaries = NodeHealth.recordProbes(
                NetworkRuntime.healthFile(activity),
                fp,
                mapOf(target to delayVal)
            )
            NodeProbeResult(delayVal, fp, summaries)
        }, Done { probe: NodeProbeResult ->
            if (version != contextVersion) return@Done
            testing.remove("node:" + key)
            tested.put(key, probe.delay)
            revealed.put(key, SystemClock.uptimeMillis())
            val fpChanged = currentFingerprint != probe.fingerprint
            currentFingerprint = probe.fingerprint
            if (fpChanged || probe.summaries.isNotEmpty()) {
                nodeHealth.clear()
                nodeHealth.putAll(probe.summaries)
            }
            rebuild()
        }, Done { e: Exception ->
            if (version != contextVersion) return@Done
            testing.remove("node:" + key)
            activity.toast(activity.getString(R.string.proxies_test_failed, MainActivity.message(e)))
            rebuild()
        })
    }

    /** Measures every member of a group in one /group/{name}/delay request.  */
    private fun testGroup(name: String?) {
        val group = proxies.get(name)
        if (group == null || group.all == null || testing.contains("group:" + name)) return
        val targets: MutableMap<String?, String?> = LinkedHashMap<String?, String?>()
        for (member in group.all) {
            val target = testTarget(member)
            if (target != null) targets.put(member, target)
        }
        if (targets.isEmpty()) return
        val version = contextVersion
        val url = testUrl(name)
        testing.add("group:" + name)
        // Stored under the key each cell reads (nodeTestKey). That differs from the request URL
        // only for nested groups with their own url, which the core probes with this group's URL.
        val resultKeys: MutableMap<String?, String?> = LinkedHashMap<String?, String?>()
        for (entry in targets.entries) resultKeys.put(
            entry.key, delayCacheKey(
                effectiveTestUrl(name, entry.key), entry.value
            )
        )
        val keys: MutableSet<String?> = HashSet<String?>(resultKeys.values)
        groupTestNodes.put(name, keys)
        refresh()
        val api = activity.api()
        val timeout = testTimeout()
        val path = ("/group/" + Controller.encode(checkNotNull(name)) + "/delay?url="
                + Controller.encode(url) + "&timeout=" + timeout)
        class GroupProbeResult(
            val values: JSONObject,
            val fingerprint: String,
            val summaries: Map<String, NodeHealth.Summary>
        )
        activity.async<GroupProbeResult>(Work {
            val result = api.call("GET", path, null, timeout + 5000)
            val json = if (!result.ok()) {
                if (result.code == 504 && (result.json().optString("message")
                            == "get delay: all proxies timeout")
                ) {
                    val failed = JSONObject()
                    for (member in targets.keys) failed.put(member, 0)
                    failed
                } else {
                    throw IOException(result.error())
                }
            } else {
                result.json()
            }
            val measured = LinkedHashMap<String, Int>()
            for ((member, leafTarget) in targets) {
                if (member == null || leafTarget == null) continue
                val v = LatencyResults.value(json.opt(member)) ?: continue
                measured[leafTarget] = v
            }
            val fp = NetworkRuntime.detectEnvironment(activity).fingerprint
            val summaries = if (measured.isNotEmpty()) {
                NodeHealth.recordProbes(NetworkRuntime.healthFile(activity), fp, measured)
            } else {
                NodeHealth.loadSummaries(NetworkRuntime.healthFile(activity), fp)
            }
            GroupProbeResult(json, fp, summaries)
        }, Done { probe: GroupProbeResult ->
            if (version != contextVersion) return@Done
            testing.remove("group:" + name)
            groupTestNodes.remove(name)
            val now = SystemClock.uptimeMillis()
            for (entry in targets.entries) {
                if (entry.value != testTarget(entry.key)) continue
                val value = LatencyResults.value(probe.values.opt(entry.key))
                if (value == null) continue  // Omitted entries do not mean a failed probe.

                val key: String = resultKeys.get(entry.key)!!
                tested.put(key, value)
                revealed.put(key, now)
            }
            val fpChanged = currentFingerprint != probe.fingerprint
            currentFingerprint = probe.fingerprint
            if (fpChanged || probe.summaries.isNotEmpty()) {
                nodeHealth.clear()
                nodeHealth.putAll(probe.summaries)
            }
            rebuild()
        }, Done { e: Exception ->
            if (version != contextVersion) return@Done
            testing.remove("group:" + name)
            groupTestNodes.remove(name)
            activity.toast(activity.getString(R.string.proxies_test_failed, MainActivity.message(e)))
            rebuild()
        })
    }

    private fun switching(): Boolean {
        for (queue in selections.values) if (queue.running()) return true
        return false
    }

    private fun isTesting(key: String): Boolean {
        if (testing.contains("node:" + key)) return true
        for (keys in groupTestNodes.values) if (keys.contains(key)) return true
        return false
    }

    private fun select(groupName: String, node: String) {
        val group = proxies.get(groupName)
        if (group == null || !SELECTABLE.contains(group.type) || node == group.now) return
        var queue = selections.get(groupName)
        if (queue == null || !queue.running()) {
            queue = SelectionQueue(group.now)
            selections.put(groupName, queue)
        }
        val send = queue.choose(node)
        group.now = node
        loadVersion++ // An older snapshot cannot overwrite an optimistic selection.
        finishLoading()
        rebuild()
        if (send != null) sendSelection(groupName, send, queue)
    }

    private fun sendSelection(groupName: String, node: String, queue: SelectionQueue) {
        val version = contextVersion
        val api = activity.api()
        val autoClose = Prefs.get(activity).getBoolean(Prefs.AUTO_CLOSE, true)
        val leaf = leafOf(node)
        activity.async<Boolean?>(
            Work {
                if (version != contextVersion) return@Work false
                api.send(
                    "PUT", "/proxies/" + Controller.encode(groupName),
                    JSONObject().put("name", node).toString()
                )
                if (autoClose && version == contextVersion) {
                    try {
                        activity.io.execute {
                            if (version == contextVersion) closeOffLeaf(api, groupName, leaf)
                        }
                    } catch (_: Exception) {
                    }
                }
                true
            }, Done { ok: Boolean? -> finishSelection(groupName, node, queue, version, null) },
            Done { e: Exception -> finishSelection(groupName, node, queue, version, e) })
    }

    private fun finishSelection(
        groupName: String, sent: String, queue: SelectionQueue,
        version: Int, error: Exception?
    ) {
        if (version != contextVersion) return
        val next = queue.complete(sent, error == null)
        val group = proxies.get(groupName)
        if (group != null) group.now = queue.shown()
        if (error != null) activity.toast(
            activity.getString(
                R.string.proxies_switch_failed,
                groupName, MainActivity.message(error)
            )
        )
        rebuild()
        if (next != null) sendSelection(groupName, next, queue)
        else {
            if (error == null) activity.onProxyNodeChanged()
            if (!switching()) load()
        }
    }

    private fun leafOf(name: String?): String? {
        var current = name
        for (i in 0..7) {
            val proxy = proxies.get(current)
            if (proxy == null || proxy.now.isEmpty()) break
            current = proxy.now
        }
        return current
    }

    private fun updateProvider(provider: Provider) {
        val version = contextVersion
        val key = "update:" + provider.name
        if (testing.contains(key)) return
        testing.add(key)
        refresh()
        val api = activity.api()
        val path = "/providers/proxies/" + Controller.encode(checkNotNull(provider.name))
        activity.async<Boolean?>(Work {
            val result = api.call("PUT", path, null, 30000)
            if (!result.ok()) throw IOException(result.error())
            true
        }, Done { ok: Boolean? ->
            if (version != contextVersion) return@Done
            testing.remove(key)
            activity.toast(activity.getString(R.string.proxies_provider_updated, provider.name))
            load()
        }, Done { e: Exception ->
            if (version != contextVersion) return@Done
            testing.remove(key)
            activity.toast(
                activity.getString(
                    R.string.proxies_provider_error, provider.name,
                    MainActivity.message(e)
                )
            )
            load()
        })
    }

    private fun nowChain(group: String?): String {
        val chain = StringBuilder()
        var current: String? = proxies[group]!!.now
        var i = 0
        while (i < 4 && current != null && !current.isEmpty()) {
            if (chain.length > 0) chain.append(" › ")
            chain.append(current)
            val next = proxies.get(current)
            current = if (next == null) null else next.now
            i++
        }
        return chain.toString()
    }

    private fun delayText(delay: Int): String? {
        return if (delay > 0) delay.toString() + " ms" else if (delay == 0) activity.getString(R.string.proxies_timeout) else ""
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int {
            return rows.size
        }

        override fun getItem(position: Int): Any {
            return rows.get(position)
        }

        override fun getItemId(position: Int): Long {
            return position.toLong()
        }

        override fun getViewTypeCount(): Int {
            return 6
        }

        override fun getItemViewType(position: Int): Int {
            return rows.get(position).kind
        }

        override fun isEnabled(position: Int): Boolean {
            return false
        }

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val row = rows.get(position)
            when (row.kind) {
                DRAWER_ROW -> return header(row, convert)
                GROUP_ROW -> return header(row, convert)
                NODES_ROW -> return nodes(row, convert)
                PROVIDER_ROW -> return provider(row, convert)
                SECTION_ROW -> {
                    val view = if (convert is TextView)
                        convert
                    else
                        Ui.label(activity, activity.getString(R.string.proxies_providers))
                    view.setPadding(Ui.dp(activity, 4f), Ui.dp(activity, 16f), 0, Ui.dp(activity, 4f))
                    return view
                }

                else -> {
                    return messageView(row, convert)
                }
            }
        }
    }

    /** Loading with a spinner, a failure with a button to try again, or just why the list is empty.  */
    private fun messageView(row: Row, convert: View?): View {
        val box = if (convert is LinearLayout && convert.getTag() == "message") convert else newMessageView()
        val waiting = activity.getString(R.string.loading) == row.label
        box.getChildAt(0).setVisibility(if (waiting) View.VISIBLE else View.GONE)
        (box.getChildAt(1) as TextView).setText(row.label)
        box.getChildAt(2).setVisibility(if (failed && proxies.isEmpty()) View.VISIBLE else View.GONE)
        return box
    }

    private fun newMessageView(): LinearLayout {
        val box = Ui.vertical(activity)
        box.setTag("message")
        box.setGravity(Gravity.CENTER_HORIZONTAL)
        box.setPadding(0, Ui.dp(activity, 48f), 0, 0)
        val spinner = ProgressBar(activity)
        spinner.setIndeterminateTintList(ColorStateList.valueOf(Ui.color(activity, R.color.app_primary)))
        box.addView(spinner, LinearLayout.LayoutParams(Ui.dp(activity, 32f), Ui.dp(activity, 32f)))
        val text = Ui.text(activity, "", 14f, R.color.app_on_surface_variant)
        text.setGravity(Gravity.CENTER)
        box.addView(text, Ui.margins(Ui.matchWidth(), activity, 0f, 12f, 0f, 12f))
        val retry = Ui.button(activity, activity.getString(R.string.retry), false)
        retry.setOnClickListener { load() }
        box.addView(retry, Ui.wrap())
        return box
    }

    private class HeaderHolder {
        var behavior: TextView? = null
        var root: LinearLayout? = null
        var brand: ImageView? = null
        var name: TextView? = null
        var type: TextView? = null
        var typeIcon: ImageView? = null
        var detail: TextView? = null
        var latency: TextView? = null
        var test: ImageView? = null
        var testing: ProgressBar? = null
        var expand: ImageView? = null
    }

    private fun header(row: Row, convert: View?): View {
        var convert = convert
        val holder: HeaderHolder
        if (convert != null && convert.getTag() is HeaderHolder) {
            holder = convert.getTag() as HeaderHolder
        } else {
            holder = HeaderHolder()
            val outer = Ui.vertical(activity)
            outer.setLayoutParams(
                AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            val card = Ui.horizontal(activity)
            card.setBackground(
                Ui.surface(activity)
            )
            Ui.clickable(card, Ui.LIST_RADIUS)
            Ui.press(card)
            card.setPadding(
                Ui.dp(activity, 14f), Ui.dp(activity, 6f), Ui.dp(activity, 4f),
                Ui.dp(activity, 6f)
            )
            holder.brand = ImageView(activity)
            card.addView(
                holder.brand, Ui.margins(
                    LinearLayout.LayoutParams(
                        Ui.dp(activity, 26f), Ui.dp(activity, 26f)
                    ), activity, 0f, 0f, 12f, 0f
                )
            )
            val texts = Ui.vertical(activity)
            val titleRow = Ui.horizontal(activity)
            holder.name = Ui.single(Ui.title(activity, ""))
            // Shrinks before the type chip does, so long names ellipsize instead of pushing it out.
            titleRow.addView(
                holder.name, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            )
            holder.type = Ui.chip(
                activity, "", Ui.color(activity, R.color.app_on_surface_variant),
                Ui.color(activity, R.color.app_badge)
            )
            titleRow.addView(holder.type, Ui.margins(Ui.wrap(), activity, 8f, 0f, 0f, 0f))
            holder.typeIcon = Ui.icon(
                activity, R.drawable.ic_speed,
                R.color.app_on_surface_variant, 14f
            )
            val chipPad = Ui.dp(activity, 4f)
            holder.typeIcon!!.setPadding(chipPad, chipPad, chipPad, chipPad)
            holder.typeIcon!!.setBackground(
                Ui.rounded(
                    Ui.color(activity, R.color.app_badge),
                    Ui.dp(activity, 8f).toFloat()
                )
            )
            titleRow.addView(
                holder.typeIcon, Ui.margins(
                    LinearLayout.LayoutParams(
                        Ui.dp(activity, 22f), Ui.dp(activity, 22f)
                    ), activity, 8f, 0f, 0f, 0f
                )
            )
            holder.behavior = Ui.chip(activity, "", 0, 0)
            holder.behavior!!.setTypeface(Typeface.MONOSPACE)
            holder.behavior!!.setTextSize(10f)
            titleRow.addView(holder.behavior, Ui.margins(Ui.wrap(), activity, 6f, 0f, 0f, 0f))
            texts.addView(titleRow, Ui.matchWidth())
            holder.detail = Ui.single(Ui.text(activity, "", 12f, R.color.app_on_surface_variant))
            holder.detail!!.setPadding(0, Ui.dp(activity, 2f), 0, 0)
            texts.addView(holder.detail)
            card.addView(texts, Ui.weight(1f))
            holder.latency = Ui.text(activity, "", 12f, R.color.app_on_surface_variant)
            holder.latency!!.setTypeface(Typeface.DEFAULT_BOLD)
            card.addView(holder.latency, Ui.margins(Ui.wrap(), activity, 8f, 0f, 0f, 0f))
            holder.test = Ui.iconButton(
                activity, R.drawable.ic_latency_test,
                activity.getString(R.string.proxies_test_group)
            )
            val testPad = Ui.dp(activity, 13f)
            holder.test!!.setPadding(testPad, testPad, testPad, testPad)
            val testBox = FrameLayout(activity)
            val target = Ui.dp(activity, 48f)
            testBox.addView(holder.test, FrameLayout.LayoutParams(target, target))
            holder.testing = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall)
            holder.testing!!.setIndeterminateTintList(ColorStateList.valueOf(Ui.color(activity, R.color.app_primary)))
            val spinnerSize = Ui.dp(activity, 18f)
            testBox.addView(holder.testing, FrameLayout.LayoutParams(spinnerSize, spinnerSize, Gravity.CENTER))
            card.addView(testBox)
            holder.expand = Ui.icon(
                activity, R.drawable.ic_expand,
                R.color.app_on_surface_variant, 24f
            )
            card.addView(
                holder.expand, Ui.margins(
                    LinearLayout.LayoutParams(
                        Ui.dp(activity, 24f), Ui.dp(activity, 24f)
                    ), activity, 0f, 0f, 8f, 0f
                )
            )
            outer.addView(card, Ui.matchWidth())
            holder.root = card
            outer.setTag(holder)
            convert = outer
        }
        val drawer = row.kind == DRAWER_ROW
        (convert as LinearLayout).setPadding(
            Ui.dp(activity, (row.depth * 12).toFloat()), Ui.dp(activity, 8f),
            0, Ui.dp(activity, 2f)
        )
        holder.name!!.setText(row.label)
        val brand = Brands.icon(row.label.orEmpty())
        holder.brand!!.setImageResource(brand)
        holder.brand!!.setVisibility(if (brand == 0) View.GONE else View.VISIBLE)
        holder.root!!.setOnClickListener(View.OnClickListener { v: View? -> toggle(row.key) })
        holder.root!!.setOnLongClickListener(if (drawer) null else OnLongClickListener { v: View? ->
            testGroup(row.key)
            true
        })
        holder.root!!.setLongClickable(!drawer)
        holder.test!!.setVisibility(if (drawer) View.GONE else View.VISIBLE)
        holder.test!!.setOnClickListener(if (drawer) null else View.OnClickListener { v: View? -> testGroup(row.key) })
        val busy = !drawer && testing.contains("group:" + row.key)
        Ui.setEnabled(checkNotNull(holder.test), !busy)
        if (busy) holder.test!!.setVisibility(View.INVISIBLE)
        holder.testing!!.setVisibility(if (busy) View.VISIBLE else View.GONE)
        if (drawer) {
            holder.type!!.setText(
                activity.getResources().getQuantityString(
                    R.plurals.proxies_groups,
                    row.count, row.count
                )
            )
            holder.type!!.setVisibility(View.VISIBLE)
            holder.typeIcon!!.setVisibility(View.GONE)
            holder.behavior!!.setVisibility(View.GONE)
            holder.detail!!.setVisibility(View.GONE)
            holder.latency!!.setText("")
        } else {
            val group: Proxy = proxies.get(row.key)!!
            // Known group types read as an icon (long press names it); others keep the text.
            val typeIcon: Int = groupTypeIcon(group.type)
            holder.type!!.setText(group.type)
            holder.type!!.setVisibility(if (typeIcon == 0) View.VISIBLE else View.GONE)
            holder.typeIcon!!.setVisibility(if (typeIcon > 0) View.VISIBLE else View.GONE)
            if (typeIcon > 0) {
                holder.typeIcon!!.setImageResource(typeIcon)
                holder.typeIcon!!.setContentDescription(group.type)
                holder.typeIcon!!.setTooltipText(group.type)
            }
            bindBehavior(checkNotNull(holder.behavior), group.switchBehavior)
            var chain = nowChain(row.key)
            if (!group.fixed.isEmpty() && group.type != "Selector") chain =
                activity.getString(R.string.proxies_fixed, chain)
            holder.detail!!.setText(
                if (chain.isEmpty()) activity.getResources().getQuantityString(
                    R.plurals.proxies_nodes, row.count, row.count
                ) else chain
            )
            holder.detail!!.setVisibility(View.VISIBLE)
            val delay = if (group.now.isEmpty()) -1 else delay(row.key, group.now, 0)
            holder.latency!!.setText(delayText(delay))
            holder.latency!!.setTextColor(Ui.latencyColor(activity, delay))
        }
        turnChevron(holder.expand!!, row)
        return convert
    }

    /** Turns with the group. The list may bind a row again meanwhile: the turn goes on from its place.  */
    private fun turnChevron(chevron: View, row: Row) {
        val angle = if (row.open) 180f else 0f
        val since = SystemClock.uptimeMillis() - toggledAt
        chevron.animate().cancel()
        if (row.key != toggledKey || since >= Motion.SLOW || !Motion.enabled) {
            chevron.setRotation(angle)
            return
        }
        val left = 1f - Motion.OUT.getInterpolation(since / Motion.SLOW.toFloat())
        chevron.setRotation(angle + (if (row.open) -180f else 180f) * left)
        chevron.animate().rotation(angle).setDuration(Motion.SLOW - since).setInterpolator(Motion.OUT).start()
    }

    /** The rows of a group that was just opened drop in below it.  */
    private fun dropIn(line: View, row: Row) {
        val since = SystemClock.uptimeMillis() - toggledAt
        line.animate().cancel()
        val left = if (row.group == null || row.group != toggledKey || !Motion.enabled) 0f
        else 1f - Motion.OUT.getInterpolation((since / Motion.SLOW.toFloat()).coerceIn(0f, 1f))
        line.setAlpha(1f - left)
        line.setTranslationY(-Ui.dp(activity, 12f) * left)
        if (left > 0f) line.animate().alpha(1f).translationY(0f).setDuration(Motion.SLOW - since).setInterpolator(Motion.OUT).start()
    }

    /** What happens to open connections when the group switches node; long press explains it.  */
    private fun bindBehavior(view: TextView, behavior: String) {
        val (fg, bg, tip) = when (behavior) {
            "trans-conn" -> Triple(R.color.app_good, R.color.app_good_soft, R.string.proxies_switch_trans)
            "keep-conn" -> Triple(
                R.color.app_on_secondary_container, R.color.app_secondary_container, R.string.proxies_switch_keep
            )
            "reset-conn" -> Triple(R.color.app_on_surface_variant, R.color.app_badge, R.string.proxies_switch_reset)
            else -> {
                view.setVisibility(View.GONE)
                return
            }
        }
        view.setVisibility(View.VISIBLE)
        view.setText(behavior)
        view.setTextColor(Ui.color(activity, fg))
        view.setBackground(Ui.rounded(Ui.color(activity, bg), Ui.dp(activity, 6f).toFloat()))
        view.setTooltipText(activity.getString(tip))
    }

    private class Cell {
        var root: LinearLayout? = null

        /** The node it shows and whether that is selected, to tell a new choice from a new row.  */
        var shown: String? = null
        var selected = false
        var name: TextView? = null
        var layer: TextView? = null
        var badge: TextView? = null
        var type: TextView? = null
        var bottom: LinearLayout? = null
    }

    private fun newCell(): Cell {
        val cell = Cell()
        cell.root = Ui.press<LinearLayout>(Ui.vertical(activity))
        val pad = Ui.dp(activity, 10f)
        cell.root!!.setPadding(pad, Ui.dp(activity, 8f), pad, Ui.dp(activity, 8f))
        val top = Ui.horizontal(activity)
        top.setGravity(Gravity.TOP)
        cell.name = Ui.text(activity, "", 13f, R.color.app_on_surface)
        cell.name!!.setMaxLines(2)
        cell.name!!.setEllipsize(TextUtils.TruncateAt.END)
        cell.name!!.setMinLines(2)
        top.addView(cell.name, Ui.weight(1f))
        // Below each other, so that the name keeps its width on a narrow phone.
        val badges = Ui.vertical(activity)
        badges.setGravity(Gravity.END)
        cell.layer = Ui.chip(
            activity, "", Ui.color(activity, R.color.app_level),
            Ui.color(activity, R.color.app_level_soft)
        )
        cell.layer!!.setTextSize(9f)
        cell.layer!!.setPadding(Ui.dp(activity, 5f), Ui.dp(activity, 1f), Ui.dp(activity, 5f), Ui.dp(activity, 1f))
        badges.addView(cell.layer, Ui.wrap())
        cell.badge = Ui.chip(
            activity, "", Ui.color(activity, R.color.app_on_surface_variant),
            Ui.color(activity, R.color.app_badge)
        )
        cell.badge!!.setVisibility(View.GONE)
        badges.addView(cell.badge, Ui.margins(Ui.wrap(), activity, 0f, 2f, 0f, 0f))
        top.addView(badges, Ui.margins(Ui.wrap(), activity, 6f, 0f, 0f, 0f))
        cell.root!!.addView(top, Ui.matchWidth())
        cell.bottom = Ui.horizontal(activity)
        cell.type = Ui.single(Ui.text(activity, "", 11f, R.color.app_on_surface_variant))
        cell.bottom!!.addView(cell.type, Ui.weight(1f))
        val latency = Ui.text(activity, "", 11f, R.color.app_on_surface_variant)
        latency.setTypeface(Typeface.DEFAULT_BOLD)
        cell.bottom!!.addView(latency, Ui.wrap())
        val spinner = ProgressBar(
            activity, null,
            android.R.attr.progressBarStyleSmall
        )
        spinner.setIndeterminateTintList(
            ColorStateList.valueOf(
                Ui.color(activity, R.color.app_primary)
            )
        )
        spinner.setVisibility(View.GONE)
        cell.bottom!!.addView(
            spinner, LinearLayout.LayoutParams(
                Ui.dp(activity, 14f), Ui.dp(activity, 14f)
            )
        )
        cell.root!!.addView(cell.bottom, Ui.margins(Ui.matchWidth(), activity, 0f, 4f, 0f, 0f))
        cell.root!!.setTag(cell)
        return cell
    }

    private fun nodes(row: Row, convert: View?): View {
        val line: LinearLayout
        if (convert is LinearLayout && convert.getChildCount() == columns && "nodes" == convert.getContentDescription()) {
            line = convert
        } else {
            line = Ui.horizontal(activity)
            line.setContentDescription("nodes")
            line.setLayoutParams(
                AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            line.setGravity(Gravity.TOP)
            for (i in 0..<columns) {
                val params = Ui.weight(1f)
                params.leftMargin = if (i == 0) 0 else Ui.dp(activity, 8f)
                line.addView(newCell().root, params)
            }
        }
        line.setPadding(Ui.dp(activity, (row.depth * 12).toFloat()), Ui.dp(activity, 8f), 0, 0)
        for (i in 0..<columns) {
            val cell = line.getChildAt(i).getTag() as Cell
            if (i >= row.nodes!!.size) {
                cell.root!!.setVisibility(View.INVISIBLE)
                continue
            }
            cell.root!!.setVisibility(View.VISIBLE)
            val name = row.nodes!![i]
            val variants = row.variants!!.get(name)
            if (variants != null) bindMenu(cell, row.group, name, variants)
            else bindNode(cell, row.group, name, null, null)
        }
        dropIn(line, row)
        return line
    }

    private fun styleCell(cell: Cell, selected: Boolean) {
        val shape = if (selected)
            Ui.outlined(activity, Theme.nodeActive(activity), Ui.NODE_RADIUS, Ui.color(activity, R.color.app_primary), 2f)
        else
            Ui.outlined(
                activity, Ui.color(activity, R.color.app_nested), Ui.NODE_RADIUS,
                Ui.color(activity, R.color.app_nested_outline)
            )
        cell.root!!.setBackground(Ui.ripple(activity, shape, Ui.dp(activity, Ui.NODE_RADIUS).toFloat()))
        cell.name!!.setTextColor(
            Ui.color(
                activity,
                R.color.app_on_surface
            )
        )
        cell.name!!.setTypeface(if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT)
    }

    private fun healthGradeColor(grade: String): Int {
        val res = when (grade) {
            "good" -> R.color.status_enabled
            "bad" -> R.color.status_error
            else -> R.color.status_pending
        }
        return activity.getColor(res)
    }

    private fun bindHealthBadge(badge: TextView, target: String?) {
        val summary = if (target != null) nodeHealth[target] else null
        if (summary == null || summary.samples < 2) {
            badge.setVisibility(View.GONE)
            badge.setTooltipText(null)
            return
        }
        val fg = healthGradeColor(summary.grade)
        val bg = (fg and 0x00FFFFFF) or 0x22000000
        badge.setText("${summary.successRate}%")
        badge.setTextColor(fg)
        badge.setBackground(Ui.rounded(bg, Ui.dp(activity, 6f).toFloat()))
        val p50 = summary.p50Ms?.let { "${it}ms" } ?: "—"
        val p95 = summary.p95Ms?.let { "${it}ms" } ?: "—"
        badge.setTooltipText(
            activity.getString(
                R.string.proxies_health_tooltip,
                summary.successRate,
                summary.successCount,
                summary.samples,
                p50,
                p95
            )
        )
        badge.setVisibility(View.VISIBLE)
    }

    private fun bindLayer(cell: Cell, proxy: Proxy?) {
        val layer = if (proxy == null) "" else proxy.layer
        cell.layer!!.setText(layer)
        cell.layer!!.setVisibility(if (layer.isEmpty()) View.GONE else View.VISIBLE)
    }

    /** One node; inside a dialer menu, base is the node it was folded into and onPick closes it.  */
    private fun bindNode(cell: Cell, groupName: String?, name: String, base: String?, onPick: Runnable?) {
        val group = if (groupName == null) null else proxies.get(groupName)
        val selectable = group != null && SELECTABLE.contains(group.type)
        val proxy = proxies.get(name)
        val selected = group != null && name == group.now
        val shown = groupName + "\n" + name
        val chosen = selected && !cell.selected && cell.shown == shown
        cell.shown = shown
        cell.selected = selected
        styleCell(cell, selected)
        if (chosen) {
            cell.root!!.setScaleX(0.96f)
            cell.root!!.setScaleY(0.96f)
            cell.root!!.animate().scaleX(1f).scaleY(1f).setDuration(Motion.SLOW).setInterpolator(Motion.SPRING).start()
        }
        bindLayer(cell, proxy)
        if (base == null) {
            cell.name!!.setText(name)
            cell.type!!.setText(typeText(proxy))
        } else {
            // Fade the shared base so the suffix that tells variants apart stands out.
            val text = SpannableString(name)
            text.setSpan(
                ForegroundColorSpan(Ui.color(activity, R.color.app_on_surface_variant)),
                0, base.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            cell.name!!.setText(text)
            cell.type!!.setText(typeText(proxy) + (if (proxy == null || proxy.dialer.isEmpty()) "" else " → " + proxy.dialer))
        }
        val measurable = proxy == null || !NO_LATENCY.contains(proxy.type)
        val target = testTarget(name)
        bindHealthBadge(cell.badge!!, if (measurable) target else null)
        bindLatency(
            cell.bottom, nodeTestKey(groupName, name),
            if (measurable) delay(groupName, name, 0) else -1
        )
        cell.root!!.setOnClickListener(if (selectable) View.OnClickListener { v: View? ->
            select(groupName!!, name)
            if (onPick != null) onPick.run()
        } else null)
        cell.root!!.setClickable(selectable)
        cell.root!!.setOnLongClickListener(OnLongClickListener { v: View? ->
            if (target != null) testNode(groupName, name)
            true
        })
    }

    /** The node a long press measures: the node itself, or the leaf a group currently uses.  */
    private fun testTarget(name: String?): String? {
        val leaf = if (isLeaf(name)) name else leafOf(name)
        return if (isLeaf(leaf)) leaf else null
    }

    /**
     * A base node with its {tag} relay variants folded in. Tapping opens a picker of all of them;
     * a long press tests the selected member, or every member when none is selected.
     */
    private fun bindMenu(cell: Cell, groupName: String?, base: String, variants: MutableList<String?>) {
        val group = if (groupName == null) null else proxies.get(groupName)
        val hasBase = proxies.containsKey(base)
        val members: MutableList<String> = ArrayList<String>()
        if (hasBase && !hiddenLanding(groupName, base)) members.add(base)
        members.addAll(variants.filterNotNull())
        val now = if (group != null && members.contains(group.now)) group.now else null
        styleCell(cell, now != null)
        cell.name!!.setText(base)
        cell.badge!!.setText((if (hasBase) "+" else "") + variants.size + " ▾")
        cell.badge!!.setTextColor(Ui.color(activity, R.color.app_on_surface_variant))
        cell.badge!!.setTooltipText(null)
        cell.badge!!.setBackground(
            Ui.rounded(
                Ui.color(
                    activity, if (now != null)
                        R.color.app_surface
                    else
                        R.color.app_badge
                ), Ui.dp(activity, 8f).toFloat()
            )
        )
        cell.badge!!.setVisibility(View.VISIBLE)
        val proxy = proxies.get(now ?: if (hasBase) base else variants.get(0))
        bindLayer(cell, proxy)
        var relay = ""
        if (now != null && now != base) {
            relay = " · " + now.substring(base.length)
            if (proxy != null && !proxy.dialer.isEmpty()) relay += " → " + proxy.dialer
        }
        // Only the selected member's latency is shown; the spinner follows whichever is measured.
        var shown = now
        if (shown == null) {
            shown = members.get(0)
            for (member in members) {
                if (isTesting(nodeTestKey(groupName, member))) {
                    shown = member
                    break
                }
            }
        }
        // The relay comes last: it may be long and get cut off.
        val text = SpannableStringBuilder(typeText(proxy))
        val shownHealth = testTarget(shown)?.let { nodeHealth[it] }
        if (shownHealth != null && shownHealth.samples >= 2) {
            text.append(" · ").append(
                "${shownHealth.successRate}%",
                ForegroundColorSpan(healthGradeColor(shownHealth.grade)),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        cell.type!!.setText(text.append(relay))
        bindLatency(
            cell.bottom, nodeTestKey(groupName, shown),
            if (now == null) -1 else delay(groupName, now, 0)
        )
        cell.root!!.setOnClickListener(View.OnClickListener { v: View? -> openMenu(v!!, groupName, base, members) })
        cell.root!!.setClickable(true)
        cell.root!!.setOnLongClickListener(OnLongClickListener { v: View? ->
            for (member in if (now == null) members else mutableListOf<String?>(now)) {
                val target = testTarget(member)
                if (target != null) testNode(groupName, member)
            }
            true
        })
    }

    private fun openMenu(anchor: View, groupName: String?, base: String, members: MutableList<String>) {
        if (menu != null) menu!!.dismiss()
        val panel = Ui.vertical(activity)
        val pad = Ui.dp(activity, 6f)
        panel.setPadding(pad, pad, pad, pad)
        val cells: MutableList<Cell?> = ArrayList<Cell?>()
        for (i in members.indices) {
            val cell = newCell()
            panel.addView(
                cell.root,
                Ui.margins(Ui.matchWidth(), activity, 0f, (if (i == 0) 0 else 6).toFloat(), 0f, 0f)
            )
            cells.add(cell)
        }
        val scroll = ScrollView(activity)
        scroll.addView(panel)
        val width = min(
            max(anchor.getWidth(), Ui.dp(activity, 240f)),
            activity.getResources().getDisplayMetrics().widthPixels - Ui.dp(activity, 32f)
        )
        val popup = PopupWindow(scroll, width, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(
            Ui.rounded(
                Ui.color(activity, R.color.app_surface_variant),
                Ui.dp(activity, 16f).toFloat()
            )
        )
        popup.setElevation(Ui.dp(activity, 8f).toFloat())
        popup.setOutsideTouchable(true)
        menuBinder = Runnable {
            for (i in cells.indices) {
                val name = members.get(i)
                bindNode(
                    cells.get(i)!!, groupName, name, if (name == base) null else base,
                    Runnable { popup.dismiss() })
            }
        }
        menuBinder!!.run()
        popup.setOnDismissListener(PopupWindow.OnDismissListener {
            if (menu !== popup) return@OnDismissListener
            menu = null
            menuBinder = null
        })
        menu = popup
        popup.showAsDropDown(anchor, 0, Ui.dp(activity, 4f))
    }

    init {
        message = activity.getString(R.string.loading)
        expanded.addAll(Prefs.get(activity).getStringSet(Prefs.EXPANDED, mutableSetOf<String?>())!!)
    }

    /** The latency an animator is revealing, so rebinding the same cell lets it finish.  */
    private class Reveal {
        var name: String? = null
        var animator: ValueAnimator? = null
    }

    /** Spinner while a node is measured, then the result counts up, or a timeout shakes in.  */
    private fun bindLatency(bottom: LinearLayout?, name: String, delay: Int) {
        val latency = bottom!!.getChildAt(1) as TextView
        val spinner = bottom.getChildAt(2) as ProgressBar
        var reveal: Reveal? = latency.getTag() as Reveal?
        if (reveal == null) {
            reveal = Reveal()
            latency.setTag(reveal)
        }
        if (isTesting(name)) {
            if (reveal.animator != null) reveal.animator!!.cancel()
            latency.setVisibility(View.GONE)
            if (spinner.getVisibility() != View.VISIBLE) {
                spinner.setVisibility(View.VISIBLE)
                spinner.setAlpha(0f)
                spinner.setScaleX(0.4f)
                spinner.setScaleY(0.4f)
                spinner.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.FAST)
                    .setInterpolator(Motion.OUT).start()
            }
            return
        }
        spinner.animate().cancel()
        spinner.setVisibility(View.GONE)
        latency.setVisibility(View.VISIBLE)
        latency.setTextColor(Ui.latencyColor(activity, delay))
        if (reveal.animator != null && reveal.animator!!.isRunning() && name == reveal.name) return
        if (reveal.animator != null) reveal.animator!!.cancel()
        reveal.animator = null
        latency.setAlpha(1f)
        latency.setTranslationX(0f)
        latency.setTranslationY(0f)
        latency.setText(delayText(delay))
        val at = revealed.get(name)
        if (at == null) return
        val age = SystemClock.uptimeMillis() - at
        if (age >= REVEAL_MS) {
            revealed.remove(name)
            return
        }
        val shift = Ui.dp(activity, 6f).toFloat()
        val animator = ValueAnimator.ofFloat(0f, 1f)
        if (delay > 0) {
            animator.setDuration(REVEAL_MS)
            animator.setInterpolator(Motion.OUT)
            animator.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
                val f = a!!.getAnimatedValue() as Float
                latency.setText(Math.round(delay * f).toString() + " ms")
                latency.setAlpha(min(1f, f * 2.5f))
                latency.setTranslationY(shift * (1f - f))
            })
        } else {
            animator.setDuration(Motion.SLOW)
            animator.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
                val f = a!!.getAnimatedValue() as Float
                latency.setAlpha(min(1f, f * 4f))
                latency.setTranslationX(shift * (sin(f * Math.PI * 4) * (1f - f)).toFloat())
            })
        }
        reveal.name = name
        reveal.animator = animator
        animator.start()
    }

    private class ProviderHolder {
        var name: TextView? = null
        var detail: TextView? = null
        var usage: View? = null
        var usageFill: View? = null
        var update: ImageView? = null
        var expand: ImageView? = null
        var card: LinearLayout? = null
    }

    private fun provider(row: Row, convert: View?): View {
        var convert = convert
        val holder: ProviderHolder
        if (convert != null && convert.getTag() is ProviderHolder) {
            holder = convert.getTag() as ProviderHolder
        } else {
            holder = ProviderHolder()
            val outer = Ui.vertical(activity)
            outer.setPadding(0, Ui.dp(activity, 8f), 0, Ui.dp(activity, 2f))
            outer.setLayoutParams(
                AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            val card = Ui.vertical(activity)
            card.setBackground(
                Ui.surface(activity)
            )
            Ui.clickable(card, Ui.LIST_RADIUS)
            Ui.press(card)
            card.setPadding(
                Ui.dp(activity, 14f), Ui.dp(activity, 10f), Ui.dp(activity, 4f),
                Ui.dp(activity, 10f)
            )
            val top = Ui.horizontal(activity)
            val texts = Ui.vertical(activity)
            holder.name = Ui.single(Ui.title(activity, ""))
            texts.addView(holder.name)
            holder.detail = Ui.text(activity, "", 12f, R.color.app_on_surface_variant)
            texts.addView(holder.detail)
            top.addView(texts, Ui.weight(1f))
            holder.update = Ui.iconButton(
                activity, R.drawable.ic_refresh,
                activity.getString(R.string.proxies_update)
            )
            top.addView(holder.update)
            holder.expand = Ui.icon(
                activity, R.drawable.ic_expand,
                R.color.app_on_surface_variant, 24f
            )
            top.addView(
                holder.expand, Ui.margins(
                    LinearLayout.LayoutParams(
                        Ui.dp(activity, 24f), Ui.dp(activity, 24f)
                    ), activity, 0f, 0f, 8f, 0f
                )
            )
            card.addView(top, Ui.matchWidth())
            val usage = Ui.horizontal(activity)
            usage.setBackground(
                Ui.rounded(
                    Ui.color(activity, R.color.app_surface_variant),
                    Ui.dp(activity, 3f).toFloat()
                )
            )
            val fill = View(activity)
            fill.setBackground(
                Ui.rounded(
                    Ui.color(activity, R.color.app_primary),
                    Ui.dp(activity, 3f).toFloat()
                )
            )
            usage.addView(fill, LinearLayout.LayoutParams(0, Ui.dp(activity, 6f), 0f))
            val rest = View(activity)
            usage.addView(rest, LinearLayout.LayoutParams(0, Ui.dp(activity, 6f), 1f))
            card.addView(usage, Ui.margins(Ui.matchWidth(), activity, 0f, 8f, 10f, 0f))
            holder.usage = usage
            holder.usageFill = fill
            holder.card = card
            outer.addView(card, Ui.matchWidth())
            outer.setTag(holder)
            convert = outer
        }
        val provider = row.provider
        holder.name!!.setText(provider!!.name)
        val detail = StringBuilder(provider.vehicle).append(" · ")
            .append(
                activity.getResources().getQuantityString(
                    R.plurals.proxies_nodes,
                    provider.proxies.size, provider.proxies.size
                )
            )
        val updated = since(provider.updatedAt)
        if (!updated.isEmpty()) detail.append(" · ").append(activity.getString(R.string.proxies_updated_ago, updated))
        if (provider.total > 0) {
            detail.append('\n').append(
                activity.getString(
                    R.string.proxies_usage,
                    Ui.bytes(provider.upload + provider.download), Ui.bytes(provider.total)
                )
            )
            if (provider.expire > 0) detail.append(" · ").append(
                activity.getString(
                    R.string.proxies_expires,
                    EXPIRE_DATE.format(Instant.ofEpochSecond(min(provider.expire, MAX_EXPIRE)).atZone(ZoneId.systemDefault()))
                )
            )
            val used = min(1f, (provider.upload + provider.download) / provider.total.toFloat())
            (holder.usageFill!!.getLayoutParams() as LinearLayout.LayoutParams).weight = used
            ((holder.usage as LinearLayout).getChildAt(1)
                .getLayoutParams() as LinearLayout.LayoutParams).weight = 1 - used
            holder.usage!!.setVisibility(View.VISIBLE)
            holder.usage!!.requestLayout()
        } else {
            holder.usage!!.setVisibility(View.GONE)
        }
        holder.detail!!.setText(detail)
        Ui.setEnabled(checkNotNull(holder.update), !testing.contains("update:" + provider.name))
        holder.update!!.setOnClickListener(View.OnClickListener { v: View? -> updateProvider(provider) })
        holder.card!!.setOnClickListener(View.OnClickListener { v: View? -> toggle(row.key) })
        holder.expand!!.setRotation((if (row.open) 180 else 0).toFloat())
        return convert
    }

    /** How long ago an ISO timestamp was, "" when unknown.  */
    private fun since(iso: String?): String {
        if (iso == null || iso.isEmpty()) return ""
        try {
            val then = OffsetDateTime.parse(iso).toInstant().toEpochMilli()
            val diff = System.currentTimeMillis() - then
            if (diff < 0 || then < 86400000L) return ""
            return Ui.elapsed(activity, diff)
        } catch (e: Exception) {
            return ""
        }
    }

    companion object {
        private val BUILTIN = mutableListOf<String?>(
            "Direct", "Reject", "RejectDrop",
            "Pass", "Compatible", "Selector", "URLTest", "Fallback", "LoadBalance", "Relay",
            "Unknown"
        )
        private val NO_LATENCY = mutableListOf<String?>("Reject", "RejectDrop", "Pass")
        private val SELECTABLE = mutableListOf<String?>("Selector", "URLTest", "Fallback")

        // A trailing [abc] puts the group into drawer abc, like the web dashboard.
        private val DRAWER: Pattern = Pattern.compile("^(.*\\S)\\s*\\[([^\\[\\]]+)]$")
        private const val MAX_EXPIRE = 253402214400L
        private val EXPIRE_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

        private const val DRAWER_ROW = 0
        private const val GROUP_ROW = 1
        private const val NODES_ROW = 2
        private const val SECTION_ROW = 3
        private const val PROVIDER_ROW = 4
        private const val MESSAGE_ROW = 5

        private fun parseSnapshot(
            proxiesJson: JSONObject,
            providersJson: JSONObject,
            configs: JSONObject
        ): ParsedProxies {
            val proxies = HashMap<String?, Proxy>()
            val groups = ArrayList<String?>()
            val providers = ArrayList<Provider>()
            val landingNodes = HashSet<String?>()
            val map = proxiesJson.optJSONObject("proxies")
            var globalOrder: MutableList<String?>? = null
            if (map != null) {
                val keys = map.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val proxy: Proxy = parseProxy(map.optJSONObject(key), key)
                    proxies.put(key, proxy)
                    if (proxy.all != null) {
                        if (!proxy.hidden) groups.add(key)
                        if (key == "GLOBAL") globalOrder = ArrayList<String?>(proxy.all)
                    }
                }
            }
            if (globalOrder != null) {
                globalOrder.add("GLOBAL")
                val orderMap = HashMap<String?, Int>(globalOrder.size * 2)
                for (i in globalOrder.indices) orderMap.putIfAbsent(globalOrder[i], i)
                Collections.sort<String?>(
                    groups,
                    Comparator { a: String?, b: String? ->
                        Integer.compare(orderMap[a] ?: -1, orderMap[b] ?: -1)
                    })
            }
            val providerMap = providersJson.optJSONObject("providers")
            if (providerMap != null) {
                val keys = providerMap.keys()
                while (keys.hasNext()) {
                    val value = providerMap.optJSONObject(keys.next())
                    if (value == null) continue
                    val provider = Provider()
                    provider.name = value.optString("name")
                    provider.vehicle = value.optString("vehicleType")
                    if (provider.name == "default" || provider.vehicle == "Compatible") continue
                    provider.updatedAt = value.optString("updatedAt", "")
                    val list = value.optJSONArray("proxies")
                    if (list != null) {
                        for (i in 0..<list.length()) {
                            val item = list.optJSONObject(i)
                            if (item == null) continue
                            val name = item.optString("name")
                            var proxy = proxies.get(name)
                            if (proxy == null) {
                                proxy = parseProxy(item, name)
                                proxies.put(name, proxy)
                            }
                            proxy.provider = provider.name
                            provider.proxies.add(name)
                        }
                    }
                    val sub = value.optJSONObject("subscriptionInfo")
                    if (sub != null) {
                        provider.upload = sub.optLong("Upload")
                        provider.download = sub.optLong("Download")
                        provider.total = sub.optLong("Total")
                        provider.expire = sub.optLong("Expire")
                    }
                    providers.add(provider)
                }
            }
            for (name in proxies.keys) {
                val base = RelayNames.base(name)
                if (base != null) landingNodes.add(base)
            }
            return ParsedProxies(proxies, groups, providers, landingNodes, configs)
        }

        // Cores without provider support answer 404; that is not an error for this page.
        private fun providersOrEmpty(api: Controller): JSONObject {
            try {
                return api.json("/providers/proxies")
            } catch (e: Exception) {
                return JSONObject()
            }
        }

        private fun configsOrEmpty(api: Controller): JSONObject {
            try {
                return api.json("/configs")
            } catch (e: Exception) {
                return JSONObject()
            }
        }

        private fun parseProxy(value: JSONObject?, name: String?): Proxy {
            val proxy = Proxy()
            proxy.name = name
            if (value == null) {
                proxy.type = "Unknown"
                return proxy
            }
            proxy.type = value.optString("type", "Unknown")
            proxy.now = value.optString("now", "")
            proxy.fixed = value.optString("fixed", "")
            proxy.testUrl = value.optString("testUrl", "")
            proxy.hidden = value.optBoolean("hidden")
            proxy.dialer = value.optString("dialer-proxy", "")
            proxy.switchBehavior = value.optString("switch-behavior", "")
            val all = value.optJSONArray("all")
            if (all != null) {
                proxy.all = ArrayList<String>()
                for (i in 0..<all.length()) proxy.all!!.add(all.optString(i))
            } else {
                proxy.transport = value.optString("transport", "")
                proxy.layer = NodeLabel.layer(value.optString("layer", ""), value.optBoolean("udp"))
            }
            proxy.history = lastDelay(value.optJSONArray("history"))
            val extra = value.optJSONObject("extra")
            if (extra != null) {
                val urls = extra.keys()
                while (urls.hasNext()) {
                    val url: String? = urls.next()
                    val entry = extra.optJSONObject(url)
                    if (entry != null) proxy.extra.put(url, lastDelay(entry.optJSONArray("history")))
                }
            }
            return proxy
        }

        private fun lastDelay(history: JSONArray?): Int {
            if (history == null || history.length() == 0) return -1
            val last = history.optJSONObject(history.length() - 1)
            return if (last == null) -1 else last.optInt("delay", -1)
        }

        private fun matches(name: String?, segments: Array<String?>): Boolean {
            if (segments.size == 0) return true
            val lower = name!!.lowercase()
            for (segment in segments) if (lower.contains(segment!!)) return true
            return false
        }

        /** Connections that still run through the group but not on the new node are cut.  */
        private fun closeOffLeaf(api: Controller, group: String, leaf: String?) {
            try {
                val list = api.json("/connections").optJSONArray("connections")
                if (list == null) return
                for (i in 0..<list.length()) {
                    val connection = list.optJSONObject(i)
                    if (connection == null) continue
                    val chains = connection.optJSONArray("chains")
                    if (chains == null) continue
                    var hasGroup = false
                    var hasLeaf = false
                    for (j in 0..<chains.length()) {
                        val hop = chains.optString(j)
                        if (hop == group) hasGroup = true
                        if (hop == leaf) hasLeaf = true
                    }
                    if (hasGroup && !hasLeaf) api.call(
                        "DELETE", "/connections/" + Controller.encode(
                            connection.optString("id")
                        ), null, 5000
                    )
                }
            } catch (ignored: Exception) {
            }
        }

        /**
         * Icons for the group types that pick a node by themselves; -1 for a plain Selector, which
         * gets no badge at all since it is the usual case, and 0 for types without an icon.
         */
        private fun groupTypeIcon(type: String?): Int {
            when (type) {
                "Selector" -> return -1
                "URLTest" -> return R.drawable.ic_speed
                "Fallback" -> return R.drawable.ic_group_fallback
                "LoadBalance" -> return R.drawable.ic_brand_load
                "Relay" -> return R.drawable.ic_link
                else -> return 0
            }
        }

        private fun typeText(proxy: Proxy?): String {
            return if (proxy == null) "" else NodeLabel.type(proxy.type!!, proxy.transport)
        }

        private const val REVEAL_MS: Long = 600
    }
}
