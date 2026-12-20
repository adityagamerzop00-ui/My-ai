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
import com.localagent.memory.MemoryScheduler
import com.localagent.routing.FastPathRouter
import com.localagent.skills.SkillExecutor
import com.localagent.sync.SyncWorker
import com.localagent.workflow.ManifestWatcher
import com.localagent.workflow.WorkflowEngine
import android.app.PendingIntent
import com.localagent.R
import kotlinx.coroutines.*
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
    @Volatile private var parserRef: LlamaEngine? = null

    /** Loads the Qwen 0.5B intent parser; any failure leaves the 1.5B path in charge (logged). */
    private suspend fun loadParser() {
        val m = ModelStore.QWEN_0_5B
        if (!ModelStore.isReady(this, m)) { FridayLog.i("ROUTER", "parser model not downloaded, using 1.5B path"); return }
        val reject = withContext(Dispatchers.IO) { runCatching { ModelStore.rejectReason(this@AgentService, m) }.getOrElse { "check failed: ${it.message}" } }
        if (reject != null) { FridayLog.e("ROUTER", "parser refused: $reject"); return }
        val am = getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val needMb = m.bytes / (1 shl 20) + 400
        val availMb = mi.availMem / (1 shl 20)
        if (mi.lowMemory || availMb < needMb) { FridayLog.w("ROUTER", "parser not loaded: ${availMb} MB free, need ${needMb} MB; using 1.5B path"); return }
        val e = LlamaEngine(ModelStore.file(this, m), nCtx = 1024)
        val t0 = System.currentTimeMillis()
        runCatching { e.warmUp(com.localagent.routing.IntentParser.prompt("hello")); parserRef = e }
            .onSuccess { FridayLog.i("ROUTER", "parser loaded in ${System.currentTimeMillis() - t0} ms (${availMb} MB free before)") }
            .onFailure { if (it is CancellationException) throw it; e.unload(); FridayLog.e("ROUTER", "parser load failed, falling back to 1.5B path", it) }
    }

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

        // 0.5 modules: stage-1 router, skills, memory, habits, workflows (off unless toggled on).
        val core = FridayCore.get(this)
        val features = core.features
        val validator = Validator(apps, contacts, habits, prefs = { key -> repo.pref("global", key) })
        val skillExec = SkillExecutor(this, validator, executor)
        val workflows = WorkflowEngine(core.workflows, scope, runNode = { node ->
            if (!features.current.workflows) { FridayLog.w("FLOW", "workflows are off in Settings"); false }
            else runWorkflowNode(node, core, validator, skillExec, executor)
        })
        val router = FastPathRouter(this, core.skills, skillExec,
            memory = { if (features.current.memory) core.memory else null },
            workflows = workflows, embedder = core.embedder,
            installedApps = { apps.pairs() }, hlc = { core.hlc.nowString() },
            enabled = { features.current.fastPath },
            videoStudio = { command ->
                if (!features.current.autonomousVideoStudio) "Video Studio is experimental and turned off. Enable it in Settings under Memory & automation first."
                else runCatching {
                    val result = core.universalExecutionEngine.execute(
                        "autonomous_video_studio", mapOf("command" to command), java.io.File(filesDir, "VideoProjects")
                    )
                    val project = java.io.File(result.getValue("project_path"), "project.json")
                    val source = org.json.JSONObject(project.readText()).optString("creativeSource", "unknown")
                    if (command.contains("test video", true) || command.contains("demo", true)) {
                        VoiceStatus.message.value = "Rendering the clearly labelled local fox-and-rabbit demo; no dialogue or music."
                        val rendered = com.localagent.video.AndroidVideoEncoder(this@AgentService).renderFoxRabbitDemo { p ->
                            VoiceStatus.message.value = "Local demo render ${p.percent}% (${p.frame}/${p.totalFrames})"
                        }
                        "Local procedural demo rendered (not Gemini-generated): ${rendered.samples} H.264 frames, 640 by 360 at 24 FPS. Saved to ${rendered.uri}. Silent; audio is not implemented."
                    } else {
                        val origin = if (source == "configured_gemini") "configured Gemini plan" else "labelled deterministic offline fixture plan (Gemini unavailable or output invalid)"
                        "Project ${result["project_id"]} saved from $origin. Video export has not been requested. Say ‘render local demo video’ for the separate fixed fox-and-rabbit encoder acceptance demo."
                    }
                }.getOrElse { "I couldn't create the Video Studio project: ${it.message?.take(160) ?: "unknown error"}" }
            })
        if (features.current.workflows) startManifestWatcher(core, workflows)
        scheduleWorkers(features.current)
        scope.launch { runCatching { core.syncKnowledge() }.onFailure { FridayLog.w("DATA", "knowledge sync failed: ${it.message}") } }

        val mainReject = if (ModelStore.isReady(this)) com.localagent.routing.ModelGuard.isInstruct(ModelStore.file(this).name)
            .let { if (it) null else "${ModelStore.file(this).name} is not an Instruct model, refusing to load" } else null
        mainReject?.let { FridayLog.e("ROUTER", it) }
        val llm: LlmEngine =
            if (ModelStore.isReady(this) && LlamaEngine.cpuSupported() && mainReject == null) LlamaEngine(ModelStore.file(this)) else StubLlmEngine()
        // 0.5.1 smart router: the 0.5B parser is a second llama.cpp context, loaded after the 1.5B only if memory allows.
        val smart = com.localagent.routing.SmartRouter(parser = { parserRef },
            dispatcher = com.localagent.routing.IntentDispatcher(this),
            enabled = { features.current.smartRouter })
        val control = ControlPlane(
            llm = llm,
            llmTimeoutMs = 10_000,
            validator = validator,
            executor = executor,
            security = speakerSecurity(),
            fastPath = router,
            smartRouter = smart,
            onExecuted = { action, ok ->
                if (ok && features.current.memory) core.habits.record(action::class.simpleName ?: "action", action.toString().take(60))
            },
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
            if (features.current.smartRouter) loadParser()
        }
        llmRef = llm

        if (!modelsPresent()) { fail("Voice models missing. See README to add them."); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            FridayLog.e("APP", "no speech recognition service on this phone")
            fail("No speech recognizer found. Install or enable the Google app (speech services)."); return
        }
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
        val sink = MemorySink(control, core)
        val l = GoogleVoiceLoop(this, reranker, tts!!, ctxProvider, sink, settings = { settings.current }, scope = scope,
            bargeIn = { features.current.bargeIn })
        loop = l
        VoiceStatus.loop = l
        VoiceStatus.tts = tts
        com.localagent.security.ConfirmPrompt.announcer = { text -> l.announce(text) }
        // Mirror the loop into the UI and apply setting changes live.
        scope.launch { l.state.collect { VoiceStatus.mode.value = VoiceStatus.from(it) } }
        scope.launch { l.partial.collect { VoiceStatus.partial.value = it } }
        scope.launch { l.meter.collect { VoiceStatus.meter.value = it } }
        scope.launch { settings.flow.collect { s -> tts?.speed = s.ttsSpeed; status(readyText(llm is LlamaEngine)) } }
        l.start()
        FridayLog.i("APP", "voice engine started (llm=${if (llm is LlamaEngine) "llama" else "stub"})")
        if (llm !is LlamaEngine) VoiceStatus.message.value = "Simple commands only until the AI brain is downloaded."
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

    /** Runs one workflow node: a saved skill by id, or a tool call through the validator + planner. */
    private suspend fun runWorkflowNode(node: com.localagent.workflow.WfNode, core: FridayCore, validator: Validator,
                                        skillExec: SkillExecutor, executor: ActionExecutor): Boolean {
        node.skill?.let { id ->
            val sk = core.skills.byId(id) ?: return false
            return skillExec.run(sk, node.params, "workflow ${node.id}", approved = false) is SkillExecutor.Result.Done
        }
        val tool = node.tool ?: return false
        val action = validator.toAction(Validator.Raw(0, tool, node.params))
        val steps = Planner.plan(action)
        if (steps.isEmpty()) return action !is Action.Unsupported && action !is Action.Clarify
        if (com.localagent.security.ConfirmationGate.classify(action) != com.localagent.security.ConfirmationGate.Level.NONE || action.risk == Risk.CONFIRM) {
            FridayLog.w("FLOW", "node ${node.id} needs confirmation, skipped in background"); return false
        }
        return executor.run(Decision(action, "workflow ${node.id}", Decision.Source.RULE, 0), steps).ok
    }

    private var watcher: ManifestWatcher? = null
    private fun startManifestWatcher(core: FridayCore, engine: WorkflowEngine) {
        val dirs = listOf(core.manifests.root)
        watcher = ManifestWatcher(dirs) { name ->
            FridayLog.i("FLOW", "manifest changed: $name")
            scope.launch { core.skills.reload(); runCatching { engine.onManifestsChanged() } }
        }.also { it.start() }
    }

    private fun scheduleWorkers(f: com.localagent.settings.Features) = runCatching {
        MemoryScheduler.apply(this, f.memory, f.habitSuggestions)
        SyncWorker.schedule(this, f.autoBackup)
    }.onFailure { FridayLog.w("APP", "worker scheduling failed: ${it.message}") }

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
        com.localagent.security.ConfirmPrompt.announcer = null
        watcher?.stop(); llmRef?.unload(); parserRef?.unload(); loop?.stop(); tts?.release(); scope.cancel()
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

    /** Records each turn in working memory and, when memory is on, as an episodic memory. */
    private class MemorySink(private val inner: IntentSink, private val core: FridayCore) : IntentSink {
        override suspend fun handle(candidates: List<ContextReranker.Candidate>, language: SpeechLanguage, audio: FloatArray?): String? {
            val reply = inner.handle(candidates, language, audio)
            val heard = candidates.firstOrNull()?.text ?: return reply
            core.working.add(com.localagent.memory.WorkingMemory.Turn(heard, reply, System.currentTimeMillis(), language.name))
            if (core.features.current.memory && heard.length >= 3) runCatching {
                core.memory.remember("User: $heard" + (reply?.let { " / Friday: $it" } ?: ""),
                    com.localagent.data.kb.MemoryKind.EPISODIC, source = "turn", importance = 0.3f)
            }.onFailure { if (it is CancellationException) throw it; FridayLog.w("MEM", "turn not saved: ${it.message}") }
            return reply
        }
    }

    private companion object { const val NOTIF_ID = 1; const val CHANNEL = "agent" }
}
