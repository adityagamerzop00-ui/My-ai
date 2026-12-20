"""Portable command-line harness. Generates actual time-varying PNG frames without third-party libraries."""
import argparse, json, signal, sys, time
from pathlib import Path
from .project import demo_project, validate_project, atomic_json, content_hash
from .timeline import Timeline
from .compositor import render_demo_frame
from .checkpoint import Checkpoint

_CANCEL=False
def _cancel(_sig,_frame):
    global _CANCEL; _CANCEL=True

def main(argv=None):
    parser=argparse.ArgumentParser(prog="friday-runtime")
    sub=parser.add_subparsers(dest="command",required=True)
    d=sub.add_parser("demo"); d.add_argument("--project",default="VideoProjects/demo-fox-rabbit")
    v=sub.add_parser("validate"); v.add_argument("project")
    r=sub.add_parser("render"); r.add_argument("project"); r.add_argument("--output"); r.add_argument("--limit-frames",type=int)
    e=sub.add_parser("encode"); e.add_argument("frames"); e.add_argument("output"); e.add_argument("--fps",type=int,default=24)
    q=sub.add_parser("inspect-frames"); q.add_argument("frames"); q.add_argument("--expected",type=int)
    sub.add_parser("capabilities")
    args=parser.parse_args(argv)
    if args.command=="capabilities":
        from .encoder import FFmpegEncoder
        print(json.dumps({"portable_renderer":"available","format":"PNG image sequence","ffmpeg":FFmpegEncoder().capabilities(),"blender":"optional, not required"},indent=2)); return 0
    if args.command=="encode":
        from .encoder import FFmpegEncoder
        print(json.dumps(FFmpegEncoder().encode_png_sequence(args.frames,args.output,args.fps),indent=2)); return 0
    if args.command=="inspect-frames":
        from .quality import inspect_sequence
        print(json.dumps(inspect_sequence(args.frames,args.expected),indent=2)); return 0
    if args.command=="demo":
        root=Path(args.project); root.mkdir(parents=True,exist_ok=True); project=demo_project(); validate_project(project)
        atomic_json(root/"project.json",project)
        print(root/"project.json"); return 0
    if args.command=="validate":
        project=validate_project(json.loads(Path(args.project).read_text(encoding="utf-8")))
        print(json.dumps({"valid":True,"frames":Timeline(__import__('fractions').Fraction(project['durationSeconds']),project['fps']).frame_count,"hash":content_hash(project)})); return 0
    project=validate_project(json.loads(Path(args.project).read_text(encoding="utf-8")))
    timeline=Timeline(__import__('fractions').Fraction(project["durationSeconds"]),project["fps"])
    count=min(timeline.frame_count,args.limit_frames or timeline.frame_count)
    output=Path(args.output or Path(args.project).parent/"frames"); output.mkdir(parents=True,exist_ok=True)
    state_path=output/"checkpoint.json"; cp=Checkpoint(state_path); state=cp.load() or {"schema":1,"nextFrame":0,"projectHash":content_hash(project)}
    if state.get("projectHash")!=content_hash(project): state={"schema":1,"nextFrame":0,"projectHash":content_hash(project)}
    start=int(state.get("nextFrame",0)); signal.signal(signal.SIGINT,_cancel)
    t0=time.monotonic()
    for index in range(start,count):
        if _CANCEL: break
        frame=render_demo_frame(index/project["fps"],project["width"],project["height"])
        frame.png(output/("frame_%06d.png"%index))
        cp.save({"schema":1,"nextFrame":index+1,"projectHash":content_hash(project),"updatedAt":time.time()})
    completed=min(count,int(cp.load().get("nextFrame",start)))
    result={"framesWritten":completed-start,"nextFrame":completed,"requestedFrames":count,"cancelled":_CANCEL,"elapsedSeconds":round(time.monotonic()-t0,3),"output":str(output),"format":"PNG sequence; not a video"}
    atomic_json(output/"render_report.json",result); print(json.dumps(result,indent=2))
    return 130 if _CANCEL else 0

if __name__=="__main__": sys.exit(main())
