// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.appcompat.content.res.AppCompatResources
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs

internal object AppIconStatePolicy {
    fun current(states: Map<AppIcon, Int>): AppIcon {
        return AppIcon.values().drop(1).firstOrNull {
            states[it] == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: AppIcon.NEKOBOX_PLUS
    }

    fun desired(selected: AppIcon): Map<AppIcon, Int> = AppIcon.values().associateWith {
        if (selected == AppIcon.NEKOBOX_PLUS) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        } else if (it == selected) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
    }

    fun selectionForDevice(selected: AppIcon, isTelevision: Boolean): AppIcon =
        if (isTelevision) AppIcon.NEKOBOX_PLUS else selected

    fun previewUiMode(appUiMode: Int, systemUiMode: Int): Int {
        return (appUiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (systemUiMode and Configuration.UI_MODE_NIGHT_MASK)
    }
}

object AppIconManager {
    const val MODE_FOLLOW_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2

    fun current(context: Context): AppIcon {
        return try {
            val packageManager = context.packageManager
            val states = AppIcon.values().associateWith {
                packageManager.getComponentEnabledSetting(it.componentName(context))
            }
            AppIconStatePolicy.current(states)
        } catch (e: Throwable) {
            Logs.w(e)
            AppIcon.NEKOBOX_PLUS
        }
    }

    fun init(context: Context) {
        if (DataStore.appIconResetVersion < 536) {
            DataStore.selectedAppIcon = AppIcon.NEKOBOX_PLUS.name
            DataStore.appIconMode = MODE_FOLLOW_SYSTEM
            DataStore.appIconResetVersion = 536
            set(context, AppIcon.NEKOBOX_PLUS)
        } else {
            applyIconMode(context, force = false)
        }
    }

    fun applyIconMode(context: Context, mode: Int = DataStore.appIconMode, force: Boolean = false) {
        try {
            val stored = AppIcon.fromName(DataStore.selectedAppIcon)
            val target = stored ?: when (mode) {
                MODE_LIGHT -> AppIcon.LIGHT_MODE
                MODE_DARK -> AppIcon.DARK_MODE
                else -> AppIcon.NEKOBOX_PLUS
            }
            val current = current(context)
            val isDefaultDisabled = target == AppIcon.NEKOBOX_PLUS &&
                context.packageManager.getComponentEnabledSetting(AppIcon.NEKOBOX_PLUS.componentName(context)) ==
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (force || stored == null || current != target || isDefaultDisabled) {
                set(context, target)
            }
        } catch (e: Throwable) {
            Logs.w(e)
        }
    }

    fun set(context: Context, selected: AppIcon) {
        try {
            val effectiveSelection = AppIconStatePolicy.selectionForDevice(
                selected,
                context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK ==
                    Configuration.UI_MODE_TYPE_TELEVISION,
            )
            DataStore.selectedAppIcon = effectiveSelection.name
            DataStore.appIconMode = when (effectiveSelection) {
                AppIcon.LIGHT_MODE -> MODE_LIGHT
                AppIcon.DARK_MODE -> MODE_DARK
                else -> MODE_FOLLOW_SYSTEM
            }

            val packageManager = context.packageManager
            val isDefaultDisabled = effectiveSelection == AppIcon.NEKOBOX_PLUS &&
                packageManager.getComponentEnabledSetting(AppIcon.NEKOBOX_PLUS.componentName(context)) ==
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (current(context) == effectiveSelection && !isDefaultDisabled) return

            val desiredStates = AppIconStatePolicy.desired(effectiveSelection)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.setComponentEnabledSettings(
                    desiredStates.map { (icon, state) ->
                        PackageManager.ComponentEnabledSetting(
                            icon.componentName(context),
                            state,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                )
            } else {
                packageManager.setComponentEnabledSetting(
                    effectiveSelection.componentName(context),
                    desiredStates[effectiveSelection] ?: PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
                desiredStates.forEach { (icon, state) ->
                    if (icon == effectiveSelection) return@forEach
                    packageManager.setComponentEnabledSetting(
                        icon.componentName(context),
                        state,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            }
            try {
                val refreshIntent = android.content.Intent(Action.REFRESH_NOTIFICATION).setPackage(context.packageName)
                context.sendBroadcast(refreshIntent)
            } catch (_: Throwable) {}
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    android.service.quicksettings.TileService.requestListeningState(
                        context,
                        ComponentName(context, io.nekohasekai.sagernet.bg.TileService::class.java)
                    )
                }
            } catch (_: Throwable) {}
        } catch (e: Throwable) {
            Logs.w(e)
        }
    }

    fun loadIcon(context: Context, icon: AppIcon): Drawable? {
        return try {
            val configuration = Configuration(context.resources.configuration).apply {
                uiMode = AppIconStatePolicy.previewUiMode(
                    uiMode,
                    Resources.getSystem().configuration.uiMode,
                )
            }
            val launcherContext = context.createConfigurationContext(configuration)
            AppCompatResources.getDrawable(launcherContext, icon.iconRes)
        } catch (e: Throwable) {
            Logs.w(e)
            null
        }
    }

    private fun AppIcon.componentName(context: Context) =
        ComponentName(context.packageName, aliasClassName)
}
