package dev.mihomod.bridge.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

/** Lazy horizontal pages; one continuous position drives both content and navigation. */
final class PagePager extends HorizontalScrollView {
    interface Listener {
        View createPage(int index);
        void onProgress(float position);
        void onSelected(int index);
    }

    private final FrameLayout[] slots;
    private final Listener listener;
    private final int slop;
    private final int minimumVelocity;
    private ValueAnimator animation;
    private int selected;
    private int pageWidth;
    private float position;
    private float downX;
    private float downY;
    private boolean vertical;
    private boolean dragging;
    private boolean flingCalled;
    private boolean laidOut;

    PagePager(Context context, int count, Listener listener) {
        super(context);
        this.listener = listener;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        minimumVelocity = ViewConfiguration.get(context).getScaledMinimumFlingVelocity();
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setFillViewport(true);
        setSmoothScrollingEnabled(false);
        LinearLayout track = new LinearLayout(context);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        slots = new FrameLayout[count];
        for (int i = 0; i < count; i++) {
            slots[i] = new FrameLayout(context);
            slots[i].setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            slots[i].setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            track.addView(slots[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        addView(track, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isMoving() { return dragging || animation != null; }

    void select(int index, boolean animate) {
        int target = (int) PagerMotion.clamp(index, slots.length);
        cancelAnimation();
        ensurePage(target);
        if (!animate || !laidOut || pageWidth == 0) {
            position = target;
            scrollTo(target * pageWidth, 0);
            finish(target);
            return;
        }
        if (Math.abs(position - target) < .001f) {
            finish(target);
            return;
        }
        ValueAnimator next = ValueAnimator.ofFloat(position, target);
        animation = next;
        next.setDuration((long) Math.min(420, 260 * Math.sqrt(Math.abs(position - target)) + 80));
        next.setInterpolator(new PathInterpolator(.2f, 0f, 0f, 1f));
        next.addUpdateListener(value -> scrollTo(
                Math.round((float) value.getAnimatedValue() * pageWidth), 0));
        next.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (animation != next) return; // A new gesture owns the fractional position now.
                animation = null;
                finish(target);
            }
        });
        next.start();
    }

    void cancelAnimation() {
        ValueAnimator old = animation;
        animation = null;
        if (old != null) old.cancel();
    }

    private void ensurePage(int index) {
        if (slots[index].getChildCount() != 0) return;
        slots[index].addView(listener.createPage(index), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void finish(int index) {
        dragging = false;
        selected = index;
        position = index;
        scrollTo(index * pageWidth, 0);
        for (int i = 0; i < slots.length; i++) {
            if (i != index) slots[i].clearFocus();
            slots[i].setDescendantFocusability(i == index ? ViewGroup.FOCUS_AFTER_DESCENDANTS
                    : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            slots[i].setImportantForAccessibility(i == index ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        listener.onProgress(position);
        listener.onSelected(index);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = Math.max(0, MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight());
        if (width != pageWidth) {
            cancelAnimation();
            laidOut = false;
            pageWidth = width;
            for (FrameLayout slot : slots) slot.getLayoutParams().width = width;
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (!laidOut) {
            laidOut = true;
            scrollTo(selected * pageWidth, 0);
        }
    }

    @Override protected void onScrollChanged(int x, int y, int oldX, int oldY) {
        super.onScrollChanged(x, y, oldX, oldY);
        if (pageWidth == 0 || slots == null) return;
        position = PagerMotion.clamp(x / (float) pageWidth, slots.length);
        ensurePage((int) Math.floor(position));
        ensurePage((int) Math.ceil(position));
        listener.onProgress(position);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                boolean interrupted = animation != null;
                cancelAnimation();
                downX = event.getX();
                downY = event.getY();
                vertical = false;
                dragging = false;
                boolean intercepted = super.onInterceptTouchEvent(event);
                return interrupted || intercepted;
            case MotionEvent.ACTION_MOVE:
                float dx = Math.abs(event.getX() - downX);
                float dy = Math.abs(event.getY() - downY);
                if (!dragging && dy > slop && dy > dx) vertical = true;
                if (vertical) return false;
                if (!dragging && (dx <= slop || dx <= dy * 1.25f)) return false;
                if (!dragging && childOwnsSwipe(getChildAt(0),
                        event.getX() < downX ? 1 : -1,
                        downX + getScrollX(), downY + getScrollY())) return false;
                dragging = super.onInterceptTouchEvent(event);
                return dragging;
        }
        return super.onInterceptTouchEvent(event);
    }

    private boolean childOwnsSwipe(View view, int direction, float x, float y) {
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                float localX = x + view.getScrollX() - child.getX();
                float localY = y + view.getScrollY() - child.getY();
                if (child.getVisibility() == VISIBLE && localX >= 0 && localY >= 0
                        && localX < child.getWidth() && localY < child.getHeight()
                        && childOwnsSwipe(child, direction, localX, localY)) return true;
            }
        }
        return view instanceof android.widget.EditText || view instanceof android.widget.SeekBar
                || view.canScrollHorizontally(direction);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) flingCalled = false;
        boolean handled = super.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) dragging = true;
        if (event.getActionMasked() == MotionEvent.ACTION_UP && !flingCalled) {
            dragging = false;
            select(PagerMotion.target(position, 0, 0, slots.length), true);
        } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            dragging = false;
            select(selected, true);
        }
        return handled;
    }

    @Override public void fling(int velocityX) {
        flingCalled = true;
        dragging = false;
        select(PagerMotion.target(position, velocityX, minimumVelocity, slots.length), true);
    }

    @Override public boolean executeKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT
                    || event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            select(selected + (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1), true);
            return true;
        }
        return super.executeKeyEvent(event);
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        boolean handled = super.onGenericMotionEvent(event);
        if (handled && event.getActionMasked() == MotionEvent.ACTION_SCROLL)
            select(Math.round(position), true);
        return handled;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setScrollable(true);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            int next = selected + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1);
            if (next < 0 || next >= slots.length) return false;
            select(next, true);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    @Override protected void onDetachedFromWindow() {
        cancelAnimation();
        super.onDetachedFromWindow();
    }
}
