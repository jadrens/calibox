package dev.calibox.android.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import kotlin.math.max

/**
 * Multi-dimensional session traffic statistics page backed by GET/DELETE /stats:
 * aggregates live + closed connections by Application, Outbound Node, Target Domain, and Inbound.
 */
internal class StatsPage(activity: MainActivity) : Page(activity) {

    internal data class StatRow(
        val key: String,
        val title: String,
        val subtitle: String,
        val upload: Long,
        val download: Long,
        val connections: Long,
        val active: Long,
        val packageName: String?,
        val uid: Int,
        val rawProcess: String
    ) {
        val total: Long get() = upload + download
    }

    private data class BuiltStats(
        val dimension: String,
        val sortBy: String,
        val query: String,
        val offline: Boolean,
        val downTotal: Long,
        val upTotal: Long,
        val downRate: Long,
        val upRate: Long,
        val activeConns: Long,
        val totalConns: Long,
        val dimensionTotalBytes: Long,
        val maxRowBytes: Long,
        val visibleTotalBytes: Long,
        val dimDisabled: Boolean,
        val rows: List<StatRow>
    )

    private var dimension: String = DIM_APPS
    private var sortBy: String = SORT_TOTAL
    private var queryText: String = ""
    private var paused: Boolean = false
    private var polling: Boolean = false
    private var offlineMode: Boolean = false

    private var lastSnapshot: JSONObject? = null
    private var lastBuilt: BuiltStats? = null
    private var buildGeneration: Int = 0
    private val visibleRows = ArrayList<StatRow>()
    private var dimensionTotalBytes: Long = 0L
    private var maxRowBytes: Long = 1L

    private var downValue: TextView? = null
    private var upValue: TextView? = null
    private var speedSummary: TextView? = null
    private var connSummary: TextView? = null
    private var dimBar: Segmented? = null
    private var sortBar: Segmented? = null
    private var searchBar: SearchBar? = null
    private var countLine: TextView? = null
    private var emptyView: TextView? = null
    private var pauseButton: ImageView? = null
    private var totals: View? = null
    private var frame: LinearLayout? = null
    private var history: StatsHistory? = null
    private var mode: String = MODE_TOTALS

    private val adapter = StatsAdapter()
    private val pollTask = Runnable { poll() }

    override fun title(): String = activity.getString(R.string.nav_stats)

    override fun icon(): Int = R.drawable.ic_stats

    override fun build(): View {
        val a = activity
        val column = Ui.vertical(a)
        val modes = Segmented(a).options(
            arrayOf(MODE_TOTALS, MODE_HISTORY),
            arrayOf(a.getString(R.string.stats_mode_totals), a.getString(R.string.stats_mode_history))
        ).listener(SegmentListener { value -> showMode(value ?: MODE_TOTALS) })
        modes.select(mode)
        column.addView(modes, Ui.margins(Ui.matchWidth(), a, 16f, 0f, 16f, 8f))
        frame = column
        totals = buildTotals().also { column.addView(it, fill()) }
        return column
    }

    private fun fill() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

    private fun showMode(next: String) {
        if (mode == next) return
        mode = next
        val inHistory = mode == MODE_HISTORY
        val view = history ?: StatsHistory(this).also {
            history = it
            frame!!.addView(it.view, fill())
        }
        totals!!.visibility = if (inHistory) View.GONE else View.VISIBLE
        view.view.visibility = if (inHistory) View.VISIBLE else View.GONE
        pauseButton?.visibility = totals!!.visibility
        Ui.enter(if (inHistory) view.view else totals!!, if (inHistory) 1 else -1)
        onHide()
        onShow()
    }

    private fun buildTotals(): View {
        val a = activity
        val prefs = Prefs.get(a)
        dimension = prefs.getString(Prefs.STATS_DIMENSION, DIM_APPS) ?: DIM_APPS
        sortBy = prefs.getString(Prefs.STATS_SORT, SORT_TOTAL) ?: SORT_TOTAL

        val root = Ui.vertical(a)

        // Compact overview card at top
        val overview = Ui.vertical(a)
        val padH = Ui.dp(a, 16f)
        val padV = Ui.dp(a, 12f)
        overview.setPadding(padH, padV, padH, padV)
        overview.background = Ui.surface(a)

        val totalsRow = Ui.horizontal(a)
        val downBox = Ui.vertical(a)
        downBox.addView(Ui.text(a, a.getString(R.string.home_download), 11f, R.color.app_on_surface_variant))
        downValue = Ui.single(Ui.text(a, "0 B", 18f, R.color.app_download)).apply {
            typeface = Typeface.DEFAULT_BOLD
        }
        downBox.addView(downValue)
        totalsRow.addView(downBox, Ui.weight(1f))

        val upBox = Ui.vertical(a)
        upBox.addView(Ui.text(a, a.getString(R.string.home_upload), 11f, R.color.app_on_surface_variant))
        upValue = Ui.single(Ui.text(a, "0 B", 18f, R.color.app_upload)).apply {
            typeface = Typeface.DEFAULT_BOLD
        }
        upBox.addView(upValue)
        totalsRow.addView(upBox, Ui.weight(1f))

        val metaBox = Ui.vertical(a).apply { gravity = Gravity.END }
        speedSummary = Ui.single(Ui.text(a, "↓ 0 B/s  ↑ 0 B/s", 11f, R.color.app_on_surface_variant))
        connSummary = Ui.single(Ui.text(a, "", 11f, R.color.app_on_surface_variant))
        metaBox.addView(speedSummary)
        metaBox.addView(connSummary, Ui.margins(Ui.wrap(), a, 0f, 3f, 0f, 0f))
        totalsRow.addView(metaBox, Ui.wrap())

        overview.addView(totalsRow, Ui.matchWidth())
        root.addView(overview, Ui.margins(Ui.matchWidth(), a, 16f, 4f, 16f, 8f))

        dimBar = Segmented(a).options(
            arrayOf(DIM_APPS, DIM_USERS, DIM_OUTBOUNDS, DIM_DOMAINS, DIM_INBOUNDS),
            arrayOf(
                a.getString(R.string.stats_dim_apps),
                a.getString(R.string.stats_dim_users),
                a.getString(R.string.stats_dim_outbounds),
                a.getString(R.string.stats_dim_domains),
                a.getString(R.string.stats_dim_inbounds)
            )
        ).listener(SegmentListener { value ->
            if (value != null) {
                dimension = value
                Prefs.get(a).edit().putString(Prefs.STATS_DIMENSION, value).apply()
                rebuildRowsAsync()
            }
        })
        dimBar!!.select(dimension)
        root.addView(dimBar, Ui.margins(Ui.matchWidth(), a, 16f, 0f, 16f, 6f))

        val searchRow = Ui.horizontal(a)
        searchBar = SearchBar(a, a.getString(R.string.stats_search_hint))
            .listener(QueryListener { q ->
                queryText = q.trim()
                rebuildRowsAsync()
            })
        searchRow.addView(searchBar, Ui.weight(1f))
        root.addView(searchRow, Ui.margins(Ui.matchWidth(), a, 16f, 0f, 16f, 6f))

        sortBar = Segmented(a).options(
            arrayOf(SORT_TOTAL, SORT_DOWNLOAD, SORT_UPLOAD, SORT_CONN),
            arrayOf(
                a.getString(R.string.stats_sort_total),
                a.getString(R.string.conn_sort_download),
                a.getString(R.string.conn_sort_upload),
                a.getString(R.string.stats_sort_conns)
            )
        ).listener(SegmentListener { value ->
            if (value != null) {
                sortBy = value
                Prefs.get(a).edit().putString(Prefs.STATS_SORT, value).apply()
                rebuildRowsAsync()
            }
        })
        sortBar!!.select(sortBy)
        root.addView(sortBar, Ui.margins(Ui.matchWidth(), a, 16f, 0f, 16f, 4f))

        countLine = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        root.addView(countLine, Ui.margins(Ui.matchWidth(), a, 20f, 2f, 16f, 4f))

        emptyView = Ui.text(a, a.getString(R.string.stats_empty), 14f, R.color.app_on_surface_variant).apply {
            gravity = Gravity.CENTER
            setPadding(Ui.dp(a, 24f), Ui.dp(a, 44f), Ui.dp(a, 24f), Ui.dp(a, 24f))
        }
        root.addView(emptyView, Ui.matchWidth())

        val list = ListView(a)
        list.divider = null
        list.setSelector(android.R.color.transparent)
        list.clipToPadding = false
        val listPad = Ui.dp(a, 16f)
        list.setPadding(listPad, 0, listPad, listPad)
        a.floatAbove(list)
        list.adapter = adapter
        list.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            if (position in visibleRows.indices) {
                showRowActions(visibleRows[position])
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    override fun addActions(bar: LinearLayout) {
        val settingsBtn = Ui.iconButton(
            activity,
            R.drawable.ic_tune,
            activity.getString(R.string.stats_settings_title)
        ).apply {
            setOnClickListener { showStatsSettingsDialog() }
        }
        pauseButton = Ui.iconButton(
            activity,
            if (paused) R.drawable.ic_play else R.drawable.ic_pause,
            activity.getString(R.string.conn_pause)
        ).apply {
            setOnClickListener {
                paused = !paused
                setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
                activity.toast(activity.getString(if (paused) R.string.conn_paused else R.string.conn_resumed))
                if (!paused) pollNow()
            }
        }
        val resetBtn = Ui.iconButton(
            activity,
            R.drawable.ic_delete,
            activity.getString(R.string.stats_reset)
        ).apply {
            setOnClickListener { if (mode == MODE_HISTORY) history?.confirmDelete() else confirmReset() }
        }
        pauseButton?.visibility = if (mode == MODE_HISTORY) View.GONE else View.VISIBLE
        bar.addView(settingsBtn)
        bar.addView(pauseButton)
        bar.addView(resetBtn)
    }

    override fun onShow() {
        if (mode == MODE_HISTORY) history?.show() else pollNow()
    }

    override fun onHide() {
        activity.main.removeCallbacks(pollTask)
        history?.hide()
    }

    override fun onEndpointChanged() {
        if (activity.isActive(this)) onShow()
    }

    internal fun onStatsFlagsChanged(@Suppress("UNUSED_PARAMETER") flags: StatsControl.Flags) {
        if (activity.isActive(this)) onShow()
    }

    private fun pollNow() {
        activity.main.removeCallbacks(pollTask)
        activity.main.post(pollTask)
    }

    private fun scheduleNextPoll() {
        if (!activity.isActive(this) || mode == MODE_HISTORY) return
        activity.main.removeCallbacks(pollTask)
        activity.main.postDelayed(pollTask, if (offlineMode) 5000L else 1500L)
    }

    private fun poll() {
        if (!activity.isActive(this) || mode == MODE_HISTORY) return
        if (paused || polling) {
            scheduleNextPoll()
            return
        }
        polling = true
        val api = activity.api()
        val appCtx = activity.applicationContext
        val dim = dimension
        val sort = sortBy
        val query = queryText
        val gen = ++buildGeneration
        activity.async<Pair<JSONObject, BuiltStats>>(
            Work {
                val snap = try {
                    val res = api.get("/stats")
                    if (res.ok()) {
                        res.json()
                    } else {
                        // Graceful fallback to /connections if an older core is still running
                        synthesizeFromConnections(api.json("/connections"))
                    }
                } catch (e: IOException) {
                    StatsControl.readOfflineSnapshot(appCtx) ?: throw e
                }
                snap to buildStats(appCtx, snap, dim, sort, query)
            },
            Done { (snap, built) ->
                polling = false
                offlineMode = built.offline
                lastSnapshot = snap
                if (gen == buildGeneration) {
                    applyBuiltStats(built)
                } else {
                    rebuildRowsAsync()
                }
                scheduleNextPoll()
            },
            Done { _ ->
                polling = false
                offlineMode = true
                if (lastSnapshot == null) {
                    lastBuilt = null
                    visibleRows.clear()
                    adapter.notifyDataSetChanged()
                    emptyView?.setOnClickListener(null)
                    emptyView?.isClickable = false
                    emptyView?.text = activity.getString(R.string.stats_unreachable)
                    emptyView?.visibility = View.VISIBLE
                }
                scheduleNextPoll()
            }
        )
    }

    private fun synthesizeFromConnections(connJson: JSONObject): JSONObject {
        val out = JSONObject()
        out.put("uploadTotal", connJson.optLong("uploadTotal", 0L))
        out.put("downloadTotal", connJson.optLong("downloadTotal", 0L))
        val conns = connJson.optJSONArray("connections") ?: JSONArray()
        out.put("activeConnections", conns.length())
        out.put("closedConnections", 0)
        out.put("totalConnections", conns.length())

        fun mapGroupObj(obj: JSONObject?): JSONArray {
            val arr = JSONArray()
            if (obj == null) return arr
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = obj.optJSONObject(k) ?: continue
                arr.put(
                    JSONObject()
                        .put("key", k)
                        .put("upload", v.optLong("upload", 0L))
                        .put("download", v.optLong("download", 0L))
                        .put("connections", 0L)
                        .put("active", 0L)
                )
            }
            return arr
        }
        out.put("outbounds", mapGroupObj(connJson.optJSONObject("outbounds")))
        out.put("inbounds", mapGroupObj(connJson.optJSONObject("inbounds")))
        out.put("apps", JSONArray())
        out.put("users", JSONArray())
        out.put("domains", JSONArray())
        return out
    }

    private fun rebuildRowsAsync() {
        val snap = lastSnapshot ?: return
        val appCtx = activity.applicationContext
        val dim = dimension
        val sort = sortBy
        val query = queryText
        val gen = ++buildGeneration
        activity.async<BuiltStats>(
            Work { buildStats(appCtx, snap, dim, sort, query) },
            Done { built ->
                if (gen == buildGeneration) {
                    applyBuiltStats(built)
                }
            },
            Done { _ -> }
        )
    }

    private fun buildStats(
        context: Context,
        snap: JSONObject,
        dim: String,
        sort: String,
        query: String
    ): BuiltStats {
        val downTotal = snap.optLong("downloadTotal", 0L)
        val upTotal = snap.optLong("uploadTotal", 0L)
        val downRate = snap.optLong("down", 0L)
        val upRate = snap.optLong("up", 0L)
        val activeConns = snap.optLong("activeConnections", 0L)
        val totalConns = snap.optLong("totalConnections", activeConns)
        val offline = snap.optBoolean("offline", false)

        val arr = snap.optJSONArray(dim) ?: JSONArray()
        val parsed = ArrayList<StatRow>(arr.length())

        if (dim == DIM_APPS) {
            val merged = LinkedHashMap<String, StatRow>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val rawKey = item.optString("key", "unknown")
                val rawProc = item.optString("process", "").ifEmpty { rawKey }
                val uid = if (item.has("uid") && !item.isNull("uid")) item.optInt("uid", -1) else -1
                val resolved = AppLabels.resolve(context, rawProc, uid)
                val subtitle = buildString {
                    if (!resolved.packageName.isNullOrEmpty() && resolved.packageName != resolved.label) {
                        append(resolved.packageName)
                    } else if (rawKey.isNotEmpty() && rawKey != resolved.label && !rawKey.startsWith("uid:")) {
                        append(rawKey)
                    }
                    if (resolved.uid >= 0) {
                        if (isNotEmpty()) append(" · ")
                        append("UID ").append(resolved.uid)
                    }
                }
                val prev = merged[resolved.key]
                if (prev == null) {
                    merged[resolved.key] = StatRow(
                        key = resolved.key,
                        title = resolved.label,
                        subtitle = subtitle,
                        upload = item.optLong("upload", 0L),
                        download = item.optLong("download", 0L),
                        connections = item.optLong("connections", 0L),
                        active = item.optLong("active", 0L),
                        packageName = resolved.packageName,
                        uid = resolved.uid,
                        rawProcess = rawProc
                    )
                } else {
                    merged[resolved.key] = prev.copy(
                        upload = prev.upload + item.optLong("upload", 0L),
                        download = prev.download + item.optLong("download", 0L),
                        connections = prev.connections + item.optLong("connections", 0L),
                        active = prev.active + item.optLong("active", 0L)
                    )
                }
            }
            parsed.addAll(merged.values)
        } else {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = item.optString("key", "unknown")
                parsed.add(
                    StatRow(
                        key = key,
                        title = key,
                        subtitle = "",
                        upload = item.optLong("upload", 0L),
                        download = item.optLong("download", 0L),
                        connections = item.optLong("connections", 0L),
                        active = item.optLong("active", 0L),
                        packageName = null,
                        uid = -1,
                        rawProcess = ""
                    )
                )
            }
        }

        val dimTotal = max(1L, parsed.sumOf { it.total })
        val filtered = if (query.isEmpty()) {
            parsed
        } else {
            parsed.filter { row ->
                row.title.contains(query, ignoreCase = true) ||
                    row.key.contains(query, ignoreCase = true) ||
                    row.subtitle.contains(query, ignoreCase = true)
            }
        }

        val sorted = filtered.sortedWith { x, y ->
            val cmp = when (sort) {
                SORT_DOWNLOAD -> y.download.compareTo(x.download)
                SORT_UPLOAD -> y.upload.compareTo(x.upload)
                SORT_CONN -> y.connections.compareTo(x.connections)
                else -> y.total.compareTo(x.total)
            }
            if (cmp != 0) cmp else y.total.compareTo(x.total)
        }

        val maxRow = max(1L, sorted.maxOfOrNull { it.total } ?: 1L)
        val visibleTotal = sorted.sumOf { it.total }
        val cfg = snap.optJSONObject("config")
        val dimDisabled = if (cfg != null) {
            when (dim) {
                DIM_APPS -> !cfg.optBoolean("apps", true)
                DIM_USERS -> !cfg.optBoolean("users", false)
                else -> !cfg.optBoolean("connections", true)
            }
        } else {
            false
        }

        return BuiltStats(
            dimension = dim,
            sortBy = sort,
            query = query,
            offline = offline,
            downTotal = downTotal,
            upTotal = upTotal,
            downRate = downRate,
            upRate = upRate,
            activeConns = activeConns,
            totalConns = totalConns,
            dimensionTotalBytes = dimTotal,
            maxRowBytes = maxRow,
            visibleTotalBytes = visibleTotal,
            dimDisabled = dimDisabled,
            rows = sorted
        )
    }

    private fun applyBuiltStats(built: BuiltStats) {
        if (!PowerLogic.hasStatsStateChanged(lastBuilt, built)) return
        lastBuilt = built
        val a = activity
        downValue?.text = Ui.bytes(built.downTotal)
        upValue?.text = Ui.bytes(built.upTotal)
        speedSummary?.text = if (built.offline) {
            a.getString(R.string.stats_offline_badge)
        } else {
            "↓ ${Ui.rate(built.downRate)}  ↑ ${Ui.rate(built.upRate)}"
        }
        connSummary?.text = a.getString(R.string.stats_conn_summary, built.activeConns, built.totalConns)

        dimensionTotalBytes = built.dimensionTotalBytes
        maxRowBytes = built.maxRowBytes
        visibleRows.clear()
        visibleRows.addAll(built.rows)

        countLine?.text = a.getString(
            R.string.stats_summary_line,
            visibleRows.size,
            Ui.bytes(built.visibleTotalBytes)
        )
        emptyView?.text = a.getString(
            if (built.dimDisabled) R.string.stats_dim_disabled else R.string.stats_empty
        )
        emptyView?.visibility = if (visibleRows.isEmpty()) View.VISIBLE else View.GONE
        if (built.dimDisabled && visibleRows.isEmpty()) {
            emptyView?.isClickable = true
            emptyView?.setOnClickListener { showStatsSettingsDialog() }
        } else {
            emptyView?.isClickable = false
            emptyView?.setOnClickListener(null)
        }
        adapter.notifyDataSetChanged()
    }

    private fun showStatsSettingsDialog() {
        val a = activity
        val current = StatsControl.readStored(a, lastSnapshot?.optJSONObject("config"))
        val initPersist = current.persist
        val initConns = current.connections
        val initApps = current.apps
        val initUsers = current.users

        val content = Ui.vertical(a)
        val padH = Ui.dp(a, 22f)
        val padV = Ui.dp(a, 12f)
        content.setPadding(padH, padV, padH, Ui.dp(a, 4f))

        val desc = Ui.text(a, a.getString(R.string.stats_settings_desc), 12.5f, R.color.app_on_surface_variant)
        content.addView(desc, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 10f))

        val persistSw = Ui.switchRow(a, a.getString(R.string.stats_opt_persist)).apply {
            isChecked = initPersist
        }
        val connsSw = Ui.switchRow(a, a.getString(R.string.stats_opt_connections)).apply {
            isChecked = initConns
        }
        val appsSw = Ui.switchRow(a, a.getString(R.string.stats_opt_apps)).apply {
            isChecked = initApps
        }
        val usersSw = Ui.switchRow(a, a.getString(R.string.stats_opt_users)).apply {
            isChecked = initUsers
        }
        content.addView(persistSw, Ui.matchWidth())
        content.addView(connsSw, Ui.matchWidth())
        content.addView(appsSw, Ui.matchWidth())
        content.addView(usersSw, Ui.matchWidth())
        val historySw = current.history?.let { on ->
            Ui.switchRow(a, a.getString(R.string.stats_opt_history)).apply { isChecked = on }
        }
        historySw?.let { content.addView(it, Ui.matchWidth()) }

        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.stats_settings_title)
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val flags = StatsControl.Flags(
                    persist = persistSw.isChecked,
                    connections = connsSw.isChecked,
                    apps = appsSw.isChecked,
                    users = usersSw.isChecked,
                    history = historySw?.isChecked
                )
                a.async<StatsControl.ApplyResult>(
                    Work { StatsControl.apply(a, flags) },
                    Done { result ->
                        a.onStatsConfigChanged(result.flags)
                        a.toast(StatsControl.feedbackMessage(a, result))
                        onShow()
                    },
                    Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                )
            }
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun confirmReset() {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.stats_reset)
            .setMessage(R.string.stats_reset_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.stats_reset_action) { _, _ ->
                val api = activity.api()
                val wasOffline = offlineMode
                activity.async<Boolean>(
                    Work {
                        try {
                            api.send("DELETE", "/stats", null)
                            true
                        } catch (e: IOException) {
                            if (wasOffline) {
                                StatsControl.clearOfflineDb(activity)
                                true
                            } else {
                                throw e
                            }
                        }
                    },
                    Done {
                        lastSnapshot = null
                        lastBuilt = null
                        activity.toast(activity.getString(R.string.stats_reset_done))
                        pollNow()
                    },
                    Done { e -> activity.showErrorOrToast(MainActivity.message(e)) }
                )
            }
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    private fun showRowActions(row: StatRow) {
        val a = activity
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        val connQuery = when (dimension) {
            DIM_APPS -> QueryFilter.term("process", row.packageName ?: row.rawProcess.ifEmpty { row.key })
            DIM_OUTBOUNDS -> QueryFilter.term("node", row.key)
            DIM_DOMAINS -> QueryFilter.term("host", row.key)
            else -> row.key
        }
        labels.add(a.getString(R.string.stats_action_view_connections))
        actions.add { a.openConnectionsWithFilter(connQuery) }

        val captureTerm = when (dimension) {
            DIM_APPS -> row.packageName ?: row.rawProcess.ifEmpty { row.key }
            else -> row.key
        }
        labels.add(a.getString(R.string.stats_action_view_capture))
        actions.add { a.openCaptureWithFilter(captureTerm) }

        if (dimension == DIM_DOMAINS && row.key != "unknown" && row.key != "(other)") {
            val clean = CaptureFormat.cleanHost(row.key)
            if (clean.isNotEmpty()) {
                labels.add(a.getString(R.string.capture_add_mitm_host, clean))
                actions.add { a.addHostToMitm(clean) }
            }
        }

        labels.add(a.getString(R.string.error_copy))
        actions.add {
            val cm = a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager?
            cm?.setPrimaryClip(ClipData.newPlainText("stat", row.key))
            a.toast(a.getString(R.string.error_copied))
        }

        val dialog = AlertDialog.Builder(a)
            .setTitle(row.title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton(R.string.error_close, null)
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    /** Dual-tone proportional bar showing download (primary segment) + upload (secondary segment). */
    internal class ProportionBar(context: Context) : View(context) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val downPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val upPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var downRatio = 0f
        private var upRatio = 0f

        init {
            trackPaint.color = Ui.color(context, R.color.app_surface_variant)
            downPaint.color = Ui.color(context, R.color.app_download)
            upPaint.color = Ui.color(context, R.color.app_upload)
        }

        fun setRatios(down: Float, up: Float) {
            downRatio = down.coerceIn(0f, 1f)
            upRatio = up.coerceIn(0f, 1f - downRatio)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h / 2f
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, r, r, trackPaint)

            val totalW = (w * (downRatio + upRatio)).coerceAtMost(w)
            if (totalW <= 0.5f) return

            // Draw full active bar in upload color first, then overlay download segment on left
            rect.set(0f, 0f, max(h, totalW), h)
            canvas.drawRoundRect(rect, r, r, upPaint)

            val downW = (w * downRatio).coerceAtMost(totalW)
            if (downW > 0.5f) {
                rect.set(0f, 0f, max(r, downW), h)
                canvas.drawRoundRect(rect, r, r, downPaint)
            }
        }
    }

    private class Holder {
        var icon: ImageView? = null
        var title: TextView? = null
        var total: TextView? = null
        var subtitle: TextView? = null
        var breakdown: TextView? = null
        var bar: ProportionBar? = null
    }

    private inner class StatsAdapter : BaseAdapter() {
        override fun getCount(): Int = visibleRows.size
        override fun getItem(position: Int): Any = visibleRows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val a = activity
            val view: View
            val holder: Holder
            if (convertView == null) {
                holder = Holder()
                val outer = Ui.vertical(a)
                outer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                outer.setPadding(0, Ui.dp(a, 4f), 0, Ui.dp(a, 4f))
                outer.layoutParams = AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )

                val card = Ui.vertical(a)
                val pad = Ui.dp(a, 13f)
                card.setPadding(Ui.dp(a, 14f), pad, Ui.dp(a, 14f), pad)
                card.background = Ui.surface(a)

                val row = Ui.horizontal(a)
                holder.icon = ImageView(a).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                row.addView(
                    holder.icon,
                    Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 34f), Ui.dp(a, 34f)), a, 0f, 0f, 12f, 0f)
                )

                val body = Ui.vertical(a)
                val topLine = Ui.horizontal(a)
                holder.title = Ui.single(Ui.text(a, "", 14f, R.color.app_on_surface)).apply {
                    typeface = Typeface.DEFAULT_BOLD
                }
                topLine.addView(holder.title, Ui.weight(1f))
                holder.total = Ui.single(Ui.text(a, "", 13f, R.color.app_on_surface)).apply {
                    typeface = Typeface.DEFAULT_BOLD
                }
                topLine.addView(holder.total, Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
                body.addView(topLine, Ui.matchWidth())

                val midLine = Ui.horizontal(a)
                holder.subtitle = Ui.single(Ui.text(a, "", 11.5f, R.color.app_on_surface_variant))
                midLine.addView(holder.subtitle, Ui.weight(1f))
                holder.breakdown = Ui.single(Ui.text(a, "", 11.5f, R.color.app_on_surface_variant))
                midLine.addView(holder.breakdown, Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
                body.addView(midLine, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 6f))

                holder.bar = ProportionBar(a)
                body.addView(
                    holder.bar,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 6f))
                )

                row.addView(body, Ui.weight(1f))
                card.addView(row, Ui.matchWidth())
                outer.addView(card, Ui.matchWidth())
                outer.tag = holder
                view = outer
            } else {
                view = convertView
                holder = view.tag as Holder
            }

            val item = visibleRows[position]
            holder.title!!.text = item.title
            val sharePct = (item.total.toDouble() * 100.0 / dimensionTotalBytes.toDouble())
                .coerceIn(0.0, 100.0)
            val pctStr = if (sharePct >= 10.0) {
                String.format(Locale.ROOT, "%.1f%%", sharePct)
            } else {
                String.format(Locale.ROOT, "%.2f%%", sharePct)
            }
            holder.total!!.text = "${Ui.bytes(item.total)} · $pctStr"

            val connMeta = if (item.active > 0) {
                a.getString(R.string.stats_row_conns_active, item.connections, item.active)
            } else {
                a.getString(R.string.stats_row_conns, item.connections)
            }
            holder.subtitle!!.text = if (item.subtitle.isNotEmpty()) {
                "${item.subtitle} · $connMeta"
            } else {
                connMeta
            }
            holder.breakdown!!.text = "↓ ${Ui.bytes(item.download)}  ↑ ${Ui.bytes(item.upload)}"

            val downRatio = item.download.toFloat() / maxRowBytes.toFloat()
            val upRatio = item.upload.toFloat() / maxRowBytes.toFloat()
            holder.bar!!.setRatios(downRatio, upRatio)

            bindIcon(a, holder.icon!!, dimension, item.key, item.packageName)
            return view
        }
    }

    companion object {
        const val MODE_TOTALS = "totals"
        const val MODE_HISTORY = "history"

        fun bindIcon(a: MainActivity, view: ImageView, dimension: String, key: String, packageName: String?) {
            if (dimension == DIM_APPS) {
                AppLabels.bindIcon(a, view, packageName, R.drawable.ic_apps, R.color.app_primary)
                return
            }
            view.tag = null
            val brand = if (dimension == DIM_DOMAINS || dimension == DIM_OUTBOUNDS) Brands.icon(key) else 0
            val fallback = when (dimension) {
                DIM_DOMAINS -> R.drawable.ic_web
                DIM_OUTBOUNDS -> R.drawable.ic_nav_proxies
                DIM_USERS -> R.drawable.ic_nav_connections
                else -> R.drawable.ic_bolt
            }
            view.setImageResource(if (brand != 0) brand else fallback)
            val tint = if (dimension == DIM_DOMAINS && brand == 0) R.color.app_on_surface_variant else R.color.app_primary
            view.imageTintList = ColorStateList.valueOf(Ui.color(a, tint))
        }

        const val DIM_APPS = "apps"
        const val DIM_USERS = "users"
        const val DIM_OUTBOUNDS = "outbounds"
        const val DIM_DOMAINS = "domains"
        const val DIM_INBOUNDS = "inbounds"

        const val SORT_TOTAL = "total"
        const val SORT_DOWNLOAD = "download"
        const val SORT_UPLOAD = "upload"
        const val SORT_CONN = "connections"
    }
}
