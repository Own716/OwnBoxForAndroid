package io.nekohasekai.sagernet.utils

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.preference.PreferenceDataStore
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.database.DataStore
import kotlin.math.roundToInt

object UiScaleManager : OnPreferenceDataStoreChangeListener {
    private val scales = HashMap<String, Int>()
    private val store by lazy { DataStore.configurationStore.also { it.registerChangeListener(this) } }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        synchronized(scales) { scales.remove(key) }
    }

    // Layout callbacks may ask for the same scale many times per frame.
    private fun scale(key: String, min: Int = 70, max: Int = 130): Int = runCatching {
        synchronized(scales) { scales.getOrPut(key) { store.getInt(key, 100).coerceIn(min, max) } }
    }.getOrDefault(100)

    fun ignoreSystemFontScale(): Boolean = runCatching { DataStore.uiIgnoreSystemFontScale }.getOrDefault(false)
    fun globalScalePct() = scale(Key.UI_GLOBAL_SCALE, 75, 125)
    fun fontScalePct() = scale(Key.UI_FONT_SCALE, 75)
    fun toolbarTitleScalePct() = scale(Key.UI_TOOLBAR_TITLE_SCALE)
    fun toolbarIconScalePct() = scale(Key.UI_TOOLBAR_ICON_SCALE)
    fun tabBarScalePct() = scale(Key.UI_TAB_BAR_SCALE)
    fun drawerScalePct() = scale(Key.UI_DRAWER_SCALE)
    fun profileCardScalePct() = scale(Key.UI_PROFILE_CARD_SCALE)
    fun bottomBarScalePct() = scale(Key.UI_BOTTOM_BAR_SCALE)

    fun toolbarTitleFactor(): Float = toolbarTitleScalePct() / 100f
    fun toolbarIconFactor(): Float = toolbarIconScalePct() / 100f
    fun tabBarFactor(): Float = tabBarScalePct() / 100f
    fun drawerFactor(): Float = drawerScalePct() / 100f
    fun profileCardFactor(): Float = profileCardScalePct() / 100f
    fun bottomBarFactor(): Float = bottomBarScalePct() / 100f

    fun getSignature(): String {
        return buildString {
            append(ignoreSystemFontScale()).append(':')
            append(globalScalePct()).append(':')
            append(fontScalePct()).append(':')
            append(toolbarTitleScalePct()).append(':')
            append(toolbarIconScalePct()).append(':')
            append(tabBarScalePct()).append(':')
            append(drawerScalePct()).append(':')
            append(profileCardScalePct()).append(':')
            append(bottomBarScalePct())
        }
    }

    fun isDefault(): Boolean {
        return !ignoreSystemFontScale() &&
            globalScalePct() == 100 &&
            fontScalePct() == 100 &&
            toolbarTitleScalePct() == 100 &&
            toolbarIconScalePct() == 100 &&
            tabBarScalePct() == 100 &&
            drawerScalePct() == 100 &&
            profileCardScalePct() == 100 &&
            bottomBarScalePct() == 100
    }

    fun resetToDefaults() {
        DataStore.uiIgnoreSystemFontScale = false
        DataStore.uiGlobalScale = 100
        DataStore.uiFontScale = 100
        DataStore.uiToolbarTitleScale = 100
        DataStore.uiToolbarIconScale = 100
        DataStore.uiTabBarScale = 100
        DataStore.uiDrawerScale = 100
        DataStore.uiProfileCardScale = 100
        DataStore.uiBottomBarScale = 100
    }

    fun applyPreset(scalePct: Int) {
        val clamped = scalePct.coerceIn(75, 125)
        DataStore.uiGlobalScale = clamped
        DataStore.uiFontScale = clamped
        DataStore.uiToolbarTitleScale = 100
        DataStore.uiToolbarIconScale = 100
        DataStore.uiTabBarScale = 100
        DataStore.uiDrawerScale = 100
        DataStore.uiProfileCardScale = 100
        DataStore.uiBottomBarScale = 100
    }

    fun formatSummary(context: Context): String {
        if (isDefault()) {
            return context.getString(R.string.ui_scale_default)
        }
        val parts = mutableListOf<String>()
        parts.add(context.getString(R.string.ui_scale_global_value, globalScalePct()))
        parts.add(context.getString(R.string.ui_scale_font_value, fontScalePct()))
        if (ignoreSystemFontScale()) {
            parts.add(context.getString(R.string.ui_scale_ignore_system))
        }
        val customRegions = listOf(
            toolbarTitleScalePct(),
            toolbarIconScalePct(),
            tabBarScalePct(),
            drawerScalePct(),
            profileCardScalePct(),
            bottomBarScalePct()
        ).count { it != 100 }
        if (customRegions > 0) {
            parts.add(context.getString(R.string.ui_scale_custom_count, customRegions))
        }
        return parts.joinToString(" · ")
    }

    fun wrapContext(base: Context): Context {
        return try {
            val ignoreSysFont = ignoreSystemFontScale()
            val globalPct = globalScalePct()
            val fontPct = fontScalePct()
            if (!ignoreSysFont && globalPct == 100 && fontPct == 100) {
                return base
            }
            scaledContext(base, ignoreSysFont, globalPct, fontPct)
        } catch (_: Throwable) {
            base
        }
    }

    // A preview uses the same system baseline even when the activity was already scaled.
    internal fun scaledContext(
        base: Context,
        ignoreSysFont: Boolean,
        globalPct: Int,
        fontPct: Int,
    ): Context {
        val sysConfig = Resources.getSystem().configuration
        val sysMetrics = Resources.getSystem().displayMetrics
        val baseDensityDpi = sysConfig.densityDpi.takeIf { it > 0 }
            ?: sysMetrics.densityDpi.takeIf { it > 0 }
            ?: base.resources.displayMetrics.densityDpi
        val sysFontScale = sysConfig.fontScale.takeIf { it > 0f } ?: 1.0f
        val baseFontScale = if (ignoreSysFont) 1.0f else sysFontScale

        val uiFactor = globalPct / 100f
        val fontFactor = fontPct / 100f

        val newConfig = Configuration()
        newConfig.densityDpi = (baseDensityDpi * uiFactor).roundToInt().coerceIn(120, 960)
        newConfig.fontScale = (baseFontScale * fontFactor).coerceIn(0.5f, 2.0f)
        return base.createConfigurationContext(newConfig)
    }
}
