package com.localagent.video

/** Exact integer frame schedule shared by the renderer and encoder. No cumulative float timestamp drift. */
object VideoTimeline {
    fun frameCount(durationSeconds: Int, fps: Int): Int {
        require(durationSeconds > 0 && fps > 0)
        return Math.multiplyExact(durationSeconds, fps)
    }
    fun presentationTimeUs(frameIndex: Int, fps: Int): Long {
        require(frameIndex >= 0 && fps > 0)
        return frameIndex.toLong() * 1_000_000L / fps
    }
    fun seconds(frameIndex: Int, fps: Int): Float {
        require(frameIndex >= 0 && fps > 0)
        return frameIndex.toFloat() / fps
    }
    fun foxPosition(frameIndex: Int, fps: Int): Float {
        val time=seconds(frameIndex,fps)
        return if(time<5f) -3.2f+time*.62f else -.1f+kotlin.math.sin((time-5f)*.7f)*.08f
    }
}
