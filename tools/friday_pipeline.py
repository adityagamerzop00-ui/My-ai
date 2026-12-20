#!/usr/bin/env python3
"""Friday's contract-first DAG, routing, staging, training, and rollout policy harness.

This standard-library-only module is intentionally independent of Android runtime state. Android
routing mirrors ``route_request`` in TaskComplexity.kt; CI and dry-run tools can exercise policies
without model downloads, device permissions, telemetry credentials, or training data.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import logging
import os
import re
import shutil
import tempfile
import threading
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable, Iterable, Mapping

LOG = logging.getLogger("friday.routing")
SMALL_MODEL = "Qwen 0.5B"
LARGE_MODEL = "Qwen 1.5B"
SMALL_MODEL_MAX = 0.38
MULTI_STEP = re.compile(r"\b(?:and then|after that|then|first|next|finally|step by step|multiple|several)\b")
REASONING = re.compile(r"\b(?:why|compare|分析|explain|reason|summari[sz]e|plan|debug|code|implement|design|research|analy[sz]e|calculate|recommend)\b")
CONJUNCTION = re.compile(r"\b(?:and|or|but|while|after|before)\b")
SYNTHETIC_MAX = 0.35
MIN_TEACHER_SCORE = 0.85
MIN_REPLAY_RATIO = 0.30
RINGS = (5, 25, 100)


def complexity_score(text: str) -> float:
    """Deterministic policy score in [0, 1], based only on request structure/cues."""
    normalized = " ".join(text.lower().split())
    if not normalized:
        return 0.0
    length = min(len(normalized) / 180.0, 0.25)
    multi = len(MULTI_STEP.findall(normalized))
    reasoning = len(REASONING.findall(normalized))
    conjunctions = len(CONJUNCTION.findall(normalized))
    score = length + min(multi * 0.18, 0.36) + min(reasoning * 0.22, 0.44)
    score += min(conjunctions * 0.07, 0.21) + min(normalized.count("?") * 0.05, 0.15)
    if sum(normalized.count(mark) for mark in (",", ";")) >= 2:
        score += 0.10
    return min(max(score, 0.0), 1.0)


def route_request(text: str, *, small_available: bool = True, large_available: bool = True) -> dict[str, Any]:
    """Select model by complexity and emit one structured, transcript-free routing event."""
    started = datetime.now(timezone.utc)
    score = complexity_score(text)
    intended = SMALL_MODEL if score <= SMALL_MODEL_MAX else LARGE_MODEL
    selected = intended
    fallback = None
    if not small_available and not large_available:
        selected, fallback = "none", "no_model_available"
    elif intended == SMALL_MODEL and not small_available:
        selected, fallback = LARGE_MODEL, "small_model_unavailable"
    elif intended == LARGE_MODEL and not large_available:
        selected, fallback = SMALL_MODEL, "large_model_unavailable"
    event = {
        "timestamp": started.isoformat(timespec="milliseconds").replace("+00:00", "Z"),
        "complexity_score": round(score, 4),
        "selected_model": selected,
        "latency_ms": 0,
        "fallback_reason": fallback,
        "execution_outcome": "routed" if selected != "none" else "unavailable",
    }
    LOG.info(json.dumps(event, sort_keys=True, separators=(",", ":")))
    return event


@dataclass(frozen=True)
class NodeContract:
    node_id: str
    inputs: Mapping[str, str]
    outputs: Mapping[str, str]
    depends_on: tuple[str, ...] = ()
    routing: str = LARGE_MODEL

    def validate_payload(self, payload: Mapping[str, Any], schema: Mapping[str, str]) -> None:
        missing = [key for key in schema if key not in payload]
        if missing:
            raise ValueError(f"{self.node_id}: missing contract fields {missing}")
        for key, expected in schema.items():
            if expected == "string" and not isinstance(payload[key], str):
                raise TypeError(f"{self.node_id}.{key}: expected string")
            if expected == "object" and not isinstance(payload[key], Mapping):
                raise TypeError(f"{self.node_id}.{key}: expected object")
            if expected == "array" and not isinstance(payload[key], (list, tuple)):
                raise TypeError(f"{self.node_id}.{key}: expected array")


class DagPlan:
    """Validated acyclic node graph; ``layers`` provides deterministic execution order."""
    def __init__(self, nodes: Iterable[NodeContract]):
        node_list = list(nodes)
        self.nodes = {node.node_id: node for node in node_list}
        if not self.nodes:
            raise ValueError("DAG must contain at least one node")
        if len(self.nodes) != len(node_list):
            raise ValueError("duplicate node id")
        for node in self.nodes.values():
            unknown = set(node.depends_on) - self.nodes.keys()
            if unknown:
                raise ValueError(f"{node.node_id}: unknown dependencies {sorted(unknown)}")
        self.layers = self._layers()

    def _layers(self) -> tuple[tuple[str, ...], ...]:
        remaining = {key: set(node.depends_on) for key, node in self.nodes.items()}
        result: list[tuple[str, ...]] = []
        complete: set[str] = set()
        while remaining:
            ready = tuple(key for key in self.nodes if key in remaining and remaining[key] <= complete)
            if not ready:
                raise ValueError("DAG contains a cycle")
            result.append(ready)
            complete.update(ready)
            for key in ready:
                del remaining[key]
        return tuple(result)

    def as_schema(self) -> dict[str, Any]:
        return {"layers": [list(layer) for layer in self.layers], "nodes": {
            node_id: {"inputs": dict(n.inputs), "outputs": dict(n.outputs),
                      "depends_on": list(n.depends_on), "routing": n.routing}
            for node_id, n in self.nodes.items()
        }}


class IsolatedStager:
    """Checkpoint each node in its own staging directory; validate before atomic promotion."""
    def __init__(self, root: Path):
        self.root = root
        self.root.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._checkpoints: dict[str, str] = {}

    def stage(self, node_id: str, relative_path: str, content: bytes) -> Path:
        if Path(relative_path).is_absolute() or ".." in Path(relative_path).parts:
            raise ValueError("staged path must stay inside its node sandbox")
        node_dir = self.root / node_id
        destination = node_dir / relative_path
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(content)
        self._checkpoints[node_id] = hashlib.sha256(content).hexdigest()
        return destination

    def checkpoint(self, node_id: str) -> str | None:
        return self._checkpoints.get(node_id)

    def promote(self, node_id: str, staged: Path, target: Path, *,
                static_check: Callable[[Path], bool], dry_run: Callable[[Path], bool],
                feature_enabled: bool = False) -> None:
        if not feature_enabled:
            raise RuntimeError("promotion blocked: feature toggle is off")
        if not static_check(staged) or not dry_run(staged):
            raise RuntimeError("promotion blocked: static check or mocked dry run failed")
        target.parent.mkdir(parents=True, exist_ok=True)
        with self._lock:
            staged_bytes = staged.read_bytes()
            old_bytes = target.read_bytes() if target.exists() else None
            fd, tmp_name = tempfile.mkstemp(prefix=f".{target.name}.", dir=target.parent)
            try:
                with os.fdopen(fd, "wb") as tmp:
                    tmp.write(staged_bytes)
                    tmp.flush()
                    os.fsync(tmp.fileno())
                os.replace(tmp_name, target)
                # Re-read after swap; a failed verification restores the previous version atomically.
                if not static_check(target) or not dry_run(target):
                    raise RuntimeError("post-promotion verification failed")
            except Exception:
                try:
                    os.unlink(tmp_name)
                except FileNotFoundError:
                    pass
                if old_bytes is None:
                    target.unlink(missing_ok=True)
                else:
                    rollback = target.with_name(target.name + ".rollback")
                    rollback.write_bytes(old_bytes)
                    os.replace(rollback, target)
                raise


def patch_manifest(manifest_path: Path, entries: Mapping[str, Iterable[Path]]) -> dict[str, str]:
    """Patch only supplied feature hashes; unrelated manifest entries remain unchanged."""
    current = json.loads(manifest_path.read_text()) if manifest_path.exists() else {"v": 1, "h": {}}
    hashes = current.setdefault("h", {})
    for feature, paths in entries.items():
        digest = hashlib.sha256()
        for path in sorted(paths, key=lambda p: str(p)):
            digest.update(path.name.encode("utf-8"))
            digest.update(path.read_bytes())
        hashes[feature] = digest.hexdigest()
    compact = json.dumps(current, sort_keys=True, separators=(",", ":")) + "\n"
    manifest_path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{manifest_path.name}.", dir=manifest_path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as tmp:
            tmp.write(compact)
            tmp.flush()
            os.fsync(tmp.fileno())
        os.replace(tmp_name, manifest_path)
    finally:
        if os.path.exists(tmp_name):
            os.unlink(tmp_name)
    return hashes


def validate_training_batch(*, teacher_scores: Iterable[float], scrubbed: bool,
                             synthetic_count: int, total_count: int, replay_ratio: float) -> None:
    scores = list(teacher_scores)
    if not scrubbed:
        raise ValueError("training batch contains unsanitized traces")
    if not scores or min(scores) < MIN_TEACHER_SCORE:
        raise ValueError("teacher score below 0.85 or no scored examples")
    if total_count <= 0 or synthetic_count < 0 or synthetic_count / total_count > SYNTHETIC_MAX:
        raise ValueError("synthetic data exceeds 35% batch cap")
    if replay_ratio < MIN_REPLAY_RATIO:
        raise ValueError("replay buffer must be at least 30%")


def training_due(new_examples: int, *, weekly_due: bool = False) -> bool:
    return weekly_due or new_examples >= 500


def validate_preproduction(*, touch_ui_regression: float, golden_pass_rate: float,
                            critical_violations: int, p95_latency_increase: float) -> None:
    if touch_ui_regression != 0:
        raise ValueError("touch/UI accuracy regression must be zero")
    if golden_pass_rate < 0.98:
        raise ValueError("golden set pass rate must be at least 98%")
    if critical_violations != 0:
        raise ValueError("critical destructive violations must be zero")
    if p95_latency_increase > 0.05:
        raise ValueError("p95 latency increase exceeds 5%")


def evaluate_canary(*, ring: int, shadow_validated: bool, error_rate: float,
                    latency_ratio: float, latency_limit: float = 1.20) -> dict[str, Any]:
    if ring not in RINGS:
        raise ValueError(f"ring must be one of {RINGS}")
    rollback = error_rate > 0.01 or latency_ratio > latency_limit
    if rollback:
        decision = "rollback"
    elif not shadow_validated:
        decision = "hold"
    else:
        decision = "advance" if ring != RINGS[-1] else "ga"
    return {"ring_percent": ring, "decision": decision, "rollback": rollback,
            "error_rate": error_rate, "latency_ratio": latency_ratio}


DEFAULT_DAG = DagPlan((
    NodeContract("inventory", {"repo": "string"}, {"map": "object"}, (), SMALL_MODEL),
    NodeContract("routing", {"request": "string"}, {"decision": "object"}, ("inventory",), LARGE_MODEL),
    NodeContract("dag_contracts", {"specs": "array"}, {"plan": "object"}, ("inventory",), LARGE_MODEL),
    NodeContract("staging", {"plan": "object"}, {"checkpoint": "string"}, ("dag_contracts",), LARGE_MODEL),
    NodeContract("manifest", {"artifacts": "array"}, {"hashes": "object"}, ("staging",), SMALL_MODEL),
    NodeContract("android_build", {"verified_source": "string"}, {"apk": "string"}, ("staging", "manifest"), LARGE_MODEL),
    NodeContract("training", {"traces": "array"}, {"gate": "object"}, ("dag_contracts",), LARGE_MODEL),
    NodeContract("beta_rollout", {"telemetry": "object"}, {"decision": "object"}, ("android_build", "training"), LARGE_MODEL),
    NodeContract("core_compatibility", {"baseline": "object"}, {"checks": "array"}, ("inventory",), SMALL_MODEL),
))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dry-run", action="store_true", help="validate DAG/contracts and run mocked policy checks")
    parser.add_argument("--update-manifest", action="store_true", help="patch compact manifest hashes for pipeline policy sources")
    parser.add_argument("--check-manifest", action="store_true", help="verify current compact hashes without writing")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    root = args.root.resolve()
    if args.dry_run:
        assert DEFAULT_DAG.layers[0] == ("inventory",)
        assert route_request("open YouTube")["selected_model"] == SMALL_MODEL
        assert route_request("Compare options and explain why, then recommend one")["selected_model"] == LARGE_MODEL
        validate_training_batch(teacher_scores=[0.85, 0.91], scrubbed=True, synthetic_count=3, total_count=10, replay_ratio=0.30)
        assert evaluate_canary(ring=5, shadow_validated=True, error_rate=0.01, latency_ratio=1.0)["decision"] == "advance"
        print("Friday mocked DAG dry run: PASS")
    sources = {
        "routing": [root / "app/src/main/java/com/localagent/routing/TaskComplexity.kt", root / "tools/friday_pipeline.py"],
        "dag_release_training_beta": [root / "tools/friday_pipeline.py"],
    }
    manifest_path = root / "specs/master_manifest.json"
    if args.update_manifest:
        patch_manifest(manifest_path, sources)
        print("Friday compact manifest: updated")
    if args.check_manifest:
        current = json.loads(manifest_path.read_text())
        expected = {}
        for feature, paths in sources.items():
            digest = hashlib.sha256()
            for path in sorted(paths, key=lambda p: str(p)):
                digest.update(path.name.encode("utf-8"))
                digest.update(path.read_bytes())
            expected[feature] = digest.hexdigest()
        if any(current.get("h", {}).get(key) != value for key, value in expected.items()):
            raise SystemExit("Friday manifest hash mismatch; run tools/friday_pipeline.py --update-manifest")
        print("Friday compact manifest: PASS")
    if not args.dry_run and not args.update_manifest and not args.check_manifest:
        parser.error("choose --dry-run, --check-manifest, and/or --update-manifest")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
