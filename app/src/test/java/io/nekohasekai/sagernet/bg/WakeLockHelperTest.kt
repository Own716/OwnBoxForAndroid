package io.nekohasekai.sagernet.bg

import android.net.wifi.WifiManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakeLockHelperTest {

    @Test
    fun preferredWifiLockModeUsesHighPerfBeforeAndroid10() {
        @Suppress("DEPRECATION")
        assertEquals(
            WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            WakeLockHelper.preferredWifiLockMode(sdkInt = 28),
        )
    }

    @Test
    fun preferredWifiLockModeUsesLowLatencyOnAndroid10AndAbove() {
        assertEquals(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            WakeLockHelper.preferredWifiLockMode(sdkInt = 29),
        )
        assertEquals(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            WakeLockHelper.preferredWifiLockMode(sdkInt = 35),
        )
        assertEquals(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            WakeLockHelper.preferredWifiLockMode(sdkInt = 36),
        )
    }

    @Test
    fun releaseNullLocksReturnsNullCleanly() {
        assertNull(WakeLockHelper.releaseCpuWakeLock(null))
        assertNull(WakeLockHelper.releaseWifiLock(null))
    }
}
