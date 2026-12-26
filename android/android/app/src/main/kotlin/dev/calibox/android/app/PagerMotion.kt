package dev.calibox.android.app

import kotlin.math.*

/** Shared fractional page position for touch settling and navigation rendering.  */
internal object PagerMotion {
    fun clamp(position: Float, count: Int): Float {
        return max(0f, min(count - 1f, position))
    }

    fun target(position: Float, velocity: Float, minimumVelocity: Float, count: Int): Int {
        var page = Math.round(position)
        if (abs(velocity) > minimumVelocity) {
            page = if (velocity > 0f)
                floor((position + .001f).toDouble()).toInt() + 1
            else
                ceil((position - .001f).toDouble()).toInt() - 1
        }
        return clamp(page.toFloat(), count).toInt()
    }

    fun weight(position: Float, index: Int): Float {
        return max(0f, 1f - abs(position - index))
    }
}
