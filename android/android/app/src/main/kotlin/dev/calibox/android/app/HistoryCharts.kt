package dev.calibox.android.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.calibox.android.R
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object Heat {
    const val LEVELS = 5
    private val SHARE = floatArrayOf(0f, .16f, .34f, .54f, .76f, 1f)

    fun color(context: Context, level: Int): Int {
        if (level <= 0) return Ui.color(context, R.color.app_surface_variant)
        return Palette.blend(Ui.color(context, R.color.app_primary), Ui.color(context, R.color.app_surface), SHARE[level])
    }

    fun textOn(context: Context, background: Int): Int {
        fun contrast(a: Int): Float {
            val x = Color.luminance(a) + .05f
            val y = Color.luminance(background) + .05f
            return max(x, y) / min(x, y)
        }
        val dark = Ui.color(context, R.color.app_on_surface)
        val light = Ui.color(context, R.color.app_on_primary)
        return if (contrast(dark) >= contrast(light)) dark else light
    }
}

private fun labelPaint(context: Context): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Ui.color(context, R.color.app_on_surface_variant)
    textSize = 10f * context.resources.displayMetrics.scaledDensity
}

private fun gridPaint(context: Context): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Ui.color(context, R.color.app_outline)
    strokeWidth = max(1, Ui.dp(context, 1f)).toFloat()
}

/** One row per day and one column per hour. */
internal class HoursHeatmap(context: Context, private val onPick: (HistoryMath.Point) -> Unit) : View(context) {
    private var days: List<LocalDate> = emptyList()
    private var labels: List<String> = emptyList()
    private var cells: Map<Pair<LocalDate, Int>, HistoryMath.Point> = emptyMap()
    private var top = 0L
    private var selected: HistoryMath.Point? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Ui.dp(context, 2f).toFloat()
        color = Ui.color(context, R.color.app_on_surface)
    }
    private val label = labelPaint(context)
    private val colors = IntArray(Heat.LEVELS + 1) { Heat.color(context, it) }
    private val rect = RectF()
    private val gap = Ui.dp(context, 2f).toFloat()
    private val header = Ui.dp(context, 18f).toFloat()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var side = 0f
    private var downX = 0f
    private var downY = 0f

    fun show(days: List<LocalDate>, labels: List<String>, points: List<HistoryMath.Point>, selected: HistoryMath.Point?) {
        val resize = days.size != this.days.size
        this.days = days
        this.labels = labels
        this.selected = selected
        cells = points.associateBy { it.date to it.start.hour }
        top = points.maxOfOrNull { it.total } ?: 0L
        side = (labels.maxOfOrNull { label.measureText(it) } ?: 0f) + Ui.dp(context, 8f)
        if (resize) requestLayout()
        invalidate()
    }

    private fun rowHeight(): Float = Ui.dp(context, if (days.size <= 7) 28f else 20f).toFloat()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (header + rowHeight() * days.size).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        val column = (width - side) / 24f
        val row = rowHeight()
        label.textAlign = Paint.Align.CENTER
        for (h in 0 until 24 step 6) canvas.drawText(String.format("%02d", h), side + column * (h + .5f), header - gap * 3, label)
        label.textAlign = Paint.Align.LEFT
        val radius = Ui.dp(context, 3f).toFloat()
        for ((i, day) in days.withIndex()) {
            val y = header + i * row
            if (days.size <= 7 || (days.size - 1 - i) % 2 == 0) {
                canvas.drawText(labels[i], 0f, y + row / 2 - (label.ascent() + label.descent()) / 2, label)
            }
            for (h in 0 until 24) {
                val point = cells[day to h]
                rect.set(side + h * column, y, side + (h + 1) * column - gap, y + row - gap)
                fill.color = colors[HistoryMath.heatLevel(point?.total ?: 0L, top)]
                canvas.drawRoundRect(rect, radius, radius, fill)
                if (point != null && point.start == selected?.start) canvas.drawRoundRect(rect, radius, radius, ring)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_UP -> if (hypot(event.x - downX, event.y - downY) <= slop) performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        val day = days.getOrNull(((downY - header) / rowHeight()).toInt())
        val hour = ((downX - side) / ((width - side) / 24f)).toInt()
        if (day == null || downY < header || downX < side) return true
        cells[day to hour]?.let(onPick)
        return true
    }
}

/** The 24 hours of one day: download at the bottom, upload stacked on it. */
internal class DayBars(context: Context) : View(context) {
    private val hours = arrayOfNulls<HistoryMath.Point>(24)
    private var top = 1024L
    private val down = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.color(context, R.color.app_download) }
    private val up = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.color(context, R.color.app_upload) }
    private val grid = gridPaint(context)
    private val label = labelPaint(context)

    fun show(points: List<HistoryMath.Point>) {
        hours.fill(null)
        for (p in points) hours[p.start.hour] = p
        top = HistoryMath.niceMax(points.maxOfOrNull { it.total } ?: 0L)
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), Ui.dp(context, 140f))
    }

    override fun onDraw(canvas: Canvas) {
        val head = Ui.dp(context, 16f).toFloat()
        val base = height - Ui.dp(context, 18f).toFloat()
        val gap = Ui.dp(context, 2f).toFloat()
        val column = width / 24f
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(Ui.bytes(top), width.toFloat(), head - gap * 2, label)
        canvas.drawLine(0f, head, width.toFloat(), head, grid)
        label.textAlign = Paint.Align.CENTER
        for (h in 0 until 24) {
            val left = h * column + gap / 2
            val right = (h + 1) * column - gap / 2
            if (h % 6 == 0) canvas.drawText(String.format("%02d", h), (left + right) / 2, height - gap, label)
            val p = hours[h] ?: continue
            val scale = (base - head) / top
            val middle = base - p.download * scale
            canvas.drawRect(left, middle, right, base, down)
            val end = middle - p.upload * scale
            if (middle - end > gap * 1.5f) canvas.drawRect(left, end, right, middle - gap / 2, up)
        }
        canvas.drawLine(0f, base, width.toFloat(), base, grid)
    }
}

/** Download and upload over time. A tap or drag picks a period. */
internal class TrendChart(context: Context, private val onPick: (HistoryMath.Point, Boolean) -> Unit) : View(context) {
    private var points: List<HistoryMath.Point> = emptyList()
    private var format: (HistoryMath.Point) -> String = { "" }
    private var top = 1024L
    private var selected = -1
    private val grid = gridPaint(context)
    private val label = labelPaint(context)
    private val path = Path()
    private val downColor = Ui.color(context, R.color.app_download)
    private val upColor = Ui.color(context, R.color.app_upload)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Ui.dp(context, 2f).toFloat()
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    fun show(points: List<HistoryMath.Point>, selected: HistoryMath.Point?, format: (HistoryMath.Point) -> String) {
        this.points = points
        this.format = format
        this.selected = points.indexOfFirst { it.start == selected?.start }
        top = HistoryMath.niceMax(points.maxOfOrNull { max(it.upload, it.download) } ?: 0L)
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), Ui.dp(context, 190f))
    }

    private val inset = Ui.dp(context, 5f).toFloat()
    private val head = Ui.dp(context, 16f).toFloat()
    private fun base(): Float = height - Ui.dp(context, 20f).toFloat()
    private fun x(i: Int): Float =
        if (points.size < 2) width / 2f else inset + (width - 2 * inset) * i / (points.size - 1)

    private fun y(value: Long): Float = base() - (base() - head) * (value.toFloat() / top)

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) return
        val gap = Ui.dp(context, 4f).toFloat()
        label.textAlign = Paint.Align.RIGHT
        for (value in longArrayOf(top, top / 2, 0L)) {
            canvas.drawLine(0f, y(value), width.toFloat(), y(value), grid)
            if (value > 0) canvas.drawText(Ui.bytes(value), width.toFloat(), y(value) - gap, label)
        }
        val last = points.size - 1
        for (i in if (last == 0) listOf(0) else listOf(0, last / 2, last).distinct()) {
            label.textAlign = if (last == 0) Paint.Align.CENTER else when (i) {
                0 -> Paint.Align.LEFT
                last -> Paint.Align.RIGHT
                else -> Paint.Align.CENTER
            }
            val at = if (last == 0) width / 2f else if (i == 0) 0f else if (i == last) width.toFloat() else x(i)
            canvas.drawText(format(points[i]), at, height - gap, label)
        }
        draw(canvas, downColor) { it.download }
        draw(canvas, upColor) { it.upload }
        val pick = points.getOrNull(selected) ?: return
        canvas.drawLine(x(selected), head, x(selected), base(), label)
        mark(canvas, pick.download, downColor)
        mark(canvas, pick.upload, upColor)
    }

    private fun mark(canvas: Canvas, value: Long, color: Int) {
        dot.color = Ui.color(context, R.color.app_surface)
        canvas.drawCircle(x(selected), y(value), Ui.dp(context, 6f).toFloat(), dot)
        dot.color = color
        canvas.drawCircle(x(selected), y(value), Ui.dp(context, 4f).toFloat(), dot)
    }

    private fun draw(canvas: Canvas, color: Int, value: (HistoryMath.Point) -> Long) {
        if (points.size == 1) {
            dot.color = color
            canvas.drawCircle(x(0), y(value(points[0])), Ui.dp(context, 4f).toFloat(), dot)
            return
        }
        path.reset()
        for ((i, p) in points.withIndex()) if (i == 0) path.moveTo(x(i), y(value(p))) else path.lineTo(x(i), y(value(p)))
        line.color = color
        canvas.drawPath(path, line)
        path.lineTo(x(points.size - 1), base())
        path.lineTo(x(0), base())
        path.close()
        area.shader = LinearGradient(
            0f, head, 0f, base(), (color and 0x00FFFFFF) or 0x40000000, color and 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.drawPath(path, area)
    }

    /** Keeps horizontal drags here; the pager would otherwise change the page. */
    override fun canScrollHorizontally(direction: Int): Boolean = points.size > 1

    private var pressX = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pressX = event.x
            MotionEvent.ACTION_MOVE -> if (abs(event.x - pressX) > ViewConfiguration.get(context).scaledTouchSlop) {
                parent?.requestDisallowInterceptTouchEvent(true)
                pick(event.x, false)
            }
            MotionEvent.ACTION_UP -> {
                pressX = event.x
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        pick(pressX, true)
        return true
    }

    private fun pick(at: Float, done: Boolean) {
        val index = if (points.size < 2) 0 else
            ((at - inset) / (width - 2 * inset) * (points.size - 1)).roundToInt().coerceIn(0, points.size - 1)
        selected = index
        invalidate()
        onPick(points[index], done)
    }
}
