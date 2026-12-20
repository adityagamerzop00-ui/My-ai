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
    private var parserLoader: ParserLoader? = null
    /** 0.6.1: the background 1.5B slot (head answers first, the 1.5B speaks when ready). */
    private var jobs: com.localagent.routing.BackgroundJobs? = null
    @Volatile private var kbReady = false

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
            enabled = { features.current.fastPath })
        if (features.current.workflows) startManifestWatcher(core, workflows)
        scheduleWorkers(features.current)
        scope.launch { runCatching { core.syncKnowledge() }.onFailure { FridayLog.w("DATA", "knowledge sync failed: ${it.message}") } }

        val mainReject = if (ModelStore.isReady(this)) com.localagent.routing.ModelGuard.isInstruct(ModelStore.file(this).name)
            .let { if (it) null else "${ModelStore.file(this).name} is not an Instruct model, refusing to load" } else null
        mainReject?.let { FridayLog.e("ROUTER", it) }
        val llm: LlmEngine =
            if (ModelStore.isReady(this) && LlamaEngine.cpuSupported() && mainReject == null) LlamaEngine(ModelStore.file(this), nCtx = MAIN_CTX) else StubLlmEngine()
        // Smart router: the 0.5B parser is a second llama.cpp context. 0.6.0: loaded before the 1.5B warm-up and
        // reloaded in the background when a command finds it missing (or after the router download).
        val loader = ParserLoader(this, scope, enabled = { features.current.smartRouter }).also { parserLoader = it }
        com.localagent.routing.RouterStatus.requestReload = { loader.maybeRetry("requested", force = true) }
        val smart = com.localagent.routing.SmartRouter(parser = { loader.current() },
            dispatcher = com.localagent.routing.IntentDispatcher(this),
            enabled = { features.current.smartRouter },
            onMissing = { loader.maybeRetry("command arrived") },
            missingReason = { com.localagent.routing.RouterStatus.fallbackReason(com.localagent.routing.RouterStatus.info.value) })
        // 0.6.0: bundled knowledge (assets/knowledge) is imported in the background; questions get reference notes.
        scope.launch {
            runCatching { core.importBundledKnowledge(); kbReady = true }
                .onFailure { if (it is CancellationException) throw it; FridayLog.w("KB", "bundled knowledge import failed: ${it.message}") }
        }
        // 0.6.1: the 1.5B runs as a background job; it is freed after 5 idle minutes (the 0.5B head stays loaded).
        val bg = com.localagent.routing.BackgroundJobs(scope, log = { FridayLog.i("JOB", it) }).also { jobs = it }
        val idle = com.localagent.routing.IdleUnloader()
        val trackedLlm = idle.track(llm)
        val cloud = com.localagent.providers.CloudEscalator(
            registry = { core.providers },
            hasSecret = { name -> core.vault.has(name) },
            cloudOn = { features.current.cloudLlm },
            askBefore = { features.current.cloudAsk },
            personalTerms = { contacts.names().associateWith { PiiScrubber.Kind.PERSON } },
            logEgress = { e -> repo.logEgress(e) },
            allowLan = { features.current.allowLan })
        val control = ControlPlane(
            llm = trackedLlm,
            jobs = bg,
            heavyBusy = { bg.busy || LlamaEngine.cpu.isLocked },
            cloud = cloud,
            llmTimeoutMs = 10_000,
            validator = validator,
            executor = executor,
            security = speakerSecurity(),
            fastPath = router,
            smartRouter = smart,
            knowledge = { q -> if (kbReady) core.knowledgeNotes(q) else emptyList() },
            onExecuted = { action, ok ->
                if (ok && features.current.memory) core.habits.record(action::class.simpleName ?: "action", action.toString().take(60))
            },
            context = {
                PromptBuilder.Ctx(transcripts = emptyList(),
                    foregroundApp = AgentAccessibilityService.foreground.value.ifEmpty { null },
                    timeOfDay = SimpleDateFormat("HH:mm", Locale.US).format(Date()))
            })

        controlRef = control
        scope.launch {
            // 0.6.0: the small router first (every command needs it), then the 1.5B weights + cached system prompt.
            loader.load("startup")
            if (llm is LlamaEngine) runCatching { llm.warmUp(PromptBuilder().build(PromptBuilder.Ctx(transcripts = listOf("hello")))) }
                .onFailure { if (it is CancellationException) throw it
                    VoiceStatus.message.value = "Language model failed to load: ${it.message}"; status(VoiceStatus.message.value) }
        }
        llmRef = llm
        if (llm is LlamaEngine) scope.launch {
            while (isActive) {
                delay(30_000)
                if (!idle.shouldUnload(llm.isLoaded, bg.busy)) continue
                // Only when nothing holds the CPU (no job, no parser call); the next job loads it again.
                if (!LlamaEngine.cpu.tryLock()) continue
                try {
                    if (idle.shouldUnload(llm.isLoaded, bg.busy)) {
                        llm.unload()
                        FridayLog.i("LLM", "1.5B unloaded after ${idle.idleMs / 60_000} min idle (0.5B router stays loaded)")
                    }
                } finally { LlamaEngine.cpu.unlock() }
            }
        }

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
        bg.announcer = { text, valid -> l.announceWhenFree(text, stillValid = valid) }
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
        jobs?.cancel("service stopped"); jobs?.announcer = null
        watcher?.stop(); llmRef?.unload(); parserLoader?.unload(); loop?.stop(); tts?.release(); scope.cancel()
        VoiceStatus.reset()
        com.localagent.routing.RouterStatus.reset()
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

    private companion object {
        const val NOTIF_ID = 1; const val CHANNEL = "agent"
        /** 0.6.0: 2048 -> 3072 so the ~1k-token system prompt + up to ~600 tokens of knowledge notes + the reply fit. */
        const val MAIN_CTX = 3072
    }
}
