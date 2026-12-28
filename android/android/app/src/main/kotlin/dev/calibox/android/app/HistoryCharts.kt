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
import java.util.Locale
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
    private var grid: Array<HistoryMath.Point?> = emptyArray()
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
    private val radius = Ui.dp(context, 3f).toFloat()
    private val hourLabels = Array(4) { String.format(Locale.ROOT, "%02d", it * 6) }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var side = 0f
    private var downX = 0f
    private var downY = 0f

    fun show(days: List<LocalDate>, labels: List<String>, points: List<HistoryMath.Point>, selected: HistoryMath.Point?) {
        val resize = days.size != this.days.size
        this.days = days
        this.labels = labels
        this.selected = selected
        val dayIndex = HashMap<LocalDate, Int>(days.size)
        for (i in days.indices) dayIndex[days[i]] = i
        val nextGrid = arrayOfNulls<HistoryMath.Point>(days.size * 24)
        for (p in points) {
            val di = dayIndex[p.date] ?: continue
            val slot = PowerLogic.heatmapCellIndex(di, p.start.hour, days.size)
            if (slot >= 0) nextGrid[slot] = p
        }
        grid = nextGrid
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
        for (idx in hourLabels.indices) {
            val h = idx * 6
            canvas.drawText(hourLabels[idx], side + column * (h + .5f), header - gap * 3, label)
        }
        label.textAlign = Paint.Align.LEFT
        val dayCount = days.size
        for (i in 0 until dayCount) {
            val y = header + i * row
            if (dayCount <= 7 || (dayCount - 1 - i) % 2 == 0) {
                canvas.drawText(labels[i], 0f, y + row / 2 - (label.ascent() + label.descent()) / 2, label)
            }
            for (h in 0 until 24) {
                val slot = PowerLogic.heatmapCellIndex(i, h, dayCount)
                val point = if (slot >= 0) grid[slot] else null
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
        if (downY < header || downX < side) return true
        val dayIdx = ((downY - header) / rowHeight()).toInt()
        val hour = ((downX - side) / ((width - side) / 24f)).toInt()
        val slot = PowerLogic.heatmapCellIndex(dayIdx, hour, days.size)
        if (slot >= 0) grid[slot]?.let(onPick)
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
    private val surfaceColor = Ui.color(context, R.color.app_surface)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Ui.dp(context, 2f).toFloat()
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inset = Ui.dp(context, 5f).toFloat()
    private val head = Ui.dp(context, 16f).toFloat()
    private val bottomPad = Ui.dp(context, 20f).toFloat()
    private val gap = Ui.dp(context, 4f).toFloat()
    private val dotOuter = Ui.dp(context, 6f).toFloat()
    private val dotInner = Ui.dp(context, 4f).toFloat()
    private var shaderHeight = -1
    private var downShader: LinearGradient? = null
    private var upShader: LinearGradient? = null
    private var topLabel = ""
    private var midLabel = ""

    fun show(points: List<HistoryMath.Point>, selected: HistoryMath.Point?, format: (HistoryMath.Point) -> String) {
        this.points = points
        this.format = format
        this.selected = points.indexOfFirst { it.start == selected?.start }
        top = HistoryMath.niceMax(points.maxOfOrNull { max(it.upload, it.download) } ?: 0L)
        topLabel = Ui.bytes(top)
        midLabel = Ui.bytes(top / 2)
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), Ui.dp(context, 190f))
    }

    private fun base(): Float = height - bottomPad
    private fun x(i: Int): Float =
        if (points.size < 2) width / 2f else inset + (width - 2 * inset) * i / (points.size - 1)

    private fun y(value: Long): Float = base() - (base() - head) * (value.toFloat() / top)

    private fun ensureShaders() {
        if (shaderHeight == height) return
        shaderHeight = height
        val bottom = base()
        downShader = LinearGradient(
            0f, head, 0f, bottom,
            (downColor and 0x00FFFFFF) or 0x40000000, downColor and 0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        upShader = LinearGradient(
            0f, head, 0f, bottom,
            (upColor and 0x00FFFFFF) or 0x40000000, upColor and 0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) return
        ensureShaders()
        val w = width.toFloat()
        label.textAlign = Paint.Align.RIGHT
        val yTop = y(top)
        val yMid = y(top / 2)
        val yZero = y(0L)
        canvas.drawLine(0f, yTop, w, yTop, grid)
        canvas.drawText(topLabel, w, yTop - gap, label)
        canvas.drawLine(0f, yMid, w, yMid, grid)
        if (top / 2 > 0) canvas.drawText(midLabel, w, yMid - gap, label)
        canvas.drawLine(0f, yZero, w, yZero, grid)

        val last = points.size - 1
        val labelY = height - gap
        if (last == 0) {
            label.textAlign = Paint.Align.CENTER
            canvas.drawText(format(points[0]), w / 2f, labelY, label)
        } else {
            label.textAlign = Paint.Align.LEFT
            canvas.drawText(format(points[0]), 0f, labelY, label)
            val midIdx = last / 2
            if (midIdx > 0 && midIdx < last) {
                label.textAlign = Paint.Align.CENTER
                canvas.drawText(format(points[midIdx]), x(midIdx), labelY, label)
            }
            label.textAlign = Paint.Align.RIGHT
            canvas.drawText(format(points[last]), w, labelY, label)
        }
        draw(canvas, downColor, downShader) { it.download }
        draw(canvas, upColor, upShader) { it.upload }
        val pick = points.getOrNull(selected) ?: return
        canvas.drawLine(x(selected), head, x(selected), base(), label)
        mark(canvas, pick.download, downColor)
        mark(canvas, pick.upload, upColor)
    }

    private fun mark(canvas: Canvas, value: Long, color: Int) {
        dot.color = surfaceColor
        canvas.drawCircle(x(selected), y(value), dotOuter, dot)
        dot.color = color
        canvas.drawCircle(x(selected), y(value), dotInner, dot)
    }

    private fun draw(canvas: Canvas, color: Int, shader: LinearGradient?, value: (HistoryMath.Point) -> Long) {
        if (points.size == 1) {
            dot.color = color
            canvas.drawCircle(x(0), y(value(points[0])), dotInner, dot)
            return
        }
        path.reset()
        for (i in points.indices) {
            val px = x(i)
            val py = y(value(points[i]))
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        line.color = color
        canvas.drawPath(path, line)
        path.lineTo(x(points.size - 1), base())
        path.lineTo(x(0), base())
        path.close()
        area.shader = shader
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
