package dev.calibox.android.app

import android.graphics.*
import android.graphics.drawable.Drawable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal class HeroCardDrawable(
    surfaceColor: Int,
    blobColor: Int,
    private val radius: Float,
) : Drawable() {
    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surfaceColor }
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = blobColor }
    private val clipPath = Path()
    private val blobPath = Path()
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        rect.set(bounds)
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.drawPath(clipPath, surfacePaint)
        val save = canvas.save()
        canvas.clipPath(clipPath)
        val w = rect.width()
        val h = rect.height()
        blobPath.reset()
        blobPath.moveTo(w * 0.44f, 0f)
        blobPath.lineTo(w, 0f)
        blobPath.lineTo(w, h)
        blobPath.lineTo(w * 0.56f, h)
        blobPath.cubicTo(w * 0.48f, h * 0.86f, w * 0.55f, h * 0.72f, w * 0.46f, h * 0.58f)
        blobPath.cubicTo(w * 0.37f, h * 0.44f, w * 0.48f, h * 0.30f, w * 0.43f, h * 0.16f)
        blobPath.cubicTo(w * 0.40f, h * 0.08f, w * 0.42f, h * 0.03f, w * 0.44f, 0f)
        blobPath.close()
        canvas.drawPath(blobPath, blobPaint)
        canvas.restoreToCount(save)
    }

    override fun getOutline(outline: Outline) { outline.setRoundRect(bounds, radius) }
    override fun setAlpha(alpha: Int) { surfacePaint.alpha = alpha; blobPaint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { surfacePaint.colorFilter = cf; blobPaint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

internal class ScallopedDrawable(
    color: Int,
    private val lobes: Int,
    private val amp: Float,
    private val phase: Float = 0f,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val path = Path()

    override fun onBoundsChange(b: Rect) { super.onBoundsChange(b); rebuild(b) }

    private fun rebuild(b: Rect) {
        path.reset()
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val baseR = (min(b.width(), b.height()) * 0.5f) / (1f + amp)
        val steps = lobes * 16
        for (i in 0..steps) {
            val t = (2.0 * PI * i / steps).toFloat()
            val r = baseR * (1f + amp * cos(lobes * t + phase))
            val x = cx + r * cos(t)
            val y = cy + r * sin(t)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    override fun draw(canvas: Canvas) { if (path.isEmpty) rebuild(bounds); canvas.drawPath(path, paint) }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
