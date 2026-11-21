package dev.mihomod.bridge.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import dev.mihomod.bridge.R;

/**
 * Last minute of download/upload rates as two smooth lines over gradient fills. New samples
 * glide in from the right and the scale eases to its new step instead of jumping.
 */
final class TrafficChart extends View {
    private static final int POINTS = 60;
    private final long[] down = new long[POINTS];
    private final long[] up = new long[POINTS];
    private int count;
    private final Paint downLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint upLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint downFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint upFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int downColor;
    private final int upColor;
    private android.animation.ValueAnimator glide;
    private float progress = 1f;
    private float shownScale = 1024;
    private int gradientHeight;

    TrafficChart(Context context) {
        super(context);
        float stroke = Ui.dp(context, 2);
        downColor = Ui.color(context, R.color.app_download);
        upColor = Ui.color(context, R.color.app_upload);
        setup(downLine, downFill, downColor, Ui.dp(context, 2.5f));
        setup(upLine, upFill, upColor, stroke);
        grid.setColor(Ui.color(context, R.color.app_outline));
        grid.setStrokeWidth(Ui.dp(context, 1));
        grid.setPathEffect(new android.graphics.DashPathEffect(new float[]{Ui.dp(context, 3), Ui.dp(context, 4)}, 0));
        label.setColor(Ui.color(context, R.color.app_on_surface_variant));
        label.setTextSize(Ui.dp(context, 10));
    }

    private static void setup(Paint line, Paint fill, int color, float stroke) {
        line.setColor(color);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(stroke);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        fill.setColor((color & 0x00FFFFFF) | 0x26000000);
        fill.setStyle(Paint.Style.FILL);
    }

    void add(long downRate, long upRate) {
        if (count < POINTS) {
            down[count] = downRate;
            up[count] = upRate;
            count++;
        } else {
            System.arraycopy(down, 1, down, 0, POINTS - 1);
            System.arraycopy(up, 1, up, 0, POINTS - 1);
            down[POINTS - 1] = downRate;
            up[POINTS - 1] = upRate;
        }
        if (glide != null) glide.cancel();
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f);
        glide.setDuration(900);
        glide.setInterpolator(new android.view.animation.LinearInterpolator());
        glide.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        glide.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (glide != null) glide.cancel();
        progress = 1f;
        super.onDetachedFromWindow();
    }

    private void shade(Paint fill, int color, float top, float bottom) {
        fill.setShader(new android.graphics.LinearGradient(0, top, 0, bottom,
                (color & 0x00FFFFFF) | 0x55000000, color & 0x00FFFFFF,
                android.graphics.Shader.TileMode.CLAMP));
    }

    void clear() {
        count = 0;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float width = getWidth();
        float height = getHeight();
        float top = Ui.dp(getContext(), 14);
        long max = 1024;
        for (int i = 0; i < count; i++) max = Math.max(max, Math.max(down[i], up[i]));
        // Round the scale up to a readable step so the axis label does not jitter every second.
        long scale = 1024;
        while (scale < max) scale *= 2;
        // Ease toward the target scale so lines rescale smoothly as the peak changes.
        shownScale += (scale - shownScale) * 0.25f;
        if (Math.abs(shownScale - scale) > scale * 0.01f) postInvalidateOnAnimation();
        else shownScale = scale;
        if (gradientHeight != (int) height) {
            gradientHeight = (int) height;
            shade(downFill, downColor, top, height);
            shade(upFill, upColor, top, height);
        }
        canvas.drawLine(0, top, width, top, grid);
        canvas.drawLine(0, (top + height) / 2, width, (top + height) / 2, grid);
        canvas.drawLine(0, height - 1, width, height - 1, grid);
        canvas.drawText(Ui.rate(scale), 0, top - Ui.dp(getContext(), 4), label);
        if (count < 2) return;
        canvas.save();
        canvas.clipRect(0, 0, width, height);
        draw(canvas, up, shownScale, width, height, top, upLine, upFill);
        draw(canvas, down, shownScale, width, height, top, downLine, downFill);
        canvas.restore();
    }

    private void draw(Canvas canvas, long[] values, float scale, float width, float height,
            float top, Paint line, Paint fill) {
        float step = width / (POINTS - 2);
        // The newest point sits one step past the edge and slides in as the glide runs.
        float offset = (POINTS - count) * step + (1f - progress) * step;
        float span = height - top - line.getStrokeWidth();
        path.reset();
        float px = 0;
        float py = 0;
        for (int i = 0; i < count; i++) {
            float x = offset + (i - 1) * step;
            float y = height - line.getStrokeWidth() / 2 - span * Math.min(1f, values[i] / scale);
            if (i == 0) {
                path.moveTo(x, y);
            } else {
                // Monotone-ish smoothing: control points halfway along x keep peaks honest.
                float mid = (px + x) / 2;
                path.cubicTo(mid, py, mid, y, x, y);
            }
            px = x;
            py = y;
        }
        canvas.drawPath(path, line);
        path.lineTo(px, height);
        path.lineTo(offset - step, height);
        path.close();
        canvas.drawPath(path, fill);
    }
}
