package com.localagent.app

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.localagent.R
import com.localagent.exec.AgentAccessibilityService
import com.localagent.intent.LlamaEngine
import com.localagent.settings.SettingsStore
import com.localagent.ui.GrainDrawable
import com.localagent.ui.OrbView
import com.localagent.ui.Palette
import com.localagent.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Friday's home screen: the orb (tap to wake or sleep), what it's doing, and the setup checklist. */
class MainActivity : Activity() {
    private lateinit var store: SettingsStore
    private lateinit var ui: Ui
    private lateinit var orb: OrbView
    private lateinit var statusText: TextView
    private lateinit var partialText: TextView
    private lateinit var messageText: TextView
    private lateinit var confirmText: TextView
    private lateinit var confirmRow: LinearLayout
    private lateinit var permState: TextView
    private lateinit var a11yState: TextView
    private lateinit var brainState: TextView
    private lateinit var startButton: TextView
    private var paletteId = ""
    private var scope: CoroutineScope? = null
    @Volatile private var downloading = false
    private var lastMode = VoiceStatus.Mode.OFF

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (handleShare(intent)) { finish(); return }   // shared in from another app (e.g. an Instagram reel link)
        store = SettingsStore.get(this)
        paletteId = store.current.palette
        val p = Palette.of(paletteId)
        ui = Ui(this, p)
        window.statusBarColor = p.bgTop
        window.navigationBarColor = p.bgBottom

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.px(20), ui.px(12), ui.px(20), ui.px(28))
        }

        // Top bar: name + logs + settings.
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.text(getString(R.string.app_name), 26f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "Logs"; textSize = 14f; setTextColor(p.textDim)
                contentDescription = "Logs"
                setPadding(ui.px(10), ui.px(10), ui.px(10), ui.px(10))
                setOnClickListener { startActivity(Intent(this@MainActivity, LogsActivity::class.java)) }
            })
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_settings); setColorFilter(p.textDim)
                background = null; contentDescription = "Settings"
                setPadding(ui.px(10), ui.px(10), ui.px(10), ui.px(10))
                setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            })
        })

        orb = OrbView(this).apply {
            palette = p
            contentDescription = "Friday. Tap to wake or sleep."
            setOnClickListener { toggleAssistant() }
        }
        column.addView(orb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.px(300)))

        statusText = ui.text("", 20f, bold = true, center = true)
        partialText = ui.text("", 15f, dim = true, center = true).apply { setPadding(0, ui.px(6), 0, 0); minLines = 2 }
        messageText = ui.text("", 13f, dim = true, center = true)
        column.addView(statusText); column.addView(partialText); column.addView(messageText)

        // Yes / No for an action waiting in the confirmation gate (delete, send, call...).
        confirmText = ui.text("", 15f, bold = true, center = true)
        confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE; setPadding(0, ui.px(10), 0, ui.px(6))
            addView(confirmText)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                addView(ui.pill("Yes", filled = true) { com.localagent.security.ConfirmPrompt.answerFromUi(true) })
                addView(ui.pill("No", filled = false) { com.localagent.security.ConfirmPrompt.answerFromUi(false) })
            })
        }
        column.addView(confirmRow)

        // Setup checklist.
        val card = ui.card()
        card.addView(ui.sectionTitle("Setup"))
        ui.stepRow("Microphone & contacts") { askPermissions() }.also { (row, s) -> card.addView(row); permState = s }
        card.addView(ui.divider())
        ui.stepRow("Screen control (accessibility)") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }.also { (row, s) -> card.addView(row); a11yState = s }
        card.addView(ui.divider())
        ui.stepRow("AI brain · ${ModelStore.QWEN_1_5B.label}") { downloadModel() }.also { (row, s) -> card.addView(row); brainState = s }
        startButton = ui.pill("Wake Friday") { toggleAssistant() }
        card.addView(startButton)
        column.addView(card)

        column.addView(ui.text("Commands run on this phone. Speech is turned into text by your phone's speech service.", 12f, dim = true, center = true)
            .apply { setPadding(0, ui.px(18), 0, 0) })

        setContentView(FrameLayout(this).apply {
            background = GrainDrawable(p)
            addView(ScrollView(this@MainActivity).apply { isFillViewport = true; addView(column) })
        })
    }

    override fun onStart() {
        super.onStart()
        if (store.current.palette != paletteId) { recreate(); return }   // palette changed in Settings
        refreshSetup()
        val s = MainScope().also { scope = it }
        s.launch { combine(VoiceStatus.mode, store.flow) { m, st -> m to st }.collect { (m, st) -> render(m, st.wakeWordEnabled, st.wakeWord, st.haptics) } }
        s.launch { VoiceStatus.partial.collect { partialText.text = if (it.isBlank()) "" else "“$it”" } }
        s.launch { VoiceStatus.message.collect { messageText.text = it } }
        s.launch { com.localagent.security.ConfirmPrompt.pending.collect { r ->
            confirmRow.visibility = if (r == null) android.view.View.GONE else android.view.View.VISIBLE
            confirmText.text = r?.let { "Confirm: ${it.summary}?" } ?: ""
        } }
        s.launch { VoiceStatus.meter.collect { orb.setLevel(it.levelDb, it.noiseDb) } }
    }

    override fun onStop() { scope?.cancel(); scope = null; super.onStop() }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleShare(intent)) finish()
    }

    /** Share sheet -> Friday (0.6.1): the shared text (usually a reel/video link) runs as a
     *  command through the normal pipeline, so the link rule opens it in its app. */
    private fun handleShare(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_SEND) return false
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: return false
        val svc = Intent(this, AgentService::class.java).putExtra(EXTRA_RUN_COMMAND, text)
        runCatching { startForegroundService(svc) }
            .onFailure { com.localagent.log.FridayLog.w("APP", "share-to-Friday start failed: ${it.message}") }
        return true
    }

    override fun onResume() { super.onResume(); refreshSetup() }

    private fun render(mode: VoiceStatus.Mode, wakeOn: Boolean, wakeWord: String, haptics: Boolean) {
        val name = wakeWord.replaceFirstChar { it.uppercase() }
        orb.state = when (mode) {
            VoiceStatus.Mode.OFF, VoiceStatus.Mode.ERROR -> OrbView.State.OFF
            VoiceStatus.Mode.STARTING, VoiceStatus.Mode.IDLE -> OrbView.State.IDLE
            VoiceStatus.Mode.LISTENING -> OrbView.State.LISTENING
            VoiceStatus.Mode.THINKING -> OrbView.State.THINKING
            VoiceStatus.Mode.SPEAKING -> OrbView.State.ACTING
        }
        statusText.text = when (mode) {
            VoiceStatus.Mode.OFF -> if (setupDone()) "Tap the orb to wake me" else "Finish setup to wake me"
            VoiceStatus.Mode.STARTING -> "Waking up…"
            VoiceStatus.Mode.IDLE -> if (wakeOn) "Say “$name, open YouTube”" else "I'm listening"
            VoiceStatus.Mode.LISTENING -> "Listening…"
            VoiceStatus.Mode.THINKING -> "On it…"
            VoiceStatus.Mode.SPEAKING -> "Speaking…"
            VoiceStatus.Mode.ERROR -> "Something went wrong"
        }
        val running = mode != VoiceStatus.Mode.OFF && mode != VoiceStatus.Mode.ERROR
        startButton.text = if (running) "Put Friday to sleep" else "Wake Friday"
        if (haptics && mode != lastMode && (mode == VoiceStatus.Mode.LISTENING || mode == VoiceStatus.Mode.SPEAKING))
            orb.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        lastMode = mode
    }

    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun a11yEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val cn = ComponentName(this, AgentAccessibilityService::class.java)
        return enabled.split(':').any { it.equals(cn.flattenToString(), true) || it.equals(cn.flattenToShortString(), true) }
    }

    private fun setupDone() = micGranted()

    private fun refreshSetup() {
        if (!::permState.isInitialized) return
        permState.text = if (micGranted()) "✓ Done" else "Grant ›"
        a11yState.text = if (a11yEnabled()) "✓ On" else "Turn on ›"
        if (!downloading) brainState.text = when {
            !LlamaEngine.cpuSupported() -> "Not supported"
            ModelStore.isReady(this) && !ModelStore.isReady(this, ModelStore.QWEN_0_5B) -> "Get router ›"
            ModelStore.isReady(this) -> "✓ Ready"
            else -> "Download ›"
        }
        if (VoiceStatus.mode.value == VoiceStatus.Mode.OFF) render(VoiceStatus.Mode.OFF, store.current.wakeWordEnabled, store.current.wakeWord, false)
    }

    private fun downloadModel() {
        if (!LlamaEngine.cpuSupported()) { messageText.text = "This phone's CPU is too old for the AI brain. Simple commands still work."; return }
        if (downloading || (ModelStore.isReady(this) && ModelStore.isReady(this, ModelStore.QWEN_0_5B))) { refreshSetup(); return }
        downloading = true
        messageText.text = "Downloading on Wi-Fi is best. Keep the app open."
        Thread {
            val err = runCatching {
                if (!ModelStore.isReady(this)) ModelStore.download(this) { pct -> runOnUiThread { brainState.text = "$pct%" } }
                if (!ModelStore.isReady(this, ModelStore.QWEN_0_5B))
                    ModelStore.download(this, ModelStore.QWEN_0_5B) { pct -> runOnUiThread { brainState.text = "Router $pct%" } }
            }.exceptionOrNull()?.message
            downloading = false
            runOnUiThread {
                messageText.text = err ?: if (VoiceStatus.mode.value != VoiceStatus.Mode.OFF) "AI brain ready. Put Friday to sleep and wake it again to use it." else "AI brain ready."
                refreshSetup()
            }
        }.start()
    }

    private fun askPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        requestPermissions(perms.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetup()
    }

    private fun toggleAssistant() {
        val running = VoiceStatus.mode.value != VoiceStatus.Mode.OFF && VoiceStatus.mode.value != VoiceStatus.Mode.ERROR
        if (running) { stopService(Intent(this, AgentService::class.java)); VoiceStatus.reset(); return }
        if (!micGranted()) { askPermissions(); return }
        VoiceStatus.message.value = ""
        // Android 14+: a microphone foreground service must be started while the app is visible, i.e. from here.
        startForegroundService(Intent(this, AgentService::class.java))
    }
}
