"""Portable project contracts and safe project management."""
import json, os, tempfile, hashlib
from pathlib import Path

PROJECT_SCHEMA = 1

def validate_project(project):
    required={"schemaVersion","projectId","title","durationSeconds","fps","width","height","scenes"}
    missing=required-set(project)
    if missing: raise ValueError("missing project fields: "+", ".join(sorted(missing)))
    if project["schemaVersion"] != PROJECT_SCHEMA: raise ValueError("unsupported schemaVersion")
    if not isinstance(project["durationSeconds"], (int,float)) or project["durationSeconds"] <= 0: raise ValueError("durationSeconds must be positive")
    if not isinstance(project["fps"], int) or not 1 <= project["fps"] <= 60: raise ValueError("fps outside supported range")
    if not 1 <= project["width"] <= 1920 or not 1 <= project["height"] <= 1080: raise ValueError("resolution outside supported range")
    end=0
    for scene in project["scenes"]:
        if scene["start"] != end or scene["end"] <= scene["start"]: raise ValueError("scenes must be contiguous, positive intervals")
        end=scene["end"]
    if end and end != project["durationSeconds"]: raise ValueError("scene timeline does not equal project duration")
    return project

def atomic_json(path, obj):
    path=Path(path); path.parent.mkdir(parents=True,exist_ok=True)
    fd,tmp=tempfile.mkstemp(prefix=path.name+".",suffix=".tmp",dir=path.parent)
    try:
        with os.fdopen(fd,"w",encoding="utf-8") as f:
            json.dump(obj,f,ensure_ascii=False,indent=2); f.flush(); os.fsync(f.fileno())
        os.replace(tmp,path)
    finally:
        if os.path.exists(tmp): os.unlink(tmp)

def content_hash(value):
    data=json.dumps(value,sort_keys=True,separators=(",",":"),ensure_ascii=False).encode()
    return hashlib.sha256(data).hexdigest()

def demo_project():
    return {"schemaVersion":1,"projectId":"demo-fox-rabbit","title":"The Fox and the Forest Friend","language":"en","durationSeconds":10,"fps":24,"width":640,"height":360,"style":"original_procedural_2d_preview","scenes":[{"id":"forest-meeting","start":0,"end":10,"characters":["fox-01","rabbit-01"],"actions":["walk","idle","look_around"]}],"characters":[{"id":"fox-01","species":"fox","name":"Milo","assetVersion":1},{"id":"rabbit-01","species":"rabbit","name":"Pip","assetVersion":1}]}
