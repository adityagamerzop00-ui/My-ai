# My AI: on-device Android agent

A private voice assistant for 4–6 GB RAM phones. Everything personal stays on the device.

| Module | Package | What it does |
|---|---|---|
| A | `data` | Room database: preferences, habit graph, tasks and steps, screen observations, recovery logs, egress log |
| B | `voice` | Silero VAD → streaming ASR → context re-ranker → Piper TTS, with barge-in (sherpa-onnx) |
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
- `tts/en_US-amy-low.onnx`, `tts/tokens.txt`, `tts/espeak-ng-data/` (vits-piper-en_US-amy-low int8)

Without them the app installs and the service starts, but the voice loop stays off. On first start the app copies `espeak-ng-data` to internal storage (about 18 MB).

## Status
- The LLM is a stub (`StubLlmEngine`). Rule-based commands work: open apps, call, timers, alarms, torch and settings. Free-form requests need the llama.cpp engine (Qwen2.5-1.5B Q4_K_M).
- The release build is signed with the debug key so it installs directly. Use your own keystore before publishing.
