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
    val workflows: Boolean = false,          // workflow engine + manifest hot reload (experimental, off by default)           // providers: use a configured cloud provider when no local model
    // Modular universal execution/video capabilities remain opt-in until runtime adapters are verified.
    val universalExecutionEngine: Boolean = false,
    val universalSkillRegistry: Boolean = false,
    val universalCheckpointManager: Boolean = false,
    val autonomousVideoStudio: Boolean = false,
    val geminiCreativeDirector: Boolean = false,
    val videoCharacterRegistry: Boolean = false,
    val proceduralAssetGeneration: Boolean = false,
    val virtualLayerEngine: Boolean = false,
    val hybridRendering: Boolean = false,
    val blenderBackend: Boolean = false,
    val pythonRenderBackend: Boolean = false,
    val ffmpegBackend: Boolean = false,
    val mediacodecBackend: Boolean = false,
    val incrementalRenderCache: Boolean = false,
    val videoBackgroundJobs: Boolean = false,
    val videoQualityInspection: Boolean = false,
    val commercialAssetRegistry: Boolean = false,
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
            .putBoolean("workflows", f.workflows)
            .putBoolean("universal_execution_engine", f.universalExecutionEngine).putBoolean("universal_skill_registry", f.universalSkillRegistry)
            .putBoolean("universal_checkpoint_manager", f.universalCheckpointManager).putBoolean("autonomous_video_studio", f.autonomousVideoStudio)
            .putBoolean("gemini_creative_director", f.geminiCreativeDirector).putBoolean("video_character_registry", f.videoCharacterRegistry)
            .putBoolean("procedural_asset_generation", f.proceduralAssetGeneration).putBoolean("virtual_layer_engine", f.virtualLayerEngine)
            .putBoolean("hybrid_rendering", f.hybridRendering).putBoolean("blender_backend", f.blenderBackend)
            .putBoolean("python_render_backend", f.pythonRenderBackend).putBoolean("ffmpeg_backend", f.ffmpegBackend)
            .putBoolean("mediacodec_backend", f.mediacodecBackend).putBoolean("incremental_render_cache", f.incrementalRenderCache)
            .putBoolean("video_background_jobs", f.videoBackgroundJobs).putBoolean("video_quality_inspection", f.videoQualityInspection)
            .putBoolean("commercial_asset_registry", f.commercialAssetRegistry)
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
            workflows = prefs.getBoolean("workflows", d.workflows),
            universalExecutionEngine = prefs.getBoolean("universal_execution_engine", d.universalExecutionEngine),
            universalSkillRegistry = prefs.getBoolean("universal_skill_registry", d.universalSkillRegistry),
            universalCheckpointManager = prefs.getBoolean("universal_checkpoint_manager", d.universalCheckpointManager),
            autonomousVideoStudio = prefs.getBoolean("autonomous_video_studio", d.autonomousVideoStudio),
            geminiCreativeDirector = prefs.getBoolean("gemini_creative_director", d.geminiCreativeDirector),
            videoCharacterRegistry = prefs.getBoolean("video_character_registry", d.videoCharacterRegistry),
            proceduralAssetGeneration = prefs.getBoolean("procedural_asset_generation", d.proceduralAssetGeneration),
            virtualLayerEngine = prefs.getBoolean("virtual_layer_engine", d.virtualLayerEngine),
            hybridRendering = prefs.getBoolean("hybrid_rendering", d.hybridRendering),
            blenderBackend = prefs.getBoolean("blender_backend", d.blenderBackend),
            pythonRenderBackend = prefs.getBoolean("python_render_backend", d.pythonRenderBackend),
            ffmpegBackend = prefs.getBoolean("ffmpeg_backend", d.ffmpegBackend),
            mediacodecBackend = prefs.getBoolean("mediacodec_backend", d.mediacodecBackend),
            incrementalRenderCache = prefs.getBoolean("incremental_render_cache", d.incrementalRenderCache),
            videoBackgroundJobs = prefs.getBoolean("video_background_jobs", d.videoBackgroundJobs),
            videoQualityInspection = prefs.getBoolean("video_quality_inspection", d.videoQualityInspection),
            commercialAssetRegistry = prefs.getBoolean("commercial_asset_registry", d.commercialAssetRegistry),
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
