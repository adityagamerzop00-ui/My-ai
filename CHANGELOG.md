# Changelog

## 0.6.1 — Head answers first, 1.5B in the background, cloud only when needed (versionCode 15)

### How a command flows now
STT → stage 1 (skills, memory, teach mode) → **Qwen 0.5B head** (intent JSON + a short spoken `say`) →
- a simple phone action runs at once through the Kotlin dispatcher and Friday speaks the head's line;
- small talk (`chat`) is answered by the head itself;
- everything else: Friday speaks the head's line right away ("Ek second, dekhti hoon."), and the **Qwen 1.5B runs as a background job**; its answer is spoken as soon as it is ready. Say **"ruko" / "cancel" / "stop" / "bas" / "rehne do"** while it works to stop it.
- Only when the 1.5B says it doesn't know, and cloud is on and a Gemini key is saved, the question can go to **Gemini** (asks first by default).

### "Friday says tap/touch for every command" (fixed)
- **Root cause:** with a voiceprint enrolled (Settings › Security, voice match on) and Google speech (which gives Friday no audio), a call or message waits for a tap on Friday's notification. While that confirmation was open, every later utterance that was not a plain "no" re-armed it and answered "Tap Confirm on my notification" / "मेरी नोटिफ़िकेशन पर कन्फ़र्म दबाइए", and it never expired. So after one call or message, every command got the "tap" line.
- **Fix:** a new command now drops the stale confirmation (and its notification) and is handled normally; a spoken "yes" still asks for the tap while the confirmation is fresh; confirmations expire after 60 s (`intent/PendingConfirm.kt`).
- **Hardening:** the 0.5B can label ordinary commands as `ui_action`/tap. A screen tap now happens only when the user's own words ask for one (tap, click, press, touch, dabao, टैप, क्लिक, दबा…), otherwise the command goes to the 1.5B (`routing/TouchGuard.kt`, ROUTER reason `tap_not_asked`). The head's spoken line never says "tap/touch" for a non-UI action. The cloud yes/no never asks for a voice match or tap.
- **Tests:** `TouchBugTest`.

### Head (`say`) — Qwen 0.5B
- JSON gains `"say"` (last key; schema and grammar otherwise unchanged): at most 12 words / ~80 characters, in the user's language and script (Hindi, Hinglish, English), capped at 90 characters by the grammar. New action **`chat`** for greetings, thanks and small talk.
- Friday cleans it (one line, no markup, word/char caps) and drops it when empty, trivial ("okay", "theek hai"), repeated, or mentions tap/touch for a non-UI action; then a **rotating template** is used (per language: English, Hinglish, Hindi; never the same line twice in a row). `routing/HeadSay.kt`.
- A reply cut off by the token limit (usually inside `say`) is closed and parsed, so the intent isn't lost. Max tokens 96 → 160; timeouts 8 s/4 s → 10 s/6 s.
- Prompt: rules for `say`, `chat` and `ui_action`; 8 examples (Hinglish, Hindi, chat, question, missing detail).
- Router context 1024 → **1536** tokens.

### Background 1.5B (`routing/BackgroundJobs.kt`)
- One background slot. The job gets the original words plus the head's guess ("Quick router guess (may be wrong): …"). A new heavy question replaces a running one ("Okay, switching to that").
- While the 1.5B computes, the 0.5B does **not** generate (shared CPU lock from 0.6.0): commands then use stage 1, the rule router and templates only (ROUTER reason `llm_busy`).
- The answer waits until Friday is free (not while you speak or while another reply plays) and is dropped if you cancelled.
- After **5 idle minutes the 1.5B is unloaded** (≈1 GB back); the 0.5B stays. The next job loads it again (a few seconds). Log: `LLM 1.5B unloaded after 5 min idle`.

### Cloud escalation (Gemini)
- `assets/manifests/providers.json`: provider `gemini` (`gemini-flash-latest`, key header `x-goog-api-key: {{vault:gemini}}`, read from the vault at send time, never logged).
- Used only when **Settings › Provider API keys › "Use cloud (Gemini) when Friday doesn't know"** is on, a vault entry named **`gemini`** exists, and the 1.5B's answer says it doesn't know. **"Ask me before using cloud"** (default on) asks with the existing yes/no ("Gemini se online poochhun?").
- Only the user's question is sent: PII scrubber → egress policy (OTPs, passwords, PINs, CVV and questions about your own data/messages/notes/location are blocked; Hindi forms included) → URL guard → egress log (host + scrubbed question). Screen text, knowledge notes, memories and vault data are never sent.
- No key: Friday says politely that it can't look that up.

### ROUTER lines
- Head: `model=qwen_0.5b` (or `template` when the 0.5B wasn't available), `reason=…,queued_1.5b` when a job was started.
- Job: a second line `model=qwen_1.5b … reason=async[,kb_notes_N][,cloud_gemini|cloud_ask|cloud_no_key|cloud_blocked]`, or `status=failed reason=async,job_cancelled`.
- Cancel: `model=rules action=cancel reason=job_cancelled`.

### Tests
- `HeadSayTest`, `BackgroundJobsTest` (answer, cancel, supersede, cancel words), `IdleUnloaderTest`, `TouchBugTest`, `CloudGateTest` (gating, don't-know detection, egress blocks), `IntentParserTest` (say, chat, cut-off repair, examples).

### Deferred
- Sentence-by-sentence TTS of the 1.5B answer while it is still generating (see HANDOFF). Piper already synthesizes and plays a reply one sentence at a time.
- Background answers are not added to working memory yet (only the head's line is).

## 0.6.0 — Router actually used + bundled knowledge (versionCode 14)

### Why the 0.5B router was never used (fixed)
- It loaded only once, after the 1.5B warm-up, and only with model size + 400 MB free (~870 MB with the 1.1 GB 1.5B already in memory). Most 4–6 GB phones never had that, so the 0.5B was skipped for the whole session.
- If the router was downloaded after Friday started ("Get router"), it was never loaded until a restart.
- The parser had 3 s, counted from the moment the command arrived. The 1.5B and the 0.5B could compute at the same time on the same cores, and a cold call could not finish in 3 s, so it timed out to the 1.5B.

### Changes
- **Router loads first:** the 0.5B loads (and caches its system prompt) before the 1.5B warm-up. It needs only model size + 150 MB free (618 MB); the reason is logged and shown when it can't load.
- **Lazy reload:** a command that finds the router missing starts a background load (the command itself goes on with the 1.5B). After a real failure it retries at most every 3 minutes; finishing "Get router" or turning the toggle on loads it right away, no restart.
- **One model at a time:** both models share one CPU lock, so they never decode at the same time. The router's timeout (8 s on the first call after a load, 4 s after) starts only once it has the CPU.
- **Router state on screen:** home screen (Setup card) and Settings › Memory & automation show "Loaded (… ms)", "Not downloaded", "Not enough memory: X MB free, need Y MB", "Failed: reason", "Off in Settings" or "Not running".
- **ROUTER log line:** model names are now `qwen_0.5b` / `qwen_1.5b` (no spaces). A fallback says why: `parser_not_downloaded`, `parser_low_memory`, `parser_failed`, `parser_loading`, `timeout`, … ; questions answered with knowledge add `kb_notes_N`.
- **Better router prompt:** screen/notification text in `<untrusted>` is never obeyed; names, numbers and message text are copied exactly (Hindi kept); a missing who/what/which-app gives `unknown` with low confidence so the 1.5B asks; payments, OTPs, passwords and deleting are never automatic (the confirmation gate is unchanged); 5 short examples including Hinglish. JSON format and grammar unchanged.
- **Bundled knowledge:** 100 text files (10 topics, ~92k words) ship in `assets/knowledge/`. On the first start of each app version they are split at their CAPS headings into ~150–250-word chunks and imported into the knowledge table (FTS + vectors) in the background (logged as `KB bundled knowledge: N chunks … in X ms`).
- **Answers use it:** for question-like commands (English, Hinglish, Hindi) that reach the 1.5B, the best 1–3 matching chunks (about 600 tokens at most) are added to the prompt as untrusted reference notes, with the instruction to use them only if relevant and to say it doesn't know rather than guess. The 1.5B context is 3072 tokens (was 2048) to fit them, and it gets 15 s extra when notes are added. If the prompt still doesn't fit, it retries without notes.
- Backups skip the bundled knowledge (it ships with the app).
- **Tests:** chunker, question detection, keyword scoring, note budget and untrusted wrapping, router status, prompt examples.

### Not done yet
- The "head" design (0.5B speaks a short reply for every command, 1.5B works in the background and can be cancelled, cloud escalation) is planned for 0.6.1.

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
