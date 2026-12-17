package com.localagent.ui

import android.graphics.Color

/** The three Friday colour palettes. Names are what Settings shows. */
data class Palette(
    val id: String,
    val name: String,
    val bgTop: Int, val bgBottom: Int,      // screen gradient
    val orbLight: Int, val orbMid: Int, val orbDeep: Int,
    val glow: Int, val accent: Int,
    val text: Int, val textDim: Int,
    val card: Int, val cardRim: Int
) {
    companion object {
        val CELESTIAL = Palette("celestial", "Celestial Pulse",
            c("#0B0D17"), c("#05060B"),
            c("#7FA2FF"), c("#2E5BFF"), c("#4B1FA8"),
            c("#6C4DFF"), c("#B9A6FF"),
            c("#F2F4FF"), c("#9AA3C7"),
            c("#14FFFFFF"), c("#26FFFFFF"))
        val EMBER = Palette("ember", "Warm Ember",
            c("#17130F"), c("#0B0907"),
            c("#FFD38A"), c("#FFB341"), c("#E2483A"),
            c("#FF6B5A"), c("#FFD9A0"),
            c("#FFF6EC"), c("#C7B39C"),
            c("#14FFFFFF"), c("#26FFFFFF"))
        val MINT = Palette("mint", "Kinetic Mint",
            c("#1A1F22"), c("#0D1012"),
            c("#9BFFE0"), c("#12C48B"), c("#0B7FA8"),
            c("#2FD3FF"), c("#B5FFF0"),
            c("#EEFFFA"), c("#93B5AE"),
            c("#14FFFFFF"), c("#26FFFFFF"))

        val ALL = listOf(CELESTIAL, EMBER, MINT)
        fun of(id: String) = ALL.firstOrNull { it.id == id } ?: CELESTIAL
        private fun c(hex: String) = Color.parseColor(hex)
    }
}
