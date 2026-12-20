# Friday portable runtime

Python 3.10+, standard library only. The core project/timeline/animation/PNG modules do not import Android, Pillow, Blender, FFmpeg, network clients, or model packages.

```sh
cd python_runtime
PYTHONPATH=. python3 -m unittest discover -s tests -v
PYTHONPATH=. python3 -m friday_runtime.cli capabilities
PYTHONPATH=. python3 -m friday_runtime.cli demo --project /tmp/friday-demo
PYTHONPATH=. python3 -m friday_runtime.cli validate /tmp/friday-demo/project.json
PYTHONPATH=. python3 -m friday_runtime.cli render /tmp/friday-demo/project.json --output /tmp/friday-demo/frames
PYTHONPATH=. python3 -m friday_runtime.cli encode /tmp/friday-demo/frames /tmp/friday-demo/final.mp4 --fps 24
```

The portable demo renderer creates a time-varying original fox/rabbit forest preview at 640x360, 24 FPS, with moving characters, limbs, clouds, and background depth. It writes each PNG to disk and checkpoints per frame; it never holds the complete frame sequence in memory. The output is an image sequence, **not a video**, until an available FFmpeg adapter encodes it. The FFmpeg adapter uses a fixed argument vector (no shell), validates an MP4 container, and returns an explicit unavailable error when no encoder is installed.

The Blender adapter is an optional source backend for Blender's bundled Python. Run it using Blender, e.g. `blender -b --python-exit-code 1 --python python_runtime/friday_runtime/backends/blender_renderer.py -- /path/to/project.json`. It creates an editable scene and renders requested frames when executed inside compatible Blender. It was not executable in this environment.

## Android runtime exchange contract

The canonical boundary is UTF-8 `project.json` plus contained asset paths under an app-authorized workspace. A runtime receives `(project_path, output_directory, start_frame, end_frame, cancellation)` and returns JSON containing backend ID, actual output paths, frame range, hashes, and validation status. The Android application must copy/import only outputs validated against its own workspace policy; never provide model output as shell/Python source. This host package is **not yet invoked by Android**; the runtime bridge and Android MediaCodec path remain pending.
