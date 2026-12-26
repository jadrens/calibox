package dev.calibox.android.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.animation.ValueAnimator.AnimatorUpdateListener
import android.content.Context
import android.os.Bundle
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.*
import kotlin.math.*

/** Lazy horizontal pages; one continuous position drives both content and navigation.  */
internal class PagePager(context: Context, count: Int, private val listener: Listener) : HorizontalScrollView(context) {
    internal interface Listener {
        fun createPage(index: Int): View?
        fun onProgress(position: Float)
        fun onSelected(index: Int)

        /** While true, horizontal swipes move between parts of the current page instead of pages.  */
        fun swipesInside(): Boolean

        fun swipeInside(direction: Int)
    }

    private val slots: Array<FrameLayout>
    private val slop: Int
    private val minimumVelocity: Int
    private var animation: ValueAnimator? = null
    private var selected = 0
    private var pageWidth = 0
    private var position = 0f
    private var downX = 0f
    private var downY = 0f
    private var vertical = false
    private var dragging = false
    private var flingCalled = false
    private var laidOut = false
    private var innerSwipe = false
    private val innerDistance = (40 * context.resources.displayMetrics.density).toInt()

    init {
        slop = ViewConfiguration.get(context).getScaledTouchSlop()
        minimumVelocity = ViewConfiguration.get(context).getScaledMinimumFlingVelocity()
        setHorizontalScrollBarEnabled(false)
        setOverScrollMode(OVER_SCROLL_NEVER)
        setFillViewport(true)
        setSmoothScrollingEnabled(false)
        val track = LinearLayout(context)
        track.setOrientation(LinearLayout.HORIZONTAL)
        track.setLayoutDirection(LAYOUT_DIRECTION_LTR)
        slots = Array(count) {
            FrameLayout(context).also { slot ->
                slot.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
                slot.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                track.addView(slot, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT))
            }
        }
        addView(
            track, LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT
            )
        )
    }

    val isMoving: Boolean
        get() = dragging || animation != null

    fun select(index: Int, animate: Boolean) {
        val target = PagerMotion.clamp(index.toFloat(), slots!!.size).toInt()
        cancelAnimation()
        ensurePage(target)
        if (!animate || !laidOut || pageWidth == 0) {
            position = target.toFloat()
            scrollTo(target * pageWidth, 0)
            finish(target)
            return
        }
        if (abs(position - target) < .001f) {
            finish(target)
            return
        }
        val next = ValueAnimator.ofFloat(position, target.toFloat())
        animation = next
        next.setDuration(min(420.0, 260 * sqrt(abs(position - target).toDouble()) + 80).toLong())
        next.setInterpolator(PathInterpolator(.2f, 0f, 0f, 1f))
        next.addUpdateListener(AnimatorUpdateListener { value: ValueAnimator? ->
            scrollTo(
                Math.round(value!!.getAnimatedValue() as Float * pageWidth), 0
            )
        })
        next.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animator: Animator) {
                if (animation !== next) return  // A new gesture owns the fractional position now.

                animation = null
                finish(target)
            }
        })
        next.start()
    }

    fun cancelAnimation() {
        val old = animation
        animation = null
        if (old != null) old.cancel()
    }

    private fun ensurePage(index: Int) {
        if (slots!![index].getChildCount() != 0) return
        slots[index].addView(
            listener.createPage(index), LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun finish(index: Int) {
        dragging = false
        selected = index
        position = index.toFloat()
        scrollTo(index * pageWidth, 0)
        for (i in slots!!.indices) {
            if (i != index) slots[i].clearFocus()
            slots[i].setDescendantFocusability(
                if (i == index)
                    FOCUS_AFTER_DESCENDANTS
                else
                    FOCUS_BLOCK_DESCENDANTS
            )
            slots[i].setImportantForAccessibility(
                if (i == index)
                    IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else
                    IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            )
        }
        listener.onProgress(position)
        listener.onSelected(index)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = max(0, MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight())
        if (width != pageWidth) {
            cancelAnimation()
            laidOut = false
            pageWidth = width
            for (slot in slots!!) slot.getLayoutParams().width = width
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!laidOut) {
            laidOut = true
            scrollTo(selected * pageWidth, 0)
        }
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        if (pageWidth == 0 || slots == null) return
        position = PagerMotion.clamp(x / pageWidth.toFloat(), slots.size)
        ensurePage(floor(position.toDouble()).toInt())
        ensurePage(ceil(position.toDouble()).toInt())
        listener.onProgress(position)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.getActionMasked()) {
            MotionEvent.ACTION_DOWN -> {
                val interrupted = animation != null
                cancelAnimation()
                downX = event.getX()
                downY = event.getY()
                vertical = false
                dragging = false
                innerSwipe = false
                val intercepted = super.onInterceptTouchEvent(event)
                return interrupted || intercepted
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.getX() - downX)
                val dy = abs(event.getY() - downY)
                if (!dragging && dy > slop && dy > dx) vertical = true
                if (vertical) return false
                if (!dragging && (dx <= slop || dx <= dy * 1.25f)) return false
                if (!dragging && childOwnsSwipe(
                        getChildAt(0),
                        if (event.getX() < downX) 1 else -1,
                        downX + getScrollX(), downY + getScrollY()
                    )
                ) return false
                if (listener.swipesInside()) {
                    innerSwipe = true
                    return true
                }
                dragging = super.onInterceptTouchEvent(event)
                return dragging
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    private fun childOwnsSwipe(view: View, direction: Int, x: Float, y: Float): Boolean {
        if (view is ViewGroup) {
            val group = view
            for (i in group.getChildCount() - 1 downTo 0) {
                val child = group.getChildAt(i)
                val localX = x + view.getScrollX() - child.getX()
                val localY = y + view.getScrollY() - child.getY()
                if (child.getVisibility() == VISIBLE && localX >= 0 && localY >= 0 && localX < child.getWidth() && localY < child.getHeight() && childOwnsSwipe(
                        child,
                        direction,
                        localX,
                        localY
                    )
                ) return true
            }
        }
        // Single-line labels report horizontal scroll range but never scroll by touch.
        return view is EditText || view is SeekBar
                || (view !is TextView && view.canScrollHorizontally(direction))
    }

    private fun startsInnerSwipe(event: MotionEvent): Boolean {
        if (dragging || vertical || event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val dx = abs(event.x - downX)
        val dy = abs(event.y - downY)
        if (dx <= slop || dx <= dy * 1.25f || !listener.swipesInside()) return false
        innerSwipe = true
        return true
    }

    /** Pages stay put; a long enough swipe moves between parts of the current page.  */
    private fun trackInnerSwipe(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                innerSwipe = false
                val dx = event.x - downX
                if (abs(dx) >= innerDistance) listener.swipeInside(if (dx < 0) 1 else -1)
                if (abs(position - selected) > .001f) select(selected, true)
            }

            MotionEvent.ACTION_CANCEL -> {
                innerSwipe = false
                if (abs(position - selected) > .001f) select(selected, true)
            }
        }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (innerSwipe || startsInnerSwipe(event)) return trackInnerSwipe(event)
        if (event.getActionMasked() == MotionEvent.ACTION_UP) flingCalled = false
        val handled = super.onTouchEvent(event)
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) dragging = true
        if (event.getActionMasked() == MotionEvent.ACTION_UP && !flingCalled) {
            dragging = false
            select(PagerMotion.target(position, 0f, 0f, slots!!.size), true)
        } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            dragging = false
            select(selected, true)
        }
        return handled
    }

    override fun fling(velocityX: Int) {
        flingCalled = true
        dragging = false
        select(PagerMotion.target(position, velocityX.toFloat(), minimumVelocity.toFloat(), slots!!.size), true)
    }

    override fun executeKeyEvent(event: KeyEvent): Boolean {
        if (event.getAction() == KeyEvent.ACTION_DOWN
            && (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT
                    || event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT)
        ) {
            select(selected + (if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1), true)
            return true
        }
        return super.executeKeyEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val handled = super.onGenericMotionEvent(event)
        if (handled && event.getActionMasked() == MotionEvent.ACTION_SCROLL) select(Math.round(position), true)
        return handled
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.setScrollable(true)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        ) {
            val next = selected + (if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
            if (next < 0 || next >= slots!!.size) return false
            select(next, true)
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onDetachedFromWindow() {
        cancelAnimation()
        super.onDetachedFromWindow()
    }
}
