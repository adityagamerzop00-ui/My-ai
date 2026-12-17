package com.localagent.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.localagent.intent.LlamaEngine

/** Minimal setup screen: grant permissions, enable accessibility, start the assistant. */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(pad, pad, pad, pad)
            addView(TextView(this@MainActivity).apply { text = "My AI"; textSize = 28f })
            addView(TextView(this@MainActivity).apply { text = "On-device assistant. Nothing personal leaves the phone."; setPadding(0, pad / 2, 0, pad) })
            addView(Button(this@MainActivity).apply { text = "1. Grant permissions"; setOnClickListener { askPermissions() } })
            addView(Button(this@MainActivity).apply { text = "2. Enable accessibility"; setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
            addView(Button(this@MainActivity).apply { text = "3. Download AI brain (${ModelStore.QWEN_1_5B.label})"
                setOnClickListener { downloadModel() } })
            addView(TextView(this@MainActivity).also { modelStatus = it }.apply { setPadding(0, 0, 0, pad / 2) })
            addView(Button(this@MainActivity).apply { text = "4. Start assistant"; setOnClickListener { start() } })
            addView(Button(this@MainActivity).apply { text = "Stop"; setOnClickListener {
                stopService(Intent(this@MainActivity, AgentService::class.java)) } })
        })
    }

    private lateinit var modelStatus: TextView
    @Volatile private var downloading = false

    override fun onResume() { super.onResume(); refreshModelStatus() }

    private fun refreshModelStatus() {
        modelStatus.text = when {
            !LlamaEngine.cpuSupported() -> "This phone's CPU is too old for the language model. Simple commands still work."
            ModelStore.isReady(this) -> "AI brain ready. Restart the assistant to use it."
            else -> "Not downloaded yet. Use Wi-Fi."
        }
    }

    private fun downloadModel() {
        if (downloading || ModelStore.isReady(this)) { refreshModelStatus(); return }
        downloading = true
        Thread {
            val msg = runCatching { ModelStore.download(this) { pct -> runOnUiThread { modelStatus.text = "Downloading… $pct%" } } }
                .exceptionOrNull()?.message
            downloading = false
            runOnUiThread { if (msg != null) modelStatus.text = msg else refreshModelStatus() }
        }.start()
    }

    private fun askPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(perms.toTypedArray(), 1)
    }

    private fun start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return }
        // Android 14+: a microphone foreground service must be started while the app is visible, i.e. from here.
        startForegroundService(Intent(this, AgentService::class.java))
    }
}
