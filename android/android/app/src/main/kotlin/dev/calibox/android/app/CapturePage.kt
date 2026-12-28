package dev.calibox.android.app

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.security.KeyChain
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * Native packet capture & HTTPS MITM inspection workbench backed by calibox-core's
 * /capture/status, /capture/requests, /mitm/ca, /mitm/hosts, and /mitm/rules endpoints.
 */
internal class CapturePage(activity: MainActivity) : Page(activity) {

    internal data class CaptureRow(
        val id: Long,
        val timestamp: String,
        val protocol: String,
        val method: String,
        val scheme: String,
        val host: String,
        val url: String,
        val status: Int,
        val durationMs: Long,
        val mitm: Boolean,
        val rewritten: Boolean,
        val requestSize: Long,
        val responseSize: Long,
        val frameCount: Int,
        val error: String,
        val appLabel: String,
        val appPackage: String?,
        val appKey: String,
        val outbound: String,
        val raw: JSONObject,
        val searchText: String = ""
    )

    private var captureEnabled = false
    private var mitmEnabled = false
    private var caReady = false
    private var hostsCount = 0
    private var rulesCount = 0
    private var capturedTotal = 0
    private var maxEntries = 1000

    private data class PollResult(
        val status: JSONObject,
        val rawBody: String?,
        val rows: ArrayList<CaptureRow>?,
        val changed: Boolean
    )

    private var bindingSwitches = false
    private var paused = false
    private var polling = false
    private var lastRequestsBody: String? = null

    // Filter states
    private var searchQuery = ""
    private var protoFilter = ""      // "", "https", "http", "ws", "tls", "tcp"
    private var statusFilter = ""     // "", "2xx", "3xx", "4xx", "5xx", "err"
    private var onlyMitm = false
    private var onlyRewritten = false
    private var appFilterKey = ""     // "" or ResolvedApp.key
    private var appFilterLabel = ""

    private val allRows = ArrayList<CaptureRow>()
    private val visibleRows = ArrayList<CaptureRow>()

    // Views
    private var captureSwitch: Switch? = null
    private var mitmSwitch: Switch? = null
    private var caBtn: TextView? = null
    private var hostsBtn: TextView? = null
    private var rulesBtn: TextView? = null
    private var searchBar: SearchBar? = null
    private var chipContainer: LinearLayout? = null
    private var summaryText: TextView? = null
    private var emptyView: TextView? = null
    private var pauseButton: ImageView? = null

    private val adapter = CaptureAdapter()
    private val pollTask = Runnable { poll() }

    override fun title(): String = activity.getString(R.string.nav_capture)

    override fun icon(): Int = R.drawable.ic_capture

    override fun build(): View {
        val a = activity
        val root = Ui.vertical(a)

        // Control card: switches + CA / Hosts / Rules buttons
        val ctrl = Ui.vertical(a)
        val padH = Ui.dp(a, 14f)
        val padV = Ui.dp(a, 10f)
        ctrl.setPadding(padH, padV, padH, padV)
        ctrl.background = Ui.surface(a)

        val switchesRow = Ui.horizontal(a)
        captureSwitch = Ui.switchRow(a, a.getString(R.string.capture_toggle_capture)).apply {
            setOnCheckedChangeListener { _: CompoundButton?, checked: Boolean ->
                if (!bindingSwitches) patchCaptureStatus(checked, null)
            }
        }
        mitmSwitch = Ui.switchRow(a, a.getString(R.string.capture_toggle_mitm)).apply {
            setOnCheckedChangeListener { _: CompoundButton?, checked: Boolean ->
                if (!bindingSwitches) patchCaptureStatus(null, checked)
            }
        }
        switchesRow.addView(captureSwitch, Ui.weight(1f))
        switchesRow.addView(mitmSwitch, Ui.margins(Ui.weight(1f), a, 10f, 0f, 0f, 0f))
        ctrl.addView(switchesRow, Ui.matchWidth())

        val toolsRow = Ui.horizontal(a)
        caBtn = smallActionPill(a, a.getString(R.string.capture_btn_ca)).apply {
            setOnClickListener { openCaDialog() }
        }
        hostsBtn = smallActionPill(a, a.getString(R.string.capture_btn_hosts, 0)).apply {
            setOnClickListener { openHostsDialog() }
        }
        rulesBtn = smallActionPill(a, a.getString(R.string.capture_btn_rules, 0)).apply {
            setOnClickListener { openRulesDialog() }
        }
        toolsRow.addView(caBtn, Ui.weight(1f))
        toolsRow.addView(hostsBtn, Ui.margins(Ui.weight(1f), a, 6f, 0f, 6f, 0f))
        toolsRow.addView(rulesBtn, Ui.weight(1f))
        ctrl.addView(toolsRow, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))

        root.addView(ctrl, Ui.margins(Ui.matchWidth(), a, 16f, 4f, 16f, 8f))

        // Search bar
        searchBar = SearchBar(a, a.getString(R.string.capture_search_hint))
            .listener(QueryListener { text ->
                searchQuery = text.trim()
                applyFilters()
            })
        root.addView(searchBar, Ui.margins(Ui.matchWidth(), a, 16f, 0f, 16f, 6f))

        // Horizontal quick-filter chips
        val chipScroll = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(Ui.dp(a, 16f), 0, Ui.dp(a, 16f), 0)
        }
        chipContainer = Ui.horizontal(a)
        chipScroll.addView(chipContainer)
        rebuildFilterChips()
        root.addView(chipScroll, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 4f))

        summaryText = Ui.text(a, "", 12f, R.color.app_on_surface_variant)
        root.addView(summaryText, Ui.margins(Ui.matchWidth(), a, 20f, 2f, 16f, 4f))

        emptyView = Ui.text(a, a.getString(R.string.capture_empty_off), 14f, R.color.app_on_surface_variant).apply {
            gravity = Gravity.CENTER
            setPadding(Ui.dp(a, 24f), Ui.dp(a, 36f), Ui.dp(a, 24f), Ui.dp(a, 24f))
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
                openDetailInspector(visibleRows[position])
            }
        }
        list.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, position, _ ->
            if (position in visibleRows.indices) {
                showQuickRowMenu(visibleRows[position])
                true
            } else {
                false
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun smallActionPill(context: Context, label: String): TextView {
        val tv = Ui.single(Ui.text(context, label, 12f, R.color.app_on_primary_container))
        tv.typeface = Typeface.DEFAULT_BOLD
        tv.gravity = Gravity.CENTER
        tv.minHeight = Ui.dp(context, 34f)
        tv.setPadding(Ui.dp(context, 8f), Ui.dp(context, 6f), Ui.dp(context, 8f), Ui.dp(context, 6f))
        tv.background = Ui.rounded(Ui.color(context, R.color.app_primary_container), Ui.dp(context, 12f).toFloat())
        Ui.clickable(tv, 12f)
        Ui.press(tv)
        return tv
    }

    override fun addActions(bar: LinearLayout) {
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
        val exportBtn = Ui.iconButton(
            activity,
            R.drawable.ic_download,
            activity.getString(R.string.capture_export_har)
        ).apply {
            setOnClickListener { exportVisibleAsHar() }
        }
        val clearBtn = Ui.iconButton(
            activity,
            R.drawable.ic_delete,
            activity.getString(R.string.capture_clear)
        ).apply {
            setOnClickListener { confirmClearHistory() }
        }
        bar.addView(pauseButton)
        bar.addView(exportBtn)
        bar.addView(clearBtn)
    }

    override fun onShow() {
        pollNow()
    }

    override fun onHide() {
        activity.main.removeCallbacks(pollTask)
    }

    override fun onEndpointChanged() {
        lastRequestsBody = null
        if (activity.isActive(this)) pollNow()
    }

    fun applyExternalQuery(term: String) {
        view()
        searchQuery = term.trim()
        searchBar?.input?.setText(searchQuery)
        applyFilters()
    }

    private fun pollNow() {
        activity.main.removeCallbacks(pollTask)
        activity.main.post(pollTask)
    }

    private fun scheduleNextPoll() {
        if (!activity.isActive(this)) return
        activity.main.removeCallbacks(pollTask)
        activity.main.postDelayed(pollTask, PowerLogic.capturePollDelayMs(captureEnabled))
    }

    private fun poll() {
        if (!activity.isActive(this)) return
        if (paused || polling) {
            scheduleNextPoll()
            return
        }
        polling = true
        val api = activity.api()
        val appCtx = activity.applicationContext
        val prevBody = lastRequestsBody
        val hadRows = allRows.isNotEmpty()
        activity.async<PollResult>(
            Work {
                val status = api.json("/capture/status")
                val enabled = status.optBoolean("capture_enabled", false)
                if (!PowerLogic.shouldFetchCaptureRequests(enabled)) {
                    val shouldClear = hadRows && status.optInt("captured_count", 0) == 0
                    PollResult(
                        status = status,
                        rawBody = if (shouldClear) null else prevBody,
                        rows = if (shouldClear) ArrayList() else null,
                        changed = shouldClear
                    )
                } else {
                    val res = api.get("/capture/requests?limit=300")
                    if (!res.ok()) throw java.io.IOException(res.error())
                    val rawBody = res.body
                    if (!PowerLogic.hasCaptureRequestsChanged(prevBody, rawBody)) {
                        PollResult(status = status, rawBody = rawBody, rows = null, changed = false)
                    } else {
                        val arr = res.json().optJSONArray("requests") ?: JSONArray()
                        PollResult(
                            status = status,
                            rawBody = rawBody,
                            rows = parseRows(appCtx, arr),
                            changed = true
                        )
                    }
                }
            },
            Done { result ->
                polling = false
                val prevEnabled = captureEnabled
                val prevMitm = mitmEnabled
                val prevTotal = capturedTotal
                val prevMax = maxEntries
                bindStatus(result.status)
                lastRequestsBody = result.rawBody
                if (result.changed && result.rows != null) {
                    allRows.clear()
                    allRows.addAll(result.rows)
                    applyFilters()
                } else if (prevEnabled != captureEnabled || prevMitm != mitmEnabled ||
                    prevTotal != capturedTotal || prevMax != maxEntries
                ) {
                    updateSummaryAndEmpty()
                }
                scheduleNextPoll()
            },
            Done { _ ->
                polling = false
                if (allRows.isEmpty()) {
                    emptyView?.text = activity.getString(R.string.stats_unreachable)
                    emptyView?.visibility = View.VISIBLE
                }
                scheduleNextPoll()
            }
        )
    }

    private fun bindStatus(status: JSONObject) {
        val a = activity
        captureEnabled = status.optBoolean("capture_enabled", false)
        mitmEnabled = status.optBoolean("mitm_enabled", false)
        caReady = status.optBoolean("ca_ready", false)
        hostsCount = status.optInt("hosts_count", 0)
        rulesCount = status.optInt("rules_count", 0)
        capturedTotal = status.optInt("captured_count", 0)
        maxEntries = status.optInt("max_entries", 1000)

        bindingSwitches = true
        captureSwitch?.isChecked = captureEnabled
        mitmSwitch?.isChecked = mitmEnabled
        bindingSwitches = false

        caBtn?.text = if (caReady) {
            "✓ " + a.getString(R.string.capture_btn_ca)
        } else {
            a.getString(R.string.capture_btn_ca)
        }
        hostsBtn?.text = a.getString(R.string.capture_btn_hosts, hostsCount)
        rulesBtn?.text = a.getString(R.string.capture_btn_rules, rulesCount)
    }

    private fun parseRows(context: Context, arr: JSONArray): ArrayList<CaptureRow> {
        val out = ArrayList<CaptureRow>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val meta = obj.optJSONObject("metadata")
            val proc = if (meta != null && !meta.isNull("process")) meta.optString("process", "") else ""
            val uid = if (meta != null && meta.has("uid") && !meta.isNull("uid")) meta.optInt("uid", -1) else -1
            val outbound = if (meta != null && !meta.isNull("outbound")) meta.optString("outbound", "") else ""
            val hasAppInfo = proc.isNotEmpty() || uid >= 0
            val resolved = if (hasAppInfo) AppLabels.resolve(context, proc, uid) else null
            val optStr = { key: String, def: String -> if (obj.isNull(key)) def else obj.optString(key, def) }
            val protocol = optStr("protocol", "http")
            val method = optStr("method", "")
            val scheme = optStr("scheme", "")
            val host = optStr("host", "")
            val url = optStr("url", "")
            val status = if (obj.isNull("status")) 0 else obj.optInt("status", 0)
            val error = optStr("error", "")
            val appLabel = resolved?.label ?: ""
            val appKey = resolved?.key ?: ""
            val searchText = buildString {
                append(host).append(' ')
                append(url).append(' ')
                append(method).append(' ')
                append(protocol).append(' ')
                if (status > 0) append(status).append(' ')
                append(appLabel).append(' ')
                append(appKey).append(' ')
                append(outbound).append(' ')
                append(error)
            }.lowercase(Locale.ROOT)

            out.add(
                CaptureRow(
                    id = obj.optLong("id", 0L),
                    timestamp = optStr("timestamp", ""),
                    protocol = protocol,
                    method = method,
                    scheme = scheme,
                    host = host,
                    url = url,
                    status = status,
                    durationMs = if (obj.isNull("duration_ms")) 0L else obj.optLong("duration_ms", 0L),
                    mitm = obj.optBoolean("mitm", false),
                    rewritten = obj.optBoolean("rewritten", false),
                    requestSize = obj.optLong("request_size", 0L),
                    responseSize = obj.optLong("response_size", 0L),
                    frameCount = obj.optInt("frame_count", 0),
                    error = error,
                    appLabel = appLabel,
                    appPackage = resolved?.packageName,
                    appKey = appKey,
                    outbound = outbound,
                    raw = obj,
                    searchText = searchText
                )
            )
        }
        return out
    }

    private fun rebuildFilterChips() {
        val a = activity
        val container = chipContainer ?: return
        container.removeAllViews()

        fun addFilterChip(label: String, active: Boolean, onClick: () -> Unit) {
            val bg = Ui.color(a, if (active) R.color.app_secondary_container else R.color.app_background)
            val fg = Ui.color(a, if (active) R.color.app_on_secondary_container else R.color.app_on_surface_variant)
            val chip = Ui.chip(a, label, fg, bg).apply {
                minHeight = Ui.dp(a, 30f)
                gravity = Gravity.CENTER
                setPadding(Ui.dp(a, 11f), Ui.dp(a, 5f), Ui.dp(a, 11f), Ui.dp(a, 5f))
                background = Ui.outlined(
                    a, bg, 8f, if (active) bg else Ui.color(a, R.color.app_outline_strong)
                )
                Ui.clickable(this, 8f)
                setOnClickListener { onClick() }
            }
            container.addView(chip, Ui.margins(Ui.wrap(), a, 0f, 0f, 6f, 0f))
        }

        // App filter chip
        val appChipText = if (appFilterKey.isEmpty()) {
            a.getString(R.string.capture_chip_app_all)
        } else {
            a.getString(R.string.capture_chip_app_named, appFilterLabel)
        }
        addFilterChip(appChipText, appFilterKey.isNotEmpty()) { openAppFilterPicker() }

        // Protocol chips
        for ((code, label) in listOf(
            "" to a.getString(R.string.capture_chip_all),
            "https" to "HTTPS",
            "http" to "HTTP",
            "ws" to "WS",
            "tls" to "TLS",
            "tcp" to "TCP"
        )) {
            addFilterChip(label, protoFilter == code) {
                protoFilter = if (protoFilter == code && code.isNotEmpty()) "" else code
                rebuildFilterChips()
                applyFilters()
            }
        }

        // MITM & Rewritten toggles
        addFilterChip("MITM", onlyMitm) {
            onlyMitm = !onlyMitm
            rebuildFilterChips()
            applyFilters()
        }
        addFilterChip(a.getString(R.string.capture_chip_rewritten), onlyRewritten) {
            onlyRewritten = !onlyRewritten
            rebuildFilterChips()
            applyFilters()
        }

        // Status chips
        for ((code, label) in listOf(
            "2xx" to "2xx",
            "3xx" to "3xx",
            "4xx" to "4xx",
            "5xx" to "5xx",
            "err" to "ERR"
        )) {
            addFilterChip(label, statusFilter == code) {
                statusFilter = if (statusFilter == code) "" else code
                rebuildFilterChips()
                applyFilters()
            }
        }
    }

    private fun openAppFilterPicker() {
        val a = activity
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        for (r in allRows) {
            if (r.appKey.isNotEmpty()) {
                val prev = counts[r.appKey]
                counts[r.appKey] = (r.appLabel.ifEmpty { r.appKey }) to ((prev?.second ?: 0) + 1)
            }
        }
        val keys = ArrayList<String>()
        val labels = ArrayList<String>()
        keys.add("")
        labels.add(a.getString(R.string.capture_chip_app_all))
        for ((k, pair) in counts.entries.sortedByDescending { it.value.second }) {
            keys.add(k)
            labels.add("${pair.first} (${pair.second})")
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.capture_chip_app_pick)
            .setItems(labels.toTypedArray()) { _, which ->
                appFilterKey = keys[which]
                appFilterLabel = if (which == 0) "" else counts[keys[which]]?.first ?: keys[which]
                rebuildFilterChips()
                applyFilters()
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun applyFilters() {
        val a = activity
        val q = searchQuery.lowercase(Locale.ROOT)
        visibleRows.clear()
        for (r in allRows) {
            if (appFilterKey.isNotEmpty() && r.appKey != appFilterKey) continue
            if (onlyMitm && !r.mitm) continue
            if (onlyRewritten && !r.rewritten) continue
            if (protoFilter.isNotEmpty()) {
                val p = r.protocol.lowercase(Locale.ROOT)
                val matchProto = when (protoFilter) {
                    "ws" -> p == "ws" || p == "wss" || p.contains("websocket")
                    else -> p == protoFilter
                }
                if (!matchProto) continue
            }
            if (statusFilter.isNotEmpty()) {
                val matchStatus = when (statusFilter) {
                    "2xx" -> r.status in 200..299
                    "3xx" -> r.status in 300..399
                    "4xx" -> r.status in 400..499
                    "5xx" -> r.status in 500..599
                    "err" -> r.error.isNotEmpty() || r.status >= 400
                    else -> true
                }
                if (!matchStatus) continue
            }
            if (q.isNotEmpty() && !r.searchText.contains(q)) continue
            visibleRows.add(r)
        }

        updateSummaryAndEmpty()
        adapter.notifyDataSetChanged()
    }

    private fun updateSummaryAndEmpty() {
        val a = activity
        summaryText?.text = a.getString(
            R.string.capture_summary_line,
            visibleRows.size,
            capturedTotal,
            maxEntries
        )
        if (visibleRows.isEmpty()) {
            emptyView?.text = when {
                !captureEnabled && !mitmEnabled && allRows.isEmpty() -> a.getString(R.string.capture_empty_off)
                allRows.isEmpty() -> a.getString(R.string.capture_empty_waiting)
                else -> a.getString(R.string.capture_empty_filtered)
            }
            emptyView?.visibility = View.VISIBLE
        } else {
            emptyView?.visibility = View.GONE
        }
    }

    private fun patchCaptureStatus(nextCapture: Boolean?, nextMitm: Boolean?) {
        val body = JSONObject()
        if (nextCapture != null) body.put("capture_enabled", nextCapture)
        if (nextMitm != null) {
            body.put("mitm_enabled", nextMitm)
            // Enabling HTTPS MITM is most useful when capture recording is also turned on
            if (nextMitm && !captureEnabled && nextCapture == null) {
                body.put("capture_enabled", true)
            }
        }
        val api = activity.api()
        activity.async<JSONObject>(
            Work { api.send("PATCH", "/capture/status", body.toString()).json() },
            Done { updated ->
                bindStatus(updated)
                pollNow()
            },
            Done { e ->
                activity.showErrorOrToast(MainActivity.message(e))
                pollNow()
            }
        )
    }

    private fun confirmClearHistory() {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.capture_clear)
            .setMessage(R.string.capture_clear_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.capture_clear_action) { _, _ ->
                val api = activity.api()
                activity.async<Controller.Result>(
                    Work { api.send("DELETE", "/capture/requests", null) },
                    Done {
                        lastRequestsBody = null
                        allRows.clear()
                        applyFilters()
                        pollNow()
                    },
                    Done { e -> activity.showErrorOrToast(MainActivity.message(e)) }
                )
            }
            .create()
        activity.track(dialog, null)
        dialog.show()
    }

    private fun exportVisibleAsHar() {
        val a = activity
        if (visibleRows.isEmpty()) {
            a.toast(a.getString(R.string.capture_export_empty))
            return
        }
        val ids = visibleRows.take(100).map { it.id }
        val fallbackItems = visibleRows.take(100).map { it.raw }
        val api = a.api()
        a.toast(a.getString(R.string.capture_export_preparing))
        a.async<String>(
            Work {
                val full = ArrayList<JSONObject>(ids.size)
                for (i in ids.indices) {
                    val res = api.get("/capture/requests/${ids[i]}")
                    if (res.ok()) {
                        full.add(res.json())
                    } else {
                        full.add(fallbackItems[i])
                    }
                }
                CaptureFormat.toHar(full)
            },
            Done { harJson ->
                a.exportTextDocument(
                    "calibox-capture-${System.currentTimeMillis() / 1000}.har",
                    "application/json",
                    harJson
                )
            },
            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
        )
    }

    private fun showQuickRowMenu(row: CaptureRow) {
        val a = activity
        val cleanHost = CaptureFormat.cleanHost(row.host)
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        if (cleanHost.isNotEmpty()) {
            items.add(a.getString(R.string.capture_add_mitm_host, cleanHost))
            actions.add { a.addHostToMitm(cleanHost) { pollNow() } }

            CaptureFormat.parentWildcard(cleanHost)?.let { wc ->
                items.add(a.getString(R.string.capture_add_mitm_host, wc))
                actions.add { a.addHostToMitm(wc) { pollNow() } }
            }
        }
        items.add(a.getString(R.string.capture_copy_url))
        actions.add {
            copyClipboard("url", CaptureFormat.fullUrl(row.raw))
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(row.host.ifEmpty { "#${row.id}" })
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton(R.string.error_close, null)
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    // =========================================================================
    // 1. CA Certificate Install, Export, Fingerprint & Regeneration Dialog
    // =========================================================================

    private fun openCaDialog() {
        val a = activity
        val api = a.api()
        a.async<Pair<JSONObject, String>>(
            Work {
                val info = api.json("/mitm/ca")
                val pemRes = api.get("/mitm/ca.crt")
                if (!pemRes.ok()) throw java.io.IOException(pemRes.error())
                info to pemRes.body
            },
            Done { (info, pem) -> showCaDialogUi(info, pem) },
            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
        )
    }

    private fun showCaDialogUi(info: JSONObject, pem: String) {
        val a = activity
        val col = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        col.setPadding(pad, Ui.dp(a, 12f), pad, Ui.dp(a, 8f))

        val cn = info.optString("common_name", "Calibox MITM Root CA")
        val fp = info.optString("fingerprint", "—")
        val validFrom = info.optString("not_before", "—")
        val validTo = info.optString("not_after", "—")
        val source = info.optString("source", "generated")

        val metaText = buildString {
            append("CN: ").append(cn).append('\n')
            append("Source: ").append(source).append('\n')
            append("Valid: ").append(validFrom).append(" → ").append(validTo).append('\n')
            append("SHA-256:\n").append(fp)
        }
        val metaBox = Ui.mono(a, metaText, 11.5f).apply {
            setTextIsSelectable(true)
            val p = Ui.dp(a, 12f)
            setPadding(p, p, p, p)
            background = Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 14f).toFloat())
        }
        col.addView(metaBox, Ui.matchWidth())

        val guide = Ui.text(a, a.getString(R.string.capture_ca_guide), 12.5f, R.color.app_on_surface_variant)
        col.addView(guide, Ui.margins(Ui.matchWidth(), a, 0f, 12f, 0f, 12f))

        val installBtn = Ui.button(a, a.getString(R.string.capture_ca_install_system), true).apply {
            setOnClickListener {
                try {
                    val intent = KeyChain.createInstallIntent()
                    intent.putExtra(KeyChain.EXTRA_NAME, "Calibox MITM CA")
                    intent.putExtra(
                        KeyChain.EXTRA_CERTIFICATE,
                        pem.toByteArray(StandardCharsets.US_ASCII)
                    )
                    a.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    a.exportTextDocument("calibox-mitm-ca.crt", "application/x-x509-ca-cert", pem)
                }
            }
        }
        col.addView(installBtn, Ui.matchWidth())

        val saveFileBtn = Ui.button(a, a.getString(R.string.capture_ca_save_file), false).apply {
            setOnClickListener {
                a.exportTextDocument("calibox-mitm-ca.crt", "application/x-x509-ca-cert", pem)
            }
        }
        val copyFpBtn = Ui.button(a, a.getString(R.string.capture_ca_copy_pem), false).apply {
            setOnClickListener { copyClipboard("ca-pem", pem) }
        }
        col.addView(Ui.buttonRow(a, saveFileBtn, copyFpBtn), Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))

        val scroll = ScrollView(a).apply { addView(col) }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.capture_ca_title)
            .setView(scroll)
            .setNegativeButton(R.string.error_close, null)
            .setNeutralButton(R.string.capture_ca_regenerate) { _, _ ->
                confirmRegenerateCa()
            }
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun confirmRegenerateCa() {
        val a = activity
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.capture_ca_regenerate)
            .setMessage(R.string.capture_ca_regenerate_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.capture_ca_regenerate) { _, _ ->
                val api = a.api()
                a.async<JSONObject>(
                    Work { api.send("POST", "/mitm/ca/regenerate", "{}").json() },
                    Done {
                        a.toast(a.getString(R.string.capture_ca_regenerated))
                        pollNow()
                        openCaDialog()
                    },
                    Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                )
            }
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    // =========================================================================
    // 2. Dynamic MITM Hosts & Excluded Hosts Editor Dialog
    // =========================================================================

    private fun openHostsDialog() {
        val a = activity
        val api = a.api()
        a.async<JSONObject>(
            Work { api.json("/mitm/hosts") },
            Done { view -> showHostsEditorUi(view) },
            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
        )
    }

    private fun showHostsEditorUi(hostsView: JSONObject) {
        val a = activity
        val col = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        col.setPadding(pad, Ui.dp(a, 10f), pad, Ui.dp(a, 6f))

        fun jsonLines(arr: JSONArray?): String {
            if (arr == null || arr.length() == 0) return ""
            val sb = StringBuilder()
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "").trim()
                if (v.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(v)
                }
            }
            return sb.toString()
        }

        val staticHosts = jsonLines(hostsView.optJSONArray("static_hosts"))
        val staticExcl = jsonLines(hostsView.optJSONArray("static_excluded_hosts"))
        if (staticHosts.isNotEmpty() || staticExcl.isNotEmpty()) {
            val staticInfo = buildString {
                if (staticHosts.isNotEmpty()) {
                    append(a.getString(R.string.capture_hosts_static)).append(": ")
                        .append(staticHosts.replace('\n', ' '))
                }
                if (staticExcl.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(a.getString(R.string.capture_hosts_static_excl)).append(": ")
                        .append(staticExcl.replace('\n', ' '))
                }
            }
            col.addView(Ui.text(a, staticInfo, 12f, R.color.app_on_surface_variant), Ui.matchWidth())
        }

        col.addView(Ui.label(a, a.getString(R.string.capture_hosts_include_label)))
        val hostsInput = multilineInput(
            a,
            a.getString(R.string.capture_hosts_include_hint),
            jsonLines(hostsView.optJSONArray("hosts")),
            4
        )
        col.addView(hostsInput, Ui.matchWidth())

        val quickAllBtn = smallActionPill(a, a.getString(R.string.capture_hosts_preset_all)).apply {
            setOnClickListener {
                val cur = hostsInput.text.toString().trim()
                if (!cur.lines().any { it.trim() == "*" }) {
                    hostsInput.setText(if (cur.isEmpty()) "*" else "$cur\n*")
                }
            }
        }
        col.addView(quickAllBtn, Ui.margins(Ui.wrap(), a, 0f, 6f, 0f, 4f))

        col.addView(Ui.label(a, a.getString(R.string.capture_hosts_exclude_label)))
        val exclInput = multilineInput(
            a,
            a.getString(R.string.capture_hosts_exclude_hint),
            jsonLines(hostsView.optJSONArray("excluded_hosts")),
            3
        )
        col.addView(exclInput, Ui.matchWidth())

        val scroll = ScrollView(a).apply { addView(col) }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.capture_hosts_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val hostsArr = parseLinesArray(hostsInput.text.toString())
                val exclArr = parseLinesArray(exclInput.text.toString())
                val payload = JSONObject()
                    .put("hosts", hostsArr)
                    .put("excluded_hosts", exclArr)
                val api = a.api()
                a.async<JSONObject>(
                    Work { api.send("PUT", "/mitm/hosts", payload.toString()).json() },
                    Done {
                        a.toast(a.getString(R.string.capture_hosts_saved))
                        pollNow()
                    },
                    Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                )
            }
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun parseLinesArray(raw: String): JSONArray {
        val arr = JSONArray()
        val seen = LinkedHashSet<String>()
        for (token in raw.split('\n', ',', ';')) {
            val s = token.trim()
            if (s.isNotEmpty() && seen.add(s)) arr.put(s)
        }
        return arr
    }

    // =========================================================================
    // 3. Dynamic MITM Rewrite Rules Manager & Structured Editor
    // =========================================================================

    private fun openRulesDialog(prefillPattern: String? = null) {
        val a = activity
        if (prefillPattern != null) {
            showRuleEditDialog(null, prefillPattern) { openRulesDialog(null) }
            return
        }
        val api = a.api()
        a.async<JSONArray>(
            Work { api.json("/mitm/rules").optJSONArray("rules") ?: JSONArray() },
            Done { rules -> showRulesManagerUi(rules) },
            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
        )
    }

    private fun showRulesManagerUi(rules: JSONArray) {
        val a = activity
        val col = Ui.vertical(a)
        val pad = Ui.dp(a, 18f)
        col.setPadding(pad, Ui.dp(a, 10f), pad, Ui.dp(a, 8f))

        var hostDialog: AlertDialog? = null

        val addBtn = Ui.button(a, a.getString(R.string.capture_rule_add), true).apply {
            setOnClickListener {
                hostDialog?.dismiss()
                showRuleEditDialog(null, null) { openRulesDialog() }
            }
        }
        col.addView(addBtn, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 10f))

        if (rules.length() == 0) {
            col.addView(
                Ui.text(a, a.getString(R.string.capture_rules_empty), 13.5f, R.color.app_on_surface_variant).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, Ui.dp(a, 18f), 0, Ui.dp(a, 18f))
                },
                Ui.matchWidth()
            )
        } else {
            for (i in 0 until rules.length()) {
                val rule = rules.optJSONObject(i) ?: continue
                val ruleId = rule.optLong("id", 0L)
                val name = rule.optString("name", "#$ruleId")
                val kind = rule.optString("kind", "url")
                val action = rule.optString("action", "")
                val pattern = rule.optString("pattern", "")
                val target = rule.optString("target", "")
                val enabled = rule.optBoolean("enabled", true)

                val card = Ui.vertical(a).apply {
                    val p = Ui.dp(a, 12f)
                    setPadding(p, Ui.dp(a, 10f), p, Ui.dp(a, 10f))
                    background = Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 16f).toFloat())
                }
                val top = Ui.horizontal(a)
                val titleView = Ui.single(Ui.text(a, name, 14f, R.color.app_on_surface)).apply {
                    typeface = Typeface.DEFAULT_BOLD
                }
                top.addView(titleView, Ui.weight(1f))

                val toggle = Switch(a).apply {
                    isChecked = enabled
                    setOnCheckedChangeListener { _, checked ->
                        val api = a.api()
                        val patch = JSONObject().put("enabled", checked).toString()
                        a.async<JSONObject>(
                            Work { api.send("PATCH", "/mitm/rules/$ruleId", patch).json() },
                            Done { pollNow() },
                            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                        )
                    }
                }
                top.addView(toggle)

                val editBtn = Ui.iconButton(a, R.drawable.ic_edit, a.getString(R.string.capture_rule_edit)).apply {
                    setOnClickListener {
                        hostDialog?.dismiss()
                        showRuleEditDialog(rule, null) { openRulesDialog() }
                    }
                }
                val delBtn = Ui.iconButton(a, R.drawable.ic_delete, a.getString(R.string.capture_clear)).apply {
                    setOnClickListener {
                        val api = a.api()
                        a.async<Controller.Result>(
                            Work { api.send("DELETE", "/mitm/rules/$ruleId", null) },
                            Done {
                                hostDialog?.dismiss()
                                pollNow()
                                openRulesDialog()
                            },
                            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                        )
                    }
                }
                top.addView(editBtn)
                top.addView(delBtn)
                card.addView(top, Ui.matchWidth())

                val desc = "$kind · $action\n$pattern" + if (target.isNotEmpty()) " → $target" else ""
                card.addView(
                    Ui.mono(a, desc, 11.5f).apply {
                        setTextColor(Ui.color(a, R.color.app_on_surface_variant))
                    },
                    Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f)
                )
                col.addView(card, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 8f))
            }
        }

        val scroll = ScrollView(a).apply { addView(col) }
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.capture_rules_title)
            .setView(scroll)
            .setNegativeButton(R.string.error_close, null)
            .create()
        hostDialog = dialog
        a.track(dialog, null)
        dialog.show()
    }

    private fun showRuleEditDialog(existing: JSONObject?, prefillPattern: String?, onSaved: () -> Unit) {
        val a = activity
        val col = Ui.vertical(a)
        val pad = Ui.dp(a, 20f)
        col.setPadding(pad, Ui.dp(a, 8f), pad, Ui.dp(a, 8f))

        val kinds = arrayOf("url", "request-header", "response-header", "request-body", "response-body")
        val kindLabels = arrayOf("URL", "Req Hdr", "Res Hdr", "Req Body", "Res Body")
        var selectedKind = existing?.optString("kind", "url")?.takeIf { it in kinds } ?: "url"

        col.addView(Ui.label(a, a.getString(R.string.capture_rule_name)))
        val nameInput = Ui.input(a, a.getString(R.string.capture_rule_name_hint), false).apply {
            setText(existing?.optString("name", "") ?: "")
        }
        col.addView(nameInput, Ui.matchWidth())

        col.addView(Ui.label(a, a.getString(R.string.capture_rule_kind)))
        val kindSeg = Segmented(a).options(kinds, kindLabels).listener(SegmentListener { v ->
            if (v != null) selectedKind = v
        })
        kindSeg.select(selectedKind)
        col.addView(kindSeg, Ui.matchWidth())

        col.addView(Ui.label(a, a.getString(R.string.capture_rule_pattern)))
        val patternInput = Ui.input(a, "^https?://example\\.com/api/.*", false).apply {
            setText(existing?.optString("pattern", "") ?: (prefillPattern ?: ""))
        }
        col.addView(patternInput, Ui.matchWidth())

        col.addView(Ui.label(a, a.getString(R.string.capture_rule_action_label)))
        val actionInput = Ui.input(
            a,
            "302 / 307 / reject / mock-200 / set / del / replace",
            false
        ).apply {
            setText(existing?.optString("action", "replace") ?: "replace")
        }
        col.addView(actionInput, Ui.matchWidth())

        col.addView(Ui.label(a, a.getString(R.string.capture_rule_target)))
        val targetInput = Ui.input(a, a.getString(R.string.capture_rule_target_hint), false).apply {
            setText(existing?.optString("target", "") ?: "")
        }
        col.addView(targetInput, Ui.matchWidth())

        col.addView(Ui.label(a, a.getString(R.string.capture_rule_value)))
        val valueInput = multilineInput(
            a,
            a.getString(R.string.capture_rule_value_hint),
            existing?.optString("value", "") ?: "",
            2
        )
        col.addView(valueInput, Ui.matchWidth())

        val scroll = ScrollView(a).apply { addView(col) }
        val dialog = AlertDialog.Builder(a)
            .setTitle(if (existing == null) R.string.capture_rule_add else R.string.capture_rule_edit)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val payload = JSONObject()
                    .put("name", nameInput.text.toString().trim())
                    .put("kind", selectedKind)
                    .put("pattern", patternInput.text.toString().trim())
                    .put("action", actionInput.text.toString().trim())
                    .put("target", targetInput.text.toString().trim())
                    .put("value", valueInput.text.toString())
                    .put("enabled", existing?.optBoolean("enabled", true) ?: true)
                val api = a.api()
                val editId = existing?.optLong("id", 0L) ?: 0L
                a.async<JSONObject>(
                    Work {
                        if (existing == null) {
                            api.send("POST", "/mitm/rules", payload.toString()).json()
                        } else {
                            api.send("PATCH", "/mitm/rules/$editId", payload.toString()).json()
                        }
                    },
                    Done {
                        pollNow()
                        onSaved()
                    },
                    Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                )
            }
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    // =========================================================================
    // 4. 4-Tab Capture Detail Inspector (Overview/Headers, Body, Diff, Frames)
    // =========================================================================

    private fun openDetailInspector(row: CaptureRow) {
        val a = activity
        val api = a.api()
        a.async<Pair<JSONObject, JSONObject?>>(
            Work {
                val detail = api.json("/capture/requests/${row.id}")
                val frames = if (row.frameCount > 0 || detail.optInt("frame_count", 0) > 0) {
                    val fRes = api.get("/capture/requests/${row.id}/frames?offset=0&limit=200")
                    if (fRes.ok()) fRes.json() else null
                } else {
                    null
                }
                detail to frames
            },
            Done { (detail, framesPage) ->
                showDetailDialog(row, detail, framesPage)
            },
            Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
        )
    }

    private fun showDetailDialog(row: CaptureRow, detail: JSONObject, initialFrames: JSONObject?) {
        val a = activity
        val root = Ui.vertical(a)
        val pad = Ui.dp(a, 16f)
        root.setPadding(pad, Ui.dp(a, 10f), pad, Ui.dp(a, 6f))

        // Quick action pills at top: Copy cURL, Export HAR, + MITM Host
        val actionsRow = Ui.horizontal(a)
        val curlBtn = smallActionPill(a, a.getString(R.string.capture_detail_curl)).apply {
            setOnClickListener { copyClipboard("curl", CaptureFormat.toCurl(detail)) }
        }
        val harBtn = smallActionPill(a, a.getString(R.string.capture_export_har_short)).apply {
            setOnClickListener {
                val har = CaptureFormat.toHar(listOf(detail))
                a.exportTextDocument("capture-${row.id}.har", "application/json", har)
            }
        }
        actionsRow.addView(curlBtn, Ui.weight(1f))
        actionsRow.addView(harBtn, Ui.margins(Ui.weight(1f), a, 6f, 0f, 0f, 0f))

        val cleanHost = CaptureFormat.cleanHost(detail.optString("host", row.host))
        if (cleanHost.isNotEmpty()) {
            val mitmHostBtn = smallActionPill(a, "+ MITM").apply {
                setOnClickListener { a.addHostToMitm(cleanHost) { pollNow() } }
            }
            actionsRow.addView(mitmHostBtn, Ui.margins(Ui.weight(0.9f), a, 6f, 0f, 0f, 0f))
        }
        root.addView(actionsRow, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 8f))

        var activeTab = "headers"
        var bodySide = "res"     // "res" or "req"
        var bodyMode = "pretty"  // "pretty", "raw", "hex"
        var keyword = ""

        val framesList = ArrayList<JSONObject>()
        var totalFrames = detail.optInt("frame_count", row.frameCount)
        if (initialFrames != null) {
            totalFrames = initialFrames.optInt("total", totalFrames)
            val arr = initialFrames.optJSONArray("frames")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { framesList.add(it) }
                }
            }
        }

        val tabValues = arrayOf("headers", "body", "diff", "frames")
        val tabLabels = arrayOf(
            a.getString(R.string.capture_tab_headers),
            a.getString(R.string.capture_tab_body),
            a.getString(R.string.capture_tab_diff),
            if (totalFrames > 0) "${a.getString(R.string.capture_tab_frames)}($totalFrames)"
            else a.getString(R.string.capture_tab_frames)
        )
        val tabSeg = Segmented(a).options(tabValues, tabLabels)
        tabSeg.select(activeTab)
        root.addView(tabSeg, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 6f))

        val findBar = SearchBar(a, a.getString(R.string.capture_detail_find_hint))
        root.addView(findBar, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 6f))

        val subControls = Ui.vertical(a)
        root.addView(subControls, Ui.matchWidth())

        val bodyContainer = Ui.vertical(a)
        val scroll = ScrollView(a).apply {
            addView(bodyContainer)
        }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 380f))
        )

        fun highlightMono(text: String, needle: String): CharSequence {
            val q = needle.trim()
            if (q.isEmpty() || text.isEmpty()) return text
            val lower = text.lowercase(Locale.ROOT)
            val qLower = q.lowercase(Locale.ROOT)
            val span = SpannableString(text)
            val bg = Ui.color(a, R.color.app_primary_container)
            val fg = Ui.color(a, R.color.app_on_primary_container)
            var idx = lower.indexOf(qLower)
            var count = 0
            while (idx >= 0 && count < 200) {
                span.setSpan(BackgroundColorSpan(bg), idx, idx + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(ForegroundColorSpan(fg), idx, idx + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                idx = lower.indexOf(qLower, idx + q.length)
                count++
            }
            return span
        }

        fun codeBlock(text: String): TextView {
            val display = if (text.isEmpty()) "—" else text
            return Ui.mono(a, highlightMono(display, keyword), 11.5f).apply {
                setTextIsSelectable(true)
                val p = Ui.dp(a, 10f)
                setPadding(p, p, p, p)
                background = Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 12f).toFloat())
            }
        }

        fun renderTab() {
            subControls.removeAllViews()
            bodyContainer.removeAllViews()

            when (activeTab) {
                "headers" -> {
                    val summarySb = StringBuilder()
                    summarySb.append("URL: ").append(CaptureFormat.fullUrl(detail)).append('\n')
                    summarySb.append("Protocol: ").append(detail.optString("protocol", "").uppercase(Locale.ROOT))
                    val st = detail.optInt("status", 0)
                    if (st > 0) summarySb.append(" · HTTP ").append(st)
                    summarySb.append(" · ").append(detail.optLong("duration_ms", 0L)).append(" ms\n")
                    summarySb.append("Traffic: ↑ ").append(Ui.bytes(detail.optLong("request_size", 0L)))
                        .append("  ↓ ").append(Ui.bytes(detail.optLong("response_size", 0L))).append('\n')
                    summarySb.append("Time: ").append(detail.optString("timestamp", ""))
                    if (row.appLabel.isNotEmpty()) {
                        summarySb.append("\nApp: ").append(row.appLabel)
                        if (!row.appPackage.isNullOrEmpty() && row.appPackage != row.appLabel) {
                            summarySb.append(" (").append(row.appPackage).append(')')
                        }
                    }
                    if (row.outbound.isNotEmpty()) {
                        summarySb.append("\nOutbound: ").append(row.outbound)
                    }
                    val matched = detail.optJSONArray("matched_rules")
                    if (matched != null && matched.length() > 0) {
                        val names = (0 until matched.length()).map { matched.optString(it) }
                        summarySb.append("\nRules: ").append(names.joinToString(", "))
                    }
                    val err = if (detail.isNull("error")) "" else detail.optString("error", "")
                    if (err.isNotEmpty()) {
                        summarySb.append("\nError: ").append(err)
                    }
                    bodyContainer.addView(codeBlock(summarySb.toString()), Ui.matchWidth())

                    val reqHeaders = CaptureFormat.formatHeaders(detail.optJSONArray("request_headers"), keyword)
                    bodyContainer.addView(Ui.label(a, a.getString(R.string.capture_req_headers)))
                    bodyContainer.addView(codeBlock(reqHeaders), Ui.matchWidth())

                    val resHeaders = CaptureFormat.formatHeaders(detail.optJSONArray("response_headers"), keyword)
                    bodyContainer.addView(Ui.label(a, a.getString(R.string.capture_res_headers)))
                    bodyContainer.addView(codeBlock(resHeaders), Ui.matchWidth())
                }

                "body" -> {
                    val sideSeg = Segmented(a).options(
                        arrayOf("res", "req"),
                        arrayOf(
                            a.getString(R.string.capture_body_response),
                            a.getString(R.string.capture_body_request)
                        )
                    ).listener(SegmentListener { v ->
                        if (v != null) {
                            bodySide = v
                            renderTab()
                        }
                    })
                    sideSeg.select(bodySide)
                    subControls.addView(sideSeg, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 6f))

                    val modeSeg = Segmented(a).options(
                        arrayOf("pretty", "raw", "hex"),
                        arrayOf("Pretty", "Raw", "Hex")
                    ).listener(SegmentListener { v ->
                        if (v != null) {
                            bodyMode = v
                            renderTab()
                        }
                    })
                    modeSeg.select(bodyMode)
                    subControls.addView(modeSeg, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 6f))

                    val isReq = bodySide == "req"
                    val bodyKey = if (isReq) "request_body" else "response_body"
                    val encKey = if (isReq) "request_body_encoding" else "response_body_encoding"
                    val rawBody = if (detail.isNull(bodyKey)) "" else detail.optString(bodyKey, "")
                    val enc = if (detail.isNull(encKey)) "none" else detail.optString(encKey, "none")
                    val truncated = detail.optBoolean(
                        if (isReq) "request_body_truncated" else "response_body_truncated",
                        false
                    )
                    val headers = detail.optJSONArray(if (isReq) "request_headers" else "response_headers")
                    val ct = CaptureFormat.headerValue(headers, "content-type")

                    val rendered = when (bodyMode) {
                        "hex" -> CaptureFormat.hexDump(CaptureFormat.decodeBodyBytes(rawBody, enc))
                        "raw" -> if (enc == "none" || rawBody.isEmpty()) "" else rawBody
                        else -> CaptureFormat.prettyBody(rawBody, enc, ct)
                    }

                    if (truncated) {
                        bodyContainer.addView(
                            Ui.text(a, a.getString(R.string.capture_body_truncated), 12f, R.color.app_warn),
                            Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 4f)
                        )
                    }
                    if (rendered.isNotEmpty()) {
                        val copyBtn = smallActionPill(a, a.getString(R.string.error_copy)).apply {
                            setOnClickListener { copyClipboard("body", rendered) }
                        }
                        bodyContainer.addView(copyBtn, Ui.margins(Ui.wrap(), a, 0f, 0f, 0f, 6f))
                    }
                    val emptyHint = if (!detail.optBoolean("mitm", false) &&
                        detail.optString("protocol").equals("tls", ignoreCase = true)
                    ) {
                        a.getString(R.string.capture_body_tls_encrypted_hint, cleanHost)
                    } else {
                        a.getString(R.string.capture_body_empty)
                    }
                    bodyContainer.addView(
                        codeBlock(rendered.ifEmpty { emptyHint }),
                        Ui.matchWidth()
                    )
                }

                "diff" -> {
                    val diff = detail.optJSONObject("rewrite_diff")
                    if (diff == null) {
                        bodyContainer.addView(
                            Ui.text(a, a.getString(R.string.capture_diff_none), 13.5f, R.color.app_on_surface_variant)
                                .apply { setPadding(0, Ui.dp(a, 12f), 0, Ui.dp(a, 12f)) },
                            Ui.matchWidth()
                        )
                        if (cleanHost.isNotEmpty()) {
                            val quickRuleBtn = Ui.button(
                                a,
                                a.getString(R.string.capture_diff_create_rule, cleanHost),
                                false
                            ).apply {
                                setOnClickListener {
                                    val escaped = cleanHost.replace(".", "\\.")
                                    openRulesDialog("^https?://$escaped/.*")
                                }
                            }
                            bodyContainer.addView(quickRuleBtn, Ui.matchWidth())
                        }
                    } else {
                        val urlBefore = diff.optString("url_before", "")
                        val urlAfter = diff.optString("url_after", "")
                        if (urlBefore.isNotEmpty() || urlAfter.isNotEmpty()) {
                            bodyContainer.addView(Ui.label(a, "URL Before → After"))
                            bodyContainer.addView(codeBlock("- $urlBefore\n+ $urlAfter"), Ui.matchWidth())
                        }
                        val hb = CaptureFormat.formatHeaders(diff.optJSONArray("headers_before"), keyword)
                        val ha = CaptureFormat.formatHeaders(diff.optJSONArray("headers_after"), keyword)
                        if (hb.isNotEmpty() || ha.isNotEmpty()) {
                            bodyContainer.addView(Ui.label(a, "Headers Before"))
                            bodyContainer.addView(codeBlock(hb), Ui.matchWidth())
                            bodyContainer.addView(Ui.label(a, "Headers After"))
                            bodyContainer.addView(codeBlock(ha), Ui.matchWidth())
                        }
                        val bb = diff.optString("body_before", "")
                        val ba = diff.optString("body_after", "")
                        if (bb.isNotEmpty() || ba.isNotEmpty()) {
                            bodyContainer.addView(Ui.label(a, "Body Before"))
                            bodyContainer.addView(codeBlock(bb), Ui.matchWidth())
                            bodyContainer.addView(Ui.label(a, "Body After"))
                            bodyContainer.addView(codeBlock(ba), Ui.matchWidth())
                        }
                    }
                }

                "frames" -> {
                    if (framesList.isEmpty()) {
                        bodyContainer.addView(
                            Ui.text(a, a.getString(R.string.capture_frames_empty), 13.5f, R.color.app_on_surface_variant)
                                .apply { setPadding(0, Ui.dp(a, 16f), 0, Ui.dp(a, 16f)) },
                            Ui.matchWidth()
                        )
                    } else {
                        val baseTs = framesList.first().optLong("timestamp_ms", 0L)
                        for (frame in framesList) {
                            val seq = frame.optInt("seq", 0)
                            val dir = frame.optString("direction", "c2s")
                            val ts = frame.optLong("timestamp_ms", baseTs)
                            val deltaMs = (ts - baseTs).coerceAtLeast(0L)
                            val tag = frame.optString("protocol_tag", "tcp").uppercase(Locale.ROOT)
                            val opcode = frame.optString("opcode", "")
                            val len = frame.optInt("length", 0)
                            val summary = frame.optString("summary", "")
                            val preview = frame.optString("text_preview", "")

                            if (keyword.isNotEmpty()) {
                                val hay = "$tag $opcode $summary $preview".lowercase(Locale.ROOT)
                                if (!hay.contains(keyword.lowercase(Locale.ROOT))) continue
                            }

                            val card = Ui.vertical(a).apply {
                                val p = Ui.dp(a, 10f)
                                setPadding(p, Ui.dp(a, 8f), p, Ui.dp(a, 8f))
                                background = Ui.rounded(
                                    Ui.color(a, R.color.app_surface_variant),
                                    Ui.dp(a, 12f).toFloat()
                                )
                                Ui.clickable(this, 12f)
                                setOnClickListener { showSingleFrameDialog(frame) }
                            }
                            val header = Ui.horizontal(a)
                            val isUpload = dir == "c2s"
                            val dirBadge = Ui.chip(
                                a,
                                if (isUpload) "↑ C→S" else "↓ S→C",
                                Ui.color(a, R.color.app_on_primary),
                                Ui.color(a, if (isUpload) R.color.app_upload else R.color.app_download)
                            )
                            header.addView(dirBadge)

                            val metaStr = buildString {
                                append("  #").append(seq)
                                append(" · ").append(tag)
                                if (opcode.isNotEmpty()) append('/').append(opcode)
                                append(" · ").append(Ui.bytes(len.toLong()))
                            }
                            header.addView(
                                Ui.single(Ui.text(a, metaStr, 12f, R.color.app_on_surface)).apply {
                                    typeface = Typeface.DEFAULT_BOLD
                                },
                                Ui.weight(1f)
                            )
                            header.addView(Ui.text(a, "+${deltaMs}ms", 11f, R.color.app_on_surface_variant))
                            card.addView(header, Ui.matchWidth())

                            val line2 = preview.ifEmpty { summary }
                            if (line2.isNotEmpty()) {
                                card.addView(
                                    Ui.single(Ui.mono(a, highlightMono(line2, keyword), 11f)).apply {
                                        setTextColor(Ui.color(a, R.color.app_on_surface_variant))
                                    },
                                    Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f)
                                )
                            }
                            bodyContainer.addView(card, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 6f))
                        }

                        if (framesList.size < totalFrames) {
                            val moreBtn = Ui.button(
                                a,
                                a.getString(R.string.capture_frames_load_more, framesList.size, totalFrames),
                                false
                            ).apply {
                                setOnClickListener {
                                    val api = a.api()
                                    val offset = framesList.size
                                    a.async<JSONObject>(
                                        Work {
                                            api.json("/capture/requests/${row.id}/frames?offset=$offset&limit=200")
                                        },
                                        Done { page ->
                                            val arr = page.optJSONArray("frames")
                                            if (arr != null) {
                                                for (i in 0 until arr.length()) {
                                                    arr.optJSONObject(i)?.let { framesList.add(it) }
                                                }
                                            }
                                            totalFrames = page.optInt("total", totalFrames)
                                            renderTab()
                                        },
                                        Done { e -> a.showErrorOrToast(MainActivity.message(e)) }
                                    )
                                }
                            }
                            bodyContainer.addView(moreBtn, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
                        }
                    }
                }
            }
        }

        tabSeg.listener(SegmentListener { v ->
            if (v != null) {
                activeTab = v
                renderTab()
            }
        })
        findBar.listener(QueryListener { q ->
            keyword = q
            renderTab()
        })

        renderTab()

        val titleStr = buildString {
            if (row.method.isNotEmpty()) append(row.method).append(' ')
            append(row.host.ifEmpty { "#${row.id}" })
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle(titleStr)
            .setView(root)
            .setNegativeButton(R.string.error_close, null)
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun showSingleFrameDialog(frame: JSONObject) {
        val a = activity
        val seq = frame.optInt("seq", 0)
        val dir = if (frame.optString("direction") == "c2s") "↑ Client → Server" else "↓ Server → Client"
        val len = frame.optInt("length", 0)
        val b64 = frame.optString("payload_base64", "")
        val bytes = if (b64.isNotEmpty()) {
            try {
                Base64.getDecoder().decode(b64)
            } catch (_: Exception) {
                ByteArray(0)
            }
        } else {
            ByteArray(0)
        }
        val preview = frame.optString("text_preview", "")
        val hex = CaptureFormat.hexDump(bytes, 16384)

        val sb = StringBuilder()
        sb.append(dir).append(" · ").append(len).append(" B\n")
        val summary = frame.optString("summary", "")
        if (summary.isNotEmpty()) sb.append(summary).append('\n')
        if (preview.isNotEmpty()) {
            sb.append("\n[UTF-8 Preview]\n").append(preview).append('\n')
        }
        if (hex.isNotEmpty()) {
            sb.append("\n[Hex + ASCII]\n").append(hex)
        }

        val tv = Ui.mono(a, sb.toString(), 11f).apply {
            setTextIsSelectable(true)
            val p = Ui.dp(a, 18f)
            setPadding(p, Ui.dp(a, 10f), p, Ui.dp(a, 10f))
        }
        val scroll = ScrollView(a).apply { addView(tv) }
        val dialog = AlertDialog.Builder(a)
            .setTitle("Frame #$seq")
            .setView(scroll)
            .setNeutralButton(R.string.error_copy) { _, _ -> copyClipboard("frame", sb.toString()) }
            .setNegativeButton(R.string.error_close, null)
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    private fun multilineInput(context: Context, hint: String, initial: String, minLines: Int): EditText {
        return EditText(context).apply {
            this.hint = hint
            setText(initial)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Ui.color(context, R.color.app_on_surface))
            setHintTextColor(Ui.color(context, R.color.app_on_surface_variant))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            this.minLines = minLines
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            val h = Ui.dp(context, 12f)
            val v = Ui.dp(context, 8f)
            setPadding(h, v, h, v)
            background = Ui.rounded(Ui.color(context, R.color.app_surface_variant), Ui.dp(context, 12f).toFloat())
        }
    }

    private fun copyClipboard(label: String, text: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager?
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        activity.toast(activity.getString(R.string.error_copied))
    }

    // =========================================================================
    // ListView Row Adapter
    // =========================================================================

    private class Holder {
        var methodBadge: TextView? = null
        var statusBadge: TextView? = null
        var mitmBadge: TextView? = null
        var rwBadge: TextView? = null
        var duration: TextView? = null
        var urlLine: TextView? = null
        var appIcon: ImageView? = null
        var metaLine: TextView? = null
        var sizeLine: TextView? = null
    }

    private inner class CaptureAdapter : BaseAdapter() {
        override fun getCount(): Int = visibleRows.size
        override fun getItem(position: Int): Any = visibleRows[position]
        override fun getItemId(position: Int): Long = visibleRows[position].id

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
                val pad = Ui.dp(a, 12f)
                card.setPadding(Ui.dp(a, 14f), pad, Ui.dp(a, 14f), pad)
                card.background = Ui.surface(a)

                // Row 1: Method/Proto badge + Status badge + MITM + RW + Spacer + Latency
                val row1 = Ui.horizontal(a)
                holder.methodBadge = Ui.chip(a, "", 0, 0)
                row1.addView(holder.methodBadge)

                holder.statusBadge = Ui.chip(a, "", 0, 0)
                row1.addView(holder.statusBadge, Ui.margins(Ui.wrap(), a, 6f, 0f, 0f, 0f))

                holder.mitmBadge = Ui.chip(
                    a,
                    "MITM",
                    Ui.color(a, R.color.app_on_primary_container),
                    Ui.color(a, R.color.app_primary_container)
                )
                row1.addView(holder.mitmBadge, Ui.margins(Ui.wrap(), a, 6f, 0f, 0f, 0f))

                holder.rwBadge = Ui.chip(
                    a,
                    "RW",
                    Ui.color(a, R.color.app_on_primary),
                    Ui.color(a, R.color.app_warn)
                )
                row1.addView(holder.rwBadge, Ui.margins(Ui.wrap(), a, 6f, 0f, 0f, 0f))

                row1.addView(View(a), Ui.weight(1f))

                holder.duration = Ui.single(Ui.text(a, "", 11.5f, R.color.app_on_surface_variant)).apply {
                    typeface = Typeface.DEFAULT_BOLD
                }
                row1.addView(holder.duration)
                card.addView(row1, Ui.matchWidth())

                // Row 2: URL / Host
                holder.urlLine = Ui.single(Ui.text(a, "", 13.5f, R.color.app_on_surface)).apply {
                    typeface = Typeface.DEFAULT_BOLD
                }
                card.addView(holder.urlLine, Ui.margins(Ui.matchWidth(), a, 0f, 5f, 0f, 4f))

                // Row 3: App icon + Host/App/Outbound + ↑req / ↓res sizes
                val row3 = Ui.horizontal(a)
                holder.appIcon = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                row3.addView(
                    holder.appIcon,
                    Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 16f), Ui.dp(a, 16f)), a, 0f, 0f, 6f, 0f)
                )
                holder.metaLine = Ui.single(Ui.text(a, "", 11.5f, R.color.app_on_surface_variant))
                row3.addView(holder.metaLine, Ui.weight(1f))

                holder.sizeLine = Ui.single(Ui.text(a, "", 11.5f, R.color.app_on_surface_variant))
                row3.addView(holder.sizeLine, Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
                card.addView(row3, Ui.matchWidth())

                outer.addView(card, Ui.matchWidth())
                outer.tag = holder
                view = outer
            } else {
                view = convertView
                holder = view.tag as Holder
            }

            val r = visibleRows[position]
            val methodLabel = r.method.ifEmpty { r.protocol.uppercase(Locale.ROOT) }
            val (mFg, mBg) = methodColors(a, methodLabel)
            styleChip(a, holder.methodBadge!!, methodLabel, mFg, mBg)

            if (r.status > 0 || r.error.isNotEmpty()) {
                holder.statusBadge!!.visibility = View.VISIBLE
                val statusLabel = if (r.status > 0) r.status.toString() else "ERR"
                val (sFg, sBg) = statusColors(a, r.status, r.error.isNotEmpty())
                styleChip(a, holder.statusBadge!!, statusLabel, sFg, sBg)
            } else if (r.frameCount > 0) {
                holder.statusBadge!!.visibility = View.VISIBLE
                styleChip(
                    a,
                    holder.statusBadge!!,
                    "${r.frameCount}F",
                    Ui.color(a, R.color.app_on_surface_variant),
                    Ui.color(a, R.color.app_surface_variant)
                )
            } else {
                holder.statusBadge!!.visibility = View.GONE
            }

            holder.mitmBadge!!.visibility = if (r.mitm) View.VISIBLE else View.GONE
            holder.rwBadge!!.visibility = if (r.rewritten) View.VISIBLE else View.GONE

            holder.duration!!.text = "${r.durationMs} ms"
            holder.duration!!.setTextColor(Ui.latencyColor(a, r.durationMs.toInt().coerceAtLeast(1)))

            val displayTarget = when {
                r.url.contains("://") -> r.url.substringAfter("://")
                r.url.isNotEmpty() && r.host.isNotEmpty() ->
                    "${r.host}${if (r.url.startsWith("/")) r.url else "/${r.url}"}"
                r.host.isNotEmpty() -> r.host
                else -> r.url.ifEmpty { "#${r.id}" }
            }
            holder.urlLine!!.text = displayTarget

            val iconView = holder.appIcon!!
            if (r.appLabel.isNotEmpty()) {
                iconView.visibility = View.VISIBLE
                AppLabels.bindIcon(a, iconView, r.appPackage, R.drawable.ic_apps, R.color.app_on_surface_variant)
            } else {
                val brand = Brands.icon(r.host)
                if (brand != 0) {
                    iconView.visibility = View.VISIBLE
                    iconView.tag = null
                    iconView.setImageResource(brand)
                    iconView.imageTintList = ColorStateList.valueOf(Ui.color(a, R.color.app_primary))
                } else {
                    iconView.visibility = View.GONE
                }
            }

            val metaParts = ArrayList<String>(3)
            metaParts.add(r.protocol.uppercase(Locale.ROOT))
            if (r.appLabel.isNotEmpty()) metaParts.add(r.appLabel)
            if (r.outbound.isNotEmpty()) metaParts.add(r.outbound)
            val shortTime = extractShortTime(r.timestamp)
            if (shortTime.isNotEmpty()) metaParts.add(shortTime)
            holder.metaLine!!.text = metaParts.joinToString(" · ")

            holder.sizeLine!!.text = "↑ ${Ui.bytes(r.requestSize)}  ↓ ${Ui.bytes(r.responseSize)}"
            return view
        }

        private fun styleChip(context: Context, tv: TextView, text: String, fg: Int, bg: Int) {
            tv.text = text
            tv.setTextColor(fg)
            tv.background = Ui.rounded(bg, Ui.dp(context, 8f).toFloat())
        }

        private fun methodColors(context: Context, method: String): Pair<Int, Int> {
            return when (method.uppercase(Locale.ROOT)) {
                "GET" -> Ui.color(context, R.color.app_on_primary_container) to
                    Ui.color(context, R.color.app_primary_container)
                "POST" -> 0xFFFFFFFF.toInt() to Ui.color(context, R.color.app_good)
                "PUT", "PATCH" -> 0xFFFFFFFF.toInt() to Ui.color(context, R.color.app_warn)
                "DELETE" -> 0xFFFFFFFF.toInt() to Ui.color(context, R.color.app_bad)
                else -> Ui.color(context, R.color.app_on_surface_variant) to
                    Ui.color(context, R.color.app_surface_variant)
            }
        }

        private fun statusColors(context: Context, status: Int, hasErr: Boolean): Pair<Int, Int> {
            return when {
                hasErr || status >= 500 -> 0xFFFFFFFF.toInt() to Ui.color(context, R.color.app_bad)
                status >= 400 -> 0xFFFFFFFF.toInt() to Ui.color(context, R.color.app_warn)
                status in 200..299 -> 0xFFFFFFFF.toInt() to Ui.color(context, R.color.app_good)
                status in 300..399 -> Ui.color(context, R.color.app_on_primary_container) to
                    Ui.color(context, R.color.app_primary_container)
                else -> Ui.color(context, R.color.app_on_surface_variant) to
                    Ui.color(context, R.color.app_surface_variant)
            }
        }

        private fun extractShortTime(rfc3339: String): String {
            val t = rfc3339.indexOf('T')
            if (t < 0 || rfc3339.length < t + 9) return ""
            return rfc3339.substring(t + 1, t + 9)
        }
    }
}
