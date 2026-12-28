package dev.calibox.android.app

import android.content.res.ColorStateList
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.AccessibilityDelegate
import android.view.View.OnLongClickListener
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.animation.OvershootInterpolator
import android.widget.*
import dev.calibox.android.GeoDownload
import dev.calibox.android.Lang
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.VpnCoreService
import dev.calibox.android.app.Controller.LineHandler
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import dev.calibox.android.app.Ui.StatusLine
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import kotlin.Array
import kotlin.Exception
import kotlin.Int
import kotlin.Throws
import kotlin.arrayOf
import kotlin.arrayOfNulls
import kotlin.toString

/** Service control, live traffic and the two switches people flip most: TUN and mode.  */
internal class HomePage(activity: MainActivity) : Page(activity) {
    private var serviceCard: LinearLayout? = null
    private var legacyOverview: LinearLayout? = null
    private var hero: HomeHeroCard? = null
    private var lastActiveState: Boolean? = null
    private val uptimeTick = object : Runnable {
        override fun run() {
            if (!activity.isActive(this@HomePage) || !homeIpEnabled()) return
            hero?.tickUptime()
            activity.main.postDelayed(this, 1000)
        }
    }
    private fun homeIpEnabled(): Boolean = Prefs.get(activity).getBoolean(Prefs.HOME_IP_CARD, true)
    private var statusDot: PulseDot? = null
    private var statusText: TextView? = null
    private var statusDetail: TextView? = null
    private var fab: FrameLayout? = null
    private var fabIcon: ImageView? = null
    private var canStart = false
    private var canStop = false
    private var fabShown = 0
    private var lastFabIcon = 0
    private var canRestart = false
    private var setupButton: TextView? = null
    private var downRate: TextView? = null
    private var upRate: TextView? = null
    private var downTotal: TextView? = null
    private var upTotal: TextView? = null
    private var connections: TextView? = null
    private var memory: TextView? = null
    private var chart: TrafficChart? = null
    private var tunSwitch: Switch? = null
    private var modes: Segmented? = null
    private var coreKernel: StatusLine? = null
    private var coreController: StatusLine? = null
    private var coreError: TextView? = null
    private var coreWarnings: StatusLine? = null

    private var traffic: Closeable? = null
    private var memoryStream: Closeable? = null
    private var binding = false
    private var busy = false

    // The kernel process can be up before its API listens; live traffic proves it is reachable.
    private var coreLoaded = false
    private var coreLoading = false
    private var statusGeneration = 0
    private var lastStatus: Deployer.Status? = null
    private val connectionPoll = Runnable { this.pollConnections() }
    private val restartStreamsTask = Runnable { this.restartStreams() }

    override fun title(): String? {
        return activity.getString(R.string.app_name)
    }

    override fun navTitle(): String? {
        return activity.getString(R.string.nav_home)
    }

    override fun icon(): Int {
        return R.drawable.ic_nav_home
    }

    private var coreButtons: LinearLayout? = null
    private var coreStart: TextView? = null
    private var coreStop: TextView? = null
    private var coreRestart: TextView? = null

    /** Root mode: TUN as the running core last reported it.  */
    private var tunOn = false
    private var connectionsStatsEnabled = true

    override fun build(): View {
        val a = activity
        val column = Ui.vertical(a)

        val service = Ui.card(a)
        serviceCard = service
        service.setBackground(
            Ui.rounded(
                Ui.color(a, R.color.app_surface_variant),
                Ui.dp(a, Ui.CARD_RADIUS).toFloat()
            )
        )
        val overview = Ui.horizontal(a)
        val status = Ui.vertical(a)
        val statusRow = Ui.horizontal(a)
        statusDot = PulseDot(a)
        statusDot!!.set(Ui.color(a, R.color.app_on_surface_variant), false)
        val dotSize = Ui.dp(a, 28f)
        val dotParams = LinearLayout.LayoutParams(dotSize, dotSize)
        dotParams.rightMargin = Ui.dp(a, 8f)
        dotParams.leftMargin = -Ui.dp(a, 6f)
        statusRow.addView(statusDot, dotParams)
        statusText = Ui.title(a, a.getString(R.string.home_checking))
        statusText!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        statusRow.addView(statusText, Ui.weight(1f))
        status.addView(statusRow)
        statusDetail = Ui.text(a, "", 13f, R.color.app_on_surface_variant)
        statusDetail!!.setPadding(0, Ui.dp(a, 2f), 0, 0)
        status.addView(statusDetail)
        overview.addView(status, Ui.weight(1f))
        val mascot = ImageView(a)
        mascot.setImageResource(R.mipmap.ic_launcher)
        val artwork = ColorMatrix()
        artwork.setSaturation(0.65f)
        mascot.setColorFilter(ColorMatrixColorFilter(artwork))
        mascot.setBackground(Ui.rounded(Ui.color(a, R.color.app_surface_variant), Ui.dp(a, 22f).toFloat()))
        mascot.setClipToOutline(true)
        mascot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        val mascotSize = Ui.dp(a, 76f)
        overview.addView(
            mascot, Ui.margins(
                LinearLayout.LayoutParams(mascotSize, mascotSize),
                a, 10f, 0f, 0f, 0f
            )
        )
        legacyOverview = overview
        hero = HomeHeroCard(a)
        service.addView(hero!!.view, Ui.matchWidth())
        service.addView(overview, Ui.matchWidth())
        applyCardStyle()
        // Start, stop and (long press) restart are the round button floating at the bottom.
        buildFab()
        setupButton = Ui.button(a, a.getString(R.string.home_go_install), true)
        setupButton!!.setOnClickListener(View.OnClickListener { v: View? ->
            if (lastStatus != null && !lastStatus!!.vpn && !lastStatus!!.root) refreshStatus()
            else if (lastStatus != null && !lastStatus!!.profile && (lastStatus!!.vpn || lastStatus!!.daemonInstalled())) {
                activity.openDashboard(DashboardPage.Companion.PROFILE)
                activity.dashboard!!.profile.chooseSource(null, null)
            }
            else activity.openSettings()
        })
        setupButton!!.setVisibility(View.GONE)
        service.addView(setupButton, Ui.margins(Ui.matchWidth(), a, 0f, 16f, 0f, 0f))
        // Root mode: the round button switches TUN, these run the daemon itself.
        coreStart = Ui.button(a, a.getString(R.string.home_start), false)
        coreStop = Ui.button(a, a.getString(R.string.home_stop), false)
        coreRestart = Ui.button(a, a.getString(R.string.home_restart), false)
        coreStart!!.setOnClickListener { serviceAction(0) }
        coreStop!!.setOnClickListener { serviceAction(1) }
        coreRestart!!.setOnClickListener { serviceAction(2) }
        // Folded by default: the round button (TUN) is all most people need.
        val section = Ui.vertical(a)
        section.addView(Ui.text(a, a.getString(R.string.home_core_controls), 14f, R.color.app_on_surface_variant))
        section.addView(Ui.buttonRow(a, coreStart, coreStop, coreRestart), Ui.matchWidth())
        coreButtons = Ui.collapsible(a, section, "home-core", false)
        coreButtons!!.setPadding(0, 0, 0, 0)
        coreButtons!!.setVisibility(View.GONE)
        service.addView(coreButtons, Ui.margins(Ui.matchWidth(), a, 0f, 12f, 0f, 0f))
        column.addView(service, Ui.cardParams(a))

        val trafficCard = Ui.card(a)
        trafficCard.addView(
            Ui.cardTitle(a, R.drawable.ic_speed, a.getString(R.string.home_traffic)),
            Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 10f)
        )
        val rates = Ui.horizontal(a)
        downRate = rateText(R.color.app_download)
        upRate = rateText(R.color.app_upload)
        downTotal = totalText()
        upTotal = totalText()
        rates.addView(
            rateBlock(
                R.drawable.ic_download, R.color.app_download,
                a.getString(R.string.home_download), downRate, downTotal
            ), Ui.weight(1f)
        )
        rates.addView(
            rateBlock(
                R.drawable.ic_upload, R.color.app_upload,
                a.getString(R.string.home_upload), upRate, upTotal
            ), Ui.weight(1f).also { it.leftMargin = Ui.dp(a, 10f) }
        )
        trafficCard.addView(rates)
        chart = TrafficChart(a)
        trafficCard.addView(
            chart, Ui.margins(
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(a, 132f)
                ), a, 0f, 12f, 0f, 0f
            )
        )
        Ui.clickable(trafficCard, Ui.CARD_RADIUS)
        Ui.press(trafficCard).setOnClickListener {
            activity.openDashboard(DashboardPage.STATS)
        }
        column.addView(trafficCard, Ui.cardParams(a))

        // FlClash-style tiles: two rows of two, each a tinted block with a big figure.
        val statsCard = Ui.vertical(a)
        val bottom = Ui.horizontal(a)
        connections = statText(bottom, R.drawable.ic_nav_connections, a.getString(R.string.home_connections), true)
        memory = statText(bottom, R.drawable.ic_memory, a.getString(R.string.home_memory), false)
        val connectionsTile = connections!!.getParent() as View
        Ui.clickable(connectionsTile, 20f)
        Ui.press(connectionsTile)!!
            .setOnClickListener(View.OnClickListener { v: View? -> activity.openDashboard(DashboardPage.Companion.CONNECTIONS) })
        statsCard.addView(bottom, Ui.matchWidth())
        column.addView(statsCard, Ui.cardParams(a))
        column.addView(stunCard(), Ui.cardParams(a))

        val control = Ui.card(a)
        control.addView(Ui.cardTitle(a, R.drawable.ic_nav_proxies, a.getString(R.string.home_proxy)))
        tunSwitch = Ui.switchRow(a, a.getString(R.string.home_tun_mode))
        tunSwitch!!.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { v: CompoundButton?, checked: Boolean ->
            if (!binding) setTun(checked)
        })
        control.addView(tunSwitch, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 0f))
        control.addView(Ui.label(a, a.getString(R.string.home_outbound_mode)))
        val defaultModes = arrayOf<String?>("rule", "global", "direct")
        modes = Segmented(a).options(defaultModes, modeLabels(defaultModes))
            .listener(SegmentListener { mode: String? -> this.setMode(mode) })
        control.addView(modes, Ui.matchWidth())
        column.addView(control, column.indexOfChild(service) + 1, Ui.cardParams(a))

        val core = Ui.card(a)
        core.addView(Ui.cardTitle(a, R.drawable.ic_memory, a.getString(R.string.home_core)))
        // One icon per fact: the kernel's state, then the controller it is reached through.
        coreKernel = StatusLine(a, 14f).set(
            R.drawable.ic_hourglass,
            R.color.app_on_surface_variant, a.getString(R.string.checking)
        )
        core.addView(coreKernel, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        coreController = StatusLine(a, 13f)
        coreController!!.setVisibility(View.GONE)
        core.addView(coreController, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        coreError = Ui.text(a, "", 12f, R.color.app_error)
        coreError!!.setPadding(Ui.dp(a, 26f), Ui.dp(a, 4f), 0, 0)
        coreError!!.setVisibility(View.GONE)
        core.addView(coreError)
        coreWarnings = StatusLine(a, 13f)
        coreWarnings!!.setVisibility(View.GONE)
        coreWarnings!!.setMinimumHeight(Ui.dp(a, 40f))
        Ui.clickable(checkNotNull(coreWarnings), 8f)
        coreWarnings!!.setOnClickListener { showWarnings() }
        core.addView(coreWarnings, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
        column.addView(core, Ui.cardParams(a))
        return scroll(column)
    }

    /** Known modes get a translated label; anything else the core lists shows as is.  */
    private fun modeLabels(values: Array<String?>): Array<String?> {
        val labels = arrayOfNulls<String>(values.size)
        for (i in values.indices) {
            when (values[i]!!.lowercase()) {
                "rule" -> labels[i] = activity.getString(R.string.mode_rule)
                "global" -> labels[i] = activity.getString(R.string.mode_global)
                "direct" -> labels[i] = activity.getString(R.string.mode_direct)
                else -> labels[i] = values[i]
            }
        }
        return labels
    }

    private fun rateText(color: Int): TextView {
        val view = Ui.single(Ui.text(activity, "—", 26f, color))
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        view.setFontFeatureSettings("tnum")
        view.setLetterSpacing(-0.02f)
        return view
    }

    /** An arrow in the series colour says download or upload, so no word is needed.  */
    /** Totals sit under the live rates rather than in tiles of their own. */
    private fun totalText(): TextView {
        val view = Ui.single(Ui.text(activity, "—", 13f, R.color.app_on_surface_variant))
        view.setFontFeatureSettings("tnum")
        return view
    }

    private fun rateBlock(icon: Int, color: Int, name: String?, value: TextView?, total: TextView?): View {
        val a = activity
        val block = Ui.vertical(a)
        val pad = Ui.dp(a, 14f)
        block.setPadding(pad, Ui.dp(a, 12f), pad, Ui.dp(a, 12f))
        block.setBackground(Ui.rounded(tint(Ui.color(a, color)), Ui.dp(a, 20f).toFloat()))
        val head = Ui.horizontal(a)
        head.setGravity(Gravity.CENTER_VERTICAL)
        val arrow = Ui.icon(a, icon, color, 16f)
        arrow.setContentDescription(name)
        head.addView(arrow, Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 16f), Ui.dp(a, 16f)), a, 0f, 0f, 6f, 0f))
        head.addView(Ui.single(Ui.text(a, name, 12f, R.color.app_on_surface_variant)), Ui.weight(1f))
        block.addView(head, Ui.matchWidth())
        block.addView(value, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 0f))
        val totalRow = Ui.horizontal(a)
        totalRow.addView(Ui.text(a, a.getString(R.string.home_total) + " ", 12f, R.color.app_on_surface_variant))
        totalRow.addView(total, Ui.weight(1f))
        block.addView(totalRow, Ui.margins(Ui.matchWidth(), a, 0f, 2f, 0f, 0f))
        return block
    }

    /** Folded: whether UDP gets out matters to games and calls. */
    private fun stunCard(): View {
        val a = activity
        val card = Ui.card(a)
        card.addView(Ui.cardTitle(a, R.drawable.ic_latency_test, a.getString(R.string.home_stun)))
        val rows = Stun.SERVERS.map { StunRow(it) }
        for (row in rows) card.addView(row.view, Ui.margins(Ui.matchWidth(), a, 0f, 12f, 0f, 0f))
        val run = Ui.button(a, a.getString(R.string.home_stun_run), true)
        run.setOnClickListener {
            Ui.setEnabled(run, false)
            run.setText(R.string.home_stun_running)
            for (row in rows) row.testing()
            a.async<List<Stun.Result>>(Work {
                Stun.probeAll(Stun.SERVERS).also { results ->
                    val countries = try {
                        GeoIp.countries(a, results.mapNotNull { it.mapped?.address })
                    } catch (e: RuntimeException) {
                        emptyMap()
                    }
                    for (result in results) result.country = result.mapped?.let { countries[it.address] }
                }
            }, Done { results: List<Stun.Result> ->
                Ui.setEnabled(run, true)
                run.setText(R.string.home_stun_run)
                results.forEachIndexed { i, result -> rows[i].show(result) }
            }, Done { e: Exception ->
                Ui.setEnabled(run, true)
                run.setText(R.string.home_stun_run)
                a.toast(MainActivity.message(e))
            })
        }
        card.addView(run, Ui.margins(Ui.matchWidth(), a, 0f, 16f, 0f, 0f))
        return Ui.collapsible(a, card, "home-stun", false)
    }

    private fun tint(color: Int): Int = (color and 0x00FFFFFF) or 0x24000000

    /** One server: a logo or initial, where it is and what it saw, and the round trip as a pill. */
    private inner class StunRow(private val server: Stun.Server) {
        val view: LinearLayout = Ui.horizontal(activity)
        private val address: TextView
        private val pill: TextView

        init {
            val a = activity
            view.setGravity(Gravity.CENTER_VERTICAL)
            val brand = Brands.icon(server.name)
            val badge: View
            if (brand != 0) {
                badge = Ui.icon(a, brand, R.color.app_on_primary_container, 36f)
                val inset = Ui.dp(a, 8f)
                badge.setPadding(inset, inset, inset, inset)
            } else {
                badge = Ui.text(a, server.name.substring(0, 1), 15f, R.color.app_on_primary_container)
                badge.setGravity(Gravity.CENTER)
                badge.setTypeface(Typeface.DEFAULT_BOLD)
            }
            badge.setBackground(Ui.rounded(Ui.color(a, R.color.app_primary_container), Ui.dp(a, 12f).toFloat()))
            view.addView(
                badge, Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 36f), Ui.dp(a, 36f)), a, 0f, 0f, 12f, 0f)
            )
            val text = Ui.vertical(a)
            text.addView(Ui.single(Ui.text(a, server.name, 14f, R.color.app_on_surface)))
            address = Ui.single(Ui.text(a, server.host, 12f, R.color.app_on_surface_variant))
            address.setFontFeatureSettings("tnum")
            text.addView(address)
            view.addView(text, Ui.weight(1f))
            pill = Ui.single(Ui.text(a, "", 12f, R.color.app_on_surface_variant))
            pill.setTypeface(Typeface.DEFAULT_BOLD)
            pill.setFontFeatureSettings("tnum")
            pill.setPadding(Ui.dp(a, 10f), Ui.dp(a, 4f), Ui.dp(a, 10f), Ui.dp(a, 4f))
            view.addView(pill)
            setPill("—", R.color.app_on_surface_variant)
            Ui.clickable(view, 12f)
            view.setOnClickListener { hero?.selectStun(server.name) }
        }

        private fun setPill(value: String, colorRes: Int) {
            val color = Ui.color(activity, colorRes)
            pill.setText(value)
            pill.setTextColor(color)
            pill.setBackground(Ui.rounded(tint(color), Ui.dp(activity, 12f).toFloat()))
        }

        fun testing() {
            address.setText(server.host)
            setPill("…", R.color.app_on_surface_variant)
        }

        fun show(result: Stun.Result) {
            val mapped = result.mapped
            if (mapped == null) {
                address.setText(result.error ?: server.host)
                setPill(activity.getString(R.string.home_stun_timeout), R.color.app_error)
                return
            }
            val country = result.country
            address.setText(
                mapped.address.hostAddress
                    + if (country != null) "  " + GeoIp.flag(country) + " " + country else ""
            )
            val color = if (result.millis < 150) R.color.app_good else if (result.millis < 400) R.color.app_warn else R.color.app_bad
            setPill(activity.getString(R.string.home_stun_ms, result.millis), color)
        }
    }

    private fun statText(row: LinearLayout, icon: Int, name: String?, first: Boolean): TextView {
        val block = Ui.vertical(activity)
        block.setGravity(Gravity.START)
        val pad = Ui.dp(activity, 18f)
        block.setPadding(pad, Ui.dp(activity, 16f), pad, Ui.dp(activity, 16f))
        block.setBackground(Ui.surface(activity))
        val label = Ui.horizontal(activity)
        label.addView(
            Ui.icon(activity, icon, R.color.app_on_surface_variant, 16f),
            Ui.margins(
                LinearLayout.LayoutParams(Ui.dp(activity, 16f), Ui.dp(activity, 16f)),
                activity, 0f, 0f, 6f, 0f
            )
        )
        label.addView(Ui.single(Ui.text(activity, name, 12f, R.color.app_on_surface_variant)), Ui.weight(1f))
        block.addView(label, Ui.matchWidth())
        val value = Ui.single(Ui.text(activity, "—", 20f, R.color.app_on_surface))
        value.setTypeface(Typeface.DEFAULT_BOLD)
        value.setFontFeatureSettings("tnum")
        value.setPadding(0, Ui.dp(activity, 4f), 0, 0)
        block.addView(value)
        val params = Ui.weight(1f)
        if (!first) params.leftMargin = Ui.dp(activity, 12f)
        row.addView(block, params)
        return value
    }

    /** Sets a figure, with a quick lift when the value actually changes.  */
    private fun figure(view: TextView?, value: String) {
        val next = Ui.figure(activity, value)
        if (next.toString().contentEquals(view!!.getText())) return
        view.setText(next)
    }

    override fun addActions(bar: LinearLayout) {
        val web = Ui.iconButton(
            activity, R.drawable.ic_web,
            activity.getString(R.string.web_panel)
        )
        web.setOnClickListener(View.OnClickListener { v: View? -> activity.openWebPanel() })
        bar.addView(web)
        val refresh = Ui.iconButton(
            activity, R.drawable.ic_refresh,
            activity.getString(R.string.refresh)
        )
        refresh.setOnClickListener(View.OnClickListener { v: View? ->
            activity.refreshEndpoint(null)
            refreshStatus()
            loadCore()
            if (homeIpEnabled()) hero?.probeIp(true)
        })
        bar.addView(refresh)
    }

    override fun onShow() {
        refreshStatus()
        loadCore()
        startStreams()
        activity.main.post(connectionPoll)
        applyCardStyle()
        activity.main.removeCallbacks(uptimeTick)
        if (homeIpEnabled()) {
            activity.main.post(uptimeTick)
            hero?.probeIfStale(30_000L)
        }
    }

    fun onProxyNodeChanged() {
        if (!homeIpEnabled()) return
        hero?.probeIp(true)
    }

    override fun onHide() {
        stopStreams()
        activity.main.removeCallbacks(connectionPoll)
        activity.main.removeCallbacks(uptimeTick)
    }

    override fun onEndpointChanged() {
        if (!activity.isActive(this)) return
        if (!busy) refreshStatus()
        stopStreams()
        startStreams()
        loadCore()
        if (homeIpEnabled()) hero?.probeIp(true)
    }

    private fun startStreams() {
        val api = activity.api()
        chart!!.clear()
        traffic = api.stream("/traffic", 10000, LineHandler { line: String? ->
            try {
                val value = JSONObject(line)
                activity.main.post(Runnable { showTraffic(value) })
            } catch (ignored: Exception) {
            }
        }, Runnable {
            activity.main.post(Runnable {
                clearTraffic()
                activity.main.removeCallbacks(restartStreamsTask)
                activity.main.postDelayed(restartStreamsTask, 3000)
            })
        })
        memoryStream = api.stream("/memory", 10000, LineHandler { line: String? ->
            try {
                val inuse = JSONObject(line).optLong("inuse")
                if (inuse > 0) activity.main.post(Runnable { figure(memory, Ui.bytes(inuse)) })
            } catch (ignored: Exception) {
            }
        }, null)
    }

    private fun clearTraffic() {
        val prevCoreLoaded = coreLoaded
        coreLoaded = false
        if (lastStatus != null && PowerLogic.shouldRefreshRootStatusOnCoreChange(
                lastStatus!!.vpn, busy, prevCoreLoaded, false
            )
        ) {
            refreshStatus()
        }
        for (view in arrayOf<TextView>(
            downRate!!,
            upRate!!,
            downTotal!!,
            upTotal!!,
            connections!!,
            memory!!
        )) view.setText("—")
        chart!!.clear()
        activity.async<Pair<Long, Long>?>(
            Work { StatsControl.readOfflineTotals(activity) },
            Done { totals ->
                if (totals != null && !coreLoaded) {
                    figure(downTotal, Ui.bytes(totals.first))
                    figure(upTotal, Ui.bytes(totals.second))
                }
            },
            Done { _ -> }
        )
    }

    private fun restartStreams() {
        if (!activity.isActive(this)) return
        stopStreams()
        startStreams()
        loadCore()
    }

    private fun stopStreams() {
        activity.main.removeCallbacks(restartStreamsTask)
        close(traffic)
        close(memoryStream)
        traffic = null
        memoryStream = null
    }

    private fun showTraffic(value: JSONObject) {
        if (!activity.isActive(this)) return
        val down = value.optLong("down")
        val up = value.optLong("up")
        figure(downRate, Ui.rate(down))
        figure(upRate, Ui.rate(up))
        if (value.has("downTotal")) figure(downTotal, Ui.bytes(value.optLong("downTotal")))
        if (value.has("upTotal")) figure(upTotal, Ui.bytes(value.optLong("upTotal")))
        chart!!.add(down, up)
        if (!coreLoaded && !coreLoading) loadCore()
    }

    internal fun onStatsFlagsChanged(flags: StatsControl.Flags) {
        connectionsStatsEnabled = flags.connections
        if (!coreLoaded) return
        if (!connectionsStatsEnabled) {
            connections?.setText(activity.getString(R.string.home_connections_off))
        } else if (activity.isActive(this)) {
            activity.main.removeCallbacks(connectionPoll)
            activity.main.post(connectionPoll)
        }
    }

    private fun pollConnections() {
        if (!activity.isActive(this)) return
        if (PowerLogic.shouldPollDeployerStatus(lastStatus?.vpn == true, busy, lastStatus != null)) {
            refreshStatus()
        }
        if (coreLoaded && !connectionsStatsEnabled) {
            connections?.setText(activity.getString(R.string.home_connections_off))
            activity.main.postDelayed(connectionPoll, 3000)
            return
        }
        val api = activity.api()
        activity.async<Int?>(
            Work { api.countConnections() },
            Done { count: Int? ->
                connections!!.setText(
                    if (coreLoaded && !connectionsStatsEnabled)
                        activity.getString(R.string.home_connections_off)
                    else
                        count.toString()
                )
                if (!coreLoaded && !coreLoading) {
                    if (traffic == null) startStreams()
                    loadCore()
                }
            },
            Done { e: Exception -> connections!!.setText("—") })
        activity.main.postDelayed(connectionPoll, 3000)
    }

    private fun loadCore() {
        val api = activity.api()
        val endpoint = activity.endpoint()
        coreLoading = true
        activity.async<Array<JSONObject>?>(
            Work { arrayOf<JSONObject>(api.json("/configs"), api.json("/version")) },
            Done { values: Array<JSONObject>? ->
                coreLoading = false
                val prevCoreLoaded = coreLoaded
                coreLoaded = true
                if (lastStatus != null && PowerLogic.shouldRefreshRootStatusOnCoreChange(
                        lastStatus!!.vpn, busy, prevCoreLoaded, true
                    )
                ) {
                    refreshStatus()
                }
                val config = values!![0]
                val version = values[1]
                bindConfig(config)
                bindWarnings(config.optInt("warnings-count"))
                val core = version.optString(
                    "version",
                    activity.getString(R.string.home_unknown_version)
                )
                val coreLabel = if (core.startsWith("calibox", ignoreCase = true)) {
                    core
                } else {
                    "calibox " + core
                }
                coreKernel!!.set(
                    R.drawable.ic_check_circle, R.color.app_good,
                    coreLabel, R.color.app_on_surface
                )
                bindController(api, endpoint)
                coreError!!.setVisibility(View.GONE)
                activity.showCore(version, config)
                Ui.setEnabled(checkNotNull(tunSwitch), true)
                Ui.setEnabled(checkNotNull(modes), true)
            }, Done { e: Exception ->
                coreLoading = false
                val prevCoreLoaded = coreLoaded
                coreLoaded = false
                if (lastStatus != null && PowerLogic.shouldRefreshRootStatusOnCoreChange(
                        lastStatus!!.vpn, busy, prevCoreLoaded, false
                    )
                ) {
                    refreshStatus()
                }
                bindWarnings(0)
                coreKernel!!.set(
                    R.drawable.ic_error, R.color.app_error,
                    activity.getString(R.string.home_subtitle_disconnected), R.color.app_on_surface
                )
                bindController(api, endpoint)
                // "Can't connect" only repeats the row above; other errors (auth, timeouts) add to it.
                val error: String = MainActivity.message(e)
                val news = error != Lang.text(R.string.err_connect, api.describe())
                coreError!!.setText(error)
                coreError!!.setVisibility(if (news) View.VISIBLE else View.GONE)
                activity.setControllerSubtitle(
                    false,
                    activity.getString(R.string.home_subtitle_disconnected)
                )
                Ui.setEnabled(checkNotNull(tunSwitch), false)
                Ui.setEnabled(checkNotNull(modes), false)
            })
    }

    /** Features the core turned off or replaced because it lacks a permission.  */
    private fun bindWarnings(count: Int) {
        coreWarnings!!.setVisibility(if (count > 0) View.VISIBLE else View.GONE)
        if (count > 0) coreWarnings!!.set(
            R.drawable.ic_warning, R.color.app_warn,
            activity.resources.getQuantityString(R.plurals.home_warnings, count, count), R.color.app_warn
        )
    }

    private fun showWarnings() {
        val api = activity.api()
        activity.async<String>(Work {
            val list = api.json("/warnings").optJSONArray("warnings")
            val lines = ArrayList<String>()
            if (list != null) for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                lines.add(item.optString("feature") + "\n" + item.optString("message"))
            }
            lines.joinToString("\n\n")
        }, Done { text -> activity.showError(text, activity.getString(R.string.home_warnings_title)) })
    }

    private fun bindController(api: Controller, endpoint: Endpoint) {
        coreController!!.set(
            R.drawable.ic_link, R.color.app_on_surface_variant,
            api.describe() + " · " + activity.getString(endpoint.source)
        )
        coreController!!.setVisibility(View.VISIBLE)
    }

    private fun bindConfig(config: JSONObject) {
        binding = true
        val tun = config.optJSONObject("tun")
        tunOn = tun != null && tun.optBoolean("enable")
        if (lastStatus == null || !lastStatus!!.vpn) {
            tunSwitch!!.setChecked(tunOn)
        }
        if (lastStatus != null && !lastStatus!!.vpn) bindStatus(lastStatus!!)
        val modeList = config.optJSONArray("mode-list")
        if (modeList != null && modeList.length() > 0) {
            val values = arrayOfNulls<String>(modeList.length())
            for (i in values.indices) values[i] = modeList.optString(i)
            modes!!.options(values, modeLabels(values))
        }
        modes!!.select(config.optString("mode", "rule").lowercase())
        StatsControl.fromConfig(config)?.let { flags ->
            connectionsStatsEnabled = flags.connections
            if (!connectionsStatsEnabled) {
                connections?.setText(activity.getString(R.string.home_connections_off))
            }
        }
        binding = false
    }

    private fun setTun(enabled: Boolean) {
        if (lastStatus != null && lastStatus!!.vpn) {
            serviceAction(if (enabled) 0 else 1)
            return
        }
        if (busy) return
        busy = true
        statusText!!.setText(if (enabled) R.string.status_starting else R.string.status_stopping)
        statusDetail!!.setText("")
        hero?.setStatus(
            activity.getString(if (enabled) R.string.home_status_starting_short else R.string.home_status_stopping_short),
            R.color.app_warn, null
        )
        Ui.setEnabled(checkNotNull(tunSwitch), false)
        canStart = false
        canStop = false
        canRestart = false
        bindFab()
        val prevRootTun = VpnCore.profileOption(activity, "root-tun")
        val api = activity.api()
        activity.async<Boolean>(Work {
            try {
                VpnCore.setProfileOption(activity, "root-tun", enabled)
                if (VpnCore.profile(activity).isFile()) VpnCore.writeRuntime(activity, false)
                try {
                    api.send(
                        "PATCH", "/configs",
                        JSONObject().put("tun", JSONObject().put("enable", enabled)).toString()
                    )
                    false
                } catch (_: Exception) {
                    Deployer.restart()
                    true
                }
            } catch (e: Exception) {
                try {
                    VpnCore.setProfileOption(activity, "root-tun", prevRootTun)
                } catch (ignored: IOException) {
                }
                throw e
            }
        }, Done { restartedDaemon: Boolean ->
            Ui.setEnabled(checkNotNull(tunSwitch), true)
            activity.toast(activity.getString(if (enabled) R.string.home_tun_on else R.string.home_tun_off))
            if (restartedDaemon) {
                waitForState(reached(false, 2), true, 0)
            } else {
                busy = false
                tunOn = enabled
                refreshStatus()
                loadCore()
            }
        }, Done { e: Exception ->
            busy = false
            Ui.setEnabled(checkNotNull(tunSwitch), true)
            activity.showError(activity.getString(R.string.home_tun_failed, MainActivity.message(e)))
            refreshStatus()
            loadCore()
        })
    }

    private fun setMode(mode: String?) {
        val api = activity.api()
        activity.async<Controller.Result?>(Work {
            api.send(
                "PATCH", "/configs",
                JSONObject().put("mode", mode).toString()
            )
        }, Done { r: Controller.Result? -> loadCore() }, Done { e: Exception ->
            activity.showError(activity.getString(R.string.home_mode_failed, MainActivity.message(e)))
            loadCore()
        })
    }

    internal fun applyStatus(status: Deployer.Status) {
        statusGeneration++
        bindStatus(status)
    }

    private fun refreshStatus() {
        val generation = ++statusGeneration
        activity.async<Deployer.Status?>(Work { Deployer.currentStatus(activity) }, Done { status: Deployer.Status? ->
            if (generation == statusGeneration) bindStatus(status!!)
        })
    }

    /** VPN mode was just started (possibly after the permission dialog); follow it up.  */
    fun onVpnStarting() = onCoreStarting(true, true)

    fun onVpnConsentCanceled() {
        busy = false
        refreshStatus()
    }

    /** The core was started outside this page, e.g. when the app opens; follow it until it is up.  */
    fun onCoreStarting(vpn: kotlin.Boolean, withTun: kotlin.Boolean = false) {
        if (busy) return
        busy = true
        val activeGeo = activity.currentDownload
        statusText!!.setText(R.string.status_starting)
        statusDetail!!.setText(activeGeo?.text() ?: "")
        hero?.setStatus(activity.getString(R.string.home_status_starting_short), R.color.app_warn, activeGeo?.text())
        Ui.setEnabled(checkNotNull(tunSwitch), false)
        canStart = false
        bindFab()
        val action = if (vpn && !withTun) 2 else 0
        waitForState(reached(vpn, action), false, 0, fast = vpn)
    }

    internal fun onDownloadProgress(progress: GeoDownload?) {
        val st = lastStatus
        val startingState = busy || (st != null && (st.preparing || (st.daemonRunning && !st.coreRunning)))
        if (!startingState) return
        if (progress != null) {
            val text = progress.text()
            statusText?.setText(R.string.status_starting)
            statusDetail?.setText(text)
            hero?.setStatus(activity.getString(R.string.home_status_starting_short), R.color.app_warn, text)
        } else if (busy) {
            statusDetail?.setText("")
            hero?.setStatus(activity.getString(R.string.home_status_starting_short), R.color.app_warn, null)
        }
    }

    private fun applyCardStyle() {
        val a = activity
        val on = homeIpEnabled()
        hero?.view?.visibility = if (on) View.VISIBLE else View.GONE
        legacyOverview?.visibility = if (on) View.GONE else View.VISIBLE
        val radius = Ui.dp(a, Ui.CARD_RADIUS).toFloat()
        if (on) {
            val blob = (Ui.color(a, R.color.app_primary_container) and 0x00FFFFFF) or 0x78000000
            serviceCard?.background = HeroCardDrawable(Ui.color(a, R.color.app_surface), blob, radius)
        } else {
            serviceCard?.background = Ui.rounded(Ui.color(a, R.color.app_surface_variant), radius)
        }
    }

    private fun syncHero(label: String, color: Int, detail: String?, startedAt: Long, active: Boolean) {
        hero?.setStatus(label, color, detail)
        hero?.setStartedAt(startedAt, active)
        if (homeIpEnabled() && lastActiveState != null && lastActiveState != active) hero?.probeIp(true)
        lastActiveState = active
    }

    private fun bindStatus(status: Deployer.Status) {
        lastStatus = status
        coreButtons!!.setVisibility(if (status.vpn) View.GONE else View.VISIBLE)
        if (status.vpn) {
            bindVpnStatus(status)
            return
        }
        tunSwitch!!.setText(R.string.home_tun_mode)
        val color: Int
        val detail: String?
        setupButton!!.setVisibility(View.GONE)
        if (!status.root) {
            color = R.color.app_error
            statusText!!.setText(R.string.status_no_root)
            detail = activity.getString(R.string.status_no_root_detail)
            setupButton!!.setText(R.string.status_request_root)
            setupButton!!.setVisibility(View.VISIBLE)
        } else if (!status.daemonInstalled() || !status.kernelInstalled()) {
            color = R.color.app_warn
            statusText!!.setText(R.string.status_not_installed)
            detail = activity.getString(R.string.status_not_installed_detail, Deployer.DIR)
            setupButton!!.setText(R.string.home_go_install)
            setupButton!!.setVisibility(View.VISIBLE)
        } else if (status.daemonRunning) {
            if (status.geoDownload != null) activity.showDownload(status.geoDownload)
            else if (activity.downloading) activity.showDownload(null)
            color = if (!status.coreRunning) R.color.app_warn
            else if (tunOn) R.color.app_good else R.color.app_on_surface_variant
            statusText!!.setText(
                if (!status.coreRunning)
                    if (status.preparing || status.geoDownload != null) R.string.status_starting else R.string.status_kernel_down
                else if (tunOn)
                    R.string.status_tun_on
                else
                    R.string.status_tun_off
            )
            detail = if (status.coreRunning)
                activity.getString(R.string.status_core_pid, status.corePid)
            else
                status.geoDownload?.text() ?: activity.getString(R.string.status_waiting_kernel)
        } else {
            if (activity.downloading) activity.showDownload(null)
            color = R.color.app_on_surface_variant
            statusText!!.setText(R.string.status_stopped)
            detail = activity.getString(
                if (status.profile)
                    R.string.status_stopped_detail
                else
                    R.string.status_no_profile_detail
            )
        }
        if (status.root && !status.profile && status.daemonInstalled()) {
            setupButton!!.setText(R.string.status_import_profile)
            setupButton!!.setVisibility(View.VISIBLE)
        }
        statusDot!!.set(Ui.color(activity, color), color == R.color.app_good)
        statusDetail!!.setText(detail)
        val rootActive = status.daemonRunning && status.coreRunning && tunOn
        val heroLabel = if (rootActive) activity.getString(R.string.home_status_running) else statusText!!.text.toString()
        val heroDetail = if (rootActive || !status.daemonRunning && status.profile && status.root && status.daemonInstalled() && status.kernelInstalled()) null else detail
        syncHero(heroLabel, color, heroDetail, status.startedAtMillis, rootActive)
        val installed = status.root && status.daemonInstalled() && status.kernelInstalled()
        coreButtons!!.setVisibility(if (installed) View.VISIBLE else View.GONE)
        val showRootTun = installed && status.daemonRunning
        tunSwitch!!.setVisibility(if (showRootTun) View.VISIBLE else View.GONE)
        binding = true
        tunSwitch!!.setChecked(status.coreRunning && tunOn)
        binding = false
        Ui.setEnabled(checkNotNull(tunSwitch), !busy && status.coreRunning)
        Ui.setEnabled(checkNotNull(coreStart), !busy && installed && !status.daemonRunning && status.profile)
        Ui.setEnabled(checkNotNull(coreStop), !busy && installed && status.daemonRunning)
        Ui.setEnabled(checkNotNull(coreRestart), !busy && installed && status.daemonRunning)
        canStart = !busy && installed && status.profile && (!status.daemonRunning || (status.coreRunning && !tunOn))
        canStop = !busy && status.coreRunning && tunOn
        canRestart = !busy && installed && status.daemonRunning
        bindFab()
    }

    private fun bindVpnStatus(status: Deployer.Status) {
        val color: Int
        val detail: String?
        setupButton!!.setVisibility(View.GONE)
        if (!status.kernelBundled) {
            color = R.color.app_error
            statusText!!.setText(R.string.status_not_installed)
            detail = activity.getString(R.string.vpn_no_kernel)
        } else if (status.daemonRunning) {
            if (status.coreRunning && activity.downloading) activity.showDownload(null)
            else if (!status.coreRunning && status.geoDownload != null && !activity.downloading) {
                activity.showDownload(status.geoDownload)
            }
            color = if (!status.coreRunning) R.color.app_warn
            else if (status.vpnTun) R.color.app_good else R.color.app_on_surface_variant
            statusText!!.setText(
                if (!status.coreRunning)
                    R.string.status_starting
                else if (status.vpnTun)
                    R.string.status_vpn_running
                else
                    R.string.status_vpn_off
            )
            detail = if (!status.coreRunning) (status.geoDownload ?: activity.currentDownload)?.text() ?: ""
            else activity.getString(if (status.vpnTun) R.string.status_vpn_detail else R.string.status_vpn_off_detail)
        } else if (!status.vpnError.isEmpty()) {
            if (activity.downloading) activity.showDownload(null)
            color = R.color.app_error
            statusText!!.setText(R.string.vpn_failed)
            detail = status.vpnError
        } else {
            color = R.color.app_on_surface_variant
            statusText!!.setText(R.string.status_vpn_stopped)
            detail = activity.getString(
                if (status.profile)
                    R.string.status_vpn_stopped_detail
                else
                    R.string.status_no_profile_detail
            )
            if (!status.profile) {
                setupButton!!.setText(R.string.status_import_profile)
                setupButton!!.setVisibility(View.VISIBLE)
            }
        }
        statusDot!!.set(Ui.color(activity, color), color == R.color.app_good)
        statusDetail!!.setText(detail)
        val vpnActive = status.daemonRunning && status.coreRunning && status.vpnTun
        val heroLabel = when {
            vpnActive -> activity.getString(R.string.home_status_running)
            !status.daemonRunning && status.vpnError.isEmpty() && status.kernelBundled -> activity.getString(R.string.home_status_stopped_short)
            else -> statusText!!.text.toString()
        }
        val heroDetail = if (vpnActive || (!status.daemonRunning && status.vpnError.isEmpty() && status.profile && status.kernelBundled)) null else detail
        syncHero(heroLabel, color, heroDetail, status.startedAtMillis, vpnActive)
        val ready = status.kernelBundled && status.profile
        tunSwitch!!.setText(R.string.home_tun_vpn_mode)
        tunSwitch!!.setVisibility(if (ready) View.VISIBLE else View.GONE)
        binding = true
        tunSwitch!!.setChecked(status.daemonRunning && status.vpnTun)
        binding = false
        Ui.setEnabled(checkNotNull(tunSwitch), !busy && ready)
        canStart = !busy && ready && !status.vpnTun
        canStop = !busy && status.vpnTun
        canRestart = !busy && ready && status.daemonRunning
        bindFab()
    }

    override fun floatingAction(): View? {
        return fab
    }

    private fun buildFab() {
        val a = activity
        fab = FrameLayout(a)
        val size = Ui.dp(a, 64f)
        fab!!.setLayoutParams(FrameLayout.LayoutParams(size, size))
        fabIcon = ImageView(a)
        fab!!.addView(
            fabIcon, FrameLayout.LayoutParams(
                Ui.dp(a, 28f), Ui.dp(a, 28f),
                Gravity.CENTER
            )
        )
        fab!!.setClickable(true)
        fab!!.setFocusable(true)
        Ui.press(checkNotNull(fab))
        fab!!.setOnClickListener(View.OnClickListener { v: View? ->
            if (lastStatus != null && !lastStatus!!.vpn) {
                if (canStop) {
                    setTun(false)
                } else if (canStart) {
                    if (!lastStatus!!.daemonRunning) startRootWithTun() else setTun(true)
                }
            } else if (canStop) serviceAction(1)
            else if (canStart) serviceAction(0)
        })
        // Long press restarts; returning true gives the usual haptic tick.
        fab!!.setOnLongClickListener(OnLongClickListener { v: View? ->
            if (!canRestart) return@OnLongClickListener false
            serviceAction(2)
            true
        })
        // Screen readers announce the long-press action as "Restart" rather than a bare gesture.
        fab!!.setAccessibilityDelegate(object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfo
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (canRestart) info.addAction(
                    AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_LONG_CLICK,
                        host.getContext().getString(R.string.home_restart)
                    )
                )
            }
        })
        fabShown = 0
        bindFab()
    }

    /**
     * Play while stopped, stop while running, greyed while busy or not set up. The icon turns
     * in when it changes, the way FlClash's start button morphs.
     */
    private fun bindFab() {
        if (fab == null) return
        val a = activity
        val state: Int = if (canStop) FAB_STOP else if (canStart) FAB_START else FAB_IDLE
        if (state == fabShown) return
        fabShown = state
        val background = if (state == FAB_START)
            R.color.app_primary
        else
            if (state == FAB_STOP) R.color.app_primary_container else R.color.app_surface_variant
        val tint = if (state == FAB_START)
            R.color.app_on_primary
        else
            if (state == FAB_STOP) R.color.app_on_primary_container else R.color.app_on_surface_variant
        val circle = GradientDrawable()
        circle.setShape(GradientDrawable.OVAL)
        circle.setColor(Ui.color(a, background))
        fab!!.setBackground(
            RippleDrawable(
                ColorStateList.valueOf(Ui.color(a, R.color.app_ripple)), circle, null
            )
        )
        Ui.elevate(checkNotNull(fab), 4f)
        fab!!.setEnabled(state != FAB_IDLE)
        fab!!.setAlpha(if (state == FAB_IDLE) 0.75f else 1f)
        fabIcon!!.setImageTintList(ColorStateList.valueOf(Ui.color(a, tint)))
        // While busy or not set up the last icon stays (play before anything is known).
        val icon = if (state == FAB_STOP)
            R.drawable.ic_stop
        else
            if (state == FAB_START || lastFabIcon == 0) R.drawable.ic_play else lastFabIcon
        val root = lastStatus != null && !lastStatus!!.vpn
        fab!!.setContentDescription(
            a.getString(
                if (icon == R.drawable.ic_stop)
                    if (root) R.string.home_tun_stop else R.string.home_vpn_stop
                else
                    if (root) R.string.home_tun_start else R.string.home_vpn_start
            )
        )
        if (icon == lastFabIcon) return
        val first = lastFabIcon == 0
        lastFabIcon = icon
        fabIcon!!.setImageResource(icon)
        if (first) return
        fabIcon!!.setRotation(-90f)
        fabIcon!!.setScaleX(0.4f)
        fabIcon!!.setScaleY(0.4f)
        fabIcon!!.animate().rotation(0f).scaleX(1f).scaleY(1f).setDuration(360)
            .setInterpolator(OvershootInterpolator(2f)).start()
    }

    private fun startRootWithTun() {
        if (busy) return
        busy = true
        statusText!!.setText(R.string.status_starting)
        statusDetail!!.setText("")
        hero?.setStatus(activity.getString(R.string.home_status_starting_short), R.color.app_warn, null)
        canStart = false
        canStop = false
        canRestart = false
        bindFab()
        activity.async<kotlin.Boolean?>(Work {
            VpnCore.setProfileOption(activity, "root-tun", true)
            if (VpnCore.profile(activity).isFile()) VpnCore.writeRuntime(activity, false)
            Deployer.start()
            true
        }, Done { _: kotlin.Boolean? ->
            waitForState(reached(false, 0), false, 0, fast = false)
        }, Done { e: Exception ->
            busy = false
            activity.showError(MainActivity.message(e))
            refreshStatus()
        })
    }

    /** 0 start, 1 stop, 2 restart.  */
    private fun serviceAction(action: Int) {
        if (busy) return
        busy = true
        statusText!!.setText(
            if (action == 0)
                R.string.status_starting
            else
                if (action == 1) R.string.status_stopping else R.string.status_restarting
        )
        statusDetail!!.setText("")
        hero?.setStatus(activity.getString(when (action) { 0 -> R.string.home_status_starting_short; 1 -> R.string.home_status_stopping_short; else -> R.string.status_restarting }), R.color.app_warn, null)
        Ui.setEnabled(checkNotNull(tunSwitch), false)
        canStart = false
        canStop = false
        canRestart = false
        bindFab()
        val vpn = lastStatus != null && lastStatus!!.vpn
        activity.async<kotlin.Boolean?>(Work {
            if (vpn) {
                // Stopping only switches the VPN off; the core keeps running as a proxy.
                if (action == 1) VpnCoreService.start(activity, false)
                else if (action == 2) VpnCoreService.restart(activity)
            } else if (action == 0) {
                Deployer.start()
            } else if (action == 1) {
                Deployer.stop()
            } else {
                Deployer.restart()
            }
            true
        }, Done { ok: kotlin.Boolean? ->
            // Starting VPN mode may first need the permission dialog, which comes back to
            // MainActivity and then onVpnStarting().
            if (vpn && action == 0 && !activity.startVpn()) {
                busy = false
                refreshStatus()
                return@Done
            }
            waitForState(reached(vpn, action), !vpn && action == 2, 0, fast = vpn)
        }, Done { e: Exception ->
            busy = false
            activity.showError(MainActivity.message(e))
            refreshStatus()
        })
    }

    /** When `action` (0 start, 1 stop, 2 restart) has taken effect.  */
    private fun reached(vpn: kotlin.Boolean, action: Int): (Deployer.Status) -> kotlin.Boolean {
        if (vpn) return when (action) {
            0 -> { s -> s.vpnTun && s.coreRunning }
            1 -> { s -> !s.vpnTun && (!s.daemonRunning || s.coreRunning) }
            else -> { s -> s.coreRunning }
        }
        val running = action != 1
        return { s -> s.daemonRunning == running && (!running || s.coreRunning) }
    }

    private class PollSnapshot(
        val status: Deployer.Status,
        val config: JSONObject?
    )

    /**
     * Polls until the daemon reaches the wanted state. A restart first has to see it go down,
     * which stop.sh takes about five seconds to do.
     */
    private fun waitForState(
        target: (Deployer.Status) -> kotlin.Boolean,
        throughStop: kotlin.Boolean,
        attempt: Int,
        fast: kotlin.Boolean = false
    ) {
        val delayMs = if (fast) 200L else 600L
        val maxAttempts = if (fast) 75 else 25
        activity.main.postDelayed(Runnable {
            activity.async<PollSnapshot?>(
                Work {
                    val st = Deployer.currentStatus(activity)
                    val cfg = if (!st.vpn && st.daemonRunning && st.coreRunning) {
                        try {
                            val ep = Endpoint.resolve(activity)
                            Controller(ep.host, ep.port, ep.secret).json("/configs")
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                    PollSnapshot(st, cfg)
                },
                Done { snap: PollSnapshot? ->
                    val status = snap!!.status
                    if (!status.vpn) {
                        if (status.geoDownload != null || activity.downloading) {
                            activity.showDownload(status.geoDownload)
                        }
                    } else if (status.geoDownload != null) {
                        activity.showDownload(status.geoDownload)
                    } else if (status.coreRunning && activity.downloading) {
                        activity.showDownload(null)
                    }
                    val stillDown = throughStop && status.daemonRunning && attempt < 10
                    val coreApiPending = !status.vpn && status.daemonRunning && status.coreRunning
                            && snap.config == null && attempt < maxAttempts - 3
                    val reached = !stillDown && !coreApiPending && target(status)
                    // VPN mode records why it stopped; no point waiting out the timeout then.
                    val failed = status.vpn && !status.daemonRunning && !status.vpnError.isEmpty() && attempt >= 1
                    if (failed) {
                        busy = false
                        bindStatus(status)
                        return@Done
                    }
                    if (reached || attempt >= maxAttempts) {
                        busy = false
                        if (snap.config != null) bindConfig(snap.config)
                        bindStatus(status)
                        activity.refreshEndpoint(Runnable {
                            this.loadCore()
                            activity.resetStatusPoll()
                        })
                        if (!target(status)) activity.toast(activity.getString(R.string.status_wait_timeout))
                        return@Done
                    }
                    waitForState(target, stillDown, if (activity.downloading) attempt else attempt + 1, fast)
                })
        }, delayMs)
    }

    companion object {
        private fun close(stream: Closeable?) {
            if (stream == null) return
            try {
                stream.close()
            } catch (ignored: IOException) {
            }
        }

        private const val FAB_START = 1
        private const val FAB_STOP = 2
        private const val FAB_IDLE = 3
    }
}
