import json
import tempfile
import unittest
from pathlib import Path

from friday_pipeline import (
    DagPlan, IsolatedStager, LARGE_MODEL, NodeContract, RINGS, SMALL_MODEL,
    complexity_score, evaluate_canary, patch_manifest, route_request,
    training_due, validate_preproduction, validate_training_batch,
)


class RoutingPolicyTest(unittest.TestCase):
    def test_complexity_routes_small_and_large(self):
        self.assertLessEqual(complexity_score("open YouTube"), 0.38)
        self.assertEqual(SMALL_MODEL, route_request("open YouTube")["selected_model"])
        event = route_request("Compare options and explain why, then recommend one")
        self.assertEqual(LARGE_MODEL, event["selected_model"])
        self.assertEqual("routed", event["execution_outcome"])
        self.assertIn("timestamp", event)
        self.assertIn("latency_ms", event)
        self.assertEqual(0.0, event["latency_ms"])

    def test_missing_models_report_fallback(self):
        self.assertEqual("small_model_unavailable", route_request("open youtube", small_available=False)["fallback_reason"])
        event = route_request("open youtube", small_available=False, large_available=False)
        self.assertEqual("none", event["selected_model"])
        self.assertEqual("no_model_available", event["fallback_reason"])


class DagAndStagingTest(unittest.TestCase):
    def test_layers_and_cycle_contract_validation(self):
        dag = DagPlan([
            NodeContract("a", {"x": "string"}, {"y": "string"}),
            NodeContract("b", {"y": "string"}, {"z": "object"}, ("a",)),
        ])
        self.assertEqual((("a",), ("b",)), dag.layers)
        with self.assertRaisesRegex(ValueError, "cycle"):
            DagPlan([NodeContract("a", {}, {}, ("b",)), NodeContract("b", {}, {}, ("a",))])
        with self.assertRaises(TypeError):
            dag.nodes["a"].validate_payload({"x": 4}, {"x": "string"})

    def test_promotion_requires_toggle_and_rolls_back_on_failed_check(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            stage = IsolatedStager(root / "stage")
            staged = stage.stage("node-x", "module.txt", b"new-good")
            target = root / "live/module.txt"
            target.parent.mkdir()
            target.write_bytes(b"old")
            ok = lambda p: p.read_bytes().startswith(b"new") or p.read_bytes() == b"old"
            dry = lambda p: p.read_bytes() != b"new-bad"
            with self.assertRaisesRegex(RuntimeError, "toggle"):
                stage.promote("node-x", staged, target, static_check=ok, dry_run=dry)
            stage.promote("node-x", staged, target, static_check=ok, dry_run=dry, feature_enabled=True)
            self.assertEqual(b"new-good", target.read_bytes())
            self.assertEqual(64, len(stage.checkpoint("node-x")))

            bad = stage.stage("node-y", "module.txt", b"new-bad")
            with self.assertRaisesRegex(RuntimeError, "static check or mocked dry run"):
                stage.promote("node-y", bad, target, static_check=ok, dry_run=dry, feature_enabled=True)
            self.assertEqual(b"new-good", target.read_bytes())

    def test_manifest_patch_preserves_unrelated_hashes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = root / "manifest.json"
            manifest.write_text('{"h":{"keep":"abc"},"v":1}')
            source = root / "source.kt"
            source.write_text("stable")
            hashes = patch_manifest(manifest, {"routing": [source]})
            self.assertEqual("abc", hashes["keep"])
            self.assertEqual(64, len(hashes["routing"]))
            self.assertEqual(1, len(manifest.read_text().splitlines()))


class TrainingAndReleaseGateTest(unittest.TestCase):
    def test_training_batch_quality_limits(self):
        validate_training_batch(teacher_scores=[0.85, 0.99], scrubbed=True, synthetic_count=3, total_count=10, replay_ratio=0.30)
        for kwargs in (
            dict(teacher_scores=[0.84], scrubbed=True, synthetic_count=0, total_count=1, replay_ratio=0.5),
            dict(teacher_scores=[0.9], scrubbed=False, synthetic_count=0, total_count=1, replay_ratio=0.5),
            dict(teacher_scores=[0.9], scrubbed=True, synthetic_count=4, total_count=10, replay_ratio=0.5),
            dict(teacher_scores=[0.9], scrubbed=True, synthetic_count=0, total_count=1, replay_ratio=0.29),
        ):
            with self.assertRaises(ValueError):
                validate_training_batch(**kwargs)
        self.assertTrue(training_due(500))
        self.assertTrue(training_due(10, weekly_due=True))
        self.assertFalse(training_due(499))

    def test_preproduction_and_canary_rollback_gates(self):
        validate_preproduction(touch_ui_regression=0, golden_pass_rate=.98, critical_violations=0, p95_latency_increase=.05)
        with self.assertRaises(ValueError):
            validate_preproduction(touch_ui_regression=0.001, golden_pass_rate=1, critical_violations=0, p95_latency_increase=0)
        self.assertEqual(RINGS, (5, 25, 100))
        self.assertEqual("advance", evaluate_canary(ring=5, shadow_validated=True, error_rate=.01, latency_ratio=1)["decision"])
        self.assertEqual("rollback", evaluate_canary(ring=25, shadow_validated=True, error_rate=.0101, latency_ratio=1)["decision"])
        self.assertEqual("hold", evaluate_canary(ring=5, shadow_validated=False, error_rate=0, latency_ratio=1)["decision"])
        self.assertEqual("ga", evaluate_canary(ring=100, shadow_validated=True, error_rate=0, latency_ratio=1)["decision"])


if __name__ == "__main__":
    unittest.main()
