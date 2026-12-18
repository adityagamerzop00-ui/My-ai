package com.localagent.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast
import com.localagent.log.FridayLog
import com.localagent.security.*
import com.localagent.ui.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings › Security: voice enrollment, LAN opt-in, vault and database status. */
class SecuritySection(private val a: Activity, private val ui: Ui, private val scope: () -> CoroutineScope?) {
    private val sec = SecuritySettings.get(a)
    private val gate = SpeakerGate(a)

    fun build(): LinearLayout = ui.card().apply {
        addView(ui.sectionTitle("Security"))
        val voiceState = ui.text("", 13f, dim = true)
        fun refreshVoice() { voiceState.text = if (gate.enrolled()) "Voiceprint enrolled. Sensitive actions (calls, messages, payments, deleting) need a challenge phrase and a voice match." else "No voiceprint. Sensitive actions need a spoken yes." }
        refreshVoice()
        addView(voiceState)
        addView(ui.pill("Enroll my voice", filled = true) { enroll(voiceState) { refreshVoice() } })
        addView(ui.pill("Delete voiceprint", filled = false) { gate.delete(); refreshVoice(); toast("Voiceprint deleted") })
        addView(toggle("Require voice match for sensitive actions", sec.voiceMatchRequired) { sec.voiceMatchRequired = it })
        addView(ui.text("Voice match is a simple on-device check, a second factor next to the spoken challenge. In Google speech mode Friday asks for a tap on its notification instead.", 12f, dim = true))
        addView(ui.divider())

        addView(toggle("Allow local network (LAN)", sec.lanOptIn) { sec.lanOptIn = it })
        val hosts = EditText(a).apply {
            hint = "LAN hosts, comma separated (e.g. mypc.local)"; setHintTextColor(ui.p.textDim); setTextColor(ui.p.text)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; isSingleLine = true
            setText(sec.lanHosts.sorted().joinToString(", "))
            setOnFocusChangeListener { _, has -> if (!has) sec.lanHosts = text.toString().split(',').toSet() }
        }
        addView(hosts)
        addView(ui.text("Off by default: Friday never connects to private, loopback or link-local addresses. When on, only the hosts listed here are reachable, and plain http:// works only for them (use a .local/.lan name or https).", 12f, dim = true))
        addView(ui.divider())

        val status = ui.text("", 13f, dim = true)
        addView(status)
        scope()?.launch {
            val text = withContext(Dispatchers.IO) {
                val backing = KeystoreKeys.backing()
                val secrets = runCatching { SecretVault.get(a).names().size }.getOrDefault(-1)
                val db = when (sec.dbEncryption) { "on" -> "encrypted (SQLCipher)"; "fallback" -> "NOT encrypted (fallback after an error, see Logs)"; else -> "not opened yet" }
                "Keys: ${backing.name.lowercase().replace("tee", "TEE").replace("strongbox", "StrongBox")} · Vault: ${if (secrets < 0) "error" else "$secrets secret(s)"} · Database: $db"
            }
            status.text = text
        }
    }

    private fun enroll(state: android.widget.TextView, done: () -> Unit) {
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { toast("Allow the microphone first."); return }
        val sc = scope() ?: return
        sc.launch {
            val loop = VoiceStatus.loop
            loop?.stop()                                        // free the mic
            try {
                val takes = ArrayList<FloatArray>()
                val lines = listOf("Friday, this is my voice.", "My voice opens the door.", "Hello Friday, it's me again.", "Seven orange rivers flow today.")
                for ((i, line) in lines.withIndex()) {
                    state.text = "Take ${i + 1} of ${lines.size}: after the beep… say \"$line\""
                    kotlinx.coroutines.delay(900)
                    val pcm = withContext(Dispatchers.IO) { VoiceCapture.record(3000) }
                    val e = withContext(Dispatchers.Default) { SpeakerVerifier.embed(pcm) }
                    if (e == null) { state.text = "Didn't hear enough speech on take ${i + 1}. Try again closer to the phone."; return@launch }
                    takes += e
                }
                val vp = SpeakerVerifier.enroll(takes)
                gate.save(vp)
                toast("Voice enrolled")
                done()
            } catch (e: Exception) {
                FridayLog.e("SEC", "enrollment failed", e); state.text = "Enrollment failed: ${e.message}"
            } finally { loop?.start() }
        }
    }

    private fun toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Switch(a).apply {
        text = label; textSize = 16f; isChecked = on; setTextColor(ui.p.text)
        setPadding(0, ui.px(8), 0, ui.px(8)); ui.tint(this)
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun toast(s: String) = Toast.makeText(a, s, Toast.LENGTH_SHORT).show()
}
