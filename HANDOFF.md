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

## 0.6.0 (2026-12-23) — automatic worker (phases 1-4 except offline STT, skipped at user's request)
- Verify+retry (#4): IntentDispatcher.executeSteps — verifyForeground (AppCatalog packages vs
  foreground; one relaunch), tapLabelVerified (pre/post ScreenReader hash; Refused->re-find+tapAt
  centre; Missing->settle 800ms+re-find; Done+unchanged logged only, never re-tapped). Planner-path
  already verified via ActionExecutor/Verifier/RecoveryEngine.
- Scheduler (#5): routing/ScheduleTimeParser (pure; EN/HI/Hinglish relative/day/daypart/clock;
  alarm/timer guard) -> RuleRouter schedule-first (NegationGuard-checked) -> schedule_task/
  cancel_schedule (ToolSpec+Validator+Planner INTERNAL ops) -> exec/ScheduleStore (prefs JSON +
  WorkManager one-time) -> app/ScheduledTaskWorker (startForegroundService w/ EXTRA_RUN_COMMAND;
  fallback tap-to-run AlertNotify) -> AgentService.runExternalCommand (waits controlRef, handle(),
  tts.speak + alert). NOTIFICATION-triggered tasks NOT built (time-based only).
- Resume (#7): routing/UiStepCodec + TaskJournal (prefs, 24h TTL); executeSteps saves tail each
  step, clears on success; IntentDispatcher.resume(); ControlPlane 1c trigger via ResumePhrases
  (short commands only) + taskResumer/hasPendingTask ctor hooks; AgentService wires journal/dispatcher.
- Watchdog (#6): AgentService.watchdog(FeatureStore) 30s loop, instance==null twice -> AlertNotify
  tap-to-Accessibility-settings (WATCHDOG_ID 9201), auto-clear on restore. Gated by autoTasks.
- Speaker confirmations (#3): ControlPlane plain-yes branch: voiceMatchRequired -> verify(audio)
  must pass when audio present, else tap-to-confirm pending (any level). 1b ConfirmPrompt path already enforced.
- Trust tiers (#11): security/TrustTiers (keyFor+waive pure); HabitScheduler.totalFor/trusted;
  AgentService records TrustTiers.keyFor (was class simpleName; old stats orphaned by key change);
  ControlPlane.decide waives CONFIRM only, executes with Source.CONFIRMATION (executor guard),
  trace reason trusted_habit. SENSITIVE never. Toggles: trustTiers/autoTasks (Features, default true).
- Local eyes (#8): VisionRunner(localLlm) — providers unusable -> 1.5B complete(SYSTEM+prompt,"",256)
  20s timeout, dump-only (no screenshot), trace Qwen 1.5B/local. AgentService passes llm.takeIf{LlamaEngine}.
- Workflows default TRUE (was opt-in). Gemini default model gemini-2.5-flash (vault gemini_model overrides).
- Signing prep (#1): build.gradle.kts FRIDAY_KEYSTORE[_PASSWORD|_ALIAS|_PASSWORD] env or keystorePath
  props (gitignored keystore.properties/*.jks) -> release config; else debug (CI unchanged). Real
  keystore + PR merge remain the user's steps. #9 offline STT skipped; #10 needs on-device test w/ key.
- Tests: ScheduleTimeParserTest/TrustTiersTest/ResumePhrasesTest/UiStepCodecTest new; rebuilt pure
  harness at /tmp/tools (jdk4py 17 + npm kotlinc 2.0.21 + stubs) = 48/48. Version 0.6.0/16.
- Think-and-do fallback (folded into 0.6.0 pre-release): VisionSteps +reply action;
  looksLikePureQuestion (question word in first 4 tokens + !looksLikeTouchTask + no deictics);
  VisionRunner gate now pure-question-only skip (was touch-task-only engagement), reply->spoken,
  fail/undecodable at step1 with no taps -> null fallthrough to 1.5B. PromptBuilder.Ctx.screenSummary
  (AgentService fills from ScreenReader.summary(), local model only) + grounding rule line.
  Tests: VisionStepsTest +4, PromptBuilderTest new; harness moved to workspace .harness/ (gitignored,
  survives /tmp wipes; toolchain still /tmp via jdk4py+npm) = 54/54.

## 0.6.1 — Links + share-to-Friday (versionCode 17, unmerged/in-flight)

- `open_link` tool end-to-end: RuleRouter `extractUrl` on ORIGINAL text (https?:// first, else bare
  domain ≥2 segments; trims `.,!?)]"'`; https-prefix; dot-in-host required; bare `photo.png`-style
  filenames rejected) → `Hit("open_link")` inside the same `!NegationGuard` block as the scheduler;
  ACTION_VIEW via Planner (Instagram reel → Instagram app plays it). Validator re-checks the URL.
- Share target: MainActivity SEND/text-plain filter + `handleShare` in onCreate/onNewIntent —
  shared text runs as a normal command via `AgentService.EXTRA_RUN_COMMAND`; home finishes so shared
  video keeps foreground.
- Local harness MOVED to workspace `harness/` (plain dir; `.harness/` dot-dir does NOT survive
  snapshot restores — it vanished once). 70/70 incl. new RuleRouterTest cases. Toolchain recipe
  unchanged (/tmp/tools: jdk4py 17.0.9.2 + kotlin-compiler 2.0.21).
- NOTE: sandbox restores can leave HEAD at the branch point with all prior work as working-tree
  changes. Before committing: `git fetch`, verify `git diff origin/<branch>` shows only the new
  delta, patch-reset-apply, re-run harness, then commit+push.

## 0.6.2 — Routing fix from on-phone logs

- Evidence (0.6.1 phone logs): "hello" → `parser_not_loaded` (0.5B loaded only after 1.5B warmUp; ~35 s cold window) → cold 1.5B → 10 s timeout twice. Piper rendered silence (0 samples @ 0 Hz) → system TTS fallback each reply.
- AgentService: `loadParser()` FIRST (unconditional; internal memory guard still protects tight phones), then 1.5B warmUp. `parserReady` CompletableDeferred completed on every loadParser exit; `SmartRouter(parser = { parserReady.await() })`.
- SmartRouter: suspend parser supplier; `route()` awaits it (parserWaitMs=20s); parser-down → lexicon rescue (`parser_down_rescue`) before returning null; parse timeout 6 s.
- ControlPlane: `SmallTalk` after stage-1, guarded by `pendingClarify == null` (trace RULES/chat/local); 1.5B load bounded 45 s + `llm_not_loaded` guard; AgentService passes llmTimeoutMs=30 s.
- PiperTts: silentStreak breaker — 3 silent sentences → `piperBroken`, straight to SystemTts; audible write resets. Root cause of device silence still unknown.

## 0.6.3 — CapCut log follow-up

- 0.6.2 phone log: "you can edit video on kepard" → parser timeout 6009 ms (1.5B warmUp still running) → lexicon rescue null (no edit-video rule; appMention fuzzy ratio kepard/capcut ~0.17, hopeless) → 1.5B answered open_app com.localagent (self!) → silent no-op launch. Vision never ran (geminiVision feature off by default).
- Fixes: AgentService startup = loadParser() only (1.5B lazy via ControlPlane bounded load); SmartRouter parse timeout 10 s; UiCommands EDIT_VIDEO regex + editVideoApp() (trailing in/on word via AppCatalog.lookup else "capcut") wired into textSteps; ControlPlane.decide self-open guard (BuildConfig.APPLICATION_ID → Clarify); PromptBuilder static line "never open yourself… unresolved editor → CapCut".
- PiperTts: silentStreak threshold 3→2 (a one-shot generate() probe was added then dropped during CI bisect — sampleRate is a property on GeneratedAudio; breaker alone suffices). Root cause of device silence still unknown.
- PiiScrubber COMMON_WORDS stoplist (can/will/may/aur/hai…): contact named "Can" no longer masks the word "can" in logs. Routing text was never scrubbed — log-display only.
- Tests: UiCommandsTest +2 (editVideoOnGarbleOpensCapCut, editVideoNamedEditorWins), new PiiScrubberTest (2) in harness.

## 0.6.4 — workable / learnable / free-to-talk

- 0.6.3 log proof: edit-video rescue opened CapCut (`local_override`, status ok) ✓; Piper breaker tripped ✓. Follow-up "import the video on it" failed: 2 parser cloud parses (9 s) + 1.5B 30 s timeout = 46 s to failure.
- UiCommands: import/add-video Lex → Tap("New project") (foreground editor). SmartRouter CODE_CLOUD: confident (≥0.85) cloud parse skips remaining alt parses (rescue-only). GoogleVoiceLoop: 5 s filler (`Phrases.oneMoment`, checks `thinkJob.isActive`). ControlPlane `llm_unparsed` → didntGet + `Phrases.hintTeach` (TeachMode already in FastPathRouter: start teaching → records taps → "save skill as \<name\>" → TriggerMatcher runs it). PiiScrubber trims term keys pre-stoplist.
- [PERSON_1] first-candidate-only masking in logs remains unexplained after source audit (whole-line scrub + stoplist verified in scratch; reranker/WakeWord cannot emit it; routing text itself is clean — WAKE line proves it). Trim fix applied defensively; watch next log.

## 0.6.5 — intent over keywords (from "start learning" log)

- Failure chain (0.6.3 log): "start learning" → 0.5B ui_action{app=start_learning} route=cloud_gemini conf 0.9 → SmartRouter cloud branch discarded (rescue null) → RuleRouter `start X` keyword regex → open_app{learning} → Validator Clarify(fake app). Service stop in log was manual (no crash); TTS fallback was the pre-existing Piper breaker, unrelated.
- Fixes: FastPathRouter teach Cmd regex gains learn/learning/seekhna variants (stage-1 anchored). SmartRouter: cloud branch now gated to NON-dispatchable actions (DISPATCHABLE set); confident action parses dispatch locally regardless of route label (trace route forced "local" + reason cloud_label_local_dispatch). RuleRouter openAppHit guard: AppCatalog.lookup==null && no dot → rule misses (fallthrough to 0.5B/vision/1.5B) instead of fake-app Clarify.
- PR #3 merged after this commit; v0.6.5 tagged on main.

## Release process (0.6.1+)

- Push a tag `v<versionName>` (e.g. `v0.6.1`) on the branch tip → CI (`.github/workflows/build.yml`,
  `on.push.tags: v*`) builds `assembleRelease` and publishes a GitHub Release with the APK attached
  (`Publish GitHub release` step, `contents: write`). No manual artifact downloads needed — sandbox
  cannot fetch Actions artifacts (Azure blob EOF), so releases must be published by CI itself.
- APK is debug-signed unless `FRIDAY_KEYSTORE*` secrets are configured in the repo.
