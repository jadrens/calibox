package dev.calibox.android.app

import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator

/** The timings all animations share. The system's animator scale applies on top of them. */
internal object Motion {
    /** Feedback to a touch, and what leaves. */
    const val FAST = 150L

    /** Changes in place. */
    const val BASE = 220L

    /** What moves or grows. */
    const val SLOW = 320L

    val STANDARD = PathInterpolator(0.2f, 0f, 0f, 1f)
    val OUT = DecelerateInterpolator(2f)
    val SPRING = OvershootInterpolator(1.5f)

    /** False when the system removes animations. What repeats without end must not start then. */
    val enabled: Boolean
        get() = ValueAnimator.areAnimatorsEnabled()
}
