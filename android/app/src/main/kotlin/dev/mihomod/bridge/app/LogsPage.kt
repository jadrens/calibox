package dev.mihomod.bridge.app

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.mihomod.bridge.R
import dev.mihomod.bridge.VpnCore
import dev.mihomod.bridge.app.Controller.LineHandler
import dev.mihomod.bridge.app.MainActivity.Done
import dev.mihomod.bridge.app.MainActivity.Work
import dev.mihomod.bridge.app.Ui.QueryListener
import dev.mihomod.bridge.app.Ui.SearchBar
import dev.mihomod.bridge.app.Ui.SegmentListener
import dev.mihomod.bridge.app.Ui.Segmented
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.time.LocalTime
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
    private var filter = ""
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
                filter = text!!.trim { it <= ' ' }.lowercase()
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
        val vpnLog = VpnCore.log(activity)
        activity.async<String?>(Work { if (vpn) tail(vpnLog) else rootTail() }, Done { text: String? ->
            val loaded: MutableList<Entry> = Companion.parse(text!!)
            paused = true
            if (pauseButton != null) pauseButton!!.setImageResource(R.drawable.ic_play)
            pending.clear()
            entries.clear()
            for (entry in loaded) entries.addFirst(entry)
            while (entries.size > LIMIT) entries.removeLast()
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
        // mihomo sends no response until the first entry of this level, so a quiet level gives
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
        for (entry in pending.drain(paused)) entries.addFirst(entry)
        if (paused) return
        while (entries.size > LIMIT) entries.removeLast()
        apply()
    }

    private fun apply() {
        visibleEntries.clear()
        for (entry in entries) {
            if (filter.isEmpty() || entry.payload.lowercase().contains(filter)
                || entry.level.contains(filter)
            ) visibleEntries.add(entry)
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

        /** Written by mihomod from the kernel's stdout (root mode).  */
        private const val ROOT_LOG = "/data/adb/mihomo/mihomo.log"

        /** logrus text lines: time="2026-11-08T10:41:24.1+08:00" level=info msg="..."  */
        private val LOG_LINE: Pattern = Pattern.compile(
            "^time=\"[^\"]*T(\\d{2}:\\d{2}:\\d{2})[^\"]*\" level=(\\w+) msg=\"(.*)\"$"
        )

        @Throws(IOException::class)
        private fun rootTail(): String? {
            val result = Root.run(
                ("[ -f " + ROOT_LOG + " ] && tail -n " + LIMIT + " "
                        + ROOT_LOG), 15
            )
            // A missing file (exit 1, no output) just means nothing was written yet.
            if (!result.ok() && !result.output.trim { it <= ' ' }
                    .isEmpty()) throw IOException(result.output.trim { it <= ' ' })
            return result.output
        }

        /** Last 512 KiB of the file, which covers LIMIT lines of typical length.  */
        @Throws(IOException::class)
        private fun tail(file: File): String {
            if (!file.isFile()) return ""
            RandomAccessFile(file, "r").use { input ->
                val start = max(0, input.length() - 512 * 1024)
                val bytes = ByteArray((input.length() - start).toInt())
                input.seek(start)
                input.readFully(bytes)
                var text = String(bytes, StandardCharsets.UTF_8)
                // Drop the partial first line when the window starts mid-file.
                if (start > 0) text = text.substring(text.indexOf('\n') + 1)
                return text
            }
        }

        private fun parse(text: String): MutableList<Entry> {
            val result = ArrayList<Entry>()
            for (line in text.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()) {
                var line = line
                line = line.trim { it <= ' ' }
                if (line.isEmpty()) continue
                val match: Matcher = LOG_LINE.matcher(line)
                if (match.matches()) {
                    result.add(Entry(match.group(1), match.group(2), unescape(match.group(3))))
                } else {
                    result.add(Entry("", "", line))
                }
            }
            val extra: Int = result.size - LIMIT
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
