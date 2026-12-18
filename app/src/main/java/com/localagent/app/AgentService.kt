package com.localagent.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.localagent.data.db.AgentDatabase
import com.localagent.data.entity.TriggerType
import com.localagent.data.repo.AgentRepository
import com.localagent.exec.ActionExecutor
import com.localagent.exec.AgentAccessibilityService
import com.localagent.intent.*
import com.localagent.log.FridayLog
import com.localagent.research.PiiScrubber
import com.localagent.research.ResearchService
import com.localagent.settings.SettingsStore
import com.localagent.voice.*
import android.app.PendingIntent
import com.localagent.R
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The background service that wires the five modules together:
 * A (Room) <- B (voice: Google STT + Piper TTS) -> C (control plane) -> D (executor) -> E (research)
 */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: VoiceEngine? = null
    private var tts: PiperTts? = null
    @Volatile private var homeCity: String? = null
    private var llmRef: LlmEngine? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() { super.onCreate(); FridayLog.init(this) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf(); return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Starting…"),
            if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        if (loop == null) {
            VoiceStatus.mode.value = VoiceStatus.Mode.STARTING
            scope.launch { runCatching { build() }.onFailure { fail("Couldn't start: ${it.message}") } }
        }
        return START_STICKY
    }

    private suspend fun build() {
        FridayLog.i("APP", "service build, version ${packageManager.getPackageInfo(packageName, 0).versionName}, SDK ${Build.VERSION.SDK_INT}")
        com.localagent.security.SecuritySettings.get(this)          // pushes the LAN/SSRF policy before any network use
        val repo = AgentRepository(AgentDatabase.get(this))
        homeCity = repo.pref("global", "home_city")

        val reranker = ContextReranker()
        val apps = PackageAppResolver(packageManager, reranker::similarity).also { it.reindex() }
        val contacts = AndroidContactResolver(this)
        // Contact names are redacted from logs too (cached; refreshed when the service restarts).
        scope.launch { runCatching { val names = contacts.names(500).associateWith { PiiScrubber.Kind.PERSON }; FridayLog.personalTerms = { names } } }
        val habits = object : HabitResolver {
            override suspend fun resolve(spoken: String) =
                repo.habitsFor(TriggerType.MANUAL).firstOrNull { it.name.equals(spoken, true) }?.let { it.id to it.name }
        }

        val research = ResearchService(repo,
            personalTerms = { contacts.names().associateWith { PiiScrubber.Kind.PERSON } },
            homeCity = { homeCity })
        val executor = ActionExecutor(this, repo, research::research, runHabit = { false })
        executor.reconcileAfterRestart()

        val llm: LlmEngine =
            if (ModelStore.isReady(this) && LlamaEngine.cpuSupported()) LlamaEngine(ModelStore.file(this)) else StubLlmEngine()
        val control = ControlPlane(
            llm = llm,
            llmTimeoutMs = 10_000,
            validator = Validator(apps, contacts, habits, prefs = { key -> repo.pref("global", key) }),
            executor = executor,
            security = speakerSecurity(),
            context = {
                PromptBuilder.Ctx(transcripts = emptyList(),
                    foregroundApp = AgentAccessibilityService.foreground.value.ifEmpty { null },
                    timeOfDay = SimpleDateFormat("HH:mm", Locale.US).format(Date()))
            })

        controlRef = control
        if (llm is LlamaEngine) scope.launch {
            // Load weights and cache the system prompt now, so the first command doesn't wait on it.
            runCatching { llm.warmUp(PromptBuilder().build(PromptBuilder.Ctx(transcripts = listOf("hello")))) }
                .onFailure { VoiceStatus.message.value = "Language model failed to load: ${it.message}"; status(VoiceStatus.message.value) }
        }
        llmRef = llm

        if (!modelsPresent()) { fail("Voice models missing. See README to add them."); return }
        val settings = SettingsStore.get(this)
        val espeak = withContext(Dispatchers.IO) { copyAssetDir("tts/espeak-ng-data") }
        tts = PiperTts(this, assets, mapOf(
            SpeechLanguage.ENGLISH to PiperVoice("tts", "en_US-amy-low.onnx"),
            SpeechLanguage.HINDI to PiperVoice("tts/hi", "hi_IN-priyamvada-medium.onnx")),
            espeak.absolutePath, settings.current.ttsSpeed)
        val ctxProvider = object : ContextProvider {
            override suspend fun current() = ContextReranker.Context(
                entities = apps.labels().associateWith { 0.5f } + contacts.names(200).associateWith { 0.7f },
                foregroundApp = AgentAccessibilityService.foreground.value.ifEmpty { null })
        }
        engineParts = EngineParts(reranker, ctxProvider, control, llm is LlamaEngine)
        startEngine(settings.current.engine)
        scope.launch { settings.flow.collect { s -> tts?.speed = s.ttsSpeed; status(readyText(llm is LlamaEngine)) } }
        // Google <-> on-device switch from Settings, applied live.
        scope.launch {
            var last = settings.current.engine
            settings.flow.collect { s -> if (s.engine != last) { last = s.engine; engineLock.withLock { startEngine(s.engine) } } }
        }
        if (llm !is LlamaEngine) VoiceStatus.message.value = "Simple commands only until the AI brain is downloaded."
    }

    private class EngineParts(val reranker: ContextReranker, val ctx: ContextProvider, val sink: IntentSink, val hasLlm: Boolean)
    private var engineParts: EngineParts? = null
    private val engineLock = kotlinx.coroutines.sync.Mutex()
    private val engineJobs = ArrayList<Job>()
    private val duplexRelease = ArrayList<() -> Unit>()

    /** Builds and starts the speech engine the user picked; falls back to the other one when its models or service are missing. */
    private fun startEngine(kind: String) {
        val parts = engineParts ?: return
        loop?.stop(); loop = null
        engineJobs.forEach { it.cancel() }; engineJobs.clear()
        duplexRelease.forEach { runCatching { it() } }; duplexRelease.clear()
        val settings = SettingsStore.get(this)
        val l: VoiceEngine? = if (kind == VoiceSettings.ENGINE_ON_DEVICE) (buildDuplex(parts) ?: buildGoogle(parts)) else (buildGoogle(parts) ?: buildDuplex(parts))
        if (l == null) { fail("No speech engine: install or enable the Google app, or use a build with the on-device models."); return }
        loop = l
        VoiceStatus.loop = l
        engineJobs += scope.launch { l.state.collect { VoiceStatus.mode.value = VoiceStatus.from(it) } }
        engineJobs += scope.launch { l.partial.collect { VoiceStatus.partial.value = it } }
        engineJobs += scope.launch { l.meter.collect { VoiceStatus.meter.value = it } }
        l.start()
        status(readyText(parts.hasLlm))
        FridayLog.i("APP", "voice engine started: ${if (l is DuplexVoiceLoop) "on-device duplex" else "google"} (requested $kind, llm=${if (parts.hasLlm) "llama" else "stub"}, wake=${settings.current.wakeWord})")
    }

    private fun buildGoogle(p: EngineParts): VoiceEngine? {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { FridayLog.e("APP", "no speech recognition service on this phone"); return null }
        val settings = SettingsStore.get(this)
        return GoogleVoiceLoop(this, p.reranker, tts!!, p.ctx, p.sink, settings = { settings.current }, scope = scope)
    }

    private fun buildDuplex(p: EngineParts): VoiceEngine? {
        val list: (String) -> Array<String>? = { assets.list(it) }
        if (!DuplexVoiceLoop.requiredPresent(list)) { FridayLog.w("APP", "on-device ASR/VAD models missing"); return null }
        return runCatching {
            val settings = SettingsStore.get(this)
            val vad = SileroVad(assets, DuplexVoiceLoop.VAD_PATH).also { v -> duplexRelease += { v.close() } }
            val detector = SpeechDetector(vad, settings = { settings.current })
            val kws = if (KwsWakeSpotter.present(assets)) runCatching { KwsWakeSpotter(assets) }
                .onFailure { FridayLog.e("WAKE", "kws failed to load", it) }.getOrNull()?.also { k -> duplexRelease += { k.release() } } else null
            val asr = SherpaStreamingAsr(assets, DuplexVoiceLoop.ASR_DIR).also { a -> duplexRelease += { a.release() } }
            val whisper = if (DuplexVoiceLoop.whisperPresent(list)) runCatching { WhisperHindi(assets, DuplexVoiceLoop.WHISPER_DIR) }
                .onFailure { FridayLog.e("STT", "whisper failed to load", it) }.getOrNull()?.also { w -> duplexRelease += { w.release() } } else null
            DuplexVoiceLoop(detector, vad, kws, asr, whisper, p.reranker, tts!!, p.ctx, p.sink, settings = { settings.current }, scope = scope)
        }.onFailure { FridayLog.e("APP", "on-device engine failed", it); duplexRelease.forEach { r -> runCatching { r() } }; duplexRelease.clear() }.getOrNull()
    }

    private var controlRef: ControlPlane? = null

    /** Module 1: voice match + tap confirmation for sensitive actions. */
    private fun speakerSecurity() = object : ControlPlane.Security {
        private val gate = com.localagent.security.SpeakerGate(this@AgentService)
        override fun voiceMatchRequired() = gate.required()
        override fun verify(audio: FloatArray) = gate.verify(audio).accepted
        override fun requestTap(prompt: String) = TapConfirm.request(this@AgentService, prompt) { yes ->
            scope.launch {
                val reply = controlRef?.answerTap(yes)
                if (!reply.isNullOrBlank()) tts?.speak(reply)
            }
        }
        override fun cancelTap() = TapConfirm.cancel(this@AgentService)
    }

    private fun readyText(hasLlm: Boolean): String {
        val s = SettingsStore.get(this).current
        val how = if (s.wakeWordEnabled) "Say \"${s.wakeWord.replaceFirstChar { it.uppercase() }}\" to start" else "Listening"
        return if (hasLlm) how else "$how (simple commands only)"
    }

    private fun fail(text: String) {
        FridayLog.e("APP", text)
        VoiceStatus.mode.value = VoiceStatus.Mode.ERROR
        VoiceStatus.message.value = text
        status(text)
    }

    /** Copies an asset folder to internal storage once per app version and returns its path. */
    private fun copyAssetDir(path: String): java.io.File {
        val dest = java.io.File(filesDir, path)
        val marker = java.io.File(dest, ".copied-v${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0))}")
        if (marker.exists()) return dest
        dest.deleteRecursively()
        fun copy(src: String, out: java.io.File) {
            val children = assets.list(src).orEmpty()
            if (children.isEmpty()) {
                out.parentFile?.mkdirs()
                assets.open(src).use { input -> out.outputStream().use { input.copyTo(it) } }
            } else {
                out.mkdirs()
                for (c in children) copy("$src/$c", java.io.File(out, c))
            }
        }
        copy(path, dest)
        marker.createNewFile()
        return dest
    }

    private fun modelsPresent(): Boolean {
        fun has(dir: String, file: String) = assets.list(dir)?.contains(file) == true
        return has("tts", "en_US-amy-low.onnx") && has("tts", "tokens.txt") &&
            has("tts/hi", "hi_IN-priyamvada-medium.onnx") && has("tts/hi", "tokens.txt")
    }

    override fun onDestroy() {
        FridayLog.i("APP", "service stopped")
        llmRef?.unload(); loop?.stop(); duplexRelease.forEach { runCatching { it() } }; tts?.release(); scope.cancel()
        VoiceStatus.reset()
        super.onDestroy()
    }

    private fun status(text: String) = getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Assistant", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name)).setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_friday).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).build()
    }

    private companion object { const val NOTIF_ID = 1; const val CHANNEL = "agent" }
}
