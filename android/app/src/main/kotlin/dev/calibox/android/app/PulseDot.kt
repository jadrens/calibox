package dev.calibox.android.app

import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

/** Status beacon: a dot that sends out a soft ring while the service is live.  */
internal class PulseDot(context: Context) : View(context) {
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pulse: ValueAnimator = ValueAnimator.ofFloat(0f, 1f)
    private var phase = 0f
    private var color = 0

    init {
        pulse.setDuration(1600)
        pulse.setRepeatCount(ValueAnimator.INFINITE)
        pulse.setInterpolator(DecelerateInterpolator(1.4f))
        pulse.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
            phase = a!!.getAnimatedValue() as Float
            invalidate()
        })
    }

    /** Colour of the dot; pulsing marks a running state.  */
    fun set(newColor: Int, pulsing: Boolean) {
        if (newColor != color) {
            val from = if (color == 0) newColor else color
            val fade = ValueAnimator.ofArgb(from, newColor)
            fade.setDuration(300)
            fade.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
                color = a!!.getAnimatedValue() as Int
                invalidate()
            })
            fade.start()
            color = from
        }
        if (pulsing && !pulse.isStarted()) pulse.start()
        else if (!pulsing && pulse.isStarted()) {
            pulse.cancel()
            phase = 0f
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        pulse.pause()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pulse.isPaused()) pulse.resume()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = getWidth() / 2f
        val cy = getHeight() / 2f
        val max = min(cx, cy)
        val core = max * 0.42f
        if (pulse.isStarted()) {
            ring.setColor(color)
            ring.setAlpha((110 * (1 - phase)).toInt())
            canvas.drawCircle(cx, cy, core + (max - core) * phase, ring)
        }
        dot.setColor(color)
        canvas.drawCircle(cx, cy, core, dot)
    }
}
