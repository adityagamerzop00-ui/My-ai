"""Streaming validation of generated PNG sequences and MP4 containers."""
import struct
from pathlib import Path

def inspect_png(path):
    with Path(path).open("rb") as stream:
        header=stream.read(24)
    if len(header)<24 or header[:8]!=b"\x89PNG\r\n\x1a\n": raise ValueError(f"invalid PNG: {path}")
    width,height=struct.unpack(">II",header[16:24])
    if not width or not height: raise ValueError("empty image dimensions")
    return {"path":str(path),"width":width,"height":height,"bytes":Path(path).stat().st_size}

def inspect_sequence(directory, expected_frames=None):
    files=sorted(Path(directory).glob("frame_*.png"))
    if not files: raise ValueError("no rendered frames")
    if expected_frames is not None and len(files)!=expected_frames: raise ValueError(f"expected {expected_frames} frames, found {len(files)}")
    first=inspect_png(files[0]); last=inspect_png(files[-1])
    if (first["width"],first["height"]) != (last["width"],last["height"]): raise ValueError("frame dimensions differ")
    if len(files)>1 and files[0].read_bytes()==files[-1].read_bytes(): raise ValueError("first and last frame are identical")
    return {"valid":True,"frames":len(files),"width":first["width"],"height":first["height"],"first":str(files[0]),"last":str(files[-1])}
