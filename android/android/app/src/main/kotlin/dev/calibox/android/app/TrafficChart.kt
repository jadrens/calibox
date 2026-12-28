package dev.calibox.android.app

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.content.Context
import android.graphics.*
import android.view.View
import android.view.animation.LinearInterpolator
import dev.calibox.android.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Last minute of download/upload rates as two smooth lines over gradient fills. New samples
 * glide in from the right and the scale eases to its new step instead of jumping.
 */
internal class TrafficChart(context: Context) : View(context) {
    private val down = LongArray(POINTS)
    private val up = LongArray(POINTS)
    private var count = 0
    private val downLine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val upLine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val downFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val upFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val downColor: Int
    private val upColor: Int
    private val topPad: Float
    private val labelGap: Float
    private val dotRadius: Float
    private val glide: ValueAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = PowerLogic.TRAFFIC_GLIDE_MS
        interpolator = LinearInterpolator()
        addUpdateListener(AnimatorUpdateListener { a: ValueAnimator ->
            progress = a.animatedValue as Float
            invalidate()
        })
    }
    private var progress = 1f
    private var shownScale = 1024f
    private var gradientHeight = 0
    private var cachedScale = -1L
    private var cachedTopLabel = ""
    private var cachedMidLabel = ""

    init {
        val stroke = Ui.dp(context, 2f).toFloat()
        topPad = Ui.dp(context, 14f).toFloat()
        labelGap = Ui.dp(context, 4f).toFloat()
        dotRadius = Ui.dp(context, 4f).toFloat()
        downColor = Ui.color(context, R.color.app_download)
        upColor = Ui.color(context, R.color.app_upload)
        setup(downLine, downFill, downColor, Ui.dp(context, 2.5f).toFloat())
        setup(upLine, upFill, upColor, stroke)
        grid.setColor((Ui.color(context, R.color.app_outline) and 0x00FFFFFF) or 0x80000000.toInt())
        grid.setStrokeWidth(Ui.dp(context, 1f).toFloat())
        label.setColor(Ui.color(context, R.color.app_on_surface_variant))
        label.setTextSize(Ui.dp(context, 10f).toFloat())
        label.setTextAlign(Paint.Align.RIGHT)
        dot.setStyle(Paint.Style.FILL)
    }

    fun add(downRate: Long, upRate: Long) {
        val prevCount = count
        val animate = PowerLogic.shouldAnimateTraffic(down, up, count, downRate, upRate)
        if (count < POINTS) {
            down[count] = downRate
            up[count] = upRate
            count++
        } else {
            System.arraycopy(down, 1, down, 0, POINTS - 1)
            System.arraycopy(up, 1, up, 0, POINTS - 1)
            down[POINTS - 1] = downRate
            up[POINTS - 1] = upRate
        }
        glide.cancel()
        if (animate) {
            progress = 0f
            glide.start()
        } else {
            progress = 1f
            if (prevCount < POINTS) invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        glide.cancel()
        progress = 1f
        super.onDetachedFromWindow()
    }

    private fun shade(fill: Paint, color: Int, top: Float, bottom: Float) {
        fill.setShader(
            LinearGradient(
                0f, top, 0f, bottom,
                (color and 0x00FFFFFF) or 0x55000000, color and 0x00FFFFFF,
                Shader.TileMode.CLAMP
            )
        )
    }

    fun clear() {
        glide.cancel()
        progress = 1f
        count = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val width = getWidth().toFloat()
        val height = getHeight().toFloat()
        val top = topPad
        var max: Long = 1024
        for (i in 0..<count) max = max(max, max(down[i], up[i]))
        // Round the scale up to a readable step so the axis label does not jitter every second.
        var scale: Long = 1024
        while (scale < max) scale *= 2
        // Ease toward the target scale so lines rescale smoothly as the peak changes.
        shownScale += (scale - shownScale) * 0.25f
        if (abs(shownScale - scale) > scale * 0.01f) postInvalidateOnAnimation()
        else shownScale = scale.toFloat()
        if (gradientHeight != height.toInt()) {
            gradientHeight = height.toInt()
            shade(downFill, downColor, top, height)
            shade(upFill, upColor, top, height)
        }
        if (scale != cachedScale) {
            cachedScale = scale
            cachedTopLabel = Ui.rate(scale)
            cachedMidLabel = Ui.rate(scale / 2)
        }
        // Quiet solid rules with the scale on the right, where the newest sample lands.
        val gap = labelGap
        canvas.drawLine(0f, top, width, top, grid)
        canvas.drawLine(0f, (top + height) / 2, width, (top + height) / 2, grid)
        canvas.drawLine(0f, height - 1, width, height - 1, grid)
        canvas.drawText(cachedTopLabel, width, top - gap, label)
        canvas.drawText(cachedMidLabel, width, (top + height) / 2 - gap, label)
        if (count < 2) return
        canvas.save()
        canvas.clipRect(0f, 0f, width, height)
        draw(canvas, up, shownScale, width, height, top, upLine, upFill)
        draw(canvas, down, shownScale, width, height, top, downLine, downFill)
        canvas.restore()
    }

    private fun draw(
        canvas: Canvas, values: LongArray, scale: Float, width: Float, height: Float,
        top: Float, line: Paint, fill: Paint
    ) {
        val step: Float = width / (POINTS - 2)
        // The newest point sits one step past the edge and slides in as the glide runs.
        val offset: Float = (POINTS - count) * step + (1f - progress) * step
        val span = height - top - line.getStrokeWidth()
        path.reset()
        var px = 0f
        var py = 0f
        for (i in 0..<count) {
            val x = offset + (i - 1) * step
            val y = height - line.getStrokeWidth() / 2 - span * min(1f, values[i] / scale)
            if (i == 0) {
                path.moveTo(x, y)
            } else {
                // Monotone-ish smoothing: control points halfway along x keep peaks honest.
                val mid = (px + x) / 2
                path.cubicTo(mid, py, mid, y, x, y)
            }
            px = x
            py = y
        }
        canvas.drawPath(path, line)
        // A dot where the line meets the right edge marks the current rate.
        if (count >= 2 && px > width) {
            val qx = px - step
            val qy = height - line.getStrokeWidth() / 2 - span * min(1f, values[count - 2] / scale)
            val r = dotRadius
            val ex = width - r * 1.5f
            val ey = qy + (py - qy) * ((ex - qx) / (px - qx)).coerceIn(0f, 1f)
            dot.setColor((line.getColor() and 0x00FFFFFF) or 0x40000000)
            canvas.drawCircle(ex, ey, r * 1.5f, dot)
            dot.setColor(line.getColor())
            canvas.drawCircle(ex, ey, r, dot)
        }
        path.lineTo(px, height)
        path.lineTo(offset - step, height)
        path.close()
        canvas.drawPath(path, fill)
    }

    companion object {
        private const val POINTS = 60
        private fun setup(line: Paint, fill: Paint, color: Int, stroke: Float) {
            line.setColor(color)
            line.setStyle(Paint.Style.STROKE)
            line.setStrokeWidth(stroke)
            line.setStrokeJoin(Paint.Join.ROUND)
            line.setStrokeCap(Paint.Cap.ROUND)
            fill.setColor((color and 0x00FFFFFF) or 0x26000000)
            fill.setStyle(Paint.Style.FILL)
        }
    }
}
