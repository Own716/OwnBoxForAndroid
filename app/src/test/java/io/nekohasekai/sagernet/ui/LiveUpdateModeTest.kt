package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveUpdateModeTest {
    @Test
    fun theTwoExistingSwitchesMapToThreeNotificationModes() {
        assertEquals(LiveUpdateMode.STANDARD, LiveUpdateMode.read(false, false))
        assertEquals(LiveUpdateMode.STANDARD, LiveUpdateMode.read(false, true))
        assertEquals(LiveUpdateMode.CARD, LiveUpdateMode.read(true, false))
        assertEquals(LiveUpdateMode.CAPSULE, LiveUpdateMode.read(true, true))
    }
}
