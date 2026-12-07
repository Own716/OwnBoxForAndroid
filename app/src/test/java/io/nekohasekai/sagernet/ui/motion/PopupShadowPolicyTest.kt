package io.nekohasekai.sagernet.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupShadowPolicyTest {

    @Test
    fun `light theme shadow stays soft restrained and fits inside symmetric halo inset`() {
        val spec = PopupShadowPolicy.forTheme(isDark = false)
        assertTrue(spec.insetDp > 0f)
        assertTrue(PopupShadowPolicy.maxBottomReachDp(spec) <= spec.insetDp)
        assertTrue(spec.ambientAlpha + spec.contactAlpha <= 42)
        assertEquals(spec.ambientOffsetYDp, 1.5f, 0.001f)
    }

    @Test
    fun `dark theme shadow fits inside halo inset and is stronger than light theme`() {
        val light = PopupShadowPolicy.forTheme(isDark = false)
        val dark = PopupShadowPolicy.forTheme(isDark = true)
        assertEquals(light.insetDp, dark.insetDp, 0.001f)
        assertTrue(PopupShadowPolicy.maxBottomReachDp(dark) <= dark.insetDp)
        assertTrue(dark.ambientAlpha > light.ambientAlpha)
        assertTrue(dark.contactAlpha > light.contactAlpha)
    }

    @Test
    fun `hostPivotRatio accounts for symmetric shadow inset and clamps cleanly`() {
        val ratio = PopupShadowPolicy.hostPivotRatio(
            anchorCenterPx = 240f,
            cardStartPx = 100,
            cardSizePx = 200,
            insetPx = 40,
            minRatio = 0.06f,
            maxRatio = 0.94f,
        )
        // hostStart = 60, totalSize = 280 -> (240 - 60) / 280 = 180 / 280
        assertEquals(180f / 280f, ratio, 0.0001f)

        val clampedLow = PopupShadowPolicy.hostPivotRatio(
            anchorCenterPx = 0f,
            cardStartPx = 100,
            cardSizePx = 200,
            insetPx = 40,
            minRatio = 0.06f,
            maxRatio = 0.94f,
        )
        assertEquals(0.06f, clampedLow, 0.0001f)

        val clampedHigh = PopupShadowPolicy.hostPivotRatio(
            anchorCenterPx = 999f,
            cardStartPx = 100,
            cardSizePx = 200,
            insetPx = 40,
            minRatio = 0.06f,
            maxRatio = 0.94f,
        )
        assertEquals(0.94f, clampedHigh, 0.0001f)
    }
}
