# Friday 0.5.0 — handoff

Base: main @ 3c619e1 (0.4.5). Work in progress on branch `friday-0.5.0-wip` until CI is green, then squashed into one commit on main.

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
- 0.5.0 squash (66f070d, parent 3c619e1, local only) was NOT pushed: origin/main is no longer 3c619e1.

## BLOCKER: main moved (not pushed, nothing forced)
origin/main = cb49df7 "Merge pull request #2 from feat/modules" (merged 2026-12-18 12:34 IST) = 7c6bcd8
"Friday 0.5.0 (Module 1): Keystore keys, vault, SQLCipher, voice check, confirmation gate, SSRF guard, log redaction".
It is a second, different implementation of the security module (also versionCode 10 / 0.5.0):
- its ConfirmationGate is a pure classifier (`classify(action, transcript): Level`, spoken challenge words/numbers),
  ours is a stateful pending-request gate (`ask/current/approve/cancel/answerFromUi/pending`) used by ControlPlane,
  FastPathRouter, SkillExecutor and MainActivity's Yes/No row.
- SecretVault differs (KEY_PREFIX + bytes API), SpeakerVerifier differs, plus SpeakerGate, SsrfGuard, KeystoreKeys,
  DbCrypto (SQLCipher on AgentDatabase), SecuritySection/SecurityPrompts in Settings, FridayLog redaction, 4 unit tests.
Cherry-picking 66f070d onto cb49df7 gives 8 conflicted files (12 hunks): CHANGELOG.md, app/build.gradle.kts,
AgentService.kt, ControlPlane.kt, security/ConfirmationGate.kt, security/SecretVault.kt, security/SpeakerVerifier.kt,
res/xml/network_security_config.xml.

Decision needed (owner): which security module wins.
- Option A (recommended): keep main's security module (it has tests, SQLCipher, log redaction, voice check) and port
  our callers to it: rename our gate to e.g. `security/PendingConfirmation.kt` (ask/approve/cancel/pending) and use
  main's `ConfirmationGate.classify` for the risk decision; use main's SecretVault API (same put/get/names); drop our
  SpeakerVerifier/VoicePrint in favour of main's; keep main's network_security_config and build.gradle (sqlcipher).
- Option B: keep ours and revert/replace main's Module 1 files (loses its tests and SQLCipher).
Then: rebase branch on cb49df7, resolve, dispatch CI (workflow_dispatch on the branch works), squash onto main.

## Next steps (0.5.x)
- Enforce speaker verification on voice "yes" (needs a short mic capture after STT releases the mic).
- Wire FallbackChain into ActionExecutor; cloud engine choice (ProviderLlmEngine) in AgentService; PiiRedactor in FridayLog.
- MiniLM embedder; default assets/manifests/*.json; unit tests for the new modules.
