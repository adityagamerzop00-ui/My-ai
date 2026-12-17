# Changelog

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
