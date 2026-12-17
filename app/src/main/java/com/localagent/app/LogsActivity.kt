package com.localagent.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.localagent.log.FridayLog
import com.localagent.settings.SettingsStore
import com.localagent.ui.GrainDrawable
import com.localagent.ui.Palette
import com.localagent.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Live view of Friday's end-to-end log (mic, speech, wake word, routing, actions, speech out), with Copy, Share and Clear. */
class LogsActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var body: android.widget.TextView
    private lateinit var scroll: ScrollView
    private var scope: CoroutineScope? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FridayLog.init(this)
        val p = Palette.of(SettingsStore.get(this).current.palette)
        ui = Ui(this, p)
        window.statusBarColor = p.bgTop
        window.navigationBarColor = p.bgBottom

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.px(16), ui.px(12), ui.px(16), ui.px(16))
        }
        column.addView(ui.text("Logs", 26f, bold = true))
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            fun btn(label: String, onClick: () -> Unit) = ui.pill(label, filled = false, onClick = onClick).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    topMargin = ui.px(12); marginEnd = ui.px(6)
                }
            }
            addView(btn("Copy") { copy() })
            addView(btn("Share") { share() })
            addView(btn("Clear") { FridayLog.clear() })
        })
        body = ui.text("", 11f).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, ui.px(12), 0, 0)
        }
        scroll = ScrollView(this).apply { addView(body) }
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(FrameLayout(this).apply {
            background = GrainDrawable(p)
            addView(column)
        })
    }

    override fun onStart() {
        super.onStart()
        val s = MainScope().also { scope = it }
        s.launch {
            FridayLog.lines.collect { lines ->
                val atBottom = !scroll.canScrollVertically(1)
                body.text = if (lines.isEmpty()) "Nothing logged yet. Wake Friday and say something." else lines.joinToString("\n")
                if (atBottom) scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
    }

    override fun onStop() { scope?.cancel(); scope = null; super.onStop() }

    /** The file log, capped so it fits through the clipboard and share sheet. */
    private fun text(): String = FridayLog.dump().takeLast(MAX_CHARS).ifBlank { "(empty log)" }

    private fun copy() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Friday log", text()))
        Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show()
    }

    private fun share() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Friday log")
            putExtra(Intent.EXTRA_TEXT, text())
        }
        startActivity(Intent.createChooser(send, "Share Friday log"))
    }

    private companion object { const val MAX_CHARS = 200_000 }
}
