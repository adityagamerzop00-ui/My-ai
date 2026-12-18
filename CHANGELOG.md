# Changelog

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
