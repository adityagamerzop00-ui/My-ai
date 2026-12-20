# Friday DAG and release policy

`friday_dag.json` is the contract-first feature graph and `../tools/friday_pipeline.py` is its standard-library policy harness. The Python harness is intended for CI, mocked dry-runs, and offline release-policy evaluation; it is not a claim that this repository has a remote training service, telemetry backend, or an LLM API endpoint.

## Isolation / promotion contract

1. A node declares typed input/output fields, dependencies, and a model-routing tier. The graph rejects missing dependencies and cycles and exposes topological layers.
2. A staging node has its own sandbox and SHA-256 checkpoint. Traversal outside that sandbox is rejected.
3. Promotion is denied while the feature toggle is off or either static validation or mocked dry-run fails. A verified file is written to a sibling temporary file and atomically replaced; post-swap check failure restores the prior bytes.
4. `specs/master_manifest.json` contains compact hashes only. `--update-manifest` patches named feature keys without rewriting unrelated entries; CI uses `--check-manifest`.

Example local checks:

```sh
python3 tools/friday_pipeline.py --dry-run
python3 -m unittest discover -s tools -p 'test_*.py' -v
python3 tools/friday_pipeline.py --update-manifest
python3 tools/friday_pipeline.py --check-manifest
```

## Routing

Android request routing keeps deterministic fast paths/rules first. For remaining requests, the shared policy scores transcript structure locally: scores at or below `0.38` can use Qwen 0.5B; higher scores bypass the small parser and go to Qwen 1.5B. Model-load failure is still permitted to use the existing fallback behavior, and every voice turn emits one redacted `ROUTER` record with UTC timestamp, complexity score, chosen model, latency, fallback reason, status, and outcome. Python policy events deliberately omit transcript text.

## Training / canary policy

The policy layer validates (it does not collect or train) scrubbed batches: every teacher score is at least 0.85, synthetic share is no more than 35%, replay share at least 30%, and training is due weekly or at 500 new examples. Pre-production rejects any touch/UI regression, golden-set pass under 98%, any critical destructive violation, or p95 latency growth above 5%. Canary rings are 5%, 25%, 100%; failed shadow validation holds progression, error rate above 1% rolls back, and the latency rollback ratio is configurable (default 1.20x baseline).

## Explicit external integrations not present

- CI now builds and uploads `app-debug` only after unit tests pass, plus the existing release artifact. This repository has no configured device push service or FCM credentials, so CI cannot deliver a handset notification on an `apk_updates` channel. The artifact is available in the GitHub Actions run; a notification requires a separately configured, permissioned delivery integration.
- There is no training corpus/teacher service, production telemetry source, canary controller, model hot-swap runtime, or rollback deployment service wired here. Policy functions and mocked tests enforce the contract in isolation; they must not be represented as live operations.
- Existing Android physical touch/accessibility, visual/UI components, habits, voice, model, search, and provider code was not changed by these policy additions.
