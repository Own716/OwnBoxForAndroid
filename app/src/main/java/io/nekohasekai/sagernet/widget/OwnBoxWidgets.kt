// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.text.format.Formatter
import android.view.View
import android.widget.RemoteViews
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.ActiveOutboundTracker
import io.nekohasekai.sagernet.bg.ServiceNotification
import io.nekohasekai.sagernet.bg.ServiceToggleActivity
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.ui.NodeSelectDialogActivity

object OwnBoxWidgetHelper {
    private val providers = listOf(
        OwnBoxWidget1x1::class.java, OwnBoxWidget2x2::class.java, OwnBoxWidget4x1::class.java,
        OwnBoxWidget4x2::class.java, OwnBoxWidgetProvider::class.java
    )
    private var lastSpeed: SpeedDisplayData? = null
    private var lastSpeedText: String? = null
    private var lastTotalText: String? = null
    private var lastProfileId: Long? = null
    private var lastNotification: ServiceNotification? = null
    @Volatile private var cachedShowDirectSpeed: Boolean = true
    @Volatile var hasSpeedWidgets = false
        private set

    internal fun shouldUpdateWidgetText(
        lastText: String?,
        lastExtra: String?,
        nextText: String,
        nextExtra: String?,
    ): Boolean = lastText != nextText || lastExtra != nextExtra

    internal fun refreshPreferences() {
        cachedShowDirectSpeed = DataStore.showDirectSpeed
    }

    fun hasWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        return providers.any { manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty() }
    }

    // Full state changes and partial speed updates must be applied in order.
    @Synchronized
    internal fun updateAllWidgets(context: Context, exit: WidgetExit? = null) {
        cachedShowDirectSpeed = DataStore.showDirectSpeed
        val manager = AppWidgetManager.getInstance(context)
        val ids = providers.associateWith { manager.getAppWidgetIds(ComponentName(context, it)) }
        hasSpeedWidgets = ids.getValue(OwnBoxWidget2x2::class.java).isNotEmpty() ||
            ids.getValue(OwnBoxWidget4x2::class.java).isNotEmpty()
        val service = DataStore.baseService?.data
        val profile = service?.proxy?.profile
        if (!hasSpeedWidgets || service?.state != BaseService.State.Connected ||
            lastProfileId != profile?.id || lastNotification !== service.notification
        ) {
            lastSpeed = null
            lastSpeedText = null
            lastTotalText = null
            lastNotification = null
            lastProfileId = null
        }
        val hasExitWidgets = hasSpeedWidgets || ids.getValue(OwnBoxWidget4x1::class.java).isNotEmpty()
        val address = WidgetExit.resolve(
            exit, profile?.id ?: 0L, ActiveOutboundTracker.activeLeafProfileId,
            hasExitWidgets && service?.state == BaseService.State.Connected && profile?.id == DataStore.selectedProxy,
            enabled = DataStore.showLandingIp, hide = false
        )
        if (ids.values.all { it.isEmpty() }) return
        val data = getCommonData(context, address)
        update1x1(context, manager, ids.getValue(OwnBoxWidget1x1::class.java), data)
        update2x2(context, manager, ids.getValue(OwnBoxWidget2x2::class.java), data)
        update4x1(context, manager, ids.getValue(OwnBoxWidget4x1::class.java), data)
        update4x2(context, manager, ids.getValue(OwnBoxWidget4x2::class.java), data)
        updateClassic(context, manager, ids.getValue(OwnBoxWidgetProvider::class.java), data)
    }

    @Synchronized
    fun updateSpeed(owner: ServiceNotification, profileId: Long, speed: SpeedDisplayData) {
        val service = DataStore.baseService?.data ?: return
        if (!hasSpeedWidgets || service.notification !== owner || service.proxy?.profile?.id != profileId ||
            service.state != BaseService.State.Connected || service.isSmartStopped
        ) return
        val context = SagerNet.application
        val nextSpeedText = speedText(context, speed)
        val nextTotalText = totalText(context, speed)
        val sameOwner = lastNotification === owner && lastProfileId == profileId
        lastSpeed = speed
        if (sameOwner && !shouldUpdateWidgetText(lastSpeedText, lastTotalText, nextSpeedText, nextTotalText)) return
        val manager = AppWidgetManager.getInstance(context)
        val updateSpeedOnly = !sameOwner || lastSpeedText != nextSpeedText
        val updateTotalOnly = !sameOwner || lastTotalText != nextTotalText
        val ids2x2 = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidget2x2::class.java))
        if (ids2x2.isNotEmpty() && updateSpeedOnly) {
            val views = RemoteViews(context.packageName, R.layout.widget_proxy_2x2)
            views.setTextViewText(R.id.widget_speed, nextSpeedText)
            manager.partiallyUpdateAppWidget(ids2x2, views)
        }
        val ids4x2 = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidget4x2::class.java))
        if (ids4x2.isNotEmpty() && (updateSpeedOnly || updateTotalOnly)) {
            val views = RemoteViews(context.packageName, R.layout.widget_proxy_4x2)
            if (updateSpeedOnly) views.setTextViewText(R.id.widget_speed, nextSpeedText)
            if (updateTotalOnly) views.setTextViewText(R.id.widget_traffic_total, nextTotalText)
            manager.partiallyUpdateAppWidget(ids4x2, views)
        }
        lastSpeedText = nextSpeedText
        lastTotalText = nextTotalText
        lastProfileId = profileId
        lastNotification = owner
    }

    private fun speedText(context: Context, stats: SpeedDisplayData): String {
        val direct = cachedShowDirectSpeed
        val tx = stats.txRateProxy + if (direct) stats.txRateDirect else 0L
        val rx = stats.rxRateProxy + if (direct) stats.rxRateDirect else 0L
        return "↑ ${Formatter.formatShortFileSize(context, tx)}/s  ↓ ${Formatter.formatShortFileSize(context, rx)}/s"
    }

    private fun totalText(context: Context, stats: SpeedDisplayData) =
        context.getString(R.string.widget_traffic_total, Formatter.formatFileSize(context, stats.txTotal + stats.rxTotal))

    private fun getPendingIntents(context: Context): Triple<PendingIntent, PendingIntent, PendingIntent> {
        val togglePending = ServiceToggleActivity.widgetPendingIntent(context)
        val switchIntent = Intent(context, NodeSelectDialogActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val switchPending = PendingIntent.getActivity(
            context, 1002, switchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val launchPending = PendingIntent.getActivity(
            context, 1000, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Triple(togglePending, switchPending, launchPending)
    }

    private fun getCommonData(context: Context, address: String): WidgetCommonData {
        val state = DataStore.liveServiceState
        val isConnected = state == BaseService.State.Connected
        val isConnecting = state == BaseService.State.Connecting
        val isSuspended = state == BaseService.State.Suspended

        val currentProfile = if (state.started) DataStore.baseService?.data?.proxy?.profile else null
        // The service keeps the profile it started with, while later latency tests write to Room.
        val profile = ProfileManager.getProfile(currentProfile?.id ?: DataStore.selectedProxy) ?: currentProfile
        val profileTitle = profile?.displayName() ?: context.getString(R.string.app_name)
        val profileType = profile?.displayType() ?: ""

        val statusText = when {
            isConnected -> context.getString(R.string.tile_connected)
            isConnecting -> context.getString(R.string.connecting)
            isSuspended -> context.getString(R.string.service_suspended_short)
            state == BaseService.State.Stopping -> context.getString(R.string.stopping)
            else -> context.getString(R.string.not_connected)
        }

        val planeIcon = if (isConnected) {
            R.drawable.ic_widget_plane_connected
        } else {
            R.drawable.ic_widget_plane_disconnected
        }

        val dotIcon = when {
            isConnected -> R.drawable.widget_dot_connected
            isConnecting || isSuspended -> R.drawable.widget_dot_pending
            else -> R.drawable.widget_dot_inactive
        }
        val latencyText = if (!isConnecting && profile?.status == 1 && profile.ping > 0) {
            "${profile.ping} ms"
        } else {
            ""
        }
        val speed = lastSpeed.takeIf { isConnected } ?: SpeedDisplayData()

        return WidgetCommonData(
            title = profileTitle,
            address = if (isConnected) address else "",
            type = profileType,
            statusText = statusText,
            planeIcon = planeIcon,
            dotIcon = dotIcon,
            latencyText = latencyText,
            speedText = speedText(context, speed),
            trafficTotalText = totalText(context, speed),
            isConnected = isConnected,
            isConnecting = isConnecting,
        )
    }

    data class WidgetCommonData(
        val title: String,
        val address: String,
        val type: String,
        val statusText: String,
        val planeIcon: Int,
        val dotIcon: Int,
        val latencyText: String,
        val speedText: String,
        val trafficTotalText: String,
        val isConnected: Boolean,
        val isConnecting: Boolean,
    )

    private fun update1x1(context: Context, manager: AppWidgetManager, ids: IntArray, data: WidgetCommonData) {
        try {
            if (ids.isEmpty()) return
            val (togglePending, _, _) = getPendingIntents(context)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_1x1).apply {
                    setImageViewResource(R.id.widget_icon, data.planeIcon)
                    setImageViewResource(R.id.widget_status_dot, data.dotIcon)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePending)
                }
                manager.updateAppWidget(id, views)
            }
        } catch (e: Throwable) {
            Logs.w("Failed to update 1x1 widget: ${e.message}")
        }
    }

    private fun RemoteViews.bindAddress(value: String) {
        // Always replace the previous value, including on privacy changes or disconnect.
        setTextViewText(R.id.widget_address, value)
        setViewVisibility(R.id.widget_address, if (value.isEmpty()) View.GONE else View.VISIBLE)
    }

    private fun update2x2(context: Context, manager: AppWidgetManager, ids: IntArray, data: WidgetCommonData) {
        try {
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)

            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val config = context.resources.configuration
                val portrait = config.orientation != Configuration.ORIENTATION_LANDSCAPE
                val height = options.getInt(
                    if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
                    else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130
                )
                val width = options.getInt(
                    if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
                    else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 130
                )
                // Reserve the header, padding and 48dp action row before fitting three text lines.
                val available = height >= 82 + 40 * config.fontScale && width >= 115 * config.fontScale
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_2x2).apply {
                    bindAddress(if (available) data.address else "")
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setTextViewText(R.id.widget_latency, data.latencyText)
                    setViewVisibility(R.id.widget_latency, if (data.latencyText.isEmpty()) View.GONE else View.VISIBLE)
                    setTextViewText(R.id.widget_speed, data.speedText)
                    setTextViewText(R.id.widget_switch_text, context.getString(R.string.switch_node_short))
                    setImageViewResource(R.id.widget_toggle_btn, data.planeIcon)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePending)
                    setOnClickPendingIntent(R.id.widget_switch_btn, switchPending)
                    setOnClickPendingIntent(R.id.widget_info_area, launchPending)
                    setOnClickPendingIntent(R.id.widget_header_area, launchPending)
                }
                manager.updateAppWidget(id, views)
            }
        } catch (e: Throwable) {
            Logs.w("Failed to update 2x2 widget: ${e.message}")
        }
    }

    private fun update4x1(context: Context, manager: AppWidgetManager, ids: IntArray, data: WidgetCommonData) {
        try {
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_4x1).apply {
                    bindAddress(data.address)
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setImageViewResource(R.id.widget_status_dot, data.dotIcon)
                    setImageViewResource(R.id.widget_toggle_btn, data.planeIcon)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePending)
                    setOnClickPendingIntent(R.id.widget_switch_btn, switchPending)
                    setOnClickPendingIntent(R.id.widget_info_area, launchPending)
                    setOnClickPendingIntent(R.id.widget_icon, launchPending)
                }
                manager.updateAppWidget(id, views)
            }
        } catch (e: Throwable) {
            Logs.w("Failed to update 4x1 widget: ${e.message}")
        }
    }

    private fun update4x2(context: Context, manager: AppWidgetManager, ids: IntArray, data: WidgetCommonData) {
        try {
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)

            val (statusBg, statusTextColor) = when {
                data.isConnected -> Pair(R.drawable.bg_chip_status_connected, Color.parseColor("#34D399"))
                data.isConnecting -> Pair(R.drawable.bg_chip_status_connecting, Color.parseColor("#FBBF24"))
                else -> Pair(R.drawable.bg_chip_status_disconnected, Color.parseColor("#94A3B8"))
            }

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_4x2).apply {
                    bindAddress(data.address)
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setInt(R.id.widget_status, "setBackgroundResource", statusBg)
                    setTextColor(R.id.widget_status, statusTextColor)

                    setTextViewText(R.id.widget_type, data.type)
                    setViewVisibility(R.id.widget_type, if (data.type.isNotEmpty()) View.VISIBLE else View.GONE)

                    setTextViewText(R.id.widget_latency, data.latencyText)
                    setViewVisibility(R.id.widget_latency, if (data.latencyText.isEmpty()) View.GONE else View.VISIBLE)
                    setTextViewText(R.id.widget_speed, data.speedText)
                    setTextViewText(R.id.widget_traffic_total, data.trafficTotalText)
                    setImageViewResource(R.id.widget_toggle_btn, data.planeIcon)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePending)
                    setOnClickPendingIntent(R.id.widget_switch_btn, switchPending)
                    setOnClickPendingIntent(R.id.widget_info_area, launchPending)
                    setOnClickPendingIntent(R.id.widget_header_area, launchPending)
                }
                manager.updateAppWidget(id, views)
            }
        } catch (e: Throwable) {
            Logs.w("Failed to update 4x2 widget: ${e.message}")
        }
    }

    private fun updateClassic(context: Context, manager: AppWidgetManager, ids: IntArray, data: WidgetCommonData) {
        try {
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.layout_widget_ownbox).apply {
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setImageViewResource(R.id.widget_toggle_btn, data.planeIcon)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePending)
                    setOnClickPendingIntent(R.id.widget_switch_btn, switchPending)
                    setOnClickPendingIntent(R.id.widget_info_area, launchPending)
                    setOnClickPendingIntent(R.id.widget_icon, launchPending)
                }
                manager.updateAppWidget(id, views)
            }
        } catch (e: Throwable) {
            Logs.w("Failed to update classic widget: ${e.message}")
        }
    }
}

class OwnBoxWidget1x1 : OwnBoxWidgetProvider()
class OwnBoxWidget2x2 : OwnBoxWidgetProvider()
class OwnBoxWidget4x1 : OwnBoxWidgetProvider()
class OwnBoxWidget4x2 : OwnBoxWidgetProvider()
