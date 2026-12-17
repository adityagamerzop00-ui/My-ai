package com.localagent.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** Small builders for Friday's frosted-glass look, shared by the main and settings screens. */
class Ui(private val ctx: Context, val p: Palette) {
    val dp = ctx.resources.displayMetrics.density
    fun px(v: Int) = (v * dp).toInt()

    /** Frosted glass card: translucent fill, 1px light rim, 24dp corners. */
    fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = 24 * dp; setColor(p.card); setStroke(px(1).coerceAtLeast(1), p.cardRim) }
        setPadding(px(20), px(18), px(20), px(18))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(16) }
    }

    fun text(s: CharSequence = "", size: Float = 15f, dim: Boolean = false, bold: Boolean = false, center: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(if (dim) p.textDim else p.text)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (center) gravity = Gravity.CENTER_HORIZONTAL
        setLineSpacing(0f, 1.15f)
    }

    fun sectionTitle(s: String) = text(s.uppercase(), 12f, dim = true, bold = true).apply { letterSpacing = 0.12f; setPadding(0, 0, 0, px(10)) }

    /** Rounded pill button in the palette's main colour. */
    fun pill(label: String, filled: Boolean = true, onClick: () -> Unit) = TextView(ctx).apply {
        text = label; textSize = 16f; gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (filled) Color.WHITE else p.text)
        background = GradientDrawable().apply {
            cornerRadius = 28 * dp
            if (filled) { orientation = GradientDrawable.Orientation.LEFT_RIGHT; colors = intArrayOf(p.orbMid, p.orbDeep) }
            else { setColor(Color.TRANSPARENT); setStroke(px(1).coerceAtLeast(1), p.cardRim) }
        }
        setPadding(px(20), px(14), px(20), px(14))
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(12) }
    }

    /** A setup step: label + state on the left, a small action on the right. */
    fun stepRow(title: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        val state = text("", 13f, dim = true)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(10), 0, px(10)); isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            addView(text(title, 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(state)
        }
        return row to state
    }

    fun tint(v: View) {
        val accent = ColorStateList.valueOf(p.orbMid)
        when (v) {
            is SeekBar -> { v.progressTintList = accent; v.thumbTintList = ColorStateList.valueOf(p.accent) }
            is Switch -> {
                v.thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.accent, p.textDim))
                v.trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.orbMid, p.cardRim))
            }
            is RadioButton -> v.buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.accent, p.textDim))
        }
    }

    fun divider() = View(ctx).apply {
        setBackgroundColor(p.cardRim)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1).coerceAtLeast(1)).apply { topMargin = px(6); bottomMargin = px(6) }
    }
}
