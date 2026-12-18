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

## Left
- Wiring listed above, SettingsActivity sections, MainActivity confirm buttons, manifest (REQUEST_DELETE_PACKAGES, WRITE_EXTERNAL_STORAGE maxSdk 28, network security config for LAN http), unit tests, CHANGELOG 0.5.0, README.

## Known compile issues
- None confirmed yet (first local compile pending).

## Next steps
1. Finish wiring, compile locally, fix.
2. Squash to one commit on main, push, watch Actions run, fix until green.
