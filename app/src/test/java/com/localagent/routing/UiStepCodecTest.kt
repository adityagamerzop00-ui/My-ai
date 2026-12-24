package com.localagent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStepCodecTest {
    @Test fun roundTripAllStepTypes() {
        val steps = listOf(
            UiStep.OpenApp("capcut"), UiStep.Tap("Text"), UiStep.ScrollDown, UiStep.ScrollUp,
            UiStep.Back, UiStep.Home, UiStep.Recents, UiStep.Notifications)
        assertEquals(steps, UiStepCodec.decode(UiStepCodec.encode(steps)))
    }

    @Test fun garbageDecodesToEmpty() {
        assertTrue(UiStepCodec.decode(null).isEmpty())
        assertTrue(UiStepCodec.decode("").isEmpty())
        assertTrue(UiStepCodec.decode("not json").isEmpty())
        assertTrue(UiStepCodec.decode("""{"t":"tap"}""").isEmpty())
    }

    @Test fun unknownEntriesAreSkipped() {
        val json = """[{"t":"tap","v":"Export"},{"t":"explode","v":"x"},{"t":"back"}]"""
        assertEquals(listOf(UiStep.Tap("Export"), UiStep.Back), UiStepCodec.decode(json))
    }

    @Test fun devanagariLabelsSurvive() {
        val steps = listOf(UiStep.OpenApp("कैपकट"), UiStep.Tap("निर्यात"))
        assertEquals(steps, UiStepCodec.decode(UiStepCodec.encode(steps)))
    }
}
