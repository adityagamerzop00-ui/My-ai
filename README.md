# Friday: on-device Android agent

A private voice assistant for 4–6 GB RAM phones. Everything personal stays on the device.

| Module | Package | What it does |
|---|---|---|
| A | `data` | Room database: preferences, habit graph, tasks and steps, screen observations, recovery logs, egress log |
| B | `voice` | Silero VAD → streaming ASR + Whisper Hindi check → context re-ranker → Piper TTS (English and Hindi voices), with barge-in (sherpa-onnx) |
| C | `intent` | Control plane: rule fast path + grammar-constrained LLM → validated typed actions |
| D | `exec` | Intent / accessibility / device adapters on their own threads, visual verification, self-healing recovery |
| E | `research` | PII scrubbing and egress policy before any web lookup (Wikipedia, DuckDuckGo, Open-Meteo, Frankfurter) |
| – | `app` | `AgentService` wires A–E; `MainActivity` is the setup screen |

## Build
CI builds `app-release.apk` on every push to `main` (Actions → latest run → Artifacts).
Locally: download `sherpa-onnx-2.0.4.aar` from the sherpa-onnx releases into `app/libs/sherpa-onnx.aar`, then `./gradlew assembleRelease`.

## Models (CI downloads them into `app/src/main/assets/`; for local builds run the same commands from the workflow)
- `vad/silero_vad.onnx`
- `asr/encoder.int8.onnx`, `asr/decoder.onnx`, `asr/joiner.int8.onnx`, `asr/tokens.txt` (sherpa-onnx-streaming-zipformer-en-20M mobile, int8 encoder)
- `tts/en_US-amy-low.onnx`, `tts/tokens.txt`, `tts/espeak-ng-data/` (vits-piper-en_US-amy-low int8, English voice)
- `asr/whisper/tiny-encoder.int8.onnx`, `asr/whisper/tiny-decoder.int8.onnx`, `asr/whisper/tiny-tokens.txt` (sherpa-onnx-whisper-tiny, multilingual: detects Hindi vs English and transcribes Hindi)
- `tts/hi/hi_IN-priyamvada-medium.onnx`, `tts/hi/tokens.txt` (vits-piper-hi_IN-priyamvada-medium int8, Hindi voice, about 19 MB)

Friday has one fixed native voice per language: Amy for English, Priyamvada for Hindi. Speak Hindi and Friday replies in Hindi with the Hindi voice; speak English and it replies in English. There is no voice switch and no fallback voice.

Without them the app installs and the service starts, but the voice loop stays off. On first start the app copies `espeak-ng-data` to internal storage (about 18 MB).

## Status
- Language model: llama.cpp (pinned tag in the workflow) built with the NDK for arm64 (armv8.2-a+dotprod), via `LlamaEngine` + `app/src/main/cpp/llama_jni.cpp`. The app downloads Qwen2.5-1.5B-Instruct Q4_K_M (1.1 GB, Apache-2.0) on the setup screen. Until it's downloaded, or on CPUs without dotprod, `StubLlmEngine` is used and only rule-based commands work.
- The release build is signed with the debug key so it installs directly. Use your own keystore before publishing.


## Friday 0.2.0: voice tuning and settings
- Speech detection adapts to the room's noise automatically (Settings › Listening shows the measured noise and the current speech bar).
- Wake word: say "Friday, open YouTube". Change it to Jarvis, Tommy or your own word in Settings, or turn it off.
- Every setting is saved instantly and applied without restarting.
- See CHANGELOG.md for details. Release builds are still signed with the debug key; sign with your own keystore before publishing to a store.
