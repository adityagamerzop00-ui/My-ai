package com.localagent.video

import android.opengl.GLES20
import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin

private object ScenePalette {
    val grass=floatArrayOf(.15f,.36f,.17f,1f); val bark=floatArrayOf(.30f,.18f,.09f,1f)
    val leaves1=floatArrayOf(.10f,.31f,.15f,1f); val leaves2=floatArrayOf(.13f,.39f,.18f,1f)
    val cloud=floatArrayOf(.93f,.97f,1f,1f); val fox=floatArrayOf(.89f,.30f,.07f,1f)
    val rabbit=floatArrayOf(.66f,.57f,.54f,1f); val foxBelly=floatArrayOf(1f,.79f,.48f,1f)
    val rabbitBelly=floatArrayOf(.94f,.86f,.82f,1f); val eye=floatArrayOf(.025f,.02f,.02f,1f)
    val tail=floatArrayOf(.75f,.22f,.045f,1f)
    val treeX=floatArrayOf(-5.4f,-3.6f,3.4f,5.3f); val cloudOffsets=floatArrayOf(-.55f,0f,.52f)
    val limbSides=floatArrayOf(-1f,1f)
}

/** OpenGL ES 2 scene with original generated low-poly geometry and deterministic time sampling. */
internal class LowPolySceneRenderer(private val width: Int, private val height: Int) {
    private val program: Int
    private val aPosition: Int
    private val aNormal: Int
    private val uMvp: Int
    private val uModel: Int
    private val uColor: Int
    private val uLight: Int
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val viewProjection = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val sphere = meshSphere(10, 14)
    private val cone = meshCone(12)
    private val cylinder = meshCylinder(12)
    private val ground = meshGround()

    init {
        val vertex = """
            uniform mat4 uMvp; uniform mat4 uModel; attribute vec3 aPosition; attribute vec3 aNormal;
            varying vec3 vNormal;
            void main(){ gl_Position=uMvp*vec4(aPosition,1.0); vNormal=normalize(mat3(uModel)*aNormal); }
        """.trimIndent()
        val fragment = """
            precision mediump float; uniform vec4 uColor; uniform vec3 uLight; varying vec3 vNormal;
            void main(){ float d=max(dot(normalize(vNormal),normalize(uLight)),0.0); float k=0.42+0.58*d; gl_FragColor=vec4(uColor.rgb*k,uColor.a); }
        """.trimIndent()
        program = link(vertex, fragment)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aNormal = GLES20.glGetAttribLocation(program, "aNormal")
        uMvp = GLES20.glGetUniformLocation(program, "uMvp")
        uModel = GLES20.glGetUniformLocation(program, "uModel")
        uColor = GLES20.glGetUniformLocation(program, "uColor")
        uLight = GLES20.glGetUniformLocation(program, "uLight")
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glClearColor(0.43f, 0.70f, 0.88f, 1f)
        Matrix.perspectiveM(projection, 0, 48f, width.toFloat() / height.coerceAtLeast(1), .1f, 80f)
    }

    fun draw(timeSeconds: Float) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glUniform3f(uLight, -.35f, .8f, .6f)
        val cameraX = if (timeSeconds < 5f) -2.7f + timeSeconds * .34f else -.95f
        Matrix.setLookAtM(view, 0, cameraX, 3.4f, 9.2f, cameraX + .25f, .9f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)

        drawMesh(ground, 0f, -.08f, 0f, 15f, 1f, 15f, ScenePalette.grass)
        for (x in ScenePalette.treeX) {
            drawMesh(cylinder, x, .66f, -1.25f, .14f, .82f, .14f, ScenePalette.bark)
            drawMesh(cone, x, 1.78f, -1.25f, .72f, 1.42f, .72f, ScenePalette.leaves1)
            drawMesh(cone, x, 2.40f, -1.25f, .53f, 1.05f, .53f, ScenePalette.leaves2)
        }
        val cloudX = ((timeSeconds * .34f + 6.5f) % 13f) - 6.5f
        for (offset in ScenePalette.cloudOffsets) drawMesh(sphere, cloudX + offset, 4.1f, -3.7f,
            .48f, .18f, .28f, ScenePalette.cloud)
        val foxX = VideoTimeline.foxPosition((timeSeconds * 24f).toInt(), 24)
        drawAnimal("fox", foxX, timeSeconds, 1f)
        if (timeSeconds >= 2.5f) drawAnimal("rabbit", minOf(3.4f, foxX + 1.65f), timeSeconds-2.5f, -1f)
    }

    private fun drawAnimal(kind: String, x: Float, t: Float, facing: Float) {
        val fox = kind == "fox"
        val coat = if (fox) ScenePalette.fox else ScenePalette.rabbit
        val light = if (fox) ScenePalette.foxBelly else ScenePalette.rabbitBelly
        val bob = sin(t*8f)*.045f
        drawMesh(sphere,x,.72f+bob,0f,.58f,.38f,.34f,coat)
        drawMesh(sphere,x+facing*.06f,.67f+bob,.30f,.36f,.27f,.10f,light)
        drawMesh(sphere,x+facing*.45f,1.16f+bob,0f,.34f,.32f,.30f,coat)
        drawMesh(sphere,x+facing*.69f,1.02f+bob,.12f,.20f,.14f,.19f,light)
        val earY = if (fox) 1.56f else 1.72f
        drawMesh(if (fox) cone else sphere,x+facing*.31f,earY+bob,0f,.13f,if (fox) .27f else .38f,.12f,coat)
        drawMesh(if (fox) cone else sphere,x+facing*.58f,earY-.04f+bob,0f,.12f,if (fox) .25f else .36f,.12f,coat)
        drawMesh(sphere,x+facing*.58f,1.22f+bob,.276f,.045f,.055f,.032f,ScenePalette.eye)
        if (fox) drawMesh(sphere,x-facing*.73f,.89f+bob,-.02f,.48f,.16f,.16f,ScenePalette.tail)
        val swing = sin(t*8f)*.32f
        for (side in ScenePalette.limbSides) {
            drawMesh(sphere,x+side*.28f,.32f+bob,0f,.14f,.32f,.14f,coat,swing*side)
            drawMesh(sphere,x+side*.29f-.08f,.08f+bob,0f,.19f,.09f,.20f,light)
        }
    }

    private fun drawMesh(mesh: Mesh,x:Float,y:Float,z:Float,sx:Float,sy:Float,sz:Float,color:FloatArray,rotation:Float=0f) {
        Matrix.setIdentityM(model,0); Matrix.translateM(model,0,x,y,z)
        if (rotation != 0f) Matrix.rotateM(model,0,rotation*57.29578f,0f,0f,1f)
        Matrix.scaleM(model,0,sx,sy,sz); Matrix.multiplyMM(mvp,0,viewProjection,0,model,0)
        GLES20.glUniformMatrix4fv(uMvp,1,false,mvp,0); GLES20.glUniformMatrix4fv(uModel,1,false,model,0)
        GLES20.glUniform4fv(uColor,1,color,0)
        mesh.positions.position(0); GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition,3,GLES20.GL_FLOAT,false,0,mesh.positions)
        mesh.normals.position(0); GLES20.glEnableVertexAttribArray(aNormal)
        GLES20.glVertexAttribPointer(aNormal,3,GLES20.GL_FLOAT,false,0,mesh.normals)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,mesh.count)
    }

    private data class Mesh(val positions:java.nio.FloatBuffer,val normals:java.nio.FloatBuffer,val count:Int)
    private fun mesh(vertices:List<FloatArray>):Mesh {
        val p=java.nio.ByteBuffer.allocateDirect(vertices.size*3*4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        val n=java.nio.ByteBuffer.allocateDirect(vertices.size*3*4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
        vertices.forEach { p.put(it[0]);p.put(it[1]);p.put(it[2]);n.put(it[3]);n.put(it[4]);n.put(it[5]) }
        p.position(0);n.position(0);return Mesh(p,n,vertices.size)
    }
    private fun meshSphere(rows:Int,cols:Int):Mesh {
        val out=mutableListOf<FloatArray>()
        fun point(r:Int,c:Int):FloatArray { val lat=-Math.PI/2+Math.PI*r/rows;val lon=2*Math.PI*c/cols
            val x=cos(lat)*cos(lon);val y=sin(lat);val z=cos(lat)*sin(lon);return floatArrayOf(x.toFloat(),y.toFloat(),z.toFloat(),x.toFloat(),y.toFloat(),z.toFloat()) }
        for(r in 0 until rows) for(c in 0 until cols){val a=point(r,c);val b=point(r+1,c);val d=point(r,c+1);val e=point(r+1,c+1);out+=listOf(a,b,d,d,b,e)}
        return mesh(out)
    }
    private fun meshCone(segments:Int):Mesh {
        val out=mutableListOf<FloatArray>();val tip=floatArrayOf(0f,1f,0f,0f,1f,0f)
        for(i in 0 until segments){val a=i*2*Math.PI/segments;val b=(i+1)*2*Math.PI/segments
            val p=floatArrayOf(cos(a).toFloat(),-1f,sin(a).toFloat(),cos(a).toFloat(),.5f,sin(a).toFloat())
            val q=floatArrayOf(cos(b).toFloat(),-1f,sin(b).toFloat(),cos(b).toFloat(),.5f,sin(b).toFloat())
            out+=tip;out+=p;out+=q;out+=floatArrayOf(0f,-1f,0f,0f,-1f,0f);out+=q;out+=p }
        return mesh(out)
    }
    private fun meshCylinder(segments:Int):Mesh {
        val out=mutableListOf<FloatArray>()
        for(i in 0 until segments){val a=2*Math.PI*i/segments;val b=2*Math.PI*(i+1)/segments
            val x=cos(a).toFloat();val z=sin(a).toFloat();val u=cos(b).toFloat();val v=sin(b).toFloat()
            val p=floatArrayOf(x,-1f,z,x,0f,z);val q=floatArrayOf(u,-1f,v,u,0f,v);val r=floatArrayOf(x,1f,z,x,0f,z);val s=floatArrayOf(u,1f,v,u,0f,v)
            out+=listOf(p,q,r,r,q,s) }
        return mesh(out)
    }
    private fun meshGround():Mesh = mesh(listOf(
        floatArrayOf(-1f,0f,-1f,0f,1f,0f),floatArrayOf(1f,0f,-1f,0f,1f,0f),floatArrayOf(-1f,0f,1f,0f,1f,0f),
        floatArrayOf(-1f,0f,1f,0f,1f,0f),floatArrayOf(1f,0f,-1f,0f,1f,0f),floatArrayOf(1f,0f,1f,0f,1f,0f)))
    private fun link(v:String,f:String):Int {
        fun compile(type:Int,source:String):Int { val shader=GLES20.glCreateShader(type);GLES20.glShaderSource(shader,source);GLES20.glCompileShader(shader)
            val ok=IntArray(1);GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,ok,0);check(ok[0]==GLES20.GL_TRUE){GLES20.glGetShaderInfoLog(shader)};return shader }
        val p=GLES20.glCreateProgram();GLES20.glAttachShader(p,compile(GLES20.GL_VERTEX_SHADER,v));GLES20.glAttachShader(p,compile(GLES20.GL_FRAGMENT_SHADER,f));GLES20.glLinkProgram(p)
        val ok=IntArray(1);GLES20.glGetProgramiv(p,GLES20.GL_LINK_STATUS,ok,0);check(ok[0]==GLES20.GL_TRUE){GLES20.glGetProgramInfoLog(p)};return p
    }
}
