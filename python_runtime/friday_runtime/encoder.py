"""Optional safe FFmpeg adapter; invokes fixed argv templates and never evaluates shell text."""
import shutil, subprocess, time
from pathlib import Path

class EncoderUnavailable(RuntimeError): pass
class EncodingError(RuntimeError): pass

class FFmpegEncoder:
    def __init__(self, executable=None): self.executable=executable or shutil.which("ffmpeg")
    def capabilities(self):
        if not self.executable: return {"available":False,"reason":"ffmpeg executable not found"}
        result=subprocess.run([self.executable,"-hide_banner","-encoders"],capture_output=True,text=True,timeout=10)
        encoders=result.stdout+result.stderr
        return {"available":result.returncode==0,"h264": "libx264" in encoders,"mpeg4":"mpeg4" in encoders}
    def encode_png_sequence(self, frames_dir, output, fps=24, start_number=0, timeout=600, cancel=None):
        caps=self.capabilities()
        if not caps["available"]: raise EncoderUnavailable(caps["reason"])
        codec="libx264" if caps.get("h264") else "mpeg4" if caps.get("mpeg4") else None
        if codec is None: raise EncoderUnavailable("no supported MP4 video encoder reported by ffmpeg")
        frames_dir=Path(frames_dir).resolve(); output=Path(output).resolve(); output.parent.mkdir(parents=True,exist_ok=True)
        frames=sorted(frames_dir.glob("frame_*.png"))
        frame_numbers=[]
        for frame in frames:
            try: frame_numbers.append(int(frame.stem.removeprefix("frame_")))
            except ValueError: raise EncodingError(f"invalid frame filename: {frame.name}")
        if not frames or frame_numbers != list(range(start_number,start_number+len(frames))):
            raise EncodingError("frame sequence is empty or has missing/non-contiguous numbered images")
        argv=[self.executable,"-hide_banner","-loglevel","error","-y","-framerate",str(int(fps)),"-start_number",str(int(start_number)),"-i",str(frames_dir/"frame_%06d.png"),"-an","-c:v",codec,"-pix_fmt","yuv420p","-movflags","+faststart",str(output)]
        process=subprocess.Popen(argv,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE,text=True)
        try:
            deadline=time.monotonic()+timeout
            while True:
                try:
                    _,err=process.communicate(timeout=min(.25,max(.01,deadline-time.monotonic())))
                    break
                except subprocess.TimeoutExpired:
                    if cancel is not None and cancel(): raise EncodingError("encoding cancelled")
                    if time.monotonic() >= deadline: raise EncodingError("encoding timed out")
            if process.returncode: raise EncodingError((err or "ffmpeg failed")[-2000:])
            if not validate_mp4(output): raise EncodingError("encoded output failed MP4 integrity validation")
            decoded=subprocess.run([self.executable,"-v","error","-i",str(output),"-f","null","-"],capture_output=True,text=True,timeout=min(timeout,120))
            if decoded.returncode: raise EncodingError("FFmpeg could not decode the completed MP4: "+(decoded.stderr or "decode failed")[-1500:])
            self._verify_probe(output,fps,frames[0],len(frames))
            return {"path":str(output),"codec":codec,"bytes":output.stat().st_size,"frames":len(frames)}
        except BaseException:
            if process.poll() is None: process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired: process.kill()
            output.unlink(missing_ok=True)
            raise

    def _verify_probe(self, output, fps, first_frame, frame_count):
        probe=shutil.which("ffprobe")
        if not probe: return
        result=subprocess.run([probe,"-v","error","-count_frames","-select_streams","v:0",
            "-show_entries","stream=codec_name,width,height,r_frame_rate,nb_read_frames",
            "-show_entries","format=duration","-of","json",str(output)],capture_output=True,text=True,timeout=20)
        if result.returncode: raise EncodingError("ffprobe rejected the MP4: "+result.stderr[-1000:])
        try:
            import json,struct
            metadata=json.loads(result.stdout); stream=metadata["streams"][0]
            with Path(first_frame).open("rb") as f: header=f.read(24)
            expected_width,expected_height=struct.unpack(">II",header[16:24])
            duration=float(metadata["format"]["duration"])
            rate_num,rate_den=map(int,stream["r_frame_rate"].split("/"))
            actual_rate=rate_num/rate_den
            actual_frames=int(stream["nb_read_frames"])
            if stream["codec_name"] not in {"h264","mpeg4"}: raise EncodingError("unexpected video codec "+stream["codec_name"])
            if (stream["width"],stream["height"])!=(expected_width,expected_height): raise EncodingError("encoded dimensions differ from input frames")
            if abs(actual_rate-fps)>.01: raise EncodingError("encoded frame rate differs from requested rate")
            if actual_frames!=frame_count: raise EncodingError(f"encoded frame count {actual_frames} differs from input {frame_count}")
            if abs(duration-frame_count/fps)>max(.25,1/fps): raise EncodingError("encoded duration differs from frame timeline")
        except EncodingError: raise
        except (KeyError,ValueError,TypeError,IndexError) as exc: raise EncodingError("invalid ffprobe video metadata") from exc

def validate_mp4(path):
    try:
        path=Path(path)
        if path.stat().st_size < 1024: return False
        found=set()
        with path.open("rb") as stream:
            head=stream.read(64)
            if b"ftyp" not in head: return False
            found.add("ftyp")
            for tag in (b"moov", b"mdat"):
                if tag in head: found.add(tag.decode())
            tail=b""
            while True:
                chunk=stream.read(1024*1024)
                if not chunk: break
                block=tail+chunk
                for tag in (b"moov",b"mdat"):
                    if tag in block: found.add(tag.decode())
                tail=block[-8:]
        return {"moov","mdat"}.issubset(found)
    except OSError: return False
