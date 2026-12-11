package io.nekohasekai.sagernet.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThemeNightModePolicyTest {

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun resolveNightModeEnabled_respectsAllModes() {
        // 0 = Follow System
        assertTrue(Theme.resolveNightModeEnabled(nightTheme = 0, systemNight = true, powerSaveMode = false))
        assertFalse(Theme.resolveNightModeEnabled(nightTheme = 0, systemNight = false, powerSaveMode = true))

        // 1 = Always Enable
        assertTrue(Theme.resolveNightModeEnabled(nightTheme = 1, systemNight = false, powerSaveMode = false))

        // 2 = Always Disable
        assertFalse(Theme.resolveNightModeEnabled(nightTheme = 2, systemNight = true, powerSaveMode = true))

        // 3 = Auto Battery (Power Save Mode)
        assertTrue(Theme.resolveNightModeEnabled(nightTheme = 3, systemNight = false, powerSaveMode = true))
        assertFalse(Theme.resolveNightModeEnabled(nightTheme = 3, systemNight = true, powerSaveMode = false))
    }

    @Test
    fun resolveEffectiveThemeId_switchesNeutralThemesWithNightState() {
        assertEquals(Theme.BLACK, Theme.resolveEffectiveThemeId(Theme.LIGHT_GRAY, nightActive = true))
        assertEquals(Theme.BLACK, Theme.resolveEffectiveThemeId(Theme.WHITE, nightActive = true))
        assertEquals(Theme.BLACK, Theme.resolveEffectiveThemeId(Theme.BLACK, nightActive = true))

        assertEquals(Theme.LIGHT_GRAY, Theme.resolveEffectiveThemeId(Theme.BLACK, nightActive = false))
        assertEquals(Theme.LIGHT_GRAY, Theme.resolveEffectiveThemeId(Theme.LIGHT_GRAY, nightActive = false))
        assertEquals(Theme.WHITE, Theme.resolveEffectiveThemeId(Theme.WHITE, nightActive = false))

        assertEquals(Theme.BLUE, Theme.resolveEffectiveThemeId(Theme.BLUE, nightActive = true))
        assertEquals(Theme.MONET, Theme.resolveEffectiveThemeId(Theme.MONET, nightActive = false))
    }

    @Test
    fun themeAndUiScaleManager_doNotMaskSystemNightMode() {
        val themeSrc = sourceFile("src/main/java/io/nekohasekai/sagernet/utils/Theme.kt").readText()
        assertFalse(
            "Theme.kt must not hardcode appTheme == BLACK override in usingNightMode/applyNightTheme",
            themeSrc.contains("if (DataStore.appTheme == BLACK) return true") ||
                themeSrc.contains("AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)\n            return")
        )
        assertTrue(
            "Theme.isSystemNight must inspect Resources.getSystem() before App context",
            themeSrc.indexOf("Resources.getSystem().configuration.uiMode") <
                themeSrc.indexOf("context.applicationContext?.resources?.configuration?.uiMode")
        )

        val scaleSrc = sourceFile("src/main/java/io/nekohasekai/sagernet/utils/UiScaleManager.kt").readText()
        assertTrue(
            "UiScaleManager.wrapContext should construct empty Configuration() so uiMode stays unfrozen",
            scaleSrc.contains("val newConfig = Configuration()")
        )
        assertFalse(
            "UiScaleManager.wrapContext must not copy base.resources.configuration",
            scaleSrc.contains("Configuration(base.resources.configuration)")
        )
    }

    @Test
    fun resolveContrastForeground_preventsInvisibleWhiteOnBrightPrimary() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()

        // Pure Black / AMOLED dark mode uses white primary pill -> must render black foreground
        assertEquals(black, Theme.resolveContrastForeground(white, preferredArgb = black))
        assertEquals(black, Theme.resolveContrastForeground(white, preferredArgb = white))
        assertEquals(black, Theme.resolveContrastForeground(white, preferredArgb = null))
        assertEquals(black, Theme.resolveContrastForeground(white, preferredArgb = 0x00000000))

        // Light Gray & Pure White themes use dark charcoal primary -> keep white foreground
        assertEquals(white, Theme.resolveContrastForeground(0xFF1F2937.toInt(), preferredArgb = white))
        assertEquals(white, Theme.resolveContrastForeground(0xFF212121.toInt(), preferredArgb = white))
        assertEquals(white, Theme.resolveContrastForeground(0xFF1F2937.toInt(), preferredArgb = 0x00000000))

        // Bright Material themes (Yellow, Lime, Amber) with missing/white preferred foreground flip to black
        assertEquals(black, Theme.resolveContrastForeground(0xFFFFEB3B.toInt(), preferredArgb = white))
        assertEquals(black, Theme.resolveContrastForeground(0xFFCDDC39.toInt(), preferredArgb = white))
        assertEquals(black, Theme.resolveContrastForeground(0xFFFFC107.toInt(), preferredArgb = white))

        // Saturated Material 500 primary themes keep intentional white foreground
        assertEquals(white, Theme.resolveContrastForeground(0xFF2196F3.toInt(), preferredArgb = white))
        assertEquals(white, Theme.resolveContrastForeground(0xFFE91E63.toInt(), preferredArgb = white))
        assertEquals(white, Theme.resolveContrastForeground(0xFF00B96B.toInt(), preferredArgb = white))
    }

    @Test
    fun reorderAndSelectButtons_doNotHardcodeWhiteOnPrimaryBackground() {
        val profileListLayout = sourceFile("src/main/res/layout/layout_profile_list.xml").readText()
        val btnStart = profileListLayout.indexOf("android:id=\"@+id/btn_save_reorder\"")
        assertTrue("btn_save_reorder must exist in layout_profile_list.xml", btnStart >= 0)
        val btnEnd = profileListLayout.indexOf("/>", btnStart)
        assertTrue("btn_save_reorder block must terminate cleanly", btnEnd > btnStart)
        val btnBlock = profileListLayout.substring(btnStart, btnEnd)
        assertTrue(
            "btn_save_reorder must bind textColor to ?attr/colorOnPrimary",
            btnBlock.contains("android:textColor=\"?attr/colorOnPrimary\""),
        )
        assertTrue(
            "btn_save_reorder must bind iconTint to ?attr/colorOnPrimary",
            btnBlock.contains("app:iconTint=\"?attr/colorOnPrimary\""),
        )
        assertFalse(
            "btn_save_reorder must not hardcode white foreground colors",
            btnBlock.contains("@android:color/white") || btnBlock.contains("@color/white"),
        )

        val themesXml = sourceFile("src/main/res/values/themes.xml").readText()
        for (styleName in listOf(
            "Theme.SagerNet.Amber",
            "Theme.SagerNet.Dialog.Amber",
            "Theme.SagerNet.Cyan",
            "Theme.SagerNet.Dialog.Cyan",
            "Theme.SagerNet.Grey",
            "Theme.SagerNet.Dialog.Grey",
            "Theme.SagerNet.LightBlue",
            "Theme.SagerNet.Dialog.LightBlue",
            "Theme.SagerNet.LightGreen",
            "Theme.SagerNet.Dialog.LightGreen",
            "Theme.SagerNet.Lime",
            "Theme.SagerNet.Dialog.Lime",
            "Theme.SagerNet.Orange",
            "Theme.SagerNet.Dialog.Orange",
            "Theme.SagerNet.Yellow",
            "Theme.SagerNet.Dialog.Yellow",
        )) {
            val styleStart = themesXml.indexOf("<style name=\"$styleName\"")
            assertTrue("$styleName must exist in themes.xml", styleStart >= 0)
            val styleEnd = themesXml.indexOf("</style>", styleStart)
            assertTrue("$styleName must close cleanly", styleEnd > styleStart)
            val styleBlock = themesXml.substring(styleStart, styleEnd)
            val expectedOnPrimary = if (styleName.endsWith(".Grey")) {
                "@color/color_grey_theme_on_primary"
            } else {
                "@color/black"
            }
            assertTrue(
                "$styleName must use a readable colorOnPrimary",
                styleBlock.contains("<item name=\"colorOnPrimary\">$expectedOnPrimary</item>"),
            )
            assertTrue(
                "$styleName must use a readable colorOnPrimarySurface",
                styleBlock.contains("<item name=\"colorOnPrimarySurface\">$expectedOnPrimary</item>") ||
                    styleName.contains("Yellow"),
            )
        }

        for (filePath in listOf(
            "src/main/java/io/nekohasekai/sagernet/ui/ToolboxSpeedTestActivity.kt",
            "src/main/java/io/nekohasekai/sagernet/ui/LocalPingActivity.kt",
            "src/main/java/io/nekohasekai/sagernet/ui/TracerouteActivity.kt",
            "src/main/java/io/nekohasekai/sagernet/ui/StunActivity.kt",
            "src/main/java/io/nekohasekai/sagernet/ui/IperfActivity.kt",
        )) {
            val src = sourceFile(filePath).readText()
            assertTrue(
                "$filePath must style its primary action button via ToolboxUiHelper.styleActionButton",
                src.contains("ToolboxUiHelper.styleActionButton"),
            )
        }

        val configSrc = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
        assertTrue(
            "ConfigurationFragment must apply contrast colors to btn_save_reorder",
            configSrc.contains("applySaveReorderButtonColors"),
        )
        assertTrue(
            "ConfigurationFragment must resolve onPrimary contrast color dynamically",
            configSrc.contains("Theme.resolveOnPrimaryColor"),
        )
        assertFalse(
            "ConfigurationFragment must not hardcode Color.WHITE on filled primary select-all button",
            configSrc.contains("btnSelectAllVisibleText?.setTextColor(Color.WHITE)"),
        )
    }
}

