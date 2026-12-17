# Changelog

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
