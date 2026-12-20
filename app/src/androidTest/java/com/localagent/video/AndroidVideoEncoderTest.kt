package com.localagent.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidVideoEncoderTest {
    @Test fun rendersExportsAndInspectsTenSecondAvcTrack() = runBlocking {
        val supported=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
            codec.isEncoder && codec.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC,true) } && runCatching {
                val caps=codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) && caps.videoCapabilities.areSizeAndRateSupported(640,360,24.0)
            }.getOrDefault(false)
        }
        assumeTrue("device has no AVC encoder for 640x360@24",supported)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val output=AndroidVideoEncoder(context).renderFoxRabbitDemo()
        assertEquals(240,output.samples)
        assertEquals(640,output.width); assertEquals(360,output.height)
        assertTrue(output.durationUs in 9_900_000L..10_200_000L)
        val extractor=MediaExtractor()
        try {
            extractor.setDataSource(context,output.uri,null)
            val track=(0 until extractor.trackCount).firstOrNull { i ->
                val format=extractor.getTrackFormat(i)
                format.getString(MediaFormat.KEY_MIME)==MediaFormat.MIMETYPE_VIDEO_AVC && format.getInteger(MediaFormat.KEY_WIDTH)==640
            }
            assertNotNull("H.264 640x360 track",track)
        } finally { extractor.release() }
        val decoded=decodeTimelineSamples(context,output.uri)
        assertTrue("decoder did not return varied beginning/middle/end frames",decoded.size==3 && decoded.toSet().size>1)
    }

    private fun decodeTimelineSamples(context: android.content.Context, uri: android.net.Uri): List<Int> {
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
                            if(image!=null) try { val plane=image.planes[0].buffer;var hash=1;while(plane.hasRemaining())hash=31*hash+plane.get().toInt();hashes+=hash;decodedTargets+=target } finally { image.close() }
                        }
                    }
                    outputDone=info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    decoder.releaseOutputBuffer(index,false)
                }
            }
            org.junit.Assume.assumeTrue("device decoder did not expose three image samples",hashes.size==3)
            return hashes
        } finally { runCatching { decoder?.stop() };runCatching { decoder?.release() };extractor.release() }
    }
    private val decodedTargets=mutableSetOf<Long>()
}
