package com.localagent.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import androidx.test.core.app.ActivityScenario
import com.localagent.app.VideoStudioActivity
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidVideoEncoderTest {
    @Test fun rendersExportsAndInspectsTenSecondAvcTrack() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val context=instrumentation.targetContext
        val diagDir=File(context.getExternalFilesDir(null),"friday-verification").apply { mkdirs() }
        val codecs=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && it.supportedTypes.any { type -> type.equals(MediaFormat.MIMETYPE_VIDEO_AVC,true) } }.map { codec ->
            val caps=runCatching { codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
            JSONObject().put("name",codec.name).put("types",codec.supportedTypes.toList().toString()).put("colorFormats",caps?.colorFormats?.joinToString()).put("surfaceInput",caps?.colorFormats?.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) ?: false).put("supports640x360At24",runCatching { caps?.videoCapabilities?.areSizeAndRateSupported(640,360,24.0) ?: false }.getOrDefault(false))
        }
        val report=JSONObject().put("device",JSONObject().put("manufacturer",Build.MANUFACTURER).put("model",Build.MODEL).put("api",Build.VERSION.SDK_INT).put("abi",Build.SUPPORTED_ABIS.firstOrNull()).put("fingerprint",Build.FINGERPRINT))
            .put("availableAvcEncoders",org.json.JSONArray(codecs)).put("requested",JSONObject().put("width",640).put("height",360).put("fps",24).put("frames",240))
        File(diagDir,"android-runtime-report.json").writeText(report.toString(2))
        val demoProject=File(context.filesDir,"VideoProjects/Friday Fox and Rabbit Local Demo").apply { mkdirs() }
        File(demoProject,"project.json").writeText(JSONObject().put("title","Friday Fox and Rabbit Local Demo").put("durationSeconds",10).put("status","instrumentation demo").toString(2))
        val supportsSurface=codecs.any { it.optBoolean("surfaceInput") }
        assertTrue("EMULATOR_CAPABILITY_LIMITATION: no listed AVC surface encoder; diagnostics saved",supportsSurface)
        val scenario=ActivityScenario.launch(VideoStudioActivity::class.java)
        val finished=CountDownLatch(1); val resultRef=AtomicReference<AndroidVideoEncoder.Result?>(); val failureRef=AtomicReference<Throwable?>()
        scenario.onActivity { activity ->
                activity.onRenderFinished={ result,error -> resultRef.set(result);failureRef.set(error);finished.countDown() }
                activity.renderDemoButton.performClick()
            }
            assertTrue("production Video Studio render did not complete within 100 seconds",finished.await(100,TimeUnit.SECONDS))
            val failure=failureRef.get()
            if(failure!=null) { report.put("renderFailure",failure.javaClass.name+": "+(failure.message ?: ""));File(diagDir,"android-runtime-report.json").writeText(report.toString(2));throw AssertionError("Video Studio production render failed",failure) }
        val output=requireNotNull(resultRef.get()) { "Video Studio completed without an encoder result" }
        val playbackReady=CountDownLatch(1); val playbackComplete=CountDownLatch(1); val playbackError=AtomicReference<Pair<Int,Int>?>()
        scenario.onActivity { activity -> activity.onVideoPrepared={playbackReady.countDown()};activity.onVideoCompleted={playbackComplete.countDown()};activity.onPlaybackError={what,extra->playbackError.set(what to extra);playbackReady.countDown()};activity.previewExportedVideo(output.uri) }
        try {
            assertTrue("Video Studio Android playback never prepared",playbackReady.await(20,TimeUnit.SECONDS))
            assertNull("VideoView playback decoder failed: ${playbackError.get()}",playbackError.get())
            assertTrue("VideoView playback did not complete the encoded clip",playbackComplete.await(20,TimeUnit.SECONDS))
        } finally { scenario.close() }
        assertEquals(240,output.samples)
        assertEquals(640,output.width); assertEquals(360,output.height)
        assertTrue(output.durationUs in 9_900_000L..10_200_000L)
        val extractor=MediaExtractor(); var extractedDurationUs=0L
        try {
            extractor.setDataSource(context,output.uri,null)
            val track=(0 until extractor.trackCount).firstOrNull { i ->
                val format=extractor.getTrackFormat(i)
                format.getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_VIDEO_AVC && format.getInteger(MediaFormat.KEY_WIDTH)==640
            }
            assertNotNull("H.264 640x360 track",track)
            extractedDurationUs=extractor.getTrackFormat(requireNotNull(track)).getLong(MediaFormat.KEY_DURATION)
        } finally { extractor.release() }
        val decoded=decodeTimelineSamples(context,output.uri,diagDir)
        assertTrue("decoder did not return varied beginning/middle/end frames",decoded.size==3 && decoded.toSet().size>1)
        val copied=File(diagDir,"android-friday-demo.mp4")
        context.contentResolver.openInputStream(output.uri)!!.use { input -> copied.outputStream().use { out -> input.copyTo(out) } }
        val memory=android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
        val thermal=if(Build.VERSION.SDK_INT>=29) (context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus else null
        report.put("codecName",output.codecName).put("mime",output.mime).put("inputSurface",true).put("colorFormat",output.colorFormat)
            .put("actual",JSONObject().put("width",output.width).put("height",output.height).put("fps",output.fps).put("samples",output.samples).put("durationUs",extractedDurationUs).put("lastSamplePresentationTimeUs",output.durationUs).put("uri",output.uri.toString()).put("size",copied.length()).put("sha256",sha256(copied)).put("timestampsUs",org.json.JSONArray(output.timestampsUs)))
            .put("decodedSampleHashes",org.json.JSONArray(decoded)).put("frameDifference",decoded.toSet().size>1).put("egl",JSONObject(output.eglDiagnostics))
            .put("memoryAfterRender",JSONObject().put("totalPssKb",memory.totalPss).put("nativePssKb",memory.nativePss)).put("thermalStatus",thermal).put("androidPlaybackCompleted",true).put("cancellation","not requested").put("cleanup","completed")
        File(diagDir,"android-runtime-report.json").writeText(report.toString(2))
        assertTrue("expected exact 240 AVC samples",output.samples==240)
    }

    private fun decodeTimelineSamples(context: android.content.Context, uri: android.net.Uri, outputDir: File): List<Int> {
        val extractor=MediaExtractor(); var decoder:android.media.MediaCodec?=null
        try {
            extractor.setDataSource(context,uri,null)
            val track=(0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_VIDEO_AVC }
            extractor.selectTrack(track); val format=extractor.getTrackFormat(track)
            decoder=android.media.MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            decoder.configure(format,null,null,0); decoder.start()
            val targets=longArrayOf(500_000L,5_000_000L,9_500_000L); val hashes=mutableListOf<Int>()
            var inputDone=false;var outputDone=false;val info=android.media.MediaCodec.BufferInfo();val deadline=System.currentTimeMillis()+45_000
            while(!outputDone && System.currentTimeMillis()<deadline) {
                if(!inputDone) {
                    val input=decoder.dequeueInputBuffer(10_000)
                    if(input>=0) {
                        val buffer=decoder.getInputBuffer(input)!!;buffer.clear()
                        val size=extractor.readSampleData(buffer,0)
                        if(size<0) { decoder.queueInputBuffer(input,0,0,0,android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true }
                        else { decoder.queueInputBuffer(input,0,size,extractor.sampleTime,0);extractor.advance() }
                    }
                }
                val index=decoder.dequeueOutputBuffer(info,10_000)
                if(index>=0) {
                    if(info.size>0) {
                        val target=targets.firstOrNull { it !in decodedTargets && info.presentationTimeUs>=it }
                        if(target!=null) {
                            val image=decoder.getOutputImage(index)
                            if(image!=null) try {
                                val plane=image.planes[0]; val bytes=plane.buffer.duplicate(); val pixels=IntArray(image.width*image.height)
                                for(y in 0 until image.height) for(x in 0 until image.width) {
                                    val yy=bytes.get(bytes.position()+y*plane.rowStride+x*plane.pixelStride).toInt() and 0xff
                                    pixels[y*image.width+x]=android.graphics.Color.rgb(yy,yy,yy)
                                }
                                var hash=1; for(pixel in pixels) hash=31*hash+pixel; hashes+=hash
                                val label=when(target){targets[0]->"first-frame.png";targets[1]->"middle-frame.png";else->"last-frame.png"}
                                val bitmap=android.graphics.Bitmap.createBitmap(pixels,image.width,image.height,android.graphics.Bitmap.Config.ARGB_8888)
                                File(outputDir,label).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }; bitmap.recycle()
                                decodedTargets+=target
                            } finally { image.close() }
                        }
                    }
                    outputDone=info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    decoder.releaseOutputBuffer(index,false)
                }
            }
            assertEquals("decoder did not expose three representative image samples",3,hashes.size)
            return hashes
        } finally { runCatching { decoder?.stop() };runCatching { decoder?.release() };extractor.release() }
    }
    private val decodedTargets=mutableSetOf<Long>()
    private fun sha256(file:File)=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
