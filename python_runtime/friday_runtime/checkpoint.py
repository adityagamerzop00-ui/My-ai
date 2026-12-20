"""Crash-safe execution checkpoint and content-addressed cache primitives."""
import json, os, tempfile
from pathlib import Path

class Checkpoint:
    def __init__(self,path): self.path=Path(path)
    def save(self,state):
        self.path.parent.mkdir(parents=True,exist_ok=True)
        fd,name=tempfile.mkstemp(dir=self.path.parent,prefix=self.path.name+".")
        try:
            with os.fdopen(fd,"w") as f: json.dump(state,f,sort_keys=True); f.flush(); os.fsync(f.fileno())
            os.replace(name,self.path)
        finally:
            if os.path.exists(name): os.unlink(name)
    def load(self):
        try:
            data=json.loads(self.path.read_text())
            if not isinstance(data,dict) or data.get("schema")!=1: return None
            return data
        except (OSError,ValueError,TypeError): return None

class RenderCache:
    def __init__(self,root): self.root=Path(root)
    def path_for(self,key):
        if not key or any(c not in "0123456789abcdef-" for c in key.lower()): raise ValueError("unsafe cache key")
        return self.root/(key+".png")
    def valid(self,key):
        path=self.path_for(key)
        try: return path.is_file() and path.stat().st_size>24 and path.read_bytes()[:8]==b"\x89PNG\r\n\x1a\n"
        except OSError: return False
    def invalidate(self,key): self.path_for(key).unlink(missing_ok=True)
