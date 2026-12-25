# Changelog

## 0.6.5 — Intent over keywords: "start learning" starts teach mode, confident 0.5B action parses execute locally, keyword app-launch only for resolvable apps (versionCode 21)

- **From the 0.6.3 phone log:** "Friday start learning" (asking for teach mode) was parsed by the 0.5B as a cloud-labelled ui_action, discarded as a "cloud question", then hijacked by a keyword rule into `open_app "learning"` → "I couldn't find an app called learning. Which app?" — the opposite of understanding intent. Three fixes:
- **Teach triggers expanded:** "start learning", "learning", "learn", "seekhna hai" start teach mode alongside "start teaching" (stage-1, before any parser/rule).
- **0.5B action parses execute locally.** SmartRouter no longer discards a parse for its route label: launch/call/message/setting/media/ui/close actions dispatch on-device even when labelled cloud_gemini; only genuine questions (query_gemini) take the chat path. The 0.5B parses it, locals execute it — the 1.5B stays last resort for chat/knowledge.
- **Keyword app-launch guard.** RuleRouter's open/start/kholo rules only fire when the named app resolves in the catalog (or is a package name); unresolvable words fall through to the 0.5B instead of launching nonsense or clarifying about fake apps.

## 0.6.4 — Workable, learnable, free to talk: import-video flow, teach hint on failure, "one moment" filler + faster parser fall-through (versionCode 20)

- **From the 0.6.3 phone log:** "edit video on CapCut" now opens CapCut via the lexicon rescue (verified in log: `local_override`, status ok). The follow-up "import the video on it" still failed: the parser burned ~9 s on two cloud parses, then the 1.5B timed out at 30 s — 46 s to a failure reply.
- **Import/add video (workable).** New lexicon: "import (the/a) video", "add video", "video import karo" → Tap("New project") in the foreground editor, so the CapCut flow continues locally by touch after the editor opens; parser cloud routes for it now local-override into the rescue instead of chat.
- **Learnable.** When everything falls through and the 1.5B output can't be parsed, Friday now adds its teach hint: say "start teaching", do the task once (Friday records your taps), then "save skill as \<name\>" — the skill then runs by voice trigger. (Teach mode existed; it was undiscoverable.)
- **Free to talk.** (1) If routing takes over 5 s, Friday speaks "One moment… / Ek pal…" instead of silence (barge-in still cancels). (2) A confident cloud/chat parse no longer burns ~4 s parsing the second speech alternative — remaining alternatives go straight to the cheap lexicon rescue. (3) The log scrubber trims contact names before its common-word stoplist, so stray-space names ("Can ") no longer mask the word "can".

## 0.6.3 — "Edit video on CapCut" really opens CapCut: editor rescue, no 1.5B warm-up starving the parser, never-open-yourself guard (versionCode 19)

- **From the 0.6.2 phone log:** "you can edit video on kepard" (CapCut misheard) hit a 6 s 0.5B parse timeout — the 1.5B warm-up was still hogging the CPU — the lexicon had no "edit video" rule, and the 1.5B finally answered `open_app com.localagent`: it opened Friday itself, silently. Three fixes:
- **No 1.5B warm-up at startup.** The 0.5B parser now loads first *alone* (it is the routing brain for English/Hindi/Hinglish); the 1.5B loads lazily on first genuine need via the bounded path. Parser timeout 6 s → 10 s as insurance. Local commands keep going to on-device execution — physical touches, zero scripts.
- **Edit-video rescue.** `UiCommands.textSteps` recognises "edit/make/create (a) video/reel (in/on X)" (EN/Hinglish/Hindi): X when it resolves to a known app, otherwise the default editor CapCut — so even an STT-garbled editor name opens the right app locally instead of dissolving into chat or the 1.5B.
- **Never open yourself.** ControlPlane refuses any open_app resolving to Friday's own package and asks which app instead; the 1.5B prompt now states explicitly: never open com.localagent/friday, open_app takes an app name from the App map, unresolved editor → CapCut.
- **Log readability + Piper.** The log scrubber no longer masks common function words that are rare names ("can" read as [PERSON_1]); Piper trips to the system voice after 2 silent sentences — it renders 0-sample silence on the test phone while the fallback speaks fine (a startup probe was tried and dropped during the release fix; the breaker alone handles the symptom).

## 0.6.2 — Routing fix from on-phone logs: 0.5B parser is the main brain (loaded first, awaited), instant local small-talk, sane 1.5B timeouts (versionCode 18)

- **Root cause (0.6.1 phone logs):** the 0.5B parser loaded only *after* the 1.5B warm-up, so the first ~35 s of every service start bypassed it (`parser_not_loaded`) and fell to a cold 1.5B that timed out at 10 s — even "hello" failed twice.
- **Parser first + awaited.** AgentService loads the 0.5B parser before the 1.5B warm-up (its memory guard still protects tight phones); SmartRouter awaits an in-progress cold load (bounded 20 s) instead of instantly bypassing, and runs the deterministic lexicon rescue even if the parser never comes up. Parse timeout 3 s → 6 s. Local commands keep routing to on-device execution (touches/apps) with no Python anywhere.
- **Instant small-talk.** New pure `routing/SmallTalk`: greetings / how-are-you / thanks / bye / name questions / standalone "ok" in English, Hindi and Hinglish, answered locally with zero model load (whole-utterance only — "hello play music" still routes normally).
- **1.5B timeouts fixed.** Completion budget 10 s → 30 s; the pre-call model load is bounded at 45 s with a clean "too slow" reply instead of an unbounded hang.
- **Piper silence breaker.** After 3 consecutive silent renders (as seen on the test phone: 0 samples), Piper is skipped for the session and the system TTS speaks directly; any audible sentence resets the streak.

## 0.6.1 — Links + share-to-Friday: paste/share an Instagram reel (or any link), Friday opens it in its app (versionCode 17)

- **open_link end-to-end (new `open_link` tool).** RuleRouter extracts the first http(s) URL or bare
  domain from the ORIGINAL command text (reel/video ids are case-sensitive; the matcher copy is
  lowercased), trims sentence punctuation, https-prefixes bare domains, and requires a real domain
  (bare filenames like "photo.png" are not links; negated commands never open). Validator re-checks;
  Planner emits ACTION_VIEW — an Instagram reel/post opens in Instagram and plays, a YouTube link in
  YouTube, anything else in the browser. The 1.5B model can call it too, with a reel example in the
  tool spec.
- **Share-to-Friday.** MainActivity gains an ACTION_SEND text/plain filter: share any text/link from
  any app (Instagram reel → Share → Friday) and it runs as a normal command through the pipeline —
  including when Friday is already open (onNewIntent). The home screen closes so the video keeps the
  foreground; failures are logged, never crash.

## 0.6.0 — Automatic worker: verify-and-retry taps, scheduled commands, task resume, keep-alive watchdog, trust tiers, local eyes (versionCode 16)

- **Verify after every touch (Phase 2).** The touch-step runner now checks its work: after opening
  an app it confirms the expected package reached the foreground (one relaunch retry); after a tap
  it compares screen signatures (`VERIFY` logs); a refused tap retries once at the node's centre, a
  missing label re-finds after a settle. Done-but-unchanged taps are logged, never re-tapped (no
  double-flipped toggles).
- **Scheduled commands.** "kal subah 8 baje WhatsApp kholo", "tomorrow at 8 am call mom",
  "5 minute baad music chalao" → new pure `ScheduleTimeParser` (EN/HI/Hinglish) + `schedule_task` /
  `cancel_schedule` tools → persisted `ScheduleStore` + one-time WorkManager jobs → at fire time the
  command runs through the normal pipeline in AgentService and Friday speaks/posts the result
  (tap-to-run alert fallback where Android 12+ refuses background service starts). Alarm/timer
  phrases are left to their own rules; negated commands never schedule.
- **Interrupted-task resume.** Touch sequences journal their remaining steps (`TaskJournal` +
  `UiStepCodec`); on failure the tail is kept (24h) and "continue / aage badhao / आगे बढ़ाओ"
  resumes at the failed step instead of starting over.
- **Keep-alive watchdog.** Every 30s the service checks the accessibility service is alive; if OEM
  battery savers killed it, one tap-to-fix alert (→ Accessibility settings) is posted, cleared when
  it returns. Gated by the new **Auto tasks** toggle.
- **Speaker-checked confirmations (fixed).** With a voiceprint enrolled, a plain spoken "yes" no
  longer approves pending actions at ANY level: the utterance must voice-match (or the on-screen
  tap is the second factor, as with Google STT text-only audio).
- **Trust tiers.** A CONFIRM-level action proven 5+ times (`TrustTiers` over habit stats) runs
  without asking, logged as `trusted_habit` on the ROUTER line; SENSITIVE (call/send/pay/delete…)
  is never waived. Toggleable in Settings.
- **Local eyes.** When no cloud provider is usable, the vision loop falls back to the on-phone 1.5B
  model reading the screen dump (no API key, fully offline; `model=Qwen 1.5B route=local`). Default
  Gemini model bumped to `gemini-2.5-flash` (override via `gemini_model` vault key as before).
- **Workflows on by default** (engine was built but opt-in) and **release-signing prep**: set
  `FRIDAY_KEYSTORE` (+ password/alias env vars, or a gitignored `keystore.properties`) and release
  builds sign properly; without them CI/local keep the debug key. Skipped per request: offline
  on-device STT (#9) — Google STT remains.
- **Think-and-do fallback (same release):** whatever the deterministic layers cannot handle now
  reaches the eyes loop (Gemini with your key, or the local 1.5B) — it can tap/type/scroll *or simply
  answer* (new `reply` step). Only clear pure information questions skip the screen look and go to
  the 1.5B chat/web-search path (`looksLikePureQuestion`, EN/HI/Hinglish, conservative). A vision
  `fail` before any tap falls through to the 1.5B tools/chat instead of giving up. The 1.5B prompt
  also carries a visible-screen summary (local-only) so its tool picks are screen-grounded.
- **Tests:** `ScheduleTimeParserTest`, `TrustTiersTest`, `ResumePhrasesTest`, `UiStepCodecTest`
  (new pure cores) — local harness 48/48 incl. regressions; full Android build via CI.

## 0.5.4 — Eyes + Gemini: see the screen, ask Gemini how to tap/edit (versionCode 15)

- **Give Friday eyes.** New `ScreenEyes` dumps the foreground screen two ways: the accessibility
  element list (labels, clickable/editable/scrollable flags, 0..1000-relative tap points) on every
  Android version, and — on API 30+ — a real screenshot photo (scaled to 800px) when a task needs it.
- **Ask Gemini with your API key.** Save a Gemini (AI Studio) key in Settings › Provider API keys
  with the name **`gemini_key`** and Friday gains a built-in Gemini provider (`gemini-2.0-flash`,
  override with a `gemini_model` vault key) through the existing guarded provider dispatcher
  (SSRF guard, circuit breaker, vault-resolved `x-goog-api-key` header, never logged). Vision
  requests send text + image parts via the Gemini dialect's new `buildVision`.
- **See → ask → tap loop.** New opt-in stage in the control plane (after rules, before the 1.5B chat;
  Settings › Provider API keys › "Gemini screen vision", **off by default**): dump/photo the screen →
  ask Gemini for the single next touch (label preferred, coordinates fallback; CapCut flow hints in
  the prompt) → execute it as a physical touch on this phone → re-dump and repeat (max 5 steps, stops
  if the screen stops changing). ROUTER lines show `model=Gemini route=cloud_gemini`.
- **Safety unchanged.** Off/no-key/no-screen-control/not-a-touch-task/provider-failure all fall
  through silently to the previous local chain. Negated commands never reach the planner; destructive
  tap labels and sensitive typing still ask first (ConfirmPrompt); outbound task/screen text is
  PII-redacted; the photo is only captured/sent with the feature on.
- **Tests:** `VisionStepsTest` (step parsing/clamping, dump formatting, prompt, touch-task heuristic),
  `GeminiVisionTest` (vision wire format + text fallback). Local pure-Kotlin run: 84/84 pass; full
  Android build via CI.

## 0.5.3 — Local foreground touch execution (CapCut-class editors), EN/HI/Hinglish reliability (versionCode 14)

- **Strictly local, physical-touch execution.** Video editing and other in-app work runs only as real
  touches in the foreground app through the Stage B Kotlin dispatcher (`ui_action`): launch the editor
  by its AppCatalog package, then tap/scroll/navigate on screen. Friday never generates or runs a
  script (no Python/FFmpeg/MoviePy/OpenCV anywhere in the path), and editing commands are never
  handed to web search or answered with how-to text. `routing/UiCommands.kt` maps the parser's params
  and the user's words to an ordered touch sequence (OpenApp → taps/scrolls), preserving every step
  of a multi-part request ("CapCut mein text add karo aur export karo" taps Text, Add text, Export).
- **CapCut-class editors first-class.** `AppCatalog`: CapCut gains spoken aliases (cap cut, cap-cut,
  कैपकट, कैप कट) and joins the prompt package map; InShot and KineMaster added. Catalog lookup now
  has a conservative fuzzy fallback (one edit on 6+ letter names) so STT mishearings ("cup cut",
  "capcutt") still resolve. The 0.5B parser prompt carries CapCut/Hinglish/Devanagari examples and
  forces those commands local; the 1.5B prompt says in-app steps are `ui_action` device actions.
- **Multi-language reliability (EN/HI/Hinglish).** The smart router now tries up to two speech
  alternatives (previously only the top transcript), Google STT language follows the re-ranked
  candidate actually acted on, and the re-ranker knows catalog aliases so en-IN/hi-IN alternatives
  snap to the intended app in any script. Replies gain a Hinglish (Roman Hindi) voice line set
  (`SpeechLanguage.HINGLISH`, English Piper voice) alongside English and Devanagari Hindi.
- **No dropped tasks at the confidence border.** Parser timeout/error, unknown or < 0.5 confidence,
  a `cloud_gemini` route for plainly local work, and unsupported dispatches first take the
  deterministic lexicon rescue (Stage B, logged as `model=rules …_rescue` in the ROUTER line);
  only then the existing chain runs: cloud_gemini → rules → 1.5B chat. A new `ui_action` tool
  (ToolSpec → Validator → `Action.UiAction` → Planner → accessibility adapter) gives rules and the
  1.5B the same touch capability, so the fallback path can still act.
- **Safety unchanged and applied everywhere.** Validator (unknown app/command → clarify/unsupported),
  confirmation gate (destructive taps — Delete/Send/Post/Share… by label or transcript — need a yes;
  the executor still refuses unconfirmed sensitive actions) and the deterministic negation guard
  (don't/never/mat/नहीं… blocks destructive intents; negated text is never lexicon-rescued) all stay
  in force on every path, direct dispatcher taps included (ConfirmPrompt).
- **Tests:** CapCut/EN/HI/Hinglish `UiCommands` sequences and rescues, catalog fuzzy/alias lookup,
  RuleRouter touch patterns, `ui_action` validator/planner/gate mapping, grammar coverage, Hinglish
  detection and phrases. (`UiCommands` is pure Kotlin, unit-tested without Android.)

## 0.5.2 — Router log line (versionCode 13)

- **One ROUTER line per voice command** saying which model handled it, in logcat, the log file and the in-app Logs screen:
  `ROUTER cmd="<text, max 60>" model=<fast-path|Qwen 0.5B|Qwen 1.5B|rules> action=<action|chat> route=<local|cloud_gemini|-> status=<ok|failed|needs_confirm|fallback> conf=<0.00> parse_ms=<n> exec_ms=<n> reason=<…|->`
- `model=Qwen 0.5B` when the 0.5B parsed it and the Kotlin dispatcher ran it; `Qwen 1.5B` with the reason when it fell back to the conversational path (`low_conf`, `unknown`, `timeout`, `parser_not_loaded`, `toggle_off`, `negation_blocked`, `cloud_unwired`, `unsupported`, `parser_error`, `clarify_pending`); `fast-path` for stage 1 (skills, memory, teach mode); `rules` for the rule router and yes/no confirmation answers. Failures add `llm_timeout`, `llm_unparsed`, `exec_failed`, `voice_mismatch`, `unsupported`.
- Built in `routing/RouterLog.kt` (`RouterTrace` filled by `SmartRouter` and `ControlPlane`, emitted once in `ControlPlane.handle`'s `finally`); the existing PII redaction runs over the line. The older per-step parser lines moved to the `PARSE` area so `ROUTER` is exactly one line per command.
- The Logs screen has no filters, so ROUTER lines appear inline with the rest of the log.
- **Tests:** `RouterLineTest` (format, truncation/quoting, emit-once, status escalation, clamping).

## 0.5.1 — Two-stage smart router (versionCode 12)

- **Smart router (stage A, intent parser):** Qwen2.5-0.5B-Instruct (official `Qwen/Qwen2.5-0.5B-Instruct-GGUF`, q4_k_m, 491 MB) runs as a second llama.cpp context and turns each command (English, Hindi, Hinglish) into one JSON intent: `action`, `params`, `route`, `negated`, `confidence`. Output is constrained by a GBNF grammar (exact key order, the nine allowed actions); anything that still fails to parse is treated as `unknown`. System prompt lives in `routing/IntentParser.SYSTEM_PROMPT`.
- **Smart router (stage B, executor):** `routing/IntentDispatcher` is plain Kotlin. launch_app → open_app (AppCatalog via the validator), call → call, message → send_message, setting → toggle_setting (wifi, bluetooth, flashlight, DND, airplane, brightness), media_control → volume up/down/mute and play/pause/next/previous media keys (or search_media when a song is named), ui_action → back/home/recents/notifications/scroll/tap-by-text through the accessibility service, close_app → go Home after a confirmation. Tool calls go through the normal validator and confirmation gate; calls, messages, destructive taps and close always ask first (`ConfirmPrompt` / `ConfirmationGate`). Every command logs `ROUTER status=ok|failed|needs_confirm|fallback parse=… exec=… total=… ms`.
- **Fallbacks:** `unknown`, confidence < 0.5, `query_gemini` / `cloud_gemini`, a parser timeout (3 s) or a missing parser all fall through to the existing rules and the 1.5B conversational model (0.4.2 rule kept: tools only for explicit device actions). No third model.
- **Code-side safety:** only GGUFs whose file name contains "Instruct" are loaded (both models; base models are refused with a log line), and the 0.5B file must match its known SHA-256 (hashed once after download, then cached by size + mtime). A deterministic negation check (don't, do not, never, stay, keep, mat, band mat, rehne do, nahi, मत, नहीं, रहने दो…) blocks close/remove/delete intents even when the model outputs them.
- **Memory:** the parser loads after the 1.5B warm-up only when the phone reports enough free RAM (model size + 400 MB) and is not in low-memory state; otherwise, or if loading fails, Friday logs it and keeps the 1.5B path.
- **Settings:** Memory & automation › "Smart router (Qwen 0.5B)", on by default. Setup › AI brain now downloads the router model after the 1.5B ("Get router ›" when only the 1.5B is present).
- **Tests:** JSON parsing (noise, braces in strings, garbage, low confidence, clamping) and the negation / model-name guards.

### Simplified
- `cloud_gemini` / `query_gemini` go to the on-device 1.5B chat; no cloud engine is wired yet.
- "Close app" sends the user Home (Android doesn't let an assistant kill other apps), after a yes.
- Turning the toggle on needs a Friday restart to load the parser; turning it off takes effect immediately (the parser stays in memory until restart).
- The parser sees only the top speech transcript, not the alternatives.
- Media control acts on the active media session / music stream, not on a named app.

## 0.5.0 — Security module, skills, memory, backups (versionCode 11)

### Security (Module 1)
- **Hardware keys**: an AES-256-GCM key in the Android Keystore, generated in StrongBox when the phone has it, otherwise the TEE (Settings › Security shows which). A second Keystore key (HMAC-SHA256) is ready for signing skills.
- **Vault**: `SecretVault` keeps API keys and tokens in EncryptedSharedPreferences under a Keystore master key. Values are never logged.
- **Encrypted database**: Room now runs on SQLCipher. The passphrase is random and stored only wrapped by the Keystore key. On the first start after the update the existing plaintext `agent.db` is exported to an encrypted copy, verified (same tables and schema version) and swapped in; the plaintext file is deleted only after that. If anything fails, Friday keeps the plaintext database and Settings shows "fallback".
- **Voice check (optional)**: enroll 4 short takes in Settings › Security. The voiceprint is the mean and spread of MFCCs and their deltas (a lightweight heuristic, not a neural speaker model), compared by cosine against a per-user threshold; scoring takes well under 100 ms. Liveness: each sensitive action asks for a fresh random challenge phrase ("orange 42"); a replay of the same clip or flat loudspeaker-like audio is rejected.
- **Confirmation gate**: calls, messages, payments, deleting, uninstalling, clearing data and resets need confirmation; with a voiceprint they need the challenge phrase plus a voice match, or a tap on Friday's notification in Google speech mode (which gives Friday no audio). The executor itself refuses unconfirmed sensitive actions.
- **Network guardrails**: every request goes through an SSRF guard that blocks private, loopback, link-local (including 169.254.169.254), CGNAT and other non-public addresses after DNS, so rebinding can't sneak through. LAN access is off unless the user opts in and lists the hosts; plain http works only for those hosts. A network security config bans cleartext elsewhere and trusts only system CAs.
- **PII redaction** now applies to every log line (phone, email, Aadhaar/PAN/IFSC, cards, UPI, IPs, contact names) and to outgoing query strings as a last check.

### Skills, routing, memory, backups
- **Routing:** stage-1 fast path (teach mode, remember/recall/forget, skill triggers, delete/uninstall with disambiguation, workflows) runs before the rules and the LLM. Toggle: Settings › Memory & automation › Fast-path routing.
- **Skills:** "start teaching" records your taps, typing and app switches through the accessibility service plus Friday's own successful steps; "save skill as <name>" stores it; saying the name runs it through the normal executor (destructive steps ask first).
- **Memory:** every turn goes to working memory and (when on) to an encrypted-at-rest local store as an episodic memory; habits are counted per hour. WorkManager jobs: consolidation every 6 h, habit suggestions hourly (off by default), daily backup (off by default).
- **Confirm prompt:** stage-1 deletes, uninstalls, cancels and destructive skill steps wait in `ConfirmPrompt` (risk from `ConfirmationGate.classify`) with on-screen Yes / No buttons and voice yes/no; with a voiceprint enrolled a voice "yes" needs a voice match, or the on-screen Yes when the engine gives no audio. Provider API keys go into `SecretVault`.
- **Voice:** extra wake words, barge-in toggle, "Test voice" button (speaks a sample and logs the TTS route), system TTS now waits briefly for its engine instead of dropping the first reply, cleaner AudioTrack drain check.
- **Accessibility:** also listens to view clicks / text changes / focus / scroll (teach mode) and re-hashes the screen on content changes (tree watcher).
- **Backup:** Backup now / Restore from file in Settings; AES-GCM encrypted, HLC last-writer-wins merge.
- **Manifest:** REQUEST_DELETE_PACKAGES, storage permission for Android 8–9 (maxSdkVersion 28).

### Not implemented / simplified
- Embeddings use a hashed bag-of-n-grams embedder (384-d), not MiniLM.
- Google Drive backup is experimental and needs your own OAuth client; local backups go to Downloads/Friday_Backups.
- Workflow engine and manifest hot reload are off by default (Settings › Workflows, experimental; restart Friday after turning on). Workflow nodes that need confirmation are skipped in the background.
- Cloud providers: API keys can be saved, but Friday still uses the on-device model (or simple commands); choosing a cloud engine is not wired yet. FallbackChain (system API → deep link → macro → accessibility) is written but not wired into the executor.

## 0.4.5 — TTS silent while "speaking" fixed
- Root cause: Google's speech recognizer mutes the media stream on many phones (to hide its beeps) and doesn't always unmute it, so Piper audio played into a muted stream. TTS now unmutes STREAM_MUSIC before every reply.
- Any Piper error (model, AudioTrack, generate) is caught and logged; previously an exception before playback left Friday stuck in "speaking" with no audio.
- Each sentence logs sample count, sample rate, peak level and time; silent output is detected.
- If Piper produces nothing audible, the reply is spoken with the phone's own TextToSpeech (en-IN / hi-IN) instead.

## 0.4.4 — Audible TTS on the speaker
- TTS now plays on the media stream (USAGE_MEDIA, CONTENT_TYPE_SPEECH), so it follows the media volume and goes to the loudspeaker.
- With no wired or Bluetooth headset connected, the AudioTrack pins the built-in speaker, so it never routes to the earpiece.
- Before speaking: audio mode is reset to NORMAL if something left it in call/communication mode, transient audio focus is taken (others duck) and released afterwards, and a muted media volume is raised to 40%.
- Playback is drained before the track is released, so short replies are no longer cut off.
- Logs the TTS route (device, volume, mode). Adds MODIFY_AUDIO_SETTINGS.

## 0.4.3 — App package map
- New `AppCatalog`: 105 apps (Google, OEM clocks/cameras/galleries, social, music/OTT, shopping/food, UPI and banking, Indian utilities, games) mapped from spoken phrases and Hindi aliases to official package names, with OEM fallbacks (e.g. timer/clock -> com.google.android.deskclock, then Samsung/Xiaomi/OnePlus/Oppo/Vivo clocks).
- The system prompt now carries a JSON map of the 43 most-used apps and tells the model to check it before web_search or any fallback; open_app takes the package name.
- The app resolver checks the map first (first installed candidate), then raw package names, then launcher labels. Logged as ROUTE "app map".
- LLM context raised to 2048 tokens for the larger cached prompt.

## 0.4.2 — Talk, don't act
- The LLM prompt now first checks whether the command explicitly asks for a device action (open an app, call, message...). If not, no tool runs and Friday answers conversationally with reply.
- Clarify is used only when a device action is asked but a detail is missing.

## 0.4.1 — English first
- Speech recognition now listens in English (en-IN) as the main language, with Hindi (hi-IN) as backup: on Android 14+ it auto-detects and switches between them; if detection is unsupported it uses plain en-IN, and if en-IN is unavailable it falls back to hi-IN.
- The MIC log line shows the active language. Logs are unchanged.

## 0.4.0 — Google speech recognition and logs
**Speech recognition**
- Speech-to-text now uses Android's default recognizer (Google), language hi-IN. On Android 14+ it also enables automatic language detection and switching between en-IN and hi-IN, so mixed Hindi and English is understood; if the recognizer rejects that (language not supported/unavailable), Friday falls back to plain hi-IN.
- Partial results show live; up to 3 alternatives are kept and the wake word is checked on all of them.
- Listening pauses while Friday is thinking or speaking and restarts after each result. Errors back off (0.5 s up to 5 s) and the recognizer is recreated after a client error or 3 errors in a row.
- Removed from the app: Silero VAD, the zipformer streaming model and Whisper Tiny (about 130 MB smaller APK). Voices are unchanged: Amy (English) and Priyamvada (Hindi).
- Barge-in (talking over a reply) is not available with the system recognizer.

**Logs**
- New end-to-end log: logcat tag `Friday`, a rolling file (`files/logs/friday.log`), and a Logs screen (button on the home screen) with Copy, Share and Clear.
- Each turn logs mic, STT alternatives, wake word, rule hits, LLM time and raw output, parsed result, decision, each step and verification, outcome, and TTS, with millisecond timings.

## 0.3.0 — Hindi
**Hindi and English, each in its own native voice**
- Two fixed Piper voices, never switched: Amy (en_US, low) for English and Priyamvada (hi_IN, medium) for Hindi. No voice picker, no fallback voice.
- Friday hears Hindi: after each turn, multilingual Whisper Tiny (int8, on device) checks whether you spoke Hindi or English (detection limited to en/hi, so never Urdu script) and transcribes Hindi in Devanagari.
- Speak Hindi and Friday answers in Hindi: the language model is told to reply in Hindi, and fixed lines (confirmations, alarm/timer/settings, errors, "Yes?") have Hindi versions. Hindi yes/no (हाँ, नहीं, ठीक है, रहने दो) work for confirmations.
- Wake word works in Hindi transcripts too (फ्राइडे, जार्विस, टॉमी, with "अरे"/"हे").
- On Hindi turns the English model's guesses are kept as extra candidates, so app and contact names and Hinglish ("youtube kholo") still resolve.
- APK grows by about 120 MB (Whisper Tiny ~104 MB, Hindi voice ~19 MB). Hindi turns take roughly 1-2 s longer on mid-range phones.

## 0.2.0 — Friday
**Speech recognition**
- Dynamic thresholding: `NoiseFloorEstimator` measures the room's noise (20th-percentile floor over ~3 s of non-speech, falls fast, rises slowly, plus fluctuation). `SpeechDetector` raises the Silero VAD cut-off in loud or fluctuating rooms, and a frame only counts as speech when it is louder than the floor by a margin.
- Barge-in uses a stricter, noise-aware bar and never teaches the noise floor (so our own voice can't skew it).
- Turns are force-ended after 15 s, so a TV can't keep the mic open.
- Wake word (Friday, Jarvis, Tommy, or a custom word) checked fuzzily at the start of the utterance; "Friday" alone gets "Yes?". A follow-up window lets you answer without repeating it.

**Settings** (saved instantly, applied live, survive restarts)
- Sensitivity, adapt to room noise, re-measure room, pause before answering, wake word on/off and choice, follow-up window, speaking speed, colour palette, haptics, reset to defaults.

**Look**
- Renamed to Friday. Animated orb face with Idle, Listening, Thinking and Acting states, ripple rings and haptic ticks.
- Palettes: Celestial Pulse, Warm Ember, Kinetic Mint. Grain texture and frosted cards.
- New adaptive launcher icon (with themed-icon layer) and notification icon.

**Quality**
- Unit tests for the noise estimator, adaptive thresholds, wake word and settings run in CI before every build.
