#!/usr/bin/env bash
# Non-root handoff for the experimental Video Studio on a connected Android device.
# Usage: scripts/verify-friday-android-device.sh /path/to/app-debug.apk [output-dir]
set -euo pipefail
APK=${1:?usage: $0 app-debug.apk [output-dir]}
OUT=${2:-"$PWD/friday-device-evidence-$(date -u +%Y%m%dT%H%M%SZ)"}
mkdir -p "$OUT"
command -v adb >/dev/null
adb get-state >/dev/null
adb install -r "$APK"
adb shell pm path com.localagent | tee "$OUT/package-path.txt"
adb logcat -c
adb shell am start -n com.localagent/.app.MainActivity
cat <<'STEPS'
On the device, open Settings, enable “Video Studio (experimental project + frame runtime)”,
then open Video Studio and use the app's local-demo route (“render local demo video”).
Keep the app foregrounded until the 10-second export completes; open/play the resulting
Friday video in Video Studio or the system media player. After playback, return to this terminal.
STEPS
read -r -p 'Press Enter after the render and playback attempt (or Ctrl-C to stop)...'
adb logcat -d -v threadtime -s AndroidRuntime:E MediaCodec:I MediaMuxer:I EGL_emulation:I > "$OUT/sanitized-logcat.txt" || true
adb shell dumpsys meminfo com.localagent > "$OUT/memory.txt" || true
adb shell dumpsys thermalservice > "$OUT/thermal.txt" || true
adb shell dumpsys battery > "$OUT/battery.txt" || true
adb shell dumpsys media.codec > "$OUT/mediacodec.txt" || true
adb shell getprop ro.build.fingerprint > "$OUT/build-fingerprint.txt"
adb shell getprop ro.product.manufacturer > "$OUT/manufacturer.txt"
adb shell getprop ro.product.model > "$OUT/model.txt"
adb shell getprop ro.opengles.version > "$OUT/gles-feature.txt"
# Shared MediaStore Movies/Friday location, accessible without root via adb pull.
adb shell ls -l /sdcard/Movies/Friday > "$OUT/media-list.txt" 2>&1 || true
adb pull /sdcard/Movies/Friday "$OUT/Movies-Friday" || true
if command -v ffprobe >/dev/null && compgen -G "$OUT/Movies-Friday/*.mp4" >/dev/null; then
  for f in "$OUT"/Movies-Friday/*.mp4; do
    ffprobe -v error -count_frames -select_streams v:0 -show_entries stream=codec_name,width,height,r_frame_rate,nb_read_frames -show_entries format=duration -of json "$f" > "$f.ffprobe.json"
    sha256sum "$f" > "$f.sha256"
  done
fi
printf 'Evidence collected in %s\n' "$OUT"
