package com.localagent.app

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import com.localagent.settings.SettingsStore
import com.localagent.ui.GrainDrawable
import com.localagent.ui.Palette
import com.localagent.ui.Ui
import com.localagent.voice.VoiceSettings
import com.localagent.voice.WakeWord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Assistant settings. Every change is saved at once and the running assistant picks it up live. */
class SettingsActivity : Activity() {
    private lateinit var store: SettingsStore
    private lateinit var ui: Ui
    private lateinit var meterText: TextView
    private val features by lazy { com.localagent.settings.FeatureStore.get(this) }
    private val verifier by lazy { com.localagent.security.SpeakerVerifier(this) }
    private var scope: CoroutineScope? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore.get(this)
        val s = store.current
        val p = Palette.of(s.palette)
        ui = Ui(this, p)
        window.statusBarColor = p.bgTop
        window.navigationBarColor = p.bgBottom

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.px(20), ui.px(16), ui.px(20), ui.px(32)) }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ui.text("‹", 30f).apply { setPadding(0, 0, ui.px(16), ui.px(4)); setOnClickListener { finish() }; contentDescription = "Back" })
            addView(ui.text("Settings", 24f, bold = true))
        })

        // Listening
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Listening"))
            addView(slider("Sensitivity", 0, 100, s.sensitivity, { v -> when { v < 34 -> "Strict"; v < 67 -> "Balanced"; else -> "Sensitive" } + " · $v" }) { v ->
                store.update { it.copy(sensitivity = v) } })
            addView(ui.text("Higher hears softer speech; lower ignores more background sound.", 12f, dim = true))
            addView(ui.divider())
            addView(toggle("Adapt to room noise", s.adaptiveNoise) { on -> store.update { it.copy(adaptiveNoise = on) } })
            addView(ui.text("Measures background noise all the time and raises the bar in loud places like cafés or traffic.", 12f, dim = true))
            meterText = ui.text("", 12f, dim = true).apply { setPadding(0, ui.px(6), 0, 0) }
            addView(meterText)
            addView(ui.pill("Re-measure this room", filled = false) {
                val l = VoiceStatus.loop
                if (l == null) toast("Wake Friday first, then re-measure.") else { l.recalibrate(); toast("Measuring… stay quiet for a second.") }
            })
            addView(ui.divider())
            addView(slider("Pause before I answer", VoiceSettings.SILENCE_MIN / 50, VoiceSettings.SILENCE_MAX / 50, s.silenceTimeoutMs / 50,
                { v -> "%.2f s".format(v * 50 / 1000f) }) { v -> store.update { it.copy(silenceTimeoutMs = v * 50) } })
            addView(ui.text("How long you can pause mid-sentence before Friday treats the command as finished.", 12f, dim = true))
        })

        // Wake word
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Wake word"))
            addView(toggle("Require wake word", s.wakeWordEnabled) { on -> store.update { it.copy(wakeWordEnabled = on) } })
            addView(ui.text("Start commands with the wake word, like “Friday, call Mom”. Off means every sentence is treated as a command.", 12f, dim = true))
            val custom = EditText(this@SettingsActivity).apply {
                hint = "Your own wake word"; setHintTextColor(p.textDim); setTextColor(p.text)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                isSingleLine = true
                setText(if (s.wakeWord in WakeWord.PRESETS) "" else s.wakeWord)
            }
            val group = RadioGroup(this@SettingsActivity).apply { orientation = RadioGroup.VERTICAL; setPadding(0, ui.px(6), 0, 0) }
            val options = WakeWord.PRESETS + "custom"
            val ids = HashMap<Int, String>()
            options.forEach { opt ->
                val rb = RadioButton(this@SettingsActivity).apply {
                    id = android.view.View.generateViewId()
                    text = if (opt == "custom") "Custom" else opt.replaceFirstChar { it.uppercase() }
                    setTextColor(p.text); textSize = 15f
                    ui.tint(this)
                }
                ids[rb.id] = opt
                group.addView(rb)
                if (opt == s.wakeWord || (opt == "custom" && s.wakeWord !in WakeWord.PRESETS)) rb.isChecked = true
            }
            custom.isEnabled = s.wakeWord !in WakeWord.PRESETS
            group.setOnCheckedChangeListener { _, checkedId ->
                val opt = ids[checkedId] ?: return@setOnCheckedChangeListener
                custom.isEnabled = opt == "custom"
                if (opt != "custom") store.update { it.copy(wakeWord = opt) }
                else applyCustom(custom.text.toString(), custom)
            }
            custom.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun afterTextChanged(e: Editable?) { if (custom.isEnabled) applyCustom(e.toString(), custom) }
            })
            addView(group); addView(custom)
            addView(ui.divider())
            addView(slider("Keep listening after a reply", 0, VoiceSettings.FOLLOW_UP_MAX, s.followUpSec,
                { v -> if (v == 0) "Off" else "$v s" }) { v -> store.update { it.copy(followUpSec = v) } })
            addView(ui.text("Answer follow-ups without saying the wake word again.", 12f, dim = true))
            addView(ui.divider())
            addView(ui.text("Extra wake words (comma separated, up to 8)", 14f))
            val extra = EditText(this@SettingsActivity).apply {
                hint = "e.g. jarvis, computer"; setHintTextColor(p.textDim); setTextColor(p.text); isSingleLine = true
                setText(s.wakeWords.filter { it != s.wakeWord }.joinToString(", "))
            }
            addView(extra)
            addView(ui.pill("Save wake words", filled = false) {
                val words = extra.text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val bad = words.filterNot { WakeWord.isValid(it) }
                if (bad.isNotEmpty()) extra.error = "Not valid: ${bad.joinToString()}"
                else { store.update { it.copy(wakeWords = listOf(it.wakeWord) + words.map { w -> WakeWord.normalize(w) }) }; toast("Wake words saved") }
            })
        })

        // Security & voice enrollment
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Voice enrollment"))
            val state = ui.text(if (verifier.enrolled) "Your voice is enrolled." else "Not enrolled.", 13f, dim = true)
            addView(state)
            addView(ui.pill("Enroll my voice (3 × 3 s)", filled = false) { enroll(state) })
            addView(ui.pill("Clear voiceprint", filled = false) { verifier.clear(); state.text = "Not enrolled." })
            addView(ui.text("Experimental: stored encrypted on this phone. Not yet used to block voice approvals.", 12f, dim = true))
        })

        // Memory & automation
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Memory & automation"))
            val f = features.current
            addView(toggle("Remember conversations", f.memory) { on -> features.update { it.copy(memory = on) }; reschedule() })
            addView(toggle("Habit suggestions", f.habitSuggestions) { on -> features.update { it.copy(habitSuggestions = on) }; reschedule() })
            addView(toggle("Fast-path routing", f.fastPath) { on -> features.update { it.copy(fastPath = on) } })
            addView(toggle("Workflows (experimental, restart Friday)", f.workflows) { on -> features.update { it.copy(workflows = on) } })
        })

        // Backup
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Backup"))
            addView(ui.text("Encrypted with this phone's key. Saved to Downloads/Friday_Backups.", 12f, dim = true))
            addView(ui.pill("Backup now", filled = false) {
                MainScope().launch {
                    val r = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { FridayCore.get(this@SettingsActivity).backupNow() } }
                    toast(r.getOrElse { "Backup failed: ${it.message}" })
                }
            })
            addView(ui.pill("Restore from file…", filled = false) {
                startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RESTORE)
            })
            addView(toggle("Daily automatic backup", features.current.autoBackup) { on ->
                features.update { it.copy(autoBackup = on) }; com.localagent.sync.SyncWorker.schedule(this@SettingsActivity, on) })
        })

        // Providers
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Provider API keys"))
            val names = ui.text(keyList(), 12f, dim = true)
            addView(names)
            val keyName = EditText(this@SettingsActivity).apply { hint = "Name (e.g. openai)"; setHintTextColor(p.textDim); setTextColor(p.text); isSingleLine = true }
            val keyValue = EditText(this@SettingsActivity).apply {
                hint = "API key"; setHintTextColor(p.textDim); setTextColor(p.text); isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            addView(keyName); addView(keyValue)
            addView(ui.pill("Save key", filled = false) {
                val n = keyName.text.toString().trim().lowercase()
                val v = keyValue.text.toString().trim()
                if (n.isEmpty() || n.startsWith("_") || v.isEmpty()) toast("Enter a name and a key")
                else { com.localagent.security.SecretVault.get(this@SettingsActivity).put(n, v); keyValue.setText(""); names.text = keyList(); toast("Saved \"$n\"") }
            })
            addView(toggle("Allow LAN endpoints (e.g. Ollama on a PC)", features.current.allowLan) { on -> features.update { it.copy(allowLan = on) } })
        })

        // Voice
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Voice"))
            addView(ui.pill("Test voice", filled = true) { testVoice() })
            addView(ui.text("Speaks a sample and logs which output it used (see Logs, tag TTS).", 12f, dim = true))
            addView(ui.divider())
            addView(toggle("Barge-in (talk over Friday to interrupt)", features.current.bargeIn) { on -> features.update { it.copy(bargeIn = on) } })
            addView(ui.divider())
            addView(slider("Speaking speed", (VoiceSettings.SPEED_MIN * 10).roundToInt(), (VoiceSettings.SPEED_MAX * 10).roundToInt(),
                (s.ttsSpeed * 10).roundToInt(), { v -> "%.1f×".format(v / 10f) }) { v -> store.update { it.copy(ttsSpeed = v / 10f) } })
        })

        // Look & feel
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Look & feel"))
            val group = RadioGroup(this@SettingsActivity).apply { orientation = RadioGroup.VERTICAL }
            Palette.ALL.forEach { pal ->
                group.addView(RadioButton(this@SettingsActivity).apply {
                    id = android.view.View.generateViewId(); text = pal.name; setTextColor(p.text); textSize = 15f; ui.tint(this)
                    isChecked = pal.id == s.palette
                    setOnClickListener { if (store.current.palette != pal.id) { store.update { it.copy(palette = pal.id) }; recreate() } }
                })
            }
            addView(group)
            addView(ui.divider())
            addView(toggle("Haptic feedback", s.haptics) { on -> store.update { it.copy(haptics = on) } })
        })

        col.addView(ui.pill("Reset to defaults", filled = false) {
            store.update { VoiceSettings() }; recreate()
        })

        setContentView(FrameLayout(this).apply {
            background = GrainDrawable(p)
            addView(ScrollView(this@SettingsActivity).apply { addView(col) })
        })
    }

    override fun onStart() {
        super.onStart()
        val sc = MainScope().also { scope = it }
        sc.launch {
            VoiceStatus.meter.collect { m ->
                meterText.text = if (VoiceStatus.loop == null) "Room noise: wake Friday to measure."
                else if (!m.calibrated) "Measuring room noise…"
                else "Room noise ${m.noiseDb.roundToInt()} dB · speech bar ${"%.2f".format(m.threshold)}"
            }
        }
    }

    override fun onStop() { scope?.cancel(); scope = null; super.onStop() }

    private fun applyCustom(raw: String, field: EditText) {
        if (WakeWord.isValid(raw)) { field.error = null; store.update { it.copy(wakeWord = WakeWord.normalize(raw)) } }
        else if (raw.isNotBlank()) field.error = "3–20 letters, one or two words"
    }

    private fun toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label; textSize = 16f; isChecked = on; setTextColor(ui.p.text)
        setPadding(0, ui.px(8), 0, ui.px(8)); ui.tint(this)
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun slider(label: String, min: Int, max: Int, value: Int, fmt: (Int) -> String, onChange: (Int) -> Unit): LinearLayout {
        val valueText = ui.text(fmt(value), 14f, dim = true)
        val bar = SeekBar(this).apply {
            this.max = max - min; progress = (value - min).coerceIn(0, max - min); ui.tint(this)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, prog: Int, fromUser: Boolean) { valueText.text = fmt(prog + min) }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { onChange((sb?.progress ?: 0) + min) }
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, ui.px(6), 0, ui.px(4))
            addView(LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(ui.text(label, 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(valueText)
            })
            addView(bar)
        }
    }

    private fun keyList(): String = com.localagent.security.SecretVault.get(this).names()
        .let { if (it.isEmpty()) "No keys saved." else "Saved: " + it.joinToString() }

    private fun reschedule() = runCatching {
        com.localagent.memory.MemoryScheduler.apply(this, features.current.memory, features.current.habitSuggestions)
    }

    private fun testVoice() {
        val sample = "Hi, I'm Friday. This is how I sound."
        val t = VoiceStatus.tts
        if (t != null) {
            com.localagent.log.FridayLog.i("TTS", "test voice requested (piper)")
            t.speak(sample) {
                val route = t.lastRoute
                com.localagent.log.FridayLog.i("TTS", "test voice route: $route")
                runOnUiThread { toast("Voice route: $route") }
            }
        } else {
            com.localagent.log.FridayLog.i("TTS", "test voice requested, service off: using system TTS")
            val sys = com.localagent.voice.SystemTts(this, android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            sys.speak(sample, null) {
                com.localagent.log.FridayLog.i("TTS", "test voice route: system TTS (service not running)")
                runOnUiThread { toast("Voice route: system TTS (Friday not running)") }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ sys.release() }, 500)
            }
        }
    }

    private fun enroll(state: TextView) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission needed"); return
        }
        state.text = "Recording… say a sentence three times when prompted (stop Friday first for best results)."
        Thread {
            val samples = (1..3).map { i ->
                runOnUiThread { state.text = "Sample $i of 3: speak now…" }
                verifier.record(3000)
            }
            val n = verifier.enroll(samples)
            runOnUiThread { state.text = if (n > 0) "Enrolled from $n sample(s)." else "Couldn't hear enough speech. Try again." }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_RESTORE || resultCode != RESULT_OK || uri == null) return
        MainScope().launch {
            val r = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("can't read file")
                    FridayCore.get(this@SettingsActivity).restore(bytes)
                }
            }
            toast(r.fold({ "Restored: $it" }, { "Restore failed: ${it.message}" }))
        }
    }

    private companion object { const val REQ_RESTORE = 41 }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
