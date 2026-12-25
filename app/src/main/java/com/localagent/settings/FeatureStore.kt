package com.localagent.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Switches for the 0.5 modules. Saved instantly; read live. */
data class Features(
    val redactLogs: Boolean = true,          // security: mask PII in FridayLog
    val allowLan: Boolean = false,           // security: allow http/LAN endpoints (e.g. Ollama on a PC)
    val speakerVerify: Boolean = false,      // security: voiceprint check before voice-approved destructive actions
    val speakerThreshold: Float = 0.85f,
    val bargeIn: Boolean = false,            // voice: talk over Friday to interrupt
    val fastPath: Boolean = true,            // routing: stage-1 lexical/embedding router before the LLM
    val smartRouter: Boolean = true,         // routing 0.5.1: Qwen 0.5B intent parser + deterministic dispatcher
    val memory: Boolean = true,              // memory: keep conversation memories and consolidate them
    val habitSuggestions: Boolean = false,   // memory: time-of-day suggestions as notifications
    val autoBackup: Boolean = false,         // sync: daily encrypted backup
    val cloudLlm: Boolean = false,
    val geminiVision: Boolean = false,       // vision: see the screen and ask Gemini (user API key) how to tap/edit; off = screen never leaves the phone
    val trustTiers: Boolean = true,          // 0.6.0 autonomy: CONFIRM-level actions run without asking after 5+ successes (SENSITIVE never waived)
    val autoTasks: Boolean = true,           // 0.6.0 autonomy: scheduled voice commands, interrupted-task resume, accessibility watchdog
    val workflows: Boolean = true,           // workflow engine + manifest hot reload (on by default since 0.6.0; toggle in Settings)           // providers: use a configured cloud provider when no local model
    val driveAccount: String = ""            // sync: Google account for Drive appDataFolder upload (experimental)
) {
    fun sanitized() = copy(speakerThreshold = speakerThreshold.coerceIn(0.5f, 0.99f))
}

class FeatureStore private constructor(ctx: Context) {
    private val prefs: SharedPreferences = ctx.applicationContext.getSharedPreferences("friday_features", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<Features> = _flow
    val current: Features get() = _flow.value

    fun update(change: (Features) -> Features) {
        val f = change(current).sanitized()
        prefs.edit()
            .putBoolean("redact_logs", f.redactLogs).putBoolean("allow_lan", f.allowLan)
            .putBoolean("speaker_verify", f.speakerVerify).putFloat("speaker_threshold", f.speakerThreshold)
            .putBoolean("barge_in", f.bargeIn).putBoolean("fast_path", f.fastPath).putBoolean("smart_router", f.smartRouter)
            .putBoolean("memory", f.memory).putBoolean("habit_suggestions", f.habitSuggestions)
            .putBoolean("auto_backup", f.autoBackup).putBoolean("cloud_llm", f.cloudLlm)
            .putBoolean("gemini_vision", f.geminiVision)
            .putBoolean("trust_tiers", f.trustTiers).putBoolean("auto_tasks", f.autoTasks)
            .putBoolean("workflows", f.workflows)
            .putString("drive_account", f.driveAccount)
            .apply()
        _flow.value = f
    }

    private fun read(): Features {
        val d = Features()
        return Features(
            redactLogs = prefs.getBoolean("redact_logs", d.redactLogs),
            allowLan = prefs.getBoolean("allow_lan", d.allowLan),
            speakerVerify = prefs.getBoolean("speaker_verify", d.speakerVerify),
            speakerThreshold = prefs.getFloat("speaker_threshold", d.speakerThreshold),
            bargeIn = prefs.getBoolean("barge_in", d.bargeIn),
            fastPath = prefs.getBoolean("fast_path", d.fastPath),
            smartRouter = prefs.getBoolean("smart_router", d.smartRouter),
            memory = prefs.getBoolean("memory", d.memory),
            habitSuggestions = prefs.getBoolean("habit_suggestions", d.habitSuggestions),
            autoBackup = prefs.getBoolean("auto_backup", d.autoBackup),
            cloudLlm = prefs.getBoolean("cloud_llm", d.cloudLlm),
            geminiVision = prefs.getBoolean("gemini_vision", d.geminiVision),
            trustTiers = prefs.getBoolean("trust_tiers", d.trustTiers),
            autoTasks = prefs.getBoolean("auto_tasks", d.autoTasks),
            workflows = prefs.getBoolean("workflows", d.workflows),
            driveAccount = prefs.getString("drive_account", d.driveAccount) ?: ""
        ).sanitized()
    }

    companion object {
        @Volatile private var instance: FeatureStore? = null
        fun get(ctx: Context): FeatureStore = instance ?: synchronized(this) { instance ?: FeatureStore(ctx).also { instance = it } }
        /** Null until something with a Context opened the store. */
        val currentOrNull: Features? get() = instance?.current
    }
}
