package dev.mihomod.bridge.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Status beacon: a dot that sends out a soft ring while the service is live. */
final class PulseDot extends View {
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator pulse = ValueAnimator.ofFloat(0f, 1f);
    private float phase;
    private int color;

    PulseDot(Context context) {
        super(context);
        pulse.setDuration(1600);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setInterpolator(new DecelerateInterpolator(1.4f));
        pulse.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    /** Colour of the dot; pulsing marks a running state. */
    void set(int newColor, boolean pulsing) {
        if (newColor != color) {
            int from = color == 0 ? newColor : color;
            ValueAnimator fade = ValueAnimator.ofArgb(from, newColor);
            fade.setDuration(300);
            fade.addUpdateListener(a -> {
                color = (int) a.getAnimatedValue();
                invalidate();
            });
            fade.start();
            color = from;
        }
        if (pulsing && !pulse.isStarted()) pulse.start();
        else if (!pulsing && pulse.isStarted()) {
            pulse.cancel();
            phase = 0;
        }
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        pulse.pause();
        super.onDetachedFromWindow();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (pulse.isPaused()) pulse.resume();
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float max = Math.min(cx, cy);
        float core = max * 0.42f;
        if (pulse.isStarted()) {
            ring.setColor(color);
            ring.setAlpha((int) (110 * (1 - phase)));
            canvas.drawCircle(cx, cy, core + (max - core) * phase, ring);
        }
        dot.setColor(color);
        canvas.drawCircle(cx, cy, core, dot);
    }
}
