package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LatencyPanelContractTest {

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun latencyTestIsDecoupledFromFragmentAndReattachesAcrossRotation() {
        val configFragment = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
        assertFalse(
            "LatencyTest must not be an inner class holding a destroyed Fragment instance",
            configFragment.contains("private inner class LatencyTest(")
        )
        assertTrue(
            "ConfigurationFragment must define decoupled private class LatencyTest",
            configFragment.contains("private class LatencyTest(")
        )
        assertTrue(
            "Home ConfigurationFragment must reattach running or displayed latency session in onViewCreated",
            configFragment.contains("if (!select) {\n            (runningLatency ?: displayedLatency)?.attach(this)\n        }")
        )
        assertTrue(
            "onDestroyView must preserve completed latency session only across configuration changes",
            configFragment.contains("val preserveCompleted = activity?.isChangingConfigurations == true") &&
                configFragment.contains("activeLatencyTest?.detach(this, preserveCompleted = preserveCompleted)")
        )
    }

    @Test
    fun latencyPanelSupportsCompletedRestoreAndLandscapeWidthCap() {
        val panel = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/LatencyPanel.kt").readText()
        assertTrue(
            "LatencyPanel must restore completed state directly during init",
            panel.contains("if (batch.complete) {\n            completed()\n        }")
        )
        assertTrue(
            "LatencyPanel.completed() must clear footer before appending views",
            panel.contains("footer.removeAllViews()")
        )
        assertTrue(
            "LatencyPanel must freeze elapsed time via batch.elapsedSeconds",
            panel.contains("batch.elapsedSeconds(SystemClock.elapsedRealtime())")
        )
        assertTrue(
            "LatencyPanel must cap width to 560dp and center horizontally for landscape/tablet screens",
            panel.contains("dp(560)") && panel.contains("Gravity.CENTER_HORIZONTAL")
        )
    }
}
