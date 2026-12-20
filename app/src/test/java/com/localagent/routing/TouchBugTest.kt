package com.localagent.routing

import com.localagent.intent.PendingConfirm
import com.localagent.intent.PendingConfirm.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.1: Friday said "tap"/"touch" for every command. */
class TouchBugTest {
    // Root cause: a call/message waiting for a tap (voiceprint enrolled + Google STT) answered every later command
    // with "Tap Confirm on my notification" and never expired.
    @Test fun aNewCommandWhileWaitingForATapIsRoutedNotAnsweredWithTap() {
        listOf("open youtube", "wifi off karo", "what time is it").forEach { _ ->
            assertEquals(Next.NEW_COMMAND, PendingConfirm.onAnswer(answer = null, ageMs = 2_000, waitingForTap = true))
        }
        assertNotEquals(Next.ASK_TAP_AGAIN, PendingConfirm.onAnswer(null, 2_000, true))
    }

    @Test fun tapWaitStillWorksForYesAndNoAndExpires() {
        assertEquals(Next.ASK_TAP_AGAIN, PendingConfirm.onAnswer(true, 2_000, waitingForTap = true))
        assertEquals(Next.CANCEL, PendingConfirm.onAnswer(false, 2_000, waitingForTap = true))
        assertEquals(Next.RUN, PendingConfirm.onAnswer(true, 2_000, waitingForTap = false))
        assertEquals(Next.EXPIRED, PendingConfirm.onAnswer(true, PendingConfirm.TTL_MS + 1, waitingForTap = true))
    }

    // Second path: the 0.5B labelled ordinary commands ui_action/tap and the dispatcher tapped whatever matched.
    @Test fun nonUiCommandsNeverBecomeATap() {
        listOf("wifi on karo" to "wifi", "open camera" to "camera", "Rahul ko call karo" to "Rahul", "volume badhao" to "volume",
            "what is the weather" to "weather").forEach { (said, target) ->
            assertEquals(said, TouchGuard.UiOp.NONE, TouchGuard.resolve("tap", target, said))
            assertEquals(said, TouchGuard.UiOp.NONE, TouchGuard.resolve("click", target, said))
            assertFalse(said, TouchGuard.userAskedToTap(said))
        }
    }

    @Test fun realTapRequestsStillTap() {
        assertEquals(TouchGuard.UiOp.TAP, TouchGuard.resolve("tap", "Send", "tap on Send"))
        assertEquals(TouchGuard.UiOp.TAP, TouchGuard.resolve("click", "Login", "login pe click karo"))
        assertEquals(TouchGuard.UiOp.TAP, TouchGuard.resolve("press", "OK", "OK dabao"))
        assertEquals(TouchGuard.UiOp.TAP, TouchGuard.resolve("tap", "Send", "सेंड पर टैप करो"))
        assertEquals(TouchGuard.UiOp.NONE, TouchGuard.resolve("tap", null, "tap"))
        assertEquals(TouchGuard.UiOp.BACK, TouchGuard.resolve("back", null, "wapas jao"))
        assertEquals(TouchGuard.UiOp.SCROLL_DOWN, TouchGuard.resolve("scroll down", null, "neeche scroll karo"))
    }

    @Test fun headNeverSpeaksTouchForNonUiIntent() {
        val p = SayPicker()
        listOf("setting", "launch_app", "call", "message", "media_control", "chat", "unknown").forEach { a ->
            val s = HeadSay.choose("Touch kar diya", a, "wifi on karo", p, SayKind.DONE)
            assertFalse("$a -> $s", HeadSay.mentionsTouch(s))
        }
        assertTrue(HeadSay.mentionsTouch(HeadSay.choose("Tapping Send.", "ui_action", "tap send", p, SayKind.DONE)))
    }
}
