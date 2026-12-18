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

        // Speech engine
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Speech engine"))
            addView(toggle("On-device duplex voice", s.engine == VoiceSettings.ENGINE_ON_DEVICE) { on ->
                store.update { it.copy(engine = if (on) VoiceSettings.ENGINE_ON_DEVICE else VoiceSettings.ENGINE_GOOGLE) } })
            addView(ui.text("On: everything stays on the phone (wake word, speech recognition, Whisper for Hindi) and you can talk over Friday to interrupt. Off: the phone's Google speech service, which may send audio to Google.", 12f, dim = true))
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
        })

        // Voice
        col.addView(ui.card().apply {
            addView(ui.sectionTitle("Voice"))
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

        col.addView(SecuritySection(this, ui) { scope ?: MainScope().also { scope = it } }.build())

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
        val sc = scope ?: MainScope().also { scope = it }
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

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
