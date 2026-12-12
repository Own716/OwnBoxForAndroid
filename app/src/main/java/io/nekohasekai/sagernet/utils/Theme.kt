package io.nekohasekai.sagernet.utils

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlin.math.pow

object Theme {

    const val MONET = 0
    const val RED = 1
    const val PINK_SSR = 2
    const val PINK = 3
    const val PURPLE = 4
    const val DEEP_PURPLE = 5
    const val INDIGO = 6
    const val BLUE = 7
    const val LIGHT_BLUE = 8
    const val CYAN = 9
    const val TEAL = 10
    const val GREEN = 11
    const val LIGHT_GREEN = 12
    const val LIME = 13
    const val YELLOW = 14
    const val AMBER = 15
    const val ORANGE = 16
    const val DEEP_ORANGE = 17
    const val BROWN = 18
    const val GREY = 19
    const val BLUE_GREY = 20
    const val BLACK = 21
    const val VERDANT_MINT = 22
    const val WHITE = 23
    const val LIGHT_GRAY = 24
    const val CUSTOM = 99

    private fun defaultTheme() = LIGHT_GRAY

    fun isValidTheme(themeId: Int): Boolean {
        return themeId in MONET..LIGHT_GRAY || themeId == CUSTOM
    }

    fun getClosestThemeForColor(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        val sat = hsv[1]
        val value = hsv[2]

        return when {
            sat < 0.18f && value >= 0.88f -> WHITE
            sat < 0.18f && value <= 0.25f -> BLACK
            else -> LIGHT_GRAY
        }
    }

    fun getSystemWallpaperColor(context: Context): Int? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val wallpaperManager = WallpaperManager.getInstance(context)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    val colors = wallpaperManager?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                    val primary = colors?.primaryColor?.toArgb()
                    if (primary != null && primary != 0) {
                        return primary
                    }
                }
                val sysAccent = context.getColor(android.R.color.system_accent1_600)
                if (sysAccent != 0) return sysAccent
            } catch (_: Throwable) {
            }
        }
        return null
    }

    fun apply(context: Context) {
        context.setTheme(getTheme(context))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (DataStore.appTheme == MONET || DataStore.useSystemTheme) &&
            !isWhiteTheme(context) && !isLightGrayTheme(context) && !isBlackTheme(context) &&
            context is android.app.Activity
        ) {
            com.google.android.material.color.DynamicColors.applyIfAvailable(context)
        }
    }

    fun applyDialog(context: Context) {
        context.setTheme(getDialogTheme(context))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (DataStore.appTheme == MONET || DataStore.useSystemTheme) &&
            !isWhiteTheme(context) && !isLightGrayTheme(context) && !isBlackTheme(context) &&
            context is android.app.Activity
        ) {
            com.google.android.material.color.DynamicColors.applyIfAvailable(context)
        }
    }

    fun getTheme(context: Context = app): Int {
        val effective = resolveEffectiveThemeId(DataStore.appTheme, usingNightMode(context))
        return getTheme(effective)
    }

    fun getDialogTheme(context: Context = app): Int {
        val effective = resolveEffectiveThemeId(DataStore.appTheme, usingNightMode(context))
        return getDialogTheme(effective)
    }

    fun getTheme(theme: Int): Int {
        return when (theme) {
            MONET -> R.style.Theme_SagerNet_Monet
            RED -> R.style.Theme_SagerNet_Red
            PINK_SSR -> R.style.Theme_SagerNet_Pink_SSR
            PINK -> R.style.Theme_SagerNet
            PURPLE -> R.style.Theme_SagerNet_Purple
            DEEP_PURPLE -> R.style.Theme_SagerNet_DeepPurple
            INDIGO -> R.style.Theme_SagerNet_Indigo
            BLUE -> R.style.Theme_SagerNet_Blue
            LIGHT_BLUE -> R.style.Theme_SagerNet_LightBlue
            CYAN -> R.style.Theme_SagerNet_Cyan
            TEAL -> R.style.Theme_SagerNet_Teal
            GREEN -> R.style.Theme_SagerNet_Green
            LIGHT_GREEN -> R.style.Theme_SagerNet_LightGreen
            LIME -> R.style.Theme_SagerNet_Lime
            YELLOW -> R.style.Theme_SagerNet_Yellow
            AMBER -> R.style.Theme_SagerNet_Amber
            ORANGE -> R.style.Theme_SagerNet_Orange
            DEEP_ORANGE -> R.style.Theme_SagerNet_DeepOrange
            BROWN -> R.style.Theme_SagerNet_Brown
            GREY -> R.style.Theme_SagerNet_Grey
            BLUE_GREY -> R.style.Theme_SagerNet_BlueGrey
            BLACK -> R.style.Theme_SagerNet_Black
            VERDANT_MINT -> R.style.Theme_SagerNet_VerdantMint
            WHITE -> R.style.Theme_SagerNet_White
            LIGHT_GRAY -> R.style.Theme_SagerNet_LightGray
            else -> R.style.Theme_SagerNet_LightGray
        }
    }

    fun getDialogTheme(theme: Int): Int {
        return when (theme) {
            MONET -> R.style.Theme_SagerNet_Dialog_Monet
            RED -> R.style.Theme_SagerNet_Dialog_Red
            PINK_SSR -> R.style.Theme_SagerNet_Dialog_Pink_SSR
            PINK -> R.style.Theme_SagerNet_Dialog
            PURPLE -> R.style.Theme_SagerNet_Dialog_Purple
            DEEP_PURPLE -> R.style.Theme_SagerNet_Dialog_DeepPurple
            INDIGO -> R.style.Theme_SagerNet_Dialog_Indigo
            BLUE -> R.style.Theme_SagerNet_Dialog_Blue
            LIGHT_BLUE -> R.style.Theme_SagerNet_Dialog_LightBlue
            CYAN -> R.style.Theme_SagerNet_Dialog_Cyan
            TEAL -> R.style.Theme_SagerNet_Dialog_Teal
            GREEN -> R.style.Theme_SagerNet_Dialog_Green
            LIGHT_GREEN -> R.style.Theme_SagerNet_Dialog_LightGreen
            LIME -> R.style.Theme_SagerNet_Dialog_Lime
            YELLOW -> R.style.Theme_SagerNet_Dialog_Yellow
            AMBER -> R.style.Theme_SagerNet_Amber
            ORANGE -> R.style.Theme_SagerNet_Dialog_Orange
            DEEP_ORANGE -> R.style.Theme_SagerNet_Dialog_DeepOrange
            BROWN -> R.style.Theme_SagerNet_Dialog_Brown
            GREY -> R.style.Theme_SagerNet_Dialog_Grey
            BLUE_GREY -> R.style.Theme_SagerNet_Dialog_BlueGrey
            BLACK -> R.style.Theme_SagerNet_Dialog_Black
            VERDANT_MINT -> R.style.Theme_SagerNet_Dialog_VerdantMint
            WHITE -> R.style.Theme_SagerNet_Dialog_White
            LIGHT_GRAY -> R.style.Theme_SagerNet_Dialog_LightGray
            else -> R.style.Theme_SagerNet_Dialog_LightGray
        }
    }

    fun isSystemNight(context: Context = app): Boolean {
        val sysUiMode = android.content.res.Resources.getSystem().configuration.uiMode
        if ((sysUiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_UNDEFINED) {
            return (sysUiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        val appUiMode = context.applicationContext?.resources?.configuration?.uiMode
            ?: context.resources?.configuration?.uiMode
        return appUiMode != null &&
            (appUiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun isPowerSaveMode(context: Context = app): Boolean {
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }

    internal fun resolveNightModeEnabled(
        nightTheme: Int,
        systemNight: Boolean,
        powerSaveMode: Boolean,
    ): Boolean = when (nightTheme) {
        0 -> systemNight
        1 -> true
        2 -> false
        else -> powerSaveMode
    }

    internal fun resolveEffectiveThemeId(appTheme: Int, nightActive: Boolean): Int = when {
        nightActive && appTheme in setOf(BLACK, WHITE, LIGHT_GRAY) -> BLACK
        !nightActive && appTheme == BLACK -> LIGHT_GRAY
        else -> appTheme
    }

    fun isWhiteTheme(context: Context = app): Boolean =
        resolveEffectiveThemeId(DataStore.appTheme, usingNightMode(context)) == WHITE

    fun isLightGrayTheme(context: Context = app): Boolean =
        resolveEffectiveThemeId(DataStore.appTheme, usingNightMode(context)) == LIGHT_GRAY

    fun isBlackTheme(context: Context = app): Boolean =
        resolveEffectiveThemeId(DataStore.appTheme, usingNightMode(context)) == BLACK

    fun getPrimaryColor(context: Context): Int {
        if (isBlackTheme(context)) {
            return Color.WHITE
        }
        if (isWhiteTheme(context)) {
            return Color.parseColor("#212121")
        }
        if (isLightGrayTheme(context)) {
            return Color.parseColor("#1F2937")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (DataStore.appTheme == MONET || DataStore.useSystemTheme)) {
            val wallpaperColor = getSystemWallpaperColor(context)
            if (wallpaperColor != null) {
                return wallpaperColor
            }
        }
        return context.getColorAttr(R.attr.colorPrimary)
    }

    var currentNightMode = -1
    fun getNightMode(): Int {
        if (currentNightMode == -1) {
            currentNightMode = DataStore.nightTheme
        }
        return getNightMode(currentNightMode)
    }

    fun getNightMode(mode: Int): Int {
        return when (mode) {
            0 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            1 -> AppCompatDelegate.MODE_NIGHT_YES
            2 -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_AUTO_BATTERY
        }
    }

    fun usingNightMode(context: Context = app): Boolean {
        return resolveNightModeEnabled(
            nightTheme = DataStore.nightTheme,
            systemNight = isSystemNight(context),
            powerSaveMode = isPowerSaveMode(context),
        )
    }

    fun applyNightTheme() {
        currentNightMode = DataStore.nightTheme
        AppCompatDelegate.setDefaultNightMode(getNightMode(DataStore.nightTheme))
    }

    private fun linearizeChannel(channelByte: Int): Double {
        val c = (channelByte and 0xFF) / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    internal fun relativeLuminance(argbColor: Int): Double {
        val r = linearizeChannel(argbColor ushr 16)
        val g = linearizeChannel(argbColor ushr 8)
        val b = linearizeChannel(argbColor)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    internal fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** Keeps a theme accent's hue while adjusting its tone for readable small labels. */
    fun resolveReadableThemeColor(
        context: Context,
        preferredArgb: Int,
        backgroundArgb: Int = context.getColorAttr(com.google.android.material.R.attr.colorSurface),
        minimumContrast: Double = 4.5,
    ): Int {
        val foreground = preferredArgb or (0xFF shl 24)
        val background = backgroundArgb or (0xFF shl 24)
        if (contrastRatio(foreground, background) >= minimumContrast) return foreground

        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(foreground, hsl)
        val darkBackground = contrastRatio(-1, background) > contrastRatio(0xFF000000.toInt(), background)
        var low = if (darkBackground) hsl[2] else 0f
        var high = if (darkBackground) 1f else hsl[2]

        repeat(24) {
            val tone = (low + high) / 2f
            val candidateHsl = hsl.copyOf().apply { this[2] = tone }
            val candidate = ColorUtils.HSLToColor(candidateHsl)
            val readable = contrastRatio(candidate, background) >= minimumContrast
            if (darkBackground) {
                if (readable) high = tone else low = tone
            } else {
                if (readable) low = tone else high = tone
            }
        }

        hsl[2] = if (darkBackground) high else low
        return ColorUtils.HSLToColor(hsl)
    }

    /**
     * Resolves a readable foreground color against [backgroundArgb].
     * Keeps [preferredArgb] when it is non-transparent and has contrast >= 2.1:1
     * (preserving saturated Material 500 primary themes like Blue/Pink/Green/VerdantMint),
     * while automatically flipping unreadable light-on-light pairs (White, Yellow, Lime,
     * Amber, bright Monet tones) to whichever of black or white provides higher contrast.
     */
    fun resolveContrastForeground(
        backgroundArgb: Int,
        preferredArgb: Int? = null,
    ): Int {
        val opaqueBg = backgroundArgb or (0xFF shl 24)
        if (preferredArgb != null && (preferredArgb ushr 24) != 0) {
            val opaquePreferred = preferredArgb or (0xFF shl 24)
            if (contrastRatio(opaquePreferred, opaqueBg) >= 2.1) {
                return opaquePreferred
            }
        }
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        return if (contrastRatio(black, opaqueBg) >= contrastRatio(white, opaqueBg)) black else white
    }

    fun resolveOnPrimaryColor(
        context: Context,
        backgroundArgb: Int = context.getColorAttr(R.attr.colorPrimary),
    ): Int {
        val preferred = context.getColorAttr(com.google.android.material.R.attr.colorOnPrimary)
        return resolveContrastForeground(
            backgroundArgb = backgroundArgb,
            preferredArgb = preferred.takeIf { (it ushr 24) != 0 },
        )
    }

}
