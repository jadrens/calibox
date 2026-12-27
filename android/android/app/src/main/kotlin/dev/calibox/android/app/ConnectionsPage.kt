package dev.calibox.android.app

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.widget.AdapterView.OnItemClickListener
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import org.json.JSONObject
import java.time.OffsetDateTime
import java.util.*
import kotlin.Any
import kotlin.Comparator
import kotlin.Exception
import kotlin.Int
import kotlin.LongArray
import kotlin.arrayOf
import kotlin.compareTo
import kotlin.div
import kotlin.longArrayOf
import kotlin.math.max
import kotlin.plus
import kotlin.text.StringBuilder
import kotlin.text.contains
import kotlin.text.equals
import kotlin.text.isEmpty
import kotlin.text.lastIndexOf
import kotlin.text.lowercase
import kotlin.text.substring
import kotlin.text.toLong
import kotlin.text.trim
import kotlin.text.uppercase

/** Active connections, refreshed every second, with per-connection speed and close.  */
internal class ConnectionsPage(activity: MainActivity) : Page(activity) {
    private class Conn {
        var id: String? = null
        var host: String? = null
        var network: String? = null
        var type: String? = null
        var process: String? = null
        var rule: String? = null

        /** Logo of the site set when a GeoSite rule matched, else 0.  */
        var ruleIcon: Int = 0
        var ruleName: String = ""
        var chain: String? = null
        var hops: String = ""
        var chainsDisplay: String = ""
        var source: String? = null
        var start: Long = 0
        var upload: Long = 0
        var download: Long = 0
        var uploadSpeed: Long = 0
        var downloadSpeed: Long = 0
        var metadata: JSONObject? = null
    }

    private class ConnSnapshot(
        val items: ArrayList<Conn>,
        val downloadTotal: Long,
        val uploadTotal: Long
    )

    private val all: MutableList<Conn> = ArrayList<Conn>()
    private val visibleEntries: MutableList<Conn> = ArrayList<Conn>()
    private val previous: MutableMap<String?, LongArray?> = HashMap<String?, LongArray?>()
    private val starts: MutableMap<String?, Long?> = Collections.synchronizedMap(HashMap<String?, Long?>())
    private val adapter = Adapter()
    private val poll = Runnable { this.poll() }
    private var summary: TextView? = null
    private var empty: TextView? = null
    private var sorts: Segmented? = null
    private var pauseButton: ImageView? = null
    private var filter = QueryFilter.parse("")
    private var search: SearchBar? = null
    private var paused = false
    private var polling = false
    private var lastPoll: Long = 0
    private var connectionsEnabled = true

    override fun title(): String? {
        return activity.getString(R.string.nav_connections)
    }

    override fun icon(): Int {
        return R.drawable.ic_nav_connections
    }

    override fun build(): View {
        val column = Ui.vertical(activity)
        val search = SearchBar(activity, activity.getString(R.string.conn_filter))
            .listener(QueryListener { text: String ->
                filter = QueryFilter.parse(text)
                apply()
            })
        this.search = search
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16f, 6f, 16f, 8f))
        sorts = Segmented(activity).options(
            arrayOf<String>("time", "download", "upload", "speed"),
            arrayOf<String?>(
                activity.getString(R.string.conn_sort_newest),
                activity.getString(R.string.conn_sort_download),
                activity.getString(R.string.conn_sort_upload),
                activity.getString(R.string.conn_sort_speed)
            )
        ).listener(SegmentListener { value: String? ->
            Prefs.get(activity).edit().putString(Prefs.CONNECTION_SORT, value).apply()
            apply()
        })
        sorts!!.select(Prefs.get(activity).getString(Prefs.CONNECTION_SORT, "time"))
        column.addView(sorts, Ui.margins(Ui.matchWidth(), activity, 16f, 0f, 16f, 6f))
        summary = Ui.text(activity, "", 12f, R.color.app_on_surface_variant)
        column.addView(summary, Ui.margins(Ui.matchWidth(), activity, 20f, 2f, 16f, 4f))
        empty = Ui.text(activity, "", 14f, R.color.app_on_surface_variant)
        empty!!.setGravity(Gravity.CENTER)
        empty!!.setPadding(0, Ui.dp(activity, 48f), 0, 0)
        column.addView(empty, Ui.matchWidth())
        val list = ListView(activity)
        list.setDivider(null)
        list.setSelector(android.R.color.transparent)
        list.setClipToPadding(false)
        val pad = Ui.dp(activity, 16f)
        list.setPadding(pad, 0, pad, pad)
        activity.floatAbove(list)
        list.setAdapter(adapter)
        list.setOnItemClickListener(OnItemClickListener { parent: AdapterView<*>?, view: View?, position: Int, id: Long ->
            details(
                visibleEntries.get(position)
            )
        })
        column.addView(
            list, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        return column
    }

    override fun addActions(bar: LinearLayout) {
        pauseButton = Ui.iconButton(
            activity, if (paused) R.drawable.ic_play else R.drawable.ic_pause,
            activity.getString(R.string.conn_pause)
        )
        pauseButton!!.setOnClickListener(View.OnClickListener { v: View? ->
            paused = !paused
            pauseButton!!.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
            activity.toast(activity.getString(if (paused) R.string.conn_paused else R.string.conn_resumed))
        })
        val closeAll = Ui.iconButton(
            activity, R.drawable.ic_delete,
            activity.getString(R.string.conn_close_all)
        )
        closeAll.setOnClickListener(View.OnClickListener { v: View? -> closeAll() })
        bar.addView(pauseButton)
        bar.addView(closeAll)
    }

    fun applyExternalQuery(term: String) {
        view()
        search?.input?.setText(term)
        filter = QueryFilter.parse(term)
        apply()
    }

    internal fun onStatsFlagsChanged(flags: StatsControl.Flags) {
        val prev = connectionsEnabled
        connectionsEnabled = flags.connections
        if (!connectionsEnabled) {
            activity.main.removeCallbacks(poll)
            showDisabledState()
        } else if (!prev && activity.isActive(this)) {
            empty?.setOnClickListener(null)
            empty?.isClickable = false
            activity.main.removeCallbacks(poll)
            activity.main.post(poll)
        }
    }

    private fun showDisabledState() {
        all.clear()
        visibleEntries.clear()
        previous.clear()
        starts.clear()
        summary?.setText("")
        adapter.notifyDataSetChanged()
        empty?.setText(R.string.conn_stats_disabled)
        empty?.setVisibility(View.VISIBLE)
        empty?.isClickable = true
        empty?.setOnClickListener { enableConnectionsStats() }
    }

    private fun enableConnectionsStats() {
        val current = StatsControl.readStored(activity, activity.statsFlags?.toJson())
        val next = current.copy(connections = true)
        empty?.isClickable = false
        activity.async<StatsControl.ApplyResult>(
            Work { StatsControl.apply(activity, next) },
            Done { result ->
                activity.onStatsConfigChanged(result.flags)
                activity.toast(
                    if (result.outcome == StatsControl.ApplyOutcome.LIVE ||
                        result.outcome == StatsControl.ApplyOutcome.LIVE_WITH_RUNTIME_WARN
                    ) {
                        activity.getString(R.string.conn_stats_enabled)
                    } else {
                        StatsControl.feedbackMessage(activity, result)
                    }
                )
            },
            Done { e ->
                empty?.isClickable = true
                activity.showError(activity.getString(R.string.core_change_failed, MainActivity.message(e)))
            }
        )
    }

    override fun onShow() {
        connectionsEnabled = activity.statsFlags?.connections
            ?: StatsControl.readStored(activity).connections
        activity.main.removeCallbacks(poll)
        if (!connectionsEnabled) {
            showDisabledState()
            return
        }
        empty?.setOnClickListener(null)
        empty?.isClickable = false
        activity.main.post(poll)
    }

    override fun onHide() {
        activity.main.removeCallbacks(poll)
    }

    private fun poll() {
        if (!activity.isActive(this)) return
        if (!connectionsEnabled) {
            showDisabledState()
            return
        }
        activity.main.postDelayed(poll, 1000)
        if (paused || polling) return
        polling = true
        val api = activity.api()
        activity.async<ConnSnapshot>(Work {
            val value = api.json("/connections")
            parseSnapshot(value)
        }, Done { snap: ConnSnapshot ->
            polling = false
            bind(snap)
        }, Done { e: Exception ->
            polling = false
            all.clear()
            apply()
            summary!!.setText("")
            empty!!.setText(activity.getString(R.string.conn_read_failed, MainActivity.message(e)))
            empty!!.setVisibility(View.VISIBLE)
        })
    }

    private fun parseSnapshot(value: JSONObject): ConnSnapshot {
        val list = value.optJSONArray("connections")
        val items = ArrayList<Conn>(list?.length() ?: 0)
        if (list != null) {
            for (i in 0..<list.length()) {
                val item = list.optJSONObject(i) ?: continue
                items.add(parse(item))
            }
        }
        return ConnSnapshot(
            items = items,
            downloadTotal = value.optLong("downloadTotal"),
            uploadTotal = value.optLong("uploadTotal")
        )
    }

    private fun bind(snap: ConnSnapshot) {
        val now = System.currentTimeMillis()
        val seconds = if (lastPoll == 0L) 1.0 else max(0.2, (now - lastPoll) / 1000.0)
        lastPoll = now
        all.clear()
        val next: MutableMap<String?, LongArray?> = HashMap<String?, LongArray?>(snap.items.size * 2)
        for (conn in snap.items) {
            val before = previous.get(conn.id)
            if (before != null) {
                conn.downloadSpeed = max(0, ((conn.download - before[0]) / seconds).toLong())
                conn.uploadSpeed = max(0, ((conn.upload - before[1]) / seconds).toLong())
            }
            next.put(conn.id, longArrayOf(conn.download, conn.upload))
            all.add(conn)
        }
        previous.clear()
        previous.putAll(next)
        synchronized(starts) {
            starts.keys.retainAll(next.keys)
        }
        summary!!.setText(
            activity.getResources().getQuantityString(
                R.plurals.conn_summary,
                all.size, all.size, Ui.bytes(snap.downloadTotal),
                Ui.bytes(snap.uploadTotal)
            )
        )
        apply()
    }

    private fun parse(item: JSONObject): Conn {
        val conn = Conn()
        conn.id = item.optString("id")
        val meta = item.optJSONObject("metadata")
        conn.metadata = meta
        val effectiveMeta = meta ?: JSONObject()
        var host = effectiveMeta.optString("host")
        if (host.isEmpty()) host = effectiveMeta.optString("sniffHost")
        if (host.isEmpty()) host = effectiveMeta.optString("destinationIP")
        val port = effectiveMeta.optString("destinationPort")
        conn.host = if (port.isEmpty()) host else host + ":" + port
        conn.network = effectiveMeta.optString("network").uppercase()
        conn.type = effectiveMeta.optString("type")
        conn.process = effectiveMeta.optString("process")
        if (conn.process!!.isEmpty()) {
            val path = effectiveMeta.optString("processPath")
            conn.process = path.substring(path.lastIndexOf('/') + 1)
        }
        conn.source = effectiveMeta.optString("sourceIP")
        val rawRule = item.optString("rule")
        conn.ruleName = rawRule
        val payload = item.optString("rulePayload")
        conn.rule = rawRule + (if (payload.isEmpty()) "" else "(" + payload + ")")
        conn.ruleIcon = if ("GeoSite".equals(rawRule, ignoreCase = true) && !payload.isEmpty())
            Brands.geosite(payload)
        else
            0
        val chains = item.optJSONArray("chains")
        if (chains != null && chains.length() > 0) {
            val n = chains.length()
            conn.chain = chains.optString(0)
            if (n == 1) {
                val single = conn.chain.orEmpty()
                conn.hops = single
                conn.chainsDisplay = single
            } else {
                val hopsSb = StringBuilder(n * 12)
                val revSb = StringBuilder(n * 14)
                for (i in 0..<n) {
                    if (i > 0) hopsSb.append(' ')
                    hopsSb.append(chains.optString(i))
                }
                for (i in n - 1 downTo 0) {
                    if (revSb.isNotEmpty()) revSb.append(" › ")
                    revSb.append(chains.optString(i))
                }
                conn.hops = hopsSb.toString()
                conn.chainsDisplay = revSb.toString()
            }
        } else {
            conn.chain = ""
            conn.hops = ""
            conn.chainsDisplay = ""
        }
        conn.upload = item.optLong("upload")
        conn.download = item.optLong("download")
        var start = starts.get(conn.id)
        if (start == null) {
            try {
                start = OffsetDateTime.parse(item.optString("start"))
                    .toInstant().toEpochMilli()
            } catch (e: Exception) {
                start = System.currentTimeMillis()
            }
            starts.put(conn.id, start)
        }
        conn.start = start
        return conn
    }

    private fun apply() {
        visibleEntries.clear()
        val noFilter = filter.isEmpty()
        for (conn in all) {
            if (!noFilter && !matchesConn(conn)) continue
            visibleEntries.add(conn)
        }
        val sort = if (sorts == null) "time" else sorts!!.selected()
        when (sort) {
            "download" -> visibleEntries.sortByDescending { it.download }
            "upload" -> visibleEntries.sortByDescending { it.upload }
            "speed" -> visibleEntries.sortByDescending { it.downloadSpeed + it.uploadSpeed }
            else -> visibleEntries.sortByDescending { it.start }
        }
        if (empty != null) {
            empty!!.setOnClickListener(null)
            empty!!.isClickable = false
            empty!!.setVisibility(if (visibleEntries.isEmpty()) View.VISIBLE else View.GONE)
            empty!!.setText(if (all.isEmpty()) R.string.conn_none else R.string.conn_no_match)
        }
        adapter.notifyDataSetChanged()
    }

    private fun matchesConn(conn: Conn): Boolean {
        return filter.matches(
            { field ->
                when (field) {
                    "host" -> conn.host.orEmpty()
                    "process", "app" -> conn.process.orEmpty()
                    "rule" -> conn.rule.orEmpty()
                    "chain", "proxy", "node" -> conn.hops
                    "source", "src" -> conn.source.orEmpty()
                    "net", "network" -> conn.network.orEmpty()
                    "type" -> conn.type.orEmpty()
                    else -> null
                }
            },
            { text ->
                conn.host.orEmpty().contains(text, ignoreCase = true) ||
                    conn.process.orEmpty().contains(text, ignoreCase = true) ||
                    conn.rule.orEmpty().contains(text, ignoreCase = true) ||
                    conn.hops.contains(text, ignoreCase = true) ||
                    conn.source.orEmpty().contains(text, ignoreCase = true) ||
                    conn.network.orEmpty().contains(text, ignoreCase = true) ||
                    conn.type.orEmpty().contains(text, ignoreCase = true)
            }
        )
    }

    /** Adds a term to the search text, which filters right away.  */
    private fun addTerm(term: String) {
        val input = search?.input ?: return
        val text = input.getText().toString().trim()
        input.setText(if (text.isEmpty()) term else "$text $term")
        input.setSelection(input.length())
    }

    private fun filterBy(conn: Conn) {
        val host = conn.host.orEmpty().substringBeforeLast(':').ifEmpty { conn.host.orEmpty() }
        val cleanHost = CaptureFormat.cleanHost(host)
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        if (host.isNotEmpty()) {
            labels.add(activity.getString(R.string.conn_filter_host, host))
            actions.add { addTerm(QueryFilter.term("host", host)) }
        }
        if (!conn.process.isNullOrEmpty()) {
            labels.add(activity.getString(R.string.conn_filter_app, conn.process))
            actions.add { addTerm(QueryFilter.term("app", conn.process!!)) }
        }
        val rule = conn.ruleName
        if (rule.isNotEmpty()) {
            labels.add(activity.getString(R.string.conn_filter_rule, conn.rule))
            actions.add { addTerm(QueryFilter.term("rule", conn.rule!!)) }
        }
        if (!conn.chain.isNullOrEmpty()) {
            labels.add(activity.getString(R.string.conn_filter_node, conn.chain))
            actions.add { addTerm(QueryFilter.term("node", conn.chain!!)) }
        }
        if (host.isNotEmpty()) {
            labels.add(activity.getString(R.string.conn_filter_not_host, host))
            actions.add { addTerm("-" + QueryFilter.term("host", host)) }
        }
        if (cleanHost.isNotEmpty()) {
            labels.add(activity.getString(R.string.stats_action_view_capture))
            actions.add { activity.openCaptureWithFilter(cleanHost) }
            labels.add(activity.getString(R.string.capture_add_mitm_host, cleanHost))
            actions.add { activity.addHostToMitm(cleanHost) }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.conn_filter_title)
            .setItems(labels.toTypedArray()) { _: DialogInterface?, which: Int -> actions[which].invoke() }
            .setNegativeButton(R.string.cancel, null)
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    private fun close(id: String?) {
        val api = activity.api()
        activity.async<Controller.Result?>(
            Work { api.send("DELETE", "/connections/" + Controller.encode(checkNotNull(id)), null) },
            Done { r: Controller.Result? ->
                val it = all.iterator()
                while (it.hasNext()) if (it.next().id == id) it.remove()
                apply()
            })
    }

    private fun closeAll() {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.conn_close_all)
            .setMessage(
                activity.getResources().getQuantityString(
                    R.plurals.conn_close_all_message, all.size, all.size
                )
            )
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(
                R.string.conn_disconnect,
                DialogInterface.OnClickListener { d: DialogInterface?, w: Int ->
                    val api = activity.api()
                    activity.async<Controller.Result?>(
                        Work { api.send("DELETE", "/connections", null) },
                        Done { r: Controller.Result? ->
                            all.clear()
                            apply()
                            activity.toast(activity.getString(R.string.conn_closed_all))
                        })
                })
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    private fun details(conn: Conn) {
        val text = StringBuilder()
        val meta = conn.metadata
        if (meta != null) {
            val keys = meta.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = meta.optString(key)
                if (!value.isEmpty() && value != "0") text.append(key).append(": ").append(value).append('\n')
            }
        }
        text.append("rule: ").append(conn.rule).append('\n')
        if (conn.chainsDisplay.isNotEmpty()) {
            text.append("chains: ").append(conn.chainsDisplay).append('\n')
        }
        text.append("download: ").append(Ui.bytes(conn.download)).append('\n')
        text.append("upload: ").append(Ui.bytes(conn.upload)).append('\n')
        text.append("duration: ").append(Ui.elapsed(activity, System.currentTimeMillis() - conn.start))
        val body = Ui.mono(activity, text.toString().trim { it <= ' ' }, 12f)
        body.setTextIsSelectable(true)
        val pad = Ui.dp(activity, 20f)
        body.setPadding(pad, Ui.dp(activity, 8f), pad, 0)
        val scroll = ScrollView(activity)
        scroll.addView(body)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(conn.host)
            .setView(scroll)
            .setNegativeButton(R.string.conn_dismiss, null)
            .setNeutralButton(R.string.conn_filter_title,
                DialogInterface.OnClickListener { d: DialogInterface?, w: Int -> filterBy(conn) })
            .setPositiveButton(
                R.string.conn_close_one,
                DialogInterface.OnClickListener { d: DialogInterface?, w: Int -> close(conn.id) })
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    private class Holder {
        var host: TextView? = null
        var time: TextView? = null
        var network: TextView? = null
        var process: TextView? = null
        var totals: TextView? = null
        var ruleIcon: ImageView? = null
        var chain: TextView? = null
        var speed: TextView? = null
        var close: ImageView? = null
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int {
            return visibleEntries.size
        }

        override fun getItem(position: Int): Any {
            return visibleEntries.get(position)
        }

        override fun getItemId(position: Int): kotlin.Long {
            return position.toLong()
        }

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            var convert = convert
            val holder: Holder
            if (convert == null) {
                holder = Holder()
                val outer = Ui.vertical(activity)
                // The close button is focusable, which would otherwise swallow row clicks.
                outer.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
                outer.setPadding(0, Ui.dp(activity, 4f), 0, Ui.dp(activity, 4f))
                outer.setLayoutParams(
                    AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                val card = Ui.vertical(activity)
                val pad = Ui.dp(activity, 12f)
                card.setPadding(Ui.dp(activity, 14f), pad, Ui.dp(activity, 4f), pad)
                card.setBackground(
                    Ui.surface(activity)
                )
                val first = Ui.horizontal(activity)
                holder.host = Ui.single(Ui.text(activity, "", 14f, R.color.app_on_surface))
                holder.host!!.setTypeface(Typeface.DEFAULT_BOLD)
                first.addView(holder.host, Ui.weight(1f))
                holder.time = Ui.text(activity, "", 11f, R.color.app_on_surface_variant)
                first.addView(holder.time, Ui.margins(Ui.wrap(), activity, 8f, 0f, 0f, 0f))
                holder.close = Ui.iconButton(
                    activity, R.drawable.ic_close,
                    activity.getString(R.string.conn_disconnect)
                )
                first.addView(holder.close)
                card.addView(first, Ui.matchWidth())
                val second = Ui.horizontal(activity)
                holder.network = Ui.chip(
                    activity, "",
                    Ui.color(activity, R.color.app_on_primary_container),
                    Ui.color(activity, R.color.app_primary_container)
                )
                second.addView(holder.network)
                holder.process = Ui.single(Ui.text(activity, "", 12f, R.color.app_on_surface_variant))
                second.addView(holder.process, Ui.margins(Ui.weight(1f), activity, 8f, 0f, 0f, 0f))
                holder.totals = Ui.text(activity, "", 12f, R.color.app_on_surface_variant)
                second.addView(holder.totals, Ui.margins(Ui.wrap(), activity, 8f, 0f, 10f, 0f))
                card.addView(second, Ui.matchWidth())
                val third = Ui.horizontal(activity)
                holder.ruleIcon = ImageView(activity)
                third.addView(
                    holder.ruleIcon, Ui.margins(
                        LinearLayout.LayoutParams(
                            Ui.dp(activity, 14f), Ui.dp(activity, 14f)
                        ), activity, 0f, 0f, 6f, 0f
                    )
                )
                holder.chain = Ui.single(Ui.text(activity, "", 12f, R.color.app_on_surface_variant))
                third.addView(holder.chain, Ui.weight(1f))
                holder.speed = Ui.text(activity, "", 12f, R.color.app_download)
                holder.speed!!.setTypeface(Typeface.DEFAULT_BOLD)
                third.addView(holder.speed, Ui.margins(Ui.wrap(), activity, 8f, 0f, 10f, 0f))
                card.addView(third, Ui.margins(Ui.matchWidth(), activity, 0f, 4f, 0f, 0f))
                outer.addView(card, Ui.matchWidth())
                outer.setTag(holder)
                convert = outer
            } else {
                holder = convert.getTag() as Holder
            }
            val conn = visibleEntries.get(position)
            holder.host!!.setText(conn.host)
            holder.time!!.setText(Ui.elapsed(activity, System.currentTimeMillis() - conn.start))
            holder.network!!.setText(conn.network + (if (conn.type!!.isEmpty()) "" else " · " + conn.type))
            holder.process!!.setText(conn.process)
            holder.totals!!.setText("↓ " + Ui.bytes(conn.download) + "  ↑ " + Ui.bytes(conn.upload))
            holder.ruleIcon!!.setImageResource(conn.ruleIcon)
            holder.ruleIcon!!.setVisibility(if (conn.ruleIcon == 0) View.GONE else View.VISIBLE)
            holder.chain!!.setText(if (conn.rule!!.isEmpty()) conn.chain else conn.rule + " › " + conn.chain)
            val speed = conn.downloadSpeed + conn.uploadSpeed
            holder.speed!!.setText(
                if (speed > 0) ("↓ " + Ui.rate(conn.downloadSpeed) + " ↑ "
                        + Ui.rate(conn.uploadSpeed)) else ""
            )
            holder.close!!.setOnClickListener(View.OnClickListener { v: View? -> close(conn.id) })
            return convert
        }
    }
}
