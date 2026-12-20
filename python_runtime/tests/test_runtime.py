import json, struct, tempfile, unittest, zlib
from pathlib import Path
from friday_runtime.animation import sample_keyframes, sample_path, character_pose
from friday_runtime.timeline import Timeline, scene_ranges
from friday_runtime.project import demo_project, validate_project, atomic_json, content_hash
from friday_runtime.procedural_assets import character_spec, asset_hash
from friday_runtime.compositor import render_demo_frame
from friday_runtime.checkpoint import Checkpoint, RenderCache
from friday_runtime.encoder import FFmpegEncoder, validate_mp4
from friday_runtime.quality import inspect_sequence
from friday_runtime.resource_budget import RuntimeConditions, calculate_budget

class RuntimeTests(unittest.TestCase):
    def test_default_frame_accounting_and_exact_reject(self):
        self.assertEqual(5760,Timeline(__import__('fractions').Fraction(240),24).frame_count)
        self.assertEqual(2880,Timeline(__import__('fractions').Fraction(240),12).frame_count)
        self.assertEqual([(0,24),(24,72)],scene_ranges([1,2],24))
        with self.assertRaises(ValueError): Timeline(__import__('fractions').Fraction(1,7),24).frame_count
    def test_interpolation_easing_path_and_actions(self):
        self.assertEqual(5,sample_keyframes([(0,0),(10,10)],5))
        self.assertAlmostEqual(2.5,sample_keyframes([(0,0),(10,10)],5,"ease_in"))
        self.assertEqual((5.0,5.0),sample_path([(0,0),(10,10)],5,10))
        self.assertNotEqual(character_pose("walk",0),character_pose("walk",.1))
        self.assertNotEqual(character_pose("blink",1.5),character_pose("blink",0))
    def test_procedural_assets_stable_and_distinct(self):
        fox=character_spec("fox"); rabbit=character_spec("rabbit")
        self.assertNotEqual(asset_hash(fox),asset_hash(rabbit)); self.assertEqual(fox,character_spec("fox"))
        for species in ("fox","rabbit","bear","bird","turtle"): character_spec(species)
    def test_project_contract_and_corruption(self):
        p=demo_project(); validate_project(p); p["scenes"][0]["end"]=9
        with self.assertRaises(ValueError): validate_project(p)
        with tempfile.TemporaryDirectory() as td:
            cp=Checkpoint(Path(td)/"checkpoint.json"); cp.save({"schema":1,"nextFrame":7}); self.assertEqual(7,cp.load()["nextFrame"])
            cp.path.write_text("broken"); self.assertIsNone(cp.load())
    def test_real_png_frames_have_valid_headers_and_motion(self):
        with tempfile.TemporaryDirectory() as td:
            a=render_demo_frame(0,160,90); b=render_demo_frame(1,160,90)
            pa,pb=Path(td)/"a.png",Path(td)/"b.png"; a.png(pa); b.png(pb)
            self.assertEqual(b"\x89PNG\r\n\x1a\n",pa.read_bytes()[:8])
            self.assertNotEqual(pa.read_bytes(),pb.read_bytes())
            self.assertEqual((160,90),struct.unpack(">II",pa.read_bytes()[16:24]))
            render_demo_frame(0,64,48).png(Path(td)/"frame_000000.png")
            render_demo_frame(1,64,48).png(Path(td)/"frame_000001.png")
            self.assertEqual(2,inspect_sequence(td,2)["frames"])
    def test_cache_validation(self):
        with tempfile.TemporaryDirectory() as td:
            cache=RenderCache(td); key=content_hash({"frame":1}); path=cache.path_for(key)
            render_demo_frame(.5,64,48).png(path); self.assertTrue(cache.valid(key)); cache.invalidate(key); self.assertFalse(cache.valid(key))
    def test_encoder_capability_and_mp4_integrity_fail_closed(self):
        with tempfile.TemporaryDirectory() as td:
            bad=Path(td)/"fake.mp4"; bad.write_bytes(b"not a movie")
            self.assertFalse(validate_mp4(bad))
            tiny=Path(td)/"tiny.mp4"; tiny.write_bytes(b"\\0\\0\\0 ftyp"+b"moov mdat"*20)
            self.assertFalse(validate_mp4(tiny))
        self.assertIn("available",FFmpegEncoder(executable=None).capabilities())
    def test_resource_policy_adapts_and_honors_pause_conditions(self):
        normal=calculate_budget(RuntimeConditions(4000,4000))
        severe=calculate_budget(RuntimeConditions(3000,1000,thermal_severity=4))
        self.assertTrue(normal.may_start_heavy_job); self.assertEqual(3,normal.active_layer_batch)
        self.assertFalse(severe.may_start_heavy_job); self.assertEqual("severe thermal pressure",severe.pause_reason)

if __name__=="__main__": unittest.main()
