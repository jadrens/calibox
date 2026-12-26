package dev.calibox.android.app

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.calibox.android.R
import dev.calibox.android.VpnCore
import dev.calibox.android.app.Controller.LineHandler
import dev.calibox.android.app.MainActivity.Done
import dev.calibox.android.app.MainActivity.Work
import dev.calibox.android.app.Ui.QueryListener
import dev.calibox.android.app.Ui.SearchBar
import dev.calibox.android.app.Ui.SegmentListener
import dev.calibox.android.app.Ui.Segmented
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.concurrent.Volatile
import kotlin.math.max

/** Streams /logs; newest entries first, capped so long sessions stay light.  */
internal class LogsPage(activity: MainActivity) : Page(activity) {
    private class Entry(val time: String?, val level: String, val payload: String)

    private val entries = LinkedList<Entry>()
    private val pending = PendingLogs<Entry>(LIMIT)
    private val visibleEntries: MutableList<Entry> = ArrayList<Entry>()
    private val adapter: Adapter = Adapter()
    private val clock: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

    @Volatile
    private var streamVersion = 0
    private val flush = Runnable { this.flush() }
    private var stream: Closeable? = null
    private var streamKey: String? = null
    private var paused = false
    private var filter = QueryFilter.parse("")
    private var empty: TextView? = null
    private var pauseButton: ImageView? = null

    override fun title(): String? {
        return activity.getString(R.string.nav_logs)
    }

    override fun icon(): Int {
        return R.drawable.ic_nav_logs
    }

    override fun build(): View {
        val column = Ui.vertical(activity)
        val levels = Segmented(activity).options(
            arrayOf<String>("debug", "info", "warning", "error"),
            arrayOf<String>("Debug", "Info", "Warning", "Error")
        ).listener(SegmentListener { value: String? ->
            Prefs.get(activity).edit().putString(Prefs.LOG_LEVEL, value).apply()
            // Entries of the old level would otherwise stay mixed into the new view.
            entries.clear()
            pending.clear()
            apply()
            restart()
        })
        levels.select(level())
        column.addView(levels, Ui.margins(Ui.matchWidth(), activity, 16f, 4f, 16f, 8f))
        val search = SearchBar(activity, activity.getString(R.string.logs_filter))
            .listener(QueryListener { text: String ->
                filter = QueryFilter.parse(text)
                apply()
            })
        column.addView(search, Ui.margins(Ui.matchWidth(), activity, 16f, 0f, 16f, 8f))
        empty = Ui.text(
            activity, activity.getString(R.string.logs_waiting), 14f,
            R.color.app_on_surface_variant
        )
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
            activity.getString(R.string.logs_pause)
        )
        pauseButton!!.setOnClickListener(View.OnClickListener { v: View? ->
            paused = !paused
            pauseButton!!.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
            if (!paused) flush()
        })
        val load = Ui.iconButton(
            activity, R.drawable.ic_refresh,
            activity.getString(R.string.logs_load_file)
        )
        load.setOnClickListener(View.OnClickListener { v: View? -> loadFile() })
        val clear = Ui.iconButton(
            activity, R.drawable.ic_delete,
            activity.getString(R.string.logs_clear)
        )
        clear.setOnClickListener(View.OnClickListener { v: View? ->
            entries.clear()
            pending.clear()
            apply()
        })
        bar.addView(load)
        bar.addView(pauseButton)
        bar.addView(clear)
    }

    /**
     * Shows the tail of the kernel's log file as a snapshot and pauses the live stream, so it
     * works even when the controller's /logs stream does not.
     */
    private fun loadFile() {
        val vpn = VpnCore.vpnMode(activity)
        val vpnLogs = VpnCore.logFiles(activity)
        activity.async<String?>(Work { if (vpn) history(vpnLogs) else rootHistory() }, Done { text: String? ->
            val loaded: MutableList<Entry> = Companion.parse(text!!)
            paused = true
            if (pauseButton != null) pauseButton!!.setImageResource(R.drawable.ic_play)
            pending.clear()
            entries.clear()
            for (entry in loaded) entries.addFirst(entry)
            apply()
            activity.toast(
                if (loaded.isEmpty())
                    activity.getString(R.string.logs_file_empty)
                else
                    activity.getString(R.string.logs_file_loaded, loaded.size)
            )
        }, Done { e: Exception ->
            activity.toast(
                activity.getString(
                    R.string.logs_file_failed,
                    MainActivity.message(e)
                )
            )
        })
    }

    private fun level(): String? {
        return Prefs.get(activity).getString(Prefs.LOG_LEVEL, "info")
    }

    override fun onShow() {
        val api = activity.api()
        val key = api.describe() + "|" + api.secret + "|" + level()
        if (stream != null && key == streamKey) return
        restart()
    }

    override fun onHide() {
        // The stream only lives while the tab is visible; the buffer survives.
        stop()
    }

    override fun onEndpointChanged() {
        if (activity.isActive(this)) restart()
    }

    private fun restart() {
        stop()
        val version = streamVersion
        val api = activity.api()
        streamKey = api.describe() + "|" + api.secret + "|" + level()
        // The core sends no response until the first entry of this level, so a quiet level gives
        // no sign of success; drop the failure note from the previous attempt instead.
        if (empty != null && entries.isEmpty()) empty!!.setText(R.string.logs_waiting)
        stream = api.stream("/logs?level=" + level(), 0, LineHandler { line: String? ->
            if (version != streamVersion) return@LineHandler
            try {
                val value = JSONObject(line)
                val entry = Entry(
                    clock.format(LocalTime.now()), value.optString("type"),
                    value.optString("payload")
                )
                if (pending.offer(entry)) activity.main.postDelayed(flush, 250)
            } catch (ignored: Exception) {
            }
        }, Runnable {
            activity.main.post(Runnable {
                if (version != streamVersion) return@Runnable
                if (!activity.isActive(this)) return@Runnable
                stream = null
                if (entries.isEmpty()) empty!!.setText(R.string.logs_stream_failed)
                activity.main.postDelayed(Runnable {
                    if (activity.isActive(this) && stream == null) restart()
                }, 3000)
            })
        })
    }

    private fun stop() {
        streamVersion++
        if (stream != null) {
            try {
                stream!!.close()
            } catch (ignored: IOException) {
            }
        }
        stream = null
    }

    private fun flush() {
        val drained = pending.drain(paused)
        // Back to live: the history snapshot makes way for the stream.
        if (!paused && entries.size > LIMIT) entries.clear()
        for (entry in drained) entries.addFirst(entry)
        if (paused) return
        while (entries.size > LIMIT) entries.removeLast()
        apply()
    }

    private fun apply() {
        visibleEntries.clear()
        for (entry in entries) {
            if (filter.isEmpty() || filter.matches(mapOf("level" to entry.level, "msg" to entry.payload)))
                visibleEntries.add(entry)
        }
        if (empty != null) {
            empty!!.setVisibility(if (visibleEntries.isEmpty()) View.VISIBLE else View.GONE)
            if (visibleEntries.isEmpty()) empty!!.setText(if (entries.isEmpty()) R.string.logs_waiting else R.string.logs_no_match)
        }
        adapter.notifyDataSetChanged()
    }

    private fun levelColor(level: String): Int {
        when (level) {
            "error" -> return Ui.color(activity, R.color.app_error)
            "warning" -> return Ui.color(activity, R.color.app_warn)
            "debug" -> return Ui.color(activity, R.color.app_on_surface_variant)
            else -> return Ui.color(activity, R.color.app_primary)
        }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int {
            return visibleEntries.size
        }

        override fun getItem(position: Int): Any {
            return visibleEntries.get(position)
        }

        override fun getItemId(position: Int): Long {
            return position.toLong()
        }

        override fun isEnabled(position: Int): Boolean {
            return false
        }

        override fun getView(position: Int, convert: View?, parent: ViewGroup?): View {
            val view: TextView
            if (convert is TextView) {
                view = convert
            } else {
                view = Ui.text(activity, "", 12f, R.color.app_on_surface)
                view.setTextIsSelectable(false)
                view.setLayoutParams(
                    AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                view.setPadding(
                    Ui.dp(activity, 4f), Ui.dp(activity, 6f), Ui.dp(activity, 4f),
                    Ui.dp(activity, 6f)
                )
            }
            val entry = visibleEntries.get(position)
            val text = SpannableStringBuilder()
            text.append(entry.time).append("  ")
            text.setSpan(
                ForegroundColorSpan(Ui.color(activity, R.color.app_on_surface_variant)),
                0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            val start = text.length
            text.append(entry.level.uppercase())
            text.setSpan(
                ForegroundColorSpan(levelColor(entry.level)), start, text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            text.setSpan(
                StyleSpan(Typeface.BOLD), start, text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            text.append("  ").append(entry.payload)
            view.setText(text)
            view.setBackgroundColor(if (position % 2 == 0) 0 else Ui.color(activity, R.color.app_surface))
            return view
        }
    }

    companion object {
        private const val LIMIT = 1500

        /** Written by caliboxd from the kernel's stdout (root mode).  */
        private const val ROOT_LOG = "/data/adb/calibox/calibox.log"

        /** logrus text lines: time="2026-11-08T10:41:24.1+08:00" level=info msg="..."  */
        private val LOG_LINE: Pattern = Pattern.compile(
            "^time=\"([^\"]*)\" level=(\\w+) msg=\"(.*)\"$"
        )

        /** tracing_subscriber::fmt lines: 2026-12-17T05:00:00.123456Z  INFO target: msg  */
        private val TRACING_LINE: Pattern = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2}T[0-9:.]+(?:Z|[+-]\\d{2}:\\d{2}))\\s+(TRACE|DEBUG|INFO|WARN|WARNING|ERROR)\\s+(.*)$"
        )
        private val ANSI_ESCAPE: Pattern = Pattern.compile("\u001B\\[[;\\d]*[A-Za-z]")

        /** Entries read from the log files: about a week of info-level logs.  */
        private const val HISTORY = 20000
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
        private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.ROOT)

        @Throws(IOException::class)
        private fun rootHistory(): String? {
            val files = (5 downTo 1).joinToString(" ") { ROOT_LOG + "." + it } + " " + ROOT_LOG
            val result = Root.run("cat " + files + " 2>/dev/null | tail -n " + HISTORY, 30)
            return result.output
        }

        /** The files back to back, trimmed to the last 4 MiB, which covers HISTORY lines.  */
        @Throws(IOException::class)
        private fun history(files: List<File>): String {
            val text = StringBuilder()
            for (file in files) if (file.isFile()) text.append(file.readText(StandardCharsets.UTF_8))
            val start = max(0, text.length - 4 * 1024 * 1024)
            // Drop the partial first line when the window starts mid-file.
            return if (start == 0) text.toString()
            else text.substring(text.indexOf("\n", start) + 1)
        }

        /** Local time, with the date for entries from before today.  */
        private fun localTime(stamp: String): String {
            return try {
                val time = OffsetDateTime.parse(stamp).atZoneSameInstant(ZoneId.systemDefault())
                (if (time.toLocalDate() == LocalDate.now()) TIME else DATE_TIME).format(time)
            } catch (e: DateTimeParseException) {
                stamp
            }
        }

        private fun parse(text: String): MutableList<Entry> {
            val result = ArrayList<Entry>()
            for (rawLine in text.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                val line = ANSI_ESCAPE.matcher(rawLine).replaceAll("").trim { it <= ' ' }
                if (line.isEmpty()) continue
                val logrus: Matcher = LOG_LINE.matcher(line)
                if (logrus.matches()) {
                    result.add(Entry(localTime(logrus.group(1)), logrus.group(2), unescape(logrus.group(3))))
                    continue
                }
                val tracing: Matcher = TRACING_LINE.matcher(line)
                if (tracing.matches()) {
                    val lvl = when (tracing.group(2)) {
                        "WARN", "WARNING" -> "warning"
                        "TRACE" -> "debug"
                        else -> tracing.group(2).lowercase(Locale.ROOT)
                    }
                    result.add(Entry(localTime(tracing.group(1)), lvl, tracing.group(3)))
                } else {
                    result.add(Entry("", "", line))
                }
            }
            val extra: Int = result.size - HISTORY
            return if (extra > 0) result.subList(extra, result.size) else result
        }

        private fun unescape(value: String): String {
            val out = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value.get(i)
                if (c == '\\' && i + 1 < value.length) {
                    val next = value.get(++i)
                    out.append(if (next == 'n') '\n' else if (next == 't') '\t' else next)
                } else {
                    out.append(c)
                }
                i++
            }
            return out.toString()
        }
    }
}
