"""Bounded-memory RGB raster compositor and stdlib PNG writer for preview frames."""
import math, struct, zlib

class Canvas:
    def __init__(self, width, height, color=(0,0,0)):
        if not (1 <= width <= 1920 and 1 <= height <= 1080): raise ValueError("unsupported canvas size")
        self.width, self.height = width, height
        self.pixels = bytearray(bytes(color) * (width*height))
    def rect(self, x0, y0, x1, y1, color):
        x0=max(0,int(x0)); x1=min(self.width,int(x1)); y0=max(0,int(y0)); y1=min(self.height,int(y1))
        row=bytes(color)*(x1-x0)
        for y in range(y0,y1):
            start=(y*self.width+x0)*3; self.pixels[start:start+len(row)]=row
    def ellipse(self, cx, cy, rx, ry, color):
        if rx <= 0 or ry <= 0: return
        left=max(0,int(cx-rx)); right=min(self.width-1,int(cx+rx)); top=max(0,int(cy-ry)); bottom=min(self.height-1,int(cy+ry))
        rgb=bytes(color)
        for y in range(top,bottom+1):
            q=1-((y-cy)/ry)**2
            if q < 0: continue
            dx=rx*math.sqrt(q); a=max(left,int(cx-dx)); b=min(right,int(cx+dx))
            for x in range(a,b+1):
                i=(y*self.width+x)*3; self.pixels[i:i+3]=rgb
    def line(self, x0,y0,x1,y1,color,width=3):
        steps=max(1,int(max(abs(x1-x0),abs(y1-y0))))
        for n in range(steps+1):
            t=n/steps; self.ellipse(x0+(x1-x0)*t,y0+(y1-y0)*t,width/2,width/2,color)
    def png(self, path):
        def chunk(tag, data): return struct.pack(">I",len(data))+tag+data+struct.pack(">I",zlib.crc32(tag+data)&0xffffffff)
        scan=bytearray()
        stride=self.width*3
        for y in range(self.height): scan.append(0); scan.extend(self.pixels[y*stride:(y+1)*stride])
        with open(path,"wb") as f:
            f.write(b"\x89PNG\r\n\x1a\n")
            f.write(chunk(b"IHDR",struct.pack(">IIBBBBB",self.width,self.height,8,2,0,0,0)))
            f.write(chunk(b"IDAT",zlib.compress(scan,6))); f.write(chunk(b"IEND",b""))

def _animal(canvas, species, x, ground, t, facing=1):
    # Flat vector-like construction with actual time-dependent limb/body/camera motion.
    bob=math.sin(t*9)*2.5; leg=math.sin(t*9)*7
    if species == "fox": body=(229,112,43); belly=(255,207,128); ear=(232,119,46); tail=(216,87,32)
    else: body=(207,187,177); belly=(247,230,218); ear=(196,167,161); tail=(244,228,219)
    s=1.0; y=ground-bob
    # tail, legs, torso, ears, head, face; draw order intentionally controls occlusion.
    canvas.ellipse(x-30*facing,y-18,18,10,tail)
    if species=="fox": canvas.ellipse(x-43*facing,y-18,7,6,(255,239,204))
    for offset in (-12,12):
        lx=x+offset*facing
        canvas.line(lx,y+12,lx+leg*(1 if offset<0 else -1),ground,body,5)
    canvas.ellipse(x,y,25,16,body); canvas.ellipse(x+4*facing,y+3,14,9,belly)
    if species=="rabbit":
        canvas.ellipse(x+12*facing,y-34,5,19,ear); canvas.ellipse(x+2*facing,y-35,5,18,ear)
    else:
        canvas.ellipse(x+10*facing,y-27,6,10,ear); canvas.ellipse(x-4*facing,y-28,6,9,ear)
    canvas.ellipse(x+16*facing,y-19,17,15,body)
    canvas.ellipse(x+30*facing,y-15,8,5,(255,236,211) if species=="fox" else belly)
    canvas.ellipse(x+21*facing,y-22,2.2,2.5,(30,30,35))
    canvas.ellipse(x+29*facing,y-16,2,2,(45,35,35))

def render_demo_frame(time_seconds, width=640, height=360):
    if time_seconds < 0: raise ValueError("negative frame timestamp")
    c=Canvas(width,height,(113,190,232))
    # distant sky clouds (animated), hills and ground (back-to-front layers)
    drift=(time_seconds*9)%(width+120)-60
    for cx in (drift, drift+230, drift-210):
        c.ellipse(cx,55,31,13,(245,250,250)); c.ellipse(cx+22,58,26,12,(245,250,250)); c.ellipse(cx-18,61,23,10,(245,250,250))
    c.ellipse(width*.28,height*.64,width*.42,height*.20,(108,166,107)); c.ellipse(width*.80,height*.66,width*.42,height*.22,(75,143,88))
    c.rect(0,int(height*.68),width,height,(83,151,79))
    # layered stylized trees; trunks and canopy are time-independent cached-shape candidates.
    for tx in range(35,width,125):
        c.rect(tx-4,int(height*.47),tx+5,int(height*.72),(101,75,52))
        c.ellipse(tx,int(height*.43),24,30,(48,119,70))
        c.ellipse(tx-13,int(height*.47),15,20,(56,132,73))
    # camera tracks fox during first half, then settles on the pair.
    fox_x=95+min(time_seconds,5)*42
    if time_seconds>5: fox_x=305+math.sin((time_seconds-5)*.5)*5
    _animal(c,"fox",fox_x,int(height*.79),time_seconds,1)
    if time_seconds>=2.5:
        rabbit_x=min(width-100,fox_x+105)
        _animal(c,"rabbit",rabbit_x,int(height*.79),time_seconds-2.5,-1)
    return c
