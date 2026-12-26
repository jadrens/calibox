package dev.calibox.android.app

import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.calibox.android.R
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Traffic by day, hour or 5 minutes from GET /stats/history. */
internal class StatsHistory(private val page: StatsPage) {
    private class Slot(val from: String, val to: String, val label: String, val point: HistoryMath.Point, val step: String)
    private class Loaded(val main: JSONObject?, val hours: JSONObject?, val ranking: JSONObject?)

    private val activity = page.activity
    private val locale: Locale = activity.resources.configuration.locales[0]
    private var chart = CALENDAR
    private var range = 7
    private var offset: ZoneOffset = OffsetDateTime.now().offset
    private var month: YearMonth = YearMonth.from(today())
    private var dimension = StatsPage.DIM_APPS
    private var slot: Slot? = null
    private var only: Pair<String, String>? = null
    private var wanted = ""
    private var data: JSONObject? = null
    private var hours: JSONObject? = null
    private var ranking: JSONObject? = null
    private var shownRanking = ""
    private var active = false

    private val poll = Runnable { load() }
    private val message = Ui.text(activity, "", 14f, R.color.app_on_surface_variant)
    private val startButton = Ui.button(activity, text(R.string.stats_history_start), true)
    private val empty = Ui.card(activity)
    private val main = Ui.card(activity)
    private val rank = Ui.card(activity)
    private val monthRow = Ui.horizontal(activity)
    private val monthTitle = Ui.title(activity, "")
    private val nextMonth = arrow(-90f, R.string.stats_history_next_month) { moveMonth(1) }
    private val rangeBar = Segmented(activity)
    private val summary = Ui.text(activity, "", 13f, R.color.app_on_surface)
    private val filterChip = Ui.chip(
        activity, "", Ui.color(activity, R.color.app_on_secondary_container),
        Ui.color(activity, R.color.app_secondary_container)
    )
    private val calendar = Ui.vertical(activity)
    private val hoursMap = HoursHeatmap(activity) { pick(it, true) }
    private val trend = TrendChart(activity) { point, done -> pick(point, done) }
    private val dayTitle = Ui.label(activity, "")
    private val dayBars = DayBars(activity)
    private val nothing = Ui.text(activity, text(R.string.stats_history_none), 13f, R.color.app_on_surface_variant)
    private val heatLegend = Ui.horizontal(activity)
    private val lineLegend = Ui.horizontal(activity)
    private val note = Ui.text(activity, "", 12f, R.color.app_on_surface_variant)
    private val rankTitle = Ui.title(activity, "")
    private val clear = Ui.button(activity, text(R.string.stats_history_clear_selection), false)
    private val rows = Ui.vertical(activity)

    val view: ScrollView = build()

    private fun text(res: Int, vararg args: Any): String = activity.getString(res, *args)
    private fun today(): LocalDate = Instant.now().atOffset(offset).toLocalDate()

    private fun build(): ScrollView {
        val a = activity
        val column = Ui.vertical(a)
        val pad = Ui.dp(a, 16f)
        column.setPadding(pad, Ui.dp(a, 4f), pad, pad)

        message.gravity = Gravity.CENTER
        empty.addView(message, Ui.margins(Ui.matchWidth(), a, 0f, 16f, 0f, 16f))
        empty.addView(startButton, Ui.matchWidth())
        startButton.setOnClickListener { record() }
        startButton.visibility = View.GONE
        message.text = text(R.string.stats_history_loading)
        column.addView(empty, Ui.matchWidth())

        val charts = Segmented(a).options(
            arrayOf(CALENDAR, HOURS, TREND),
            arrayOf(text(R.string.stats_history_calendar), text(R.string.stats_history_hours), text(R.string.stats_history_trend))
        ).listener(SegmentListener { value ->
            chart = value ?: CALENDAR
            if (chart == HOURS && range != 30) range = 7
            changed()
        })
        charts.select(chart)
        main.addView(charts, Ui.matchWidth())

        monthTitle.gravity = Gravity.CENTER
        monthRow.addView(arrow(90f, R.string.stats_history_previous_month) { moveMonth(-1) })
        monthRow.addView(monthTitle, Ui.weight(1f))
        monthRow.addView(nextMonth)
        main.addView(monthRow, Ui.margins(Ui.matchWidth(), a, 0f, 6f, 0f, 2f))
        rangeBar.listener(SegmentListener { value ->
            range = value?.toIntOrNull() ?: 7
            changed()
        })
        main.addView(rangeBar, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 6f))

        summary.typeface = Typeface.DEFAULT_BOLD
        main.addView(summary, Ui.margins(Ui.matchWidth(), a, 0f, 4f, 0f, 8f))
        filterChip.maxLines = 1
        filterChip.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        filterChip.minHeight = Ui.dp(a, 36f)
        filterChip.gravity = Gravity.CENTER_VERTICAL
        filterChip.setOnClickListener {
            only = null
            load()
        }
        main.addView(filterChip, Ui.margins(Ui.wrap(), a, 0f, 0f, 0f, 8f))

        main.addView(calendar, Ui.matchWidth())
        main.addView(hoursMap, Ui.matchWidth())
        main.addView(trend, Ui.matchWidth())
        nothing.gravity = Gravity.CENTER
        main.addView(nothing, Ui.margins(Ui.matchWidth(), a, 0f, 20f, 0f, 20f))
        buildLegends()
        main.addView(heatLegend, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        main.addView(dayTitle, Ui.margins(Ui.matchWidth(), a, 0f, 14f, 0f, 4f))
        main.addView(dayBars, Ui.matchWidth())
        main.addView(lineLegend, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 0f))
        main.addView(note, Ui.margins(Ui.matchWidth(), a, 0f, 10f, 0f, 0f))
        column.addView(main, Ui.matchWidth())

        val head = Ui.horizontal(a)
        head.addView(rankTitle, Ui.weight(1f))
        head.addView(clear, Ui.wrap())
        clear.setOnClickListener {
            slot = null
            load()
        }
        rank.addView(head, Ui.matchWidth())
        val dims = Segmented(a).options(
            arrayOf(StatsPage.DIM_APPS, StatsPage.DIM_USERS, StatsPage.DIM_OUTBOUNDS, StatsPage.DIM_DOMAINS, StatsPage.DIM_INBOUNDS),
            arrayOf(
                text(R.string.stats_dim_apps), text(R.string.stats_dim_users), text(R.string.stats_dim_outbounds),
                text(R.string.stats_dim_domains), text(R.string.stats_dim_inbounds)
            )
        ).listener(SegmentListener { value ->
            dimension = value ?: StatsPage.DIM_APPS
            load()
        })
        dims.select(dimension)
        rank.addView(dims, Ui.margins(Ui.matchWidth(), a, 0f, 8f, 0f, 6f))
        rank.addView(rows, Ui.matchWidth())
        column.addView(rank, Ui.margins(Ui.matchWidth(), a, 0f, 12f, 0f, 0f))
        main.visibility = View.GONE
        rank.visibility = View.GONE

        val scroll = ScrollView(a)
        scroll.isFillViewport = true
        scroll.setOnScrollChangeListener { _, _, y, _, oldY ->
            a.contentScrolled(page, y > 0)
            a.navScrolled(y - oldY, y <= 0)
        }
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        a.floatAbove(scroll)
        return scroll
    }

    private fun arrow(rotation: Float, description: Int, click: () -> Unit): ImageView =
        Ui.iconButton(activity, R.drawable.ic_expand, text(description)).apply {
            this.rotation = rotation
            setOnClickListener { click() }
        }

    private fun buildLegends() {
        val a = activity
        val size = Ui.dp(a, 12f)
        fun mark(color: Int, radius: Float) = View(a).apply { background = Ui.rounded(color, Ui.dp(a, radius).toFloat()) }
        fun caption(res: Int) = Ui.text(a, text(res), 11f, R.color.app_on_surface_variant)
        heatLegend.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        heatLegend.addView(caption(R.string.stats_history_less), Ui.margins(Ui.wrap(), a, 0f, 0f, 6f, 0f))
        for (level in 0..Heat.LEVELS) {
            heatLegend.addView(mark(Heat.color(a, level), 3f), Ui.margins(LinearLayout.LayoutParams(size, size), a, 0f, 0f, 3f, 0f))
        }
        heatLegend.addView(caption(R.string.stats_history_more), Ui.margins(Ui.wrap(), a, 3f, 0f, 0f, 0f))
        lineLegend.gravity = Gravity.CENTER_VERTICAL
        for ((color, label) in listOf(R.color.app_download to R.string.home_download, R.color.app_upload to R.string.home_upload)) {
            lineLegend.addView(mark(Ui.color(a, color), 6f), Ui.margins(LinearLayout.LayoutParams(size, size), a, 0f, 0f, 6f, 0f))
            lineLegend.addView(caption(label), Ui.margins(Ui.wrap(), a, 0f, 0f, 16f, 0f))
        }
    }

    fun show() {
        active = true
        load()
    }

    fun hide() {
        active = false
        activity.main.removeCallbacks(poll)
    }

    private fun moveMonth(count: Long) {
        month = month.plusMonths(count)
        changed()
    }

    private fun changed() {
        slot = null
        data = null
        hours = null
        load()
    }

    private fun bounds(): Pair<LocalDate, LocalDate> =
        if (chart == CALENDAR) month.atDay(1) to month.atEndOfMonth() else today().minusDays(range - 1L) to today()

    private fun step(): String = when (chart) {
        CALENDAR -> HistoryMath.STEP_DAY
        HOURS -> HistoryMath.STEP_HOUR
        else -> HistoryMath.stepFor(range)
    }

    private fun load() {
        activity.main.removeCallbacks(poll)
        if (!active) return
        val (from, to) = bounds()
        val picked = slot
        val filter = only?.let { "&by=${it.first}&key=${Controller.encode(it.second)}" } ?: ""
        val mainPath = "/stats/history?step=${step()}&from=$from&to=$to$filter"
        val hoursPath = if (chart == CALENDAR && picked != null)
            "/stats/history?step=1h&from=${picked.from}&to=${picked.to}$filter" else null
        val rankPath = "/stats/history?step=${step()}&from=${picked?.from ?: from}&to=${picked?.to ?: to}&by=$dimension&limit=$ROWS"
        val key = "$mainPath|$hoursPath|$rankPath"
        wanted = key
        if (data != null) render()
        val api = activity.api()
        activity.async(
            Work {
                val first = api.get(mainPath)
                if (first.code == 404) return@Work Loaded(null, null, null)
                if (!first.ok()) throw IOException(first.error())
                Loaded(first.json(), hoursPath?.let(api::json), api.json(rankPath))
            },
            Done { loaded: Loaded ->
                if (wanted == key) {
                    if (loaded.main == null) {
                        fail(text(R.string.stats_history_unsupported))
                    } else {
                        data = loaded.main
                        hours = loaded.hours
                        ranking = loaded.ranking
                        offset = OffsetDateTime.parse(loaded.main.getString("from")).offset
                        render()
                    }
                    again()
                }
            },
            Done { error: Exception ->
                if (wanted == key) {
                    if (data == null) fail(MainActivity.message(error) ?: text(R.string.stats_unreachable))
                    again()
                }
            }
        )
    }

    private fun again() {
        activity.main.removeCallbacks(poll)
        if (active) activity.main.postDelayed(poll, 10_000L)
    }

    private fun fail(reason: String) {
        data = null
        message.text = reason
        startButton.visibility = View.GONE
        empty.visibility = View.VISIBLE
        main.visibility = View.GONE
        rank.visibility = View.GONE
    }

    private fun points(json: JSONObject?): List<HistoryMath.Point> {
        val array = json?.optJSONArray("points") ?: return emptyList()
        return (0 until array.length()).map { i ->
            val p = array.getJSONObject(i)
            HistoryMath.Point(
                OffsetDateTime.parse(p.getString("start")), p.optLong("upload"), p.optLong("download"), p.optLong("connections")
            )
        }
    }

    private fun render() {
        val json = data ?: return
        val enabled = json.optBoolean("enabled")
        if (!enabled && json.isNull("first")) {
            fail(text(R.string.stats_history_off))
            startButton.visibility = View.VISIBLE
            return
        }
        empty.visibility = View.GONE
        main.visibility = View.VISIBLE
        rank.visibility = View.VISIBLE

        val points = points(json)
        val isCalendar = chart == CALENDAR
        monthRow.visibility = visible(isCalendar)
        rangeBar.visibility = visible(!isCalendar)
        if (isCalendar) {
            monthTitle.text = month.format(pattern("yMMMM"))
            Ui.setEnabled(nextMonth, month < YearMonth.from(today()))
        } else {
            val values = if (chart == HOURS) arrayOf("7", "30") else arrayOf("1", "7", "30", "90", "365")
            val names = values.map { text(RANGES.getValue(it)) }.toTypedArray()
            if (rangeBar.childCount != values.size) rangeBar.options(values, names)
            if (rangeBar.selected() != range.toString()) rangeBar.select(range.toString())
        }

        val picked = slot
        if (picked == null) summarize(null, json.optLong("upload"), json.optLong("download"), json.optLong("connections"))
        else {
            val fresh = points.find { it.start == picked.point.start } ?: picked.point
            summarize(picked.label, fresh.upload, fresh.download, fresh.connections)
        }
        val filter = only
        filterChip.visibility = visible(filter != null)
        if (filter != null) filterChip.text = text(R.string.stats_history_only, name(filter.first, filter.second))

        nothing.visibility = visible(!isCalendar && points.isEmpty())
        calendar.visibility = visible(isCalendar)
        hoursMap.visibility = visible(chart == HOURS && points.isNotEmpty())
        trend.visibility = visible(chart == TREND && points.isNotEmpty())
        val (from, to) = bounds()
        when (chart) {
            CALENDAR -> renderCalendar(points)
            HOURS -> {
                val days = HistoryMath.days(from, to)
                val format = pattern("MMMd")
                hoursMap.show(days, days.map { it.format(format) }, points, picked?.point)
                hoursMap.contentDescription = summary.text
            }
            else -> {
                val filled = HistoryMath.fill(
                    points, step(), OffsetDateTime.parse(json.getString("from")), OffsetDateTime.parse(json.getString("to")),
                    json.optString("first").takeUnless { json.isNull("first") }?.let(OffsetDateTime::parse), Instant.now()
                )
                val format = if (range == 1) time else pattern("MMMd")
                trend.show(filled, picked?.point) { it.start.format(format) }
                trend.contentDescription = summary.text
            }
        }
        val dayHours = points(hours)
        val showDay = isCalendar && picked != null && hours != null
        dayTitle.visibility = visible(showDay)
        dayBars.visibility = visible(showDay && dayHours.isNotEmpty())
        if (showDay) {
            dayTitle.text = if (dayHours.isNotEmpty()) text(R.string.stats_history_by_hour, picked!!.label)
            else text(if (points.any { it.date == picked!!.point.date }) R.string.stats_history_expired else R.string.stats_history_none)
            dayBars.show(dayHours)
            dayBars.contentDescription = dayTitle.text
        }
        heatLegend.visibility = visible(isCalendar || hoursMap.visibility == View.VISIBLE)
        lineLegend.visibility = visible(trend.visibility == View.VISIBLE || dayBars.visibility == View.VISIBLE)
        note.visibility = visible(!enabled || !json.optBoolean("persist"))
        note.text = text(if (!enabled) R.string.stats_history_paused else R.string.stats_history_memory)
        renderRanking(from, to)
    }

    private fun visible(on: Boolean): Int = if (on) View.VISIBLE else View.GONE
    private fun pattern(skeleton: String): DateTimeFormatter =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)

    private val time: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    private fun summarize(label: String?, up: Long, down: Long, connections: Long) {
        val line = text(R.string.stats_history_summary, Ui.bytes(up + down), Ui.bytes(down), Ui.bytes(up), connections)
        summary.text = if (label == null) line else "$label\n$line"
    }

    private fun renderCalendar(points: List<HistoryMath.Point>) {
        val a = activity
        val byDay = points.associateBy { it.date }
        val top = points.maxOfOrNull { it.total } ?: 0L
        val full = pattern("MMMdEEE")
        val now = today()
        calendar.removeAllViews()
        val weeks = HistoryMath.calendarDays(month).chunked(7)
        val names = Ui.horizontal(a)
        for (day in weeks[0]) {
            val name = Ui.text(a, day.dayOfWeek.getDisplayName(TextStyle.NARROW_STANDALONE, locale), 11f, R.color.app_on_surface_variant)
            name.gravity = Gravity.CENTER
            names.addView(name, Ui.weight(1f))
        }
        calendar.addView(names, Ui.margins(Ui.matchWidth(), a, 0f, 0f, 0f, 4f))
        for (week in weeks) {
            val row = Ui.horizontal(a)
            for (day in week) {
                val params = LinearLayout.LayoutParams(0, Ui.dp(a, 46f), 1f)
                params.setMargins(Ui.dp(a, 1.5f), Ui.dp(a, 1.5f), Ui.dp(a, 1.5f), Ui.dp(a, 1.5f))
                row.addView(if (YearMonth.from(day) == month) cell(day, byDay[day], top, now, full) else View(a), params)
            }
            calendar.addView(row, Ui.matchWidth())
        }
    }

    private fun cell(day: LocalDate, point: HistoryMath.Point?, top: Long, now: LocalDate, full: DateTimeFormatter): View {
        val a = activity
        val total = point?.total ?: 0L
        val color = Heat.color(a, HistoryMath.heatLevel(total, top))
        val ink = Heat.textOn(a, color)
        val chosen = slot?.point?.date == day
        val background: GradientDrawable = Ui.rounded(color, Ui.dp(a, 10f).toFloat())
        if (chosen) background.setStroke(Ui.dp(a, 2f), Ui.color(a, R.color.app_on_surface))
        else if (day == now) background.setStroke(Ui.dp(a, 1.5f), Ui.color(a, R.color.app_primary))
        val box = Ui.vertical(a)
        box.gravity = Gravity.CENTER
        box.background = background
        val number = Ui.text(a, day.dayOfMonth.toString(), 13f, R.color.app_on_surface)
        number.setTextColor(ink)
        number.gravity = Gravity.CENTER
        if (day == now) number.typeface = Typeface.DEFAULT_BOLD
        box.addView(number, Ui.matchWidth())
        if (total > 0) {
            val amount = Ui.text(a, Ui.bytes(total).replace(" ", ""), 9f, R.color.app_on_surface)
            amount.setTextColor(ink)
            amount.gravity = Gravity.CENTER
            amount.maxLines = 1
            box.addView(amount, Ui.matchWidth())
        }
        if (day > now) {
            box.alpha = .4f
            return box
        }
        box.isSelected = chosen
        box.contentDescription = "${day.format(full)}, ${Ui.bytes(total)}"
        box.setOnClickListener {
            pick(point ?: HistoryMath.Point(day.atStartOfDay().atOffset(offset), 0, 0, 0), true)
        }
        return box
    }

    private fun pick(point: HistoryMath.Point, done: Boolean) {
        val step = step()
        val label = point.start.format(pattern("MMMdEEE")) +
            if (step == HistoryMath.STEP_DAY) "" else " " + point.start.format(time)
        if (!done) return summarize(label, point.upload, point.download, point.connections)
        if (slot?.point?.start == point.start && chart != TREND) {
            slot = null
        } else {
            val from = point.start.toEpochSecond()
            slot = if (step == HistoryMath.STEP_DAY) Slot(point.date.toString(), point.date.toString(), label, point, step)
            else Slot(from.toString(), (from + HistoryMath.seconds(step)).toString(), label, point, step)
        }
        hours = null
        load()
    }

    private fun name(by: String, key: String): String =
        if (by == StatsPage.DIM_APPS) AppLabels.resolve(activity, key, -1).label else key

    private fun renderRanking(from: LocalDate, to: LocalDate) {
        val a = activity
        val picked = slot
        val format = pattern("MMMd")
        rankTitle.text = picked?.label ?: if (from == to) from.format(format) else "${from.format(format)} – ${to.format(format)}"
        clear.visibility = visible(picked != null)
        val keys = ranking?.optJSONArray("keys")
        val state = "$dimension|$only|$keys"
        if (state == shownRanking) return
        shownRanking = state
        rows.removeAllViews()
        if (keys == null || keys.length() == 0) {
            val none = Ui.text(a, text(R.string.stats_history_none), 13f, R.color.app_on_surface_variant)
            none.gravity = Gravity.CENTER
            rows.addView(none, Ui.margins(Ui.matchWidth(), a, 0f, 16f, 0f, 12f))
            return
        }
        val items = (0 until keys.length()).map { keys.getJSONObject(it) }
        val top = items.maxOf { it.optLong("upload") + it.optLong("download") }.coerceAtLeast(1L)
        for (item in items) rows.addView(row(item, top), Ui.matchWidth())
    }

    private fun row(item: JSONObject, top: Long): View {
        val a = activity
        val by = dimension
        val key = item.optString("key")
        val up = item.optLong("upload")
        val down = item.optLong("download")
        val chosen = only == by to key
        val row = Ui.horizontal(a)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(Ui.dp(a, 8f), Ui.dp(a, 9f), Ui.dp(a, 8f), Ui.dp(a, 9f))
        row.background = Ui.rounded(if (chosen) Ui.color(a, R.color.app_secondary_container) else 0, Ui.dp(a, 10f).toFloat())
        val icon = ImageView(a)
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        StatsPage.bindIcon(a, icon, by, key, if (by == StatsPage.DIM_APPS) AppLabels.resolve(a, key, -1).packageName else null)
        row.addView(icon, Ui.margins(LinearLayout.LayoutParams(Ui.dp(a, 28f), Ui.dp(a, 28f)), a, 0f, 0f, 12f, 0f))
        val body = Ui.vertical(a)
        val head = Ui.horizontal(a)
        val title: TextView = Ui.single(Ui.text(a, name(by, key), 13.5f, R.color.app_on_surface))
        head.addView(title, Ui.weight(1f))
        head.addView(Ui.text(a, Ui.bytes(up + down), 13f, R.color.app_on_surface), Ui.margins(Ui.wrap(), a, 8f, 0f, 0f, 0f))
        body.addView(head, Ui.matchWidth())
        val detail = "↓ ${Ui.bytes(down)}  ↑ ${Ui.bytes(up)} · " + text(R.string.stats_row_conns, item.optLong("connections"))
        body.addView(Ui.single(Ui.text(a, detail, 11f, R.color.app_on_surface_variant)), Ui.margins(Ui.matchWidth(), a, 0f, 1f, 0f, 5f))
        val bar = StatsPage.ProportionBar(a)
        bar.setRatios(down.toFloat() / top, up.toFloat() / top)
        body.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 5f)))
        row.addView(body, Ui.weight(1f))
        row.isSelected = chosen
        row.setOnClickListener {
            only = if (chosen) null else by to key
            load()
        }
        return row
    }

    private fun record() {
        val a = activity
        Ui.setEnabled(startButton, false)
        val flags = StatsControl.readStored(a, a.statsFlags?.toJson()).copy(persist = true, history = true)
        a.async(
            Work { StatsControl.apply(a, flags) },
            Done { result: StatsControl.ApplyResult ->
                Ui.setEnabled(startButton, true)
                a.onStatsConfigChanged(result.flags)
                a.toast(StatsControl.feedbackMessage(a, result))
                load()
            },
            Done { error: Exception ->
                Ui.setEnabled(startButton, true)
                a.showErrorOrToast(MainActivity.message(error))
            }
        )
    }

    fun confirmDelete() {
        val a = activity
        val dialog = AlertDialog.Builder(a)
            .setTitle(R.string.stats_history_delete)
            .setMessage(R.string.stats_history_delete_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.stats_history_delete_action) { _, _ ->
                val api = a.api()
                a.async(
                    Work { api.send("DELETE", "/stats/history", null) },
                    Done { _: Controller.Result ->
                        a.toast(text(R.string.stats_history_deleted))
                        only = null
                        changed()
                    },
                    Done { error: Exception -> a.showErrorOrToast(MainActivity.message(error)) }
                )
            }
            .create()
        a.track(dialog, null)
        dialog.show()
    }

    companion object {
        private const val CALENDAR = "calendar"
        private const val HOURS = "hours"
        private const val TREND = "trend"
        private const val ROWS = 50
        private val RANGES = mapOf(
            "1" to R.string.stats_history_today, "7" to R.string.stats_history_7d, "30" to R.string.stats_history_30d,
            "90" to R.string.stats_history_90d, "365" to R.string.stats_history_1y
        )
    }
}
