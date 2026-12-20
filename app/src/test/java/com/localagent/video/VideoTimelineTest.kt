package com.localagent.video

import org.junit.Assert.*
import org.junit.Test

class VideoTimelineTest {
    @Test fun tenSecondOutputUsesExactFramesAndMonotonicPts() {
        assertEquals(240, VideoTimeline.frameCount(10, 24))
        assertEquals(0L, VideoTimeline.presentationTimeUs(0,24))
        assertEquals(41_666L, VideoTimeline.presentationTimeUs(1,24))
        assertEquals(9_958_333L, VideoTimeline.presentationTimeUs(239,24))
        assertTrue(VideoTimeline.presentationTimeUs(12,24)>VideoTimeline.presentationTimeUs(11,24))
    }
    @Test fun sceneMovementIsTimeDependent() {
        assertNotEquals(VideoTimeline.foxPosition(0,24), VideoTimeline.foxPosition(48,24))
        assertNotEquals(VideoTimeline.foxPosition(120,24), VideoTimeline.foxPosition(239,24))
    }
    @Test fun rejectsInvalidSchedules() {
        assertTrue(runCatching { VideoTimeline.frameCount(0,24) }.isFailure)
        assertTrue(runCatching { VideoTimeline.presentationTimeUs(-1,24) }.isFailure)
    }
}
