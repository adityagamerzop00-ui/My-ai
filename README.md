# Friday: on-device Android agent

A private voice assistant for 4–6 GB RAM phones. Commands are understood and carried out on the device; speech-to-text uses the phone's default speech recognizer (usually Google), which may send audio to Google depending on the phone's settings.

| Module | Package | What it does |
|---|---|---|
| A | `data` | Room database: preferences, habit graph, tasks and steps, screen observations, recovery logs, egress log |
| B | `voice` | Two engines, switchable in Settings: Google `SpeechRecognizer` (mixed Hindi + English), or on-device duplex (sherpa KWS wake word → Silero VAD → streaming zipformer + Whisper-tiny second pass → streaming Piper TTS with barge-in) |
| C | `intent` | Control plane: rule fast path + grammar-constrained LLM → validated typed actions |
| D | `exec` | Intent / accessibility / device adapters on their own threads, visual verification, self-healing recovery |
| E | `research` | PII scrubbing and egress policy before any web lookup (Wikipedia, DuckDuckGo, Open-Meteo, Frankfurter) |
| 1 | `security` | Keystore AES/HMAC keys (StrongBox/TEE), encrypted vault, SQLCipher DB, voice check, confirmation gate, SSRF guard |
| – | `log` | `FridayLog`: end-to-end log to logcat (tag `Friday`), a rolling file and the in-app Logs screen |
| – | `app` | `AgentService` wires A–E; `MainActivity` is the setup screen; `LogsActivity` shows the live log |

## Build
CI builds `app-release.apk` on every push to `main` (Actions → latest run → Artifacts).
Locally: download `sherpa-onnx-2.0.4.aar` from the sherpa-onnx releases into `app/libs/sherpa-onnx.aar`, then `./gradlew assembleRelease`.

## Models (CI downloads them into `app/src/main/assets/`; for local builds run the same commands from the workflow)
- `tts/en_US-amy-low.onnx`, `tts/tokens.txt`, `tts/espeak-ng-data/` (vits-piper-en_US-amy-low int8, English voice)
- `tts/hi/hi_IN-priyamvada-medium.onnx`, `tts/hi/tokens.txt` (vits-piper-hi_IN-priyamvada-medium int8, Hindi voice, about 19 MB)
- On-device duplex engine (Module 2): `kws/` (sherpa-onnx-kws-zipformer-gigaspeech-3.3M: encoder/decoder/joiner, tokens.txt, bpe.model, keywords.txt with the presets), `asr/` (sherpa-onnx-streaming-zipformer-en-20M int8, renamed to encoder.int8.onnx / decoder.onnx / joiner.int8.onnx), `whisper/` (tiny-encoder/decoder int8 + tiny-tokens.txt), `vad/silero_vad.onnx`.

Speech recognition needs no bundled model: Friday uses the phone's default speech service (the Google app). It listens in hi-IN, and on Android 14+ also asks for automatic English/Hindi detection and switching (en-IN, hi-IN), so mixed Hindi and English works.

Friday has one fixed native voice per language: Amy for English, Priyamvada for Hindi. Speak Hindi and Friday replies in Hindi with the Hindi voice; speak English and it replies in English. There is no voice switch and no fallback voice.

Without the voice models, or without a speech service on the phone, the app installs and the service starts, but the voice loop stays off. On first start the app copies `espeak-ng-data` to internal storage (about 18 MB).

## Logs
Tap **Logs** on the home screen for a live view of every turn: `MIC` (listening, speech start/end), `STT` (alternatives and timing), `WAKE`, `ROUTE`/`RULE`/`LLM` (rule hits, model time and raw output, parsed result), `DECIDE`, `EXEC`/`VERIFY`/`RECOVER` (each step and check), `TTS`. Copy, Share or Clear from there. The same lines go to logcat (`adb logcat -s Friday`) and to `files/logs/friday.log` (rotated at 512 KB).

## Status
- Language model: llama.cpp (pinned tag in the workflow) built with the NDK for arm64 (armv8.2-a+dotprod), via `LlamaEngine` + `app/src/main/cpp/llama_jni.cpp`. The app downloads Qwen2.5-1.5B-Instruct Q4_K_M (1.1 GB, Apache-2.0) on the setup screen. Until it's downloaded, or on CPUs without dotprod, `StubLlmEngine` is used and only rule-based commands work.
- The release build is signed with the debug key so it installs directly. Use your own keystore before publishing.


## Friday 0.2.0: voice tuning and settings
- Speech detection adapts to the room's noise automatically (Settings › Listening shows the measured noise and the current speech bar).
- Wake word: say "Friday, open YouTube". Change it to Jarvis, Tommy or your own word in Settings, or turn it off.
- Every setting is saved instantly and applied without restarting.
- See CHANGELOG.md for details. Release builds are still signed with the debug key; sign with your own keystore before publishing to a store.

## Friday 0.6.0: on-device duplex voice
Settings › Speech engine › **On-device duplex voice** keeps all audio on the phone: a keyword spotter listens for the wake word (Friday, Jarvis, Tommy or your own), Silero VAD finds the end of the command, a streaming recogniser transcribes it and Whisper tiny double-checks unsure or Hindi commands. You can talk over Friday to interrupt. Watch `LATENCY` lines in Logs for per-turn timing and barge-in speed.
