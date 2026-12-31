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
    private var pulsingWanted = false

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
            if (isAttachedToWindow && windowVisibility == VISIBLE && isShown) {
                val fade = ValueAnimator.ofArgb(from, newColor)
                fade.setDuration(Motion.SLOW)
                fade.addUpdateListener(AnimatorUpdateListener { a: ValueAnimator? ->
                    color = a!!.getAnimatedValue() as Int
                    invalidate()
                })
                fade.start()
                color = from
            } else {
                color = newColor
            }
        }
        pulsingWanted = pulsing
        syncPulse()
        invalidate()
    }

    private fun syncPulse() {
        if (!pulsingWanted) {
            if (pulse.isStarted) {
                pulse.cancel()
                phase = 0f
            }
            return
        }
        val visible = isAttachedToWindow && windowVisibility == VISIBLE && isShown
        if (visible && Motion.enabled) {
            if (!pulse.isStarted) pulse.start()
            else if (pulse.isPaused) pulse.resume()
        } else if (pulse.isRunning) {
            pulse.pause()
        }
    }

    override fun onDetachedFromWindow() {
        if (pulse.isRunning) pulse.pause()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncPulse()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncPulse()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncPulse()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = getWidth() / 2f
        val cy = getHeight() / 2f
        val max = min(cx, cy)
        val core = max * 0.42f
        if (pulsingWanted && pulse.isStarted) {
            ring.setColor(color)
            ring.setAlpha((110 * (1 - phase)).toInt())
            canvas.drawCircle(cx, cy, core + (max - core) * phase, ring)
        }
        dot.setColor(color)
        canvas.drawCircle(cx, cy, core, dot)
    }
}
