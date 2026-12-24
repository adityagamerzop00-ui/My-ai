package com.localagent.security

import com.localagent.intent.Action
import com.localagent.intent.Setting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustTiersTest {
    @Test fun keysAreStablePerAction() {
        assertEquals("toggle:WIFI:off", TrustTiers.keyFor(Action.ToggleSetting(Setting.WIFI, false)))
        assertEquals("toggle:FLASHLIGHT:on", TrustTiers.keyFor(Action.ToggleSetting(Setting.FLASHLIGHT, true)))
        assertEquals("ui:text", TrustTiers.keyFor(Action.UiAction("tap", "Text")))
        assertEquals("ui:scroll_down", TrustTiers.keyFor(Action.UiAction("scroll_down")))
        assertEquals("habit:morning", TrustTiers.keyFor(Action.RunHabit(7, "Morning")))
    }

    @Test fun waiveOnlyConfirmAfterEnoughSuccesses() {
        assertTrue(TrustTiers.waive(ConfirmationGate.Level.CONFIRM, TrustTiers.MIN_SUCCESSES))
        assertTrue(TrustTiers.waive(ConfirmationGate.Level.CONFIRM, 42))
        assertFalse(TrustTiers.waive(ConfirmationGate.Level.CONFIRM, TrustTiers.MIN_SUCCESSES - 1))
        assertFalse(TrustTiers.waive(ConfirmationGate.Level.NONE, 99))
    }

    @Test fun sensitiveIsNeverWaived() {
        assertFalse(TrustTiers.waive(ConfirmationGate.Level.SENSITIVE, 99))
        assertFalse(TrustTiers.waive(ConfirmationGate.Level.SENSITIVE, Int.MAX_VALUE))
    }
}
