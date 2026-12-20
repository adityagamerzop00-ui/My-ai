"""Blender background adapter source. Imported only inside Blender runtime; not needed by portable core."""
import json, sys
from pathlib import Path

class BlenderUnavailable(RuntimeError): pass

def probe():
    try:
        import bpy
        return {"available":True,"version":".".join(map(str,bpy.app.version[:3])),"background":bpy.app.background,"engine":bpy.context.scene.render.engine}
    except ImportError:
        return {"available":False,"reason":"Blender Python API (bpy) is unavailable in this interpreter"}

def _material(bpy, name, rgba):
    mat=bpy.data.materials.new(name); mat.diffuse_color=rgba; return mat

def _sphere(bpy, name, loc, scale, material, parent=None):
    bpy.ops.mesh.primitive_uv_sphere_add(segments=12, ring_count=8, location=loc)
    obj=bpy.context.object; obj.name=name; obj.scale=scale; obj.data.materials.append(material)
    if parent: obj.parent=parent
    return obj

def create_animal(bpy, species, name, x, y=0, z=0):
    palettes={"fox":((.85,.28,.07,1),(.98,.74,.42,1)),"rabbit":((.62,.52,.50,1),(.92,.82,.77,1))}
    if species not in palettes: raise ValueError("Blender demo supports fox and rabbit only")
    primary,light=palettes[species]; body=_material(bpy,name+"_coat",primary); belly=_material(bpy,name+"_belly",light); dark=_material(bpy,name+"_eyes",(.025,.02,.02,1))
    root=bpy.data.objects.new(name+"_root",None); bpy.context.collection.objects.link(root); root.location=(x,y,z)
    _sphere(bpy,name+"_body",(0,0,.8),(.62,.34,.38),body,root)
    _sphere(bpy,name+"_belly",(.08,-.27,.78),(.34,.12,.25),belly,root)
    _sphere(bpy,name+"_head",(.46,0,1.22),(.35,.31,.34),body,root)
    _sphere(bpy,name+"_eye",(.62,-.285,1.30),(.045,.035,.06),dark,root)
    ear_scale=(.11,.10,.30) if species=="rabbit" else (.14,.12,.19)
    _sphere(bpy,name+"_ear1",(.34,-.03,1.62),ear_scale,body,root)
    _sphere(bpy,name+"_ear2",(.58,-.03,1.60),ear_scale,body,root)
    legs=[]
    for i,xx in enumerate((-.35,.35)):
        for j,yy in enumerate((-.19,.19)):
            leg=_sphere(bpy,f"{name}_leg_{i}_{j}",(xx,yy,.38),(.13,.14,.34),body,root); legs.append(leg)
    if species=="fox": _sphere(bpy,name+"_tail",(-.75,.08,.95),(.43,.17,.17),body,root)
    return root,legs

def render_project(project_path, output_dir, frame_start=None, frame_end=None, render_frames=True, cancel=None):
    try: import bpy
    except ImportError as exc: raise BlenderUnavailable("run with Blender's bundled Python") from exc
    project=json.loads(Path(project_path).read_text(encoding="utf-8")); output=Path(output_dir); output.mkdir(parents=True,exist_ok=True)
    scene=bpy.context.scene; bpy.ops.object.select_all(action="SELECT"); bpy.ops.object.delete(use_global=False)
    scene.render.engine="BLENDER_EEVEE_NEXT" if "BLENDER_EEVEE_NEXT" in bpy.types.RenderSettings.bl_rna.properties["engine"].enum_items.keys() else "BLENDER_EEVEE"
    scene.render.resolution_x=int(project.get("width",640)); scene.render.resolution_y=int(project.get("height",360)); scene.render.resolution_percentage=100
    scene.render.fps=int(project.get("fps",24)); scene.render.image_settings.file_format="PNG"; scene.render.threads_mode="FIXED"; scene.render.threads=2
    scene.render.filepath=str(output/"frame_"); scene.render.use_file_extension=True
    scene.world.color=(.12,.20,.28)
    bpy.ops.mesh.primitive_plane_add(size=30, location=(0,0,0)); ground=bpy.context.object; ground.name="forest_ground"; ground.data.materials.append(_material(bpy,"grass",(.12,.34,.13,1)))
    for idx,x in enumerate((-3,2,5)):
        bpy.ops.mesh.primitive_cylinder_add(vertices=8,radius=.20,depth=2,location=(x,1,1)); bpy.context.object.data.materials.append(_material(bpy,f"tree_bark_{idx}",(.20,.11,.06,1)))
        bpy.ops.mesh.primitive_cone_add(vertices=8,radius1=1.1,radius2=.1,depth=2,location=(x,1,2.3)); bpy.context.object.data.materials.append(_material(bpy,f"tree_leaves_{idx}",(.08,.30,.12,1)))
    fox,foxlegs=create_animal(bpy,"fox","Milo",-3)
    rabbit,rabbitlegs=create_animal(bpy,"rabbit","Pip",1)
    duration=int(project.get("durationSeconds",10)); fps=scene.render.fps; scene.frame_start=frame_start or 1; scene.frame_end=frame_end or duration*fps
    for obj, offset in ((fox,0),(rabbit,2*fps)):
        obj.keyframe_insert(data_path="location",frame=1+offset)
        obj.location.x += 3.0; obj.keyframe_insert(data_path="location",frame=min(scene.frame_end,5*fps+offset))
        obj.location.z += .35; obj.keyframe_insert(data_path="location",frame=min(scene.frame_end,5*fps+offset+fps//2))
        obj.location.z -= .35; obj.keyframe_insert(data_path="location",frame=min(scene.frame_end,6*fps+offset))
        for leg in foxlegs if obj==fox else rabbitlegs:
            leg.rotation_euler[1]=-.5; leg.keyframe_insert(data_path="rotation_euler",frame=1)
            leg.rotation_euler[1]=.5; leg.keyframe_insert(data_path="rotation_euler",frame=12)
            leg.rotation_euler[1]=-.5; leg.keyframe_insert(data_path="rotation_euler",frame=24)
    bpy.ops.object.camera_add(location=(0,-10,4)); camera=bpy.context.object; camera.data.lens=42; scene.camera=camera
    camera.rotation_euler=(1.25,0,0); camera.keyframe_insert(data_path="location",frame=1); camera.location.x=1.4; camera.keyframe_insert(data_path="location",frame=scene.frame_end)
    bpy.ops.object.light_add(type="AREA",location=(0,-4,8)); bpy.context.object.data.energy=450; bpy.context.object.data.shape="DISK"; bpy.context.object.data.size=7
    scene.render.image_settings.color_mode="RGB"; scene.render.resolution_percentage=100
    blend_path=output/"scene_checkpoint.blend"
    bpy.ops.wm.save_as_mainfile(filepath=str(blend_path))
    rendered=0
    if render_frames:
        for frame_number in range(scene.frame_start,scene.frame_end+1):
            if cancel is not None and cancel(): break
            scene.frame_set(frame_number)
            scene.render.filepath=str(output/f"frame_{frame_number:06d}")
            bpy.ops.render.render(write_still=True)
            rendered+=1
    return {"renderer":"blender","frames":[scene.frame_start,scene.frame_end],"renderedFrames":rendered,"blend":str(blend_path),"status":"rendered" if render_frames and rendered == scene.frame_end-scene.frame_start+1 else "partial_or_scene_only"}

if __name__=="__main__":
    if "--" in sys.argv:
        args=sys.argv[sys.argv.index("--")+1:]
    else:
        args=sys.argv[1:]
    if args and args[0].endswith(".json"):
        project=Path(args[0]); start=int(args[1]) if len(args)>1 else None; end=int(args[2]) if len(args)>2 else None
        print(json.dumps(render_project(project,project.parent/"blender_output",start,end),indent=2))
