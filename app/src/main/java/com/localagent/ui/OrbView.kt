package com.localagent.ui

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.*

/**
 * Friday's face: a luminous circular orb with a radial glow, a 1px specular glass rim,
 * capsule eyes and an upper-right spark. Four adaptive states:
 *  IDLE: slow breathing, occasional blink, spark slowly turning
 *  LISTENING: eyes open wide and react to your voice, ripple rings on loud syllables
 *  THINKING: eyes become dots glancing up-right, spark orbits the orb
 *  ACTING (speaking / doing): eyes pulse with the voice, rings ripple out
 * Animates only while visible and attached, so it costs nothing in the background.
 */
class OrbView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    enum class State { OFF, IDLE, LISTENING, THINKING, ACTING }

    var palette: Palette = Palette.CELESTIAL
        set(v) { field = v; shadersDirty = true; invalidate() }
    var state: State = State.OFF
        set(v) { if (field != v) { field = v; stateSince = now(); if (v != State.OFF) spawnRing(); invalidate() } }

    /** Mic level relative to the room's noise floor, 0..1. */
    private var level = 0f
    private var lastRingAt = 0L
    private var stateSince = now()
    private val rings = ArrayList<Long>()     // spawn times
    private val dp = resources.displayMetrics.density

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * dp }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sparkPath = Path()
    private val rect = RectF()
    private var shadersDirty = true
    private var cx = 0f; private var cy = 0f; private var r = 0f

    /** Feed the live mic level and noise floor (dBFS); drives the listening ripples. */
    fun setLevel(levelDb: Float, noiseDb: Float) {
        val target = ((levelDb - noiseDb) / 30f).coerceIn(0f, 1f)
        level += (target - level) * 0.5f
        if (state == State.LISTENING && level > 0.55f && now() - lastRingAt > 280) spawnRing()
    }

    private fun spawnRing() { lastRingAt = now(); rings += lastRingAt; if (rings.size > 6) rings.removeAt(0) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        cx = w / 2f; cy = h / 2f; r = min(w, h) * 0.30f; shadersDirty = true
    }

    private fun buildShaders() {
        glowPaint.shader = RadialGradient(cx, cy, r * 1.65f,
            intArrayOf(withAlpha(palette.glow, 150), withAlpha(palette.glow, 40), Color.TRANSPARENT),
            floatArrayOf(0.45f, 0.75f, 1f), Shader.TileMode.CLAMP)
        orbPaint.shader = RadialGradient(cx - r * 0.35f, cy - r * 0.40f, r * 1.55f,
            intArrayOf(palette.orbLight, palette.orbMid, palette.orbDeep),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        shinePaint.shader = LinearGradient(0f, cy - r, 0f, cy - r * 0.2f,
            withAlpha(Color.WHITE, 46), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        rimPaint.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r,
            withAlpha(Color.WHITE, 120), withAlpha(Color.WHITE, 25), Shader.TileMode.CLAMP)
        shadersDirty = false
    }

    override fun onDraw(canvas: Canvas) {
        if (r <= 0f) return
        if (shadersDirty) buildShaders()
        val t = now()
        val sec = t / 1000f
        val inState = (t - stateSince) / 1000f
        val off = state == State.OFF

        // Breathing scale: slow when idle, livelier when acting.
        val breath = when (state) {
            State.OFF -> 1f
            State.IDLE -> 1f + 0.018f * sin(sec * 1.6f)
            State.LISTENING -> 1f + 0.05f * level
            State.THINKING -> 1f + 0.012f * sin(sec * 4f)
            State.ACTING -> 1f + 0.03f * (0.5f + 0.5f * sin(sec * 9f))
        }
        val rr = r * breath

        // Outer glow.
        canvas.save(); canvas.scale(breath, breath, cx, cy)
        glowPaint.alpha = if (off) 90 else 255
        canvas.drawCircle(cx, cy, r * 1.65f, glowPaint)
        canvas.restore()

        // Ripple rings (haptic-visual).
        ringPaint.color = palette.accent
        val iter = rings.iterator()
        while (iter.hasNext()) {
            val age = (t - iter.next()) / 1100f
            if (age >= 1f) { iter.remove(); continue }
            ringPaint.alpha = ((1f - age) * 150).toInt()
            canvas.drawCircle(cx, cy, rr * (1.02f + 0.55f * age), ringPaint)
        }

        // Orb body, glass shine and 1px specular rim.
        orbPaint.alpha = if (off) 150 else 255
        canvas.save(); canvas.scale(breath, breath, cx, cy)
        canvas.drawCircle(cx, cy, r, orbPaint)
        rect.set(cx - r * 0.72f, cy - r * 0.95f, cx + r * 0.72f, cy - r * 0.15f)
        canvas.drawOval(rect, shinePaint)
        canvas.drawCircle(cx, cy, r - rimPaint.strokeWidth / 2f, rimPaint)
        canvas.restore()

        drawEyes(canvas, rr, sec, inState)
        drawSpark(canvas, rr, sec)

        if (!off && isShown) postInvalidateOnAnimation()
    }

    private fun drawEyes(canvas: Canvas, rr: Float, sec: Float, inState: Float) {
        val w = rr * 0.13f
        var h: Float
        var dx = 0f; var dy = 0f
        when (state) {
            State.OFF -> h = w * 0.55f                                       // resting: closed slits
            State.IDLE -> {
                h = rr * 0.30f
                val phase = sec % 4.2f                                       // blink every ~4 s
                if (phase < 0.14f) h = max(w * 0.5f, h * abs(phase / 0.07f - 1f))
            }
            State.LISTENING -> h = rr * (0.34f + 0.10f * level) * min(1f, 0.6f + inState * 3f)
            State.THINKING -> { h = w; dx = rr * 0.07f; dy = -rr * 0.07f }    // dots, glancing up-right
            State.ACTING -> h = rr * (0.24f + 0.09f * (0.5f + 0.5f * sin(sec * 11f)))
        }
        eyePaint.alpha = if (state == State.OFF) 140 else 245
        val ey = cy - rr * 0.04f + dy
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * rr * 0.27f + dx
            rect.set(ex - w / 2f, ey - h / 2f, ex + w / 2f, ey + h / 2f)
            canvas.drawRoundRect(rect, w / 2f, w / 2f, eyePaint)
        }
    }

    private fun drawSpark(canvas: Canvas, rr: Float, sec: Float) {
        val (sx, sy) = if (state == State.THINKING) {
            val a = -PI.toFloat() / 4f + sec * 2.6f                         // orbit
            (cx + cos(a) * rr * 0.92f) to (cy + sin(a) * rr * 0.92f)
        } else (cx + rr * 0.66f) to (cy - rr * 0.66f)
        val size = rr * when (state) { State.ACTING -> 0.17f; State.OFF -> 0.10f; else -> 0.13f }
        val rot = sec * if (state == State.IDLE) 20f else 60f
        sparkPaint.color = palette.accent
        sparkPaint.alpha = if (state == State.OFF) 110 else 255
        // Four-point star.
        sparkPath.reset()
        for (i in 0 until 8) {
            val ang = Math.toRadians((rot + i * 45f).toDouble())
            val rad = if (i % 2 == 0) size else size * 0.28f
            val x = sx + (cos(ang) * rad).toFloat(); val y = sy + (sin(ang) * rad).toFloat()
            if (i == 0) sparkPath.moveTo(x, y) else sparkPath.lineTo(x, y)
        }
        sparkPath.close()
        canvas.drawPath(sparkPath, sparkPaint)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility); if (visibility == VISIBLE) invalidate()
    }

    private fun now() = System.currentTimeMillis()
    private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
}
