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

## 0.5.3 (2026-12-23) — local foreground touch execution, EN/HI/Hinglish reliability
- Scope: video editing / in-app work is local foreground physical touch only (Stage B `ui_action` +
  AppCatalog), never a generated script (no Python/FFmpeg/MoviePy/OpenCV anywhere; grep-clean).
- New pure-Kotlin `routing/UiCommands.kt`: EN/HI/Hinglish words -> ordered UiSteps (OpenApp via
  AppCatalog package, then Tap/Scroll/Back/Home...). Parser params normalised + lexicon scan merged;
  negated text is never rescued. Unit-tested (`UiCommandsTest`).
- SmartRouter: tries up to 2 STT alternatives; parser timeout / unknown / low-conf / cloud-for-local /
  unsupported dispatch -> lexicon rescue (model=rules, `*_rescue` ROUTER reason) before the
  cloud_gemini -> rules -> 1.5B chain. Negation still aborts. Timeout on alt 1 = rescue-only for alt 2.
- New `ui_action` tool end-to-end (ToolSpec -> Validator -> Action.UiAction -> Planner -> a11y adapter
  incl. notifications global) so rules/1.5B fallback can touch too. ConfirmationGate judges UiAction
  taps by label+transcript; dispatcher taps keep ConfirmPrompt. Executor defence unchanged.
- AppCatalog: CapCut aliases (cap cut, cap-cut, कैपकट, कैप कट) + prompt map; InShot/KineMaster added;
  conservative fuzzy lookup for STT mishearings (1 edit, 6+ letters). Reranker entities += aliases.
- SpeechLanguage.HINGLISH (Roman Hindi; English Piper voice, Hinglish Phrases); PiperTts normalises
  HINGLISH->ENGLISH engine. GoogleVoiceLoop reply language follows the reranked top candidate.
- Tests: 74 pure-Kotlin unit tests pass locally (kotlinc 2.0.21 + JDK 17 harness; Android files
  parse-checked, full compile via CI). Version 0.5.3 / versionCode 14.

## 0.5.4 (2026-12-23) — eyes + Gemini vision planner
- `accessibility/ScreenEyes.kt`: dump() = UiDriver.snapshot -> VisionSteps.formatDump (labels/flags/
  0..1000 coords, pure, tested); screenshotBase64() API30+ takeScreenshot -> PNG scaled 800px -> Base64.
- `providers`: Dialects.buildVision (inlineData image part, Gemini only; others text fallback);
  ProviderRegistry.complete(..., imageBase64) prefers Gemini, same guard/breaker/failover;
  reload() synthesises a built-in "gemini" provider (gemini-2.0-flash, {{vault:gemini_key}}
  x-goog-api-key) when no manifest defines one. usable() gates on the key existing.
- `routing/VisionSteps.kt` (pure): Step parse (first-object, clamp 0..1000), buildPrompt (task +
  dump + history + CapCut hints), formatDump, looksLikeTouchTask, VisionStage interface.
- `app/VisionRunner.kt`: loop <=5: dump -> (photo) -> providers.complete -> parse -> execute
  (tap label/coords via UiDriver.tapAt, type into editable, scroll/back/home) -> re-dump; stops on
  Gemini done/fail, unchanged screen x2, gated label/typing (ConfirmPrompt), or any null condition.
  NegationGuard.isNegated(task) -> null before anything. PiiRedactor on task+dump outbound.
- ControlPlane: visionStage stage after rules, before 1.5B (skipped while a clarification is open).
  ROUTER model=Gemini route=cloud_gemini. FeatureStore.geminiVision (default off) + Settings toggle
  and gemini_key/gemini_model hint in the Providers card. Version 0.5.4/15.
- Verified locally: pure subset kotlinc 2.0.21/JDK17 = 84/84 tests. Android files parse-checked;
  full compile+tests via PR CI.
