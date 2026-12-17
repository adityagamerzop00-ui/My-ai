package com.localagent.ui

import android.graphics.*
import android.graphics.drawable.Drawable
import kotlin.random.Random

/** Background: vertical palette gradient with ~2.5% organic micro-grain on top. */
class GrainDrawable(private var palette: Palette) : Drawable() {
    private val gradientPaint = Paint()
    private val grainPaint = Paint().apply { alpha = 7 }   // ≈ 2.7% of 255
    private val grain: Bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
        val r = Random(7)
        val px = IntArray(128 * 128) { val v = r.nextInt(256); Color.argb(255, v, v, v) }
        setPixels(px, 0, 128, 0, 0, 128, 128)
    }

    init { grainPaint.shader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }

    fun setPalette(p: Palette) { palette = p; onBoundsChange(bounds); invalidateSelf() }

    override fun onBoundsChange(b: Rect) {
        gradientPaint.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
            palette.bgTop, palette.bgBottom, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawRect(bounds, gradientPaint)
        canvas.drawRect(bounds, grainPaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}
