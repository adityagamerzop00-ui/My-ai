# Friday 0.5.0 — handoff

Base: main @ cb49df7 (PR #2, Module 1 security). 0.5.0 is one squashed commit on main (tree CI-green in run 50459121839 on branch `friday-0.5.0-merge`).

Local compile check: /tmp/tools (aarch64 JDK 17, SDK platform 34, aapt2 override) builds a copy with the NDK/llama build stripped (`/tmp/tools/gradle.sh compileReleaseKotlin`). Not available in a fresh sandbox; GitHub Actions is the real compiler.

## Status per module (package)
| # | Module | Package | State |
|---|---|---|---|
| 1 | security | `security/` | Written: KeystoreCipher (AES-256-GCM), AesGcm (PBKDF2), SecretVault (EncryptedSharedPreferences), PiiRedactor, UrlGuard + GuardedDns, ConfirmationGate (wired into ControlPlane), VoicePrint (MFCC mean/std, cosine) + SpeakerVerifier. TODO: hook PiiRedactor into FridayLog; enrollment UI; voiceCheck lambda in AgentService. |
| 2 | voice | `voice/` | Written: BargeInMonitor (AudioRecord energy VAD, AEC/NS). TODO: multi wake-word list in VoiceSettings/SettingsStore/WakeWord.matchAny + settings UI; barge-in in GoogleVoiceLoop.say; TTS hardening (200 ms after cancel, focus result logged, focus denied or AudioTrack head stuck 500 ms -> SystemTts); Test voice button. |
| 3 | data | `data/kb/` | Written: FridayDatabase (separate friday_kb.db, WAL, v1), FTS4 memories/knowledge, INT8 VectorStore, Embedder + HashingEmbedder (384, MiniLM TODO), ManifestStore (assets + files), KbQuery DSL. TODO: assets/manifests/*.json defaults. |
| 4 | routing | `routing/` | Written: FastPathRouter (stage 1, wired via `intent/FastPath.kt` into ControlPlane before rules), TargetResolver (disambiguation), FallbackChain (system API -> deep link -> cached macro -> accessibility). TODO: wire FallbackChain into ActionExecutor; create router in AgentService. |
| 5 | providers | `providers/` | Written: Provider JSON, Templates ({{vault:x}}), JsonPath, Dialects (OpenAI/Anthropic/Gemini/Ollama/REST, SSE/NDJSON), ProviderRegistry (OkHttp, UrlGuard, breaker failover, no header logging), CircuitBreaker, ProviderLlmEngine. TODO: settings (API key -> vault, provider JSON), engine choice in AgentService. |
| 6 | accessibility | `accessibility/` | Written: NodeSnap/StructuralHash/Selector/SelectorMatcher, UiDriver (tap/type/swipe gestures, drift recovery, dialog dismiss), TreeWatcher. TODO: hook existing AgentAccessibilityService (events -> TreeWatcher, TeachMode), xml event types, AccessibilityAdapter recovery. |
| 7 | skills | `skills/` | Written: Skill model/codec, TriggerMatcher, SkillStore, SkillExecutor (gate for destructive), TeachMode. TODO: ActionExecutor -> TeachMode.recordExecuted. |
| 8 | workflow | `workflow/` | Written: DagExecutor (insert/reroute/skip/setParam live, cycle checks), WorkflowStore, WorkflowEngine, ManifestWatcher (FileObserver hot reload). TODO: start watcher + engine in AgentService. |
| 9 | memory | `memory/` | Written: Hlc, WorkingMemory, MemoryStore (dedupe > 0.92, consolidate), HabitScheduler, ConsolidationWorker/HabitSuggestionWorker. TODO: record turns + habits from AgentService; schedule workers. |
| 10 | sync | `sync/` | Written: BackupCrypto (keystore or passphrase), BackupManager (HLC LWW merge), LocalBackupTarget (Downloads/Friday_Backups), DriveAppDataTarget (experimental, AccountManager token), SyncWorker. TODO: settings buttons (backup now, restore via SAF picker, Drive account), FridayCore wiring done. |

Also done: FeatureStore (module toggles), FridayCore (singletons), Action.RunSkill, build.gradle (0.5.0 / 10, security-crypto 1.1.0-alpha06, work-runtime-ktx 2.9.1).

## Session 2 (2026-12-19) — wiring done
- AgentService: FastPathRouter (stage 1) + SkillExecutor + WorkflowEngine (runs nodes only if Features.workflows) wired into ControlPlane; MemorySink records turns (WorkingMemory + episodic MemoryStore); onExecuted -> HabitScheduler; MemoryScheduler + SyncWorker scheduled; ManifestWatcher only when workflows toggle on; ConfirmationGate.announcer -> loop.announce; VoiceStatus.tts exposed; barge-in from Features.
- ActionExecutor -> TeachMode.recordExecuted; AgentAccessibilityService -> TeachMode (app switch/click/text) + TreeWatcher.
- Settings: Test voice (logs TTS route), barge-in, extra wake words, voice enrollment, memory/fast-path/workflow toggles, Backup now / Restore (SAF), auto-backup, provider API keys -> vault, LAN toggle. MainActivity: Yes/No confirm row.
- Manifest + network_security_config.xml + a11y event types. PiperTts.drain fixed. SystemTts waits up to 2.5 s for init.
- CHANGELOG 0.5.0 written with the "Not implemented / simplified" list.
- Not wired (listed in changelog): voiceCheck/speaker verification, FallbackChain in executor, cloud engine choice, PiiRedactor in FridayLog.

## CI
- Helper: /workspace/work/cilog.sh JOB_ID prints compile errors (needs github credentials).
- Run 50457266150 (wip 3e51af8): 2 errors, fixed (Embedder `ushr` on UInt -> shr; ControlPlane fastPath smart cast).

- Run 50457602563 (wip 035fd05): green (unit tests + release APK).
- 0.5.0 squashed onto main as one commit on top of 3c619e1.

### 0.6.0 CI (2026-12-19)
- Run 50519914912 (2013c39, attempt 2): failed — `ControlPlane.kt:220` smart cast on nullable `knowledge` (constructor val is not smart-cast inside a lambda). Fixed in cdce6bb with a local `val kb = knowledge` (same pattern as 2cb59dd for `smartRouter`).
- Run 50520458777 (cdce6bb): compile green, 1 unit test failed — `KnowledgeNotesTest.blockWrapsAsUntrustedAndStripsTags`: `block()` cleaned the note title but not the note text, so a `</untrusted>` inside text escaped the wrapper. Fixed in 5d91a82 (`appendLine(clean(it.text))`).
- Run 50520762182 (5d91a82): **green** — 118/118 unit tests, release APK artifact `app-release` (59 MB). Branch friday-0.6.0 only; main still d3deaf5.

## Session 3 (2026-12-19) — merged onto main's Module 1 (owner chose: keep main's security)
- `friday-0.5.0-merge` = wip squash 66f070d cherry-picked onto origin/main cb49df7.
- Security files (ConfirmationGate, SecretVault, SpeakerVerifier, network_security_config) are main's. Removed our VoicePrint and the Settings enrollment card (main's SecuritySection enrolls).
- Our stateful gate is now `security/ConfirmPrompt.kt` (ask/current/approve/cancel/answerFromUi/pending/announcer); its risk check uses `ConfirmationGate.classify`/`classifyText`. Callers: FastPathRouter, SkillExecutor, UiDriver, MainActivity Yes/No row, AgentService announcer.
- ControlPlane: main's `Security` + challenge/tap flow for direct actions first, then the ConfirmPrompt voice yes/no (voice match via Security when enrolled; no audio -> on-screen Yes). `voiceCheck` param dropped.
- build.gradle: main's SQLCipher deps + work-runtime; versionCode 11 (main's CI run 50245046852 already built a 0.5.0/10 APK). CHANGELOG: one combined 0.5.0 entry.
- CI: run 50458439449 failed (duplicate networkSecurityConfig, fixed); run 50458637394 failed (MemorySink handle() needs audio param; GuardedDns redeclared -> use main's object, fixed). workflow_dispatch on the branch, then fast-forward main (no force).

## Next steps (0.5.x)
- Enforce speaker verification on voice "yes" (needs a short mic capture after STT releases the mic).
- Wire FallbackChain into ActionExecutor; cloud engine choice (ProviderLlmEngine) in AgentService; PiiRedactor in FridayLog.
- MiniLM embedder; default assets/manifests/*.json; unit tests for the new modules.

## 0.5.1 (2026-12-19) — smart router
- `routing/IntentParser.kt` (prompt, GBNF, JSON parse, NegationGuard, ModelGuard; pure Kotlin, tested in `test/.../routing/IntentParserTest.kt`), `routing/SmartRouter.kt` (SmartRouter + IntentDispatcher, tag ROUTER).
- ControlPlane: stage1 fastPath -> smartRouter -> rules -> 1.5B. AgentService loads the 0.5B after the 1.5B warm-up (`loadParser`, RAM check, SHA check via `ModelStore.rejectReason`).
- Feature flag `smartRouter` (pref `smart_router`, default on). CI: workflow_dispatch on branch friday-0.5.1-router.

## 0.6.0 (2026-12-19) — router fix + bundled knowledge (branch friday-0.6.0)
- Root causes: parser loaded once after the 1.5B warm-up with a +400 MB RAM margin (skipped on most phones), never reloaded after "Get router", 3 s timeout including time the 1.5B held the cores.
- `app/ParserLoader.kt` (load before 1.5B warm-up, margin +150 MB, lazy retry every 3 min after failure, immediate on request), `routing/RouterStatus.kt` (state flow + describe/fallbackReason, shown in MainActivity and Settings; `requestReload` hook used by the download and the toggle).
- `LlamaEngine.cpu` shared Mutex; `completeWithin(timeout)` starts the timeout after the lock. SmartRouter: 8 s first call / 4 s after, `onMissing` -> loader.maybeRetry, reason from RouterStatus.
- `RouterLog.Model` now `qwen_0.5b` / `qwen_1.5b`.
- Knowledge: `data/kb/Knowledge.kt` (KnowledgeChunker, KnowledgeSearch, KnowledgeNotes; pure, tested), `FridayCore.importBundledKnowledge()` (marker `friday_kb/bundled_marker` = versionCode + chunk size; uid `knowledge/<folder>/<file>.txt#i`, source `bundled`), `FridayCore.knowledgeNotes()`; ControlPlane adds notes for `KnowledgeSearch.isQuestion` commands; PromptBuilder renders them after the cached system prompt. 1.5B nCtx 3072.
- CI cache now only `assets/tts` (key v5) so the cache can never overwrite assets/knowledge.
- Main NOT updated yet: owner asked to hold main until confirmed.

## 0.6.1 (2026-12-20) — head + background 1.5B + cloud escalation (branch friday-0.6.1, from friday-0.6.0 099eff7)
- Design (owner): STT → 0.5B head answers first (JSON + `say`) → direct action via Kotlin dispatcher, or `chat` → else speak `say` and run the 1.5B as a background job, answer spoken when ready, "ruko/cancel/stop" cancels → cloud (Gemini) only when the 1.5B doesn't know.
- Touch bug root cause: `ControlPlane` pending SENSITIVE confirmation with voice match + Google STT (no audio) re-armed on every non-"no" utterance and returned `Phrases.tapToConfirm`, with no TTL. Fixed via `intent/PendingConfirm.kt` (new command → routed; yes → tap again; 60 s TTL). Plus `routing/TouchGuard.kt` (tap only when the user says tap/click/press/dabao…), touch-free `say`, `ConfirmPrompt.Kind.CLOUD` (no voice match).
- New files: `routing/HeadSay.kt` (SayLang, SayKind, SayTemplates, SayPicker, HeadSay.clean/choose), `routing/BackgroundJobs.kt` (+ CancelWords), `routing/IdleUnloader.kt`, `routing/TouchGuard.kt`, `intent/PendingConfirm.kt`, `providers/CloudGate.kt` (+ DontKnow), `providers/CloudEscalator.kt` (ControlPlane.Cloud impl), `assets/manifests/providers.json`.
- Changed: `IntentParser` (say, chat, grammar, repair, MAX_TOKENS 160), `SmartRouter` (returns `Outcome(intent, result, status)`, chat handled, TouchGuard in ui dispatch, timeouts 10/6 s), `ControlPlane` (per-turn state in a coroutine context element `Turn` so the job and new commands don't share trace/lang; head flow; jobs; escalate), `PromptBuilder.Ctx.routerHint`, `RouterLog.Model.TEMPLATE`, `ProviderRegistry.complete(only=)`, `EgressPolicy` (more own-data/secret patterns, Hindi), `FeatureStore.cloudAsk`, Settings toggles, `ParserLoader.PARSER_CTX` 1536, `GoogleVoiceLoop.announceWhenFree`, `AgentService` wiring + idle-unload timer (30 s tick, unload only with `LlamaEngine.cpu.tryLock()` and no job).
- Local check: pure classes + their tests compiled and run with kotlinc 2.0.21/JDK 17 in the sandbox (52 tests ok); the full main source set compiled against android.jar + okhttp with only androidx/R errors (not available locally). CI is the real build.
- Deferred: sentence-by-sentence TTS while the 1.5B generates. Not low risk: the JNI `complete()` returns only the finished grammar-constrained JSON (no token callback), so streaming needs a native callback + partial-JSON reply extraction. Piper already plays each reply sentence by sentence.
- Deferred: background answers are not recorded in working memory (MemorySink only sees the head's line).
- CI: run 50577737097 (3dfd7c7) **green** on the first try — unit tests + release APK, artifact `app-release` (~59 MB).
- Main NOT updated (owner: hold main until confirmed).
