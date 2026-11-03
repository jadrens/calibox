package dev.mihomod.bridge.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import dev.mihomod.bridge.R;

/** Last minute of download/upload rates as two filled lines. */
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

    TrafficChart(Context context) {
        super(context);
        float stroke = Ui.dp(context, 2);
        setup(downLine, downFill, Ui.color(context, R.color.app_download), stroke);
        setup(upLine, upFill, Ui.color(context, R.color.app_upload), stroke);
        grid.setColor(Ui.color(context, R.color.app_outline));
        grid.setStrokeWidth(Ui.dp(context, 1));
        label.setColor(Ui.color(context, R.color.app_on_surface_variant));
        label.setTextSize(Ui.dp(context, 10));
    }

    private static void setup(Paint line, Paint fill, int color, float stroke) {
        line.setColor(color);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(stroke);
        line.setStrokeJoin(Paint.Join.ROUND);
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
        invalidate();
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
        canvas.drawLine(0, top, width, top, grid);
        canvas.drawLine(0, height - 1, width, height - 1, grid);
        canvas.drawText(Ui.rate(scale), 0, top - Ui.dp(getContext(), 4), label);
        if (count < 2) return;
        draw(canvas, down, scale, width, height, top, downLine, downFill);
        draw(canvas, up, scale, width, height, top, upLine, upFill);
    }

    private void draw(Canvas canvas, long[] values, long scale, float width, float height,
            float top, Paint line, Paint fill) {
        float step = width / (POINTS - 1);
        float offset = (POINTS - count) * step;
        float span = height - top;
        path.reset();
        for (int i = 0; i < count; i++) {
            float x = offset + i * step;
            float y = height - span * values[i] / (float) scale;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        canvas.drawPath(path, line);
        path.lineTo(width, height);
        path.lineTo(offset, height);
        path.close();
        canvas.drawPath(path, fill);
    }
}
