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
            return {"path":str(output),"codec":codec,"bytes":output.stat().st_size}
        except BaseException:
            if process.poll() is None: process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired: process.kill()
            output.unlink(missing_ok=True)
            raise

def validate_mp4(path):
    try:
        path=Path(path)
        if path.stat().st_size < 32: return False
        found=set()
        with path.open("rb") as stream:
            head=stream.read(64)
            if b"ftyp" not in head: return False
            found.add("ftyp")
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
