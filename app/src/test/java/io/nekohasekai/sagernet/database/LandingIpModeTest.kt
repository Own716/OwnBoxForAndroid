package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class LandingIpModeTest {
    @Test fun migrateOlderPreferencesWithoutChangingDisplay() {
        assertEquals(LandingIpMode.ADDRESS, LandingIpMode.read(null) { true })
        assertEquals(LandingIpMode.COUNTRY, LandingIpMode.read(null) { false })
        for (mode in LandingIpMode.entries) {
            assertEquals(mode, LandingIpMode.read(mode.value) { error("new mode must override legacy flag") })
        }
        assertEquals(LandingIpMode.OFF, LandingIpMode.read("unknown") { true })
    }

    @Test fun offNeverProbesAndOnlyTheVisibleCountryBarFetchesLocation() {
        for (visible in listOf(false, true)) {
            assertFalse(LandingIpMode.OFF.shouldQueryHome(visible))
            assertFalse(LandingIpMode.OFF.automatic)
            assertEquals(visible, LandingIpMode.COUNTRY.shouldQueryHome(visible))
            assertTrue(LandingIpMode.ADDRESS.shouldQueryHome(visible))
        }
    }
}
