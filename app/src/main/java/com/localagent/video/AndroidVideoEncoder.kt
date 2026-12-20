package com.localagent.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES20
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Incremental 10-second ES2 -> MediaCodec input Surface -> EGL -> H.264/MP4 pipeline. */
class AndroidVideoEncoder(private val context: Context) {
    data class Progress(val frame: Int, val totalFrames: Int, val percent: Int)
    data class Result(val uri: Uri, val mime: String, val width: Int, val height: Int, val fps: Int, val samples: Int, val durationUs: Long, val codecName: String, val timestampsUs: List<Long>, val eglDiagnostics: Map<String, String?>, val colorFormat: Int = MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    class RenderException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val cancelled = AtomicBoolean(false)
    fun cancel() { cancelled.set(true) }
    companion object {
        private val active = java.util.concurrent.atomic.AtomicReference<AndroidVideoEncoder?>(null)
        fun cancelActive(): Boolean = active.get()?.let { it.cancel(); true } ?: false
    }

    suspend fun renderFoxRabbitDemo(onProgress: (Progress) -> Unit = {}): Result = withContext(Dispatchers.Default) {
        val width=640; val height=360; val fps=24; val totalFrames=VideoTimeline.frameCount(10,fps)
        val encoderInfo = findEncoder(width,height,fps)
        check(active.compareAndSet(null, this@AndroidVideoEncoder)) { "another Video Studio render is already active" }
        cancelled.set(false)
        val format=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,1_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        val codec=try { MediaCodec.createByCodecName(encoderInfo.name) } catch (t:Throwable) {
            active.compareAndSet(this@AndroidVideoEncoder,null)
            throw RenderException("Could not create encoder ${encoderInfo.name}",t)
        }
        val tempDir=File(context.cacheDir,"friday-render").apply { mkdirs() }
        val partial=File(tempDir,"fox-rabbit-${System.currentTimeMillis()}.partial.mp4")
        val complete=File(tempDir,partial.name.removeSuffix(".partial.mp4")+".mp4")
        var inputSurface:android.view.Surface?=null; var egl:EglWindow?=null; var muxer:MediaMuxer?=null
        val mux=MuxState()
        try {
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface=codec.createInputSurface()
            codec.start()
            muxer=MediaMuxer(partial.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            egl=EglWindow(inputSurface)
            val scene=LowPolySceneRenderer(width,height)
            for(frame in 0 until totalFrames) {
                currentCoroutineContext().ensureActive()
                if(cancelled.get()) throw kotlinx.coroutines.CancellationException("video render cancelled")
                scene.draw(VideoTimeline.seconds(frame,fps))
                egl.present(VideoTimeline.presentationTimeUs(frame,fps))
                drain(codec,muxer,mux,false,cancelled)
                if(frame%6==0 || frame==totalFrames-1) onProgress(Progress(frame+1,totalFrames,(frame+1)*100/totalFrames))
            }
            codec.signalEndOfInputStream()
            drain(codec,muxer,mux,true,cancelled)
            check(mux.started) { "encoder did not provide an output format" }
            muxer.stop(); muxer.release(); muxer=null
            codec.stop(); codec.release()
            val eglDiagnostics=egl.diagnostics()
            egl.release(); egl=null; inputSurface.release(); inputSurface=null
            validate(partial,width,height,fps,totalFrames)
            if(complete.exists()) complete.delete()
            check(partial.renameTo(complete)) { "could not atomically finalize encoded file" }
            val uri=publish(complete)
            Result(uri,"video/avc",width,height,fps,mux.samples,mux.durationUs,encoderInfo.name,mux.timestampsUs.toList(),eglDiagnostics)
        } catch (t:Throwable) {
            runCatching { egl?.release() }; runCatching { inputSurface?.release() }
            runCatching { codec.stop() }
            runCatching { codec.release() }; runCatching { muxer?.stop() }; runCatching { muxer?.release() }
            partial.delete(); complete.delete()
            if(t is kotlinx.coroutines.CancellationException) throw t
            throw RenderException("Android video render failed: ${t.message ?: t.javaClass.simpleName}",t)
        } finally {
            active.compareAndSet(this@AndroidVideoEncoder, null)
        }
    }

    private data class CodecChoice(val name:String)
    private fun findEncoder(width:Int,height:Int,fps:Int):CodecChoice {
        val infos=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val found=infos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC,true) } && runCatching {
                val codecCaps=info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val caps=codecCaps.videoCapabilities
                codecCaps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) && caps.areSizeAndRateSupported(width,height,fps.toDouble())
            }.getOrDefault(false)
        } ?: throw RenderException("No MediaCodec AVC encoder supports ${width}x${height} at $fps FPS")
        return CodecChoice(found.name)
    }

    private class MuxState { var track=-1; var started=false; var samples=0; var durationUs=0L; val timestampsUs=mutableListOf<Long>() }
    private fun drain(codec:MediaCodec,muxer:MediaMuxer,state:MuxState,endOfStream:Boolean,cancelled:AtomicBoolean) {
        val info=MediaCodec.BufferInfo(); val deadline=System.currentTimeMillis()+30_000
        while(true) {
            if(cancelled.get()) throw kotlinx.coroutines.CancellationException("video render cancelled while draining encoder")
            val index=codec.dequeueOutputBuffer(info,if(endOfStream)1_000 else 0)
            when {
                index==MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if(!endOfStream) return
                    if(System.currentTimeMillis()>deadline) throw RenderException("timed out draining AVC encoder")
                }
                index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    check(!state.started) { "encoder format changed more than once" }
                    state.track=muxer.addTrack(codec.outputFormat); muxer.start(); state.started=true
                }
                index>=0 -> {
                    val buffer=codec.getOutputBuffer(index) ?: throw RenderException("encoder returned null output buffer")
                    if(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size=0
                    if(info.size>0) {
                        check(state.started) { "encoded sample arrived before output format" }
                        buffer.position(info.offset); buffer.limit(info.offset+info.size)
                        muxer.writeSampleData(state.track,buffer,info)
                        state.samples++; state.durationUs=maxOf(state.durationUs,info.presentationTimeUs); state.timestampsUs+=info.presentationTimeUs
                    }
                    val eos=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index,false)
                    if(eos) return
                }
            }
        }
    }

    private fun validate(file:File,width:Int,height:Int,fps:Int,expectedSamples:Int) {
        check(file.isFile && file.length()>1024) { "MP4 output is missing or empty" }
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track=(0 until extractor.trackCount).firstOrNull { i -> extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_VIDEO_AVC }
                ?: throw RenderException("MP4 has no H.264 video track")
            val fmt=extractor.getTrackFormat(track)
            check(fmt.getInteger(MediaFormat.KEY_WIDTH)==width && fmt.getInteger(MediaFormat.KEY_HEIGHT)==height) { "MP4 dimensions do not match requested output" }
            val duration=fmt.getLong(MediaFormat.KEY_DURATION)
            check(duration in 9_900_000L..10_200_000L) { "MP4 duration out of range: $duration us" }
            val decoder=MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(fmt)
            check(decoder!=null) { "no compatible AVC decoder for generated MP4" }
            extractor.selectTrack(track)
            val sampleBuffer=ByteBuffer.allocate(2*1024*1024); var count=0
            while(true) { sampleBuffer.clear(); val size=extractor.readSampleData(sampleBuffer,0); if(size<0) break; count++; extractor.advance() }
            check(count>=expectedSamples-1 && count<=expectedSamples+2) { "unexpected encoded sample count $count (expected about $expectedSamples)" }
        } finally { extractor.release() }
    }

    private fun publish(file:File):Uri {
        if(Build.VERSION.SDK_INT>=29) {
            val values=ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME,"Friday-${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE,"video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH,"${Environment.DIRECTORY_MOVIES}/Friday")
                put(MediaStore.Video.Media.IS_PENDING,1)
            }
            val uri=context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,values)
                ?: throw RenderException("could not create MediaStore output")
            try {
                context.contentResolver.openOutputStream(uri,"w")?.use { out -> FileInputStream(file).use { it.copyTo(out) } }
                    ?: throw RenderException("could not open MediaStore output")
                val done=ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING,0) }
                context.contentResolver.update(uri,done,null,null)
                file.delete(); return uri
            } catch(t:Throwable) { context.contentResolver.delete(uri,null,null); throw t }
        }
        val movies=context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val folder=File(movies,"Friday").apply { mkdirs() }
        val dest=File(folder,"Friday-${System.currentTimeMillis()}.mp4")
        check(file.renameTo(dest)) { "could not move MP4 to app-accessible Movies directory" }
        return Uri.fromFile(dest)
    }

    private class EglWindow(private val surface:android.view.Surface) {
        private val display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context:android.opengl.EGLContext
        private val window:android.opengl.EGLSurface
        private lateinit var config:android.opengl.EGLConfig
        init {
            check(display!=EGL14.EGL_NO_DISPLAY) { "EGL display unavailable" }
            val versions=IntArray(2); check(EGL14.eglInitialize(display,versions,0,versions,1)) { "EGL init failed" }
            val attrs=intArrayOf(EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,
                EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL_RECORDABLE_ANDROID,1,EGL14.EGL_NONE)
            val configs=arrayOfNulls<android.opengl.EGLConfig>(1); val count=IntArray(1)
            check(EGL14.eglChooseConfig(display,attrs,0,configs,0,1,count,0) && count[0]>0) { "no recordable ES2 EGL config" }
            config=requireNotNull(configs[0])
            val ctxAttrs=intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE)
            context=EGL14.eglCreateContext(display,config,EGL14.EGL_NO_CONTEXT,ctxAttrs,0)
            check(context!=EGL14.EGL_NO_CONTEXT) { "EGL context creation failed" }
            window=EGL14.eglCreateWindowSurface(display,config,surface,intArrayOf(EGL14.EGL_NONE),0)
            check(window!=EGL14.EGL_NO_SURFACE) { "EGL encoder window creation failed" }
            check(EGL14.eglMakeCurrent(display,window,window,context)) { "EGL make-current failed" }
        }
        fun present(timeUs:Long) {
            check(EGLExt.eglPresentationTimeANDROID(display,window,timeUs)) { "EGL presentation timestamp failed" }
            check(EGL14.eglSwapBuffers(display,window)) { "EGL encoder surface swap failed" }
        }
        fun diagnostics():Map<String,String?> {
            val cfg=arrayOf(EGL14.EGL_RED_SIZE,EGL14.EGL_GREEN_SIZE,EGL14.EGL_BLUE_SIZE,EGL14.EGL_ALPHA_SIZE,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_RENDERABLE_TYPE)
            val values=cfg.map { attr -> val v=IntArray(1); EGL14.eglGetConfigAttrib(display,config,attr,v,0); v[0].toString() }
            return mapOf("eglVendor" to EGL14.eglQueryString(display,EGL14.EGL_VENDOR),"eglVersion" to EGL14.eglQueryString(display,EGL14.EGL_VERSION),
                "glVendor" to GLES20.glGetString(GLES20.GL_VENDOR),"glRenderer" to GLES20.glGetString(GLES20.GL_RENDERER),"glVersion" to GLES20.glGetString(GLES20.GL_VERSION),"selectedConfigAttributes" to values.joinToString(","))
        }
        fun release() {
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display,window); EGL14.eglDestroyContext(display,context); EGL14.eglTerminate(display)
        }
        companion object { private const val EGL_RECORDABLE_ANDROID=0x3142 }
    }

}
