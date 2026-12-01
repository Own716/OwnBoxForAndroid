package io.nekohasekai.sagernet.widget

import android.app.ActivityManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.net.VpnService as AndroidVpnService
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.format.Formatter
import android.view.View
import android.widget.RemoteViews
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.ProxyService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.VpnService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.ui.NodeSelectDialogActivity
import io.nekohasekai.sagernet.ui.VpnRequestActivity

object OwnBoxWidgetHelper {
    const val ACTION_TOGGLE = "com.ownbox.app.widget.ACTION_TOGGLE"

    @Volatile
    private var lastToggleTime = 0L

    @Volatile
    var lastSpeedDisplayData: SpeedDisplayData? = null

    fun handleToggle(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastToggleTime < 800) {
            return
        }
        lastToggleTime = now

        val appContext = context.applicationContext
        val handler = Handler(Looper.getMainLooper())
        var completed = false
        var bound = false
        var timeoutRunnable: Runnable? = null

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (completed) {
                    runCatching { appContext.unbindService(this) }
                    return
                }
                completed = true
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                val binder = ISagerNetService.Stub.asInterface(service)
                val liveState = runCatching {
                    BaseService.State.values().getOrElse(binder.state) { resolveCrossProcessState(appContext) }
                }.getOrDefault(resolveCrossProcessState(appContext))
                DataStore.serviceState = liveState
                dispatchToggleForState(appContext, liveState)
                updateAllWidgets(appContext)
                runCatching { appContext.unbindService(this) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {}
        }

        timeoutRunnable = Runnable {
            if (!completed) {
                completed = true
                if (bound) {
                    runCatching { appContext.unbindService(connection) }
                }
                val fallbackState = resolveCrossProcessState(appContext)
                dispatchToggleForState(appContext, fallbackState)
                updateAllWidgets(appContext)
            }
        }
        handler.postDelayed(timeoutRunnable!!, 1500L)

        bound = runCatching {
            appContext.bindService(
                Intent(appContext, SagerConnection.serviceClass),
                connection,
                Context.BIND_AUTO_CREATE
            )
        }.getOrDefault(false)

        if (!bound && !completed) {
            completed = true
            timeoutRunnable?.let { handler.removeCallbacks(it) }
            dispatchToggleForState(appContext, resolveCrossProcessState(appContext))
            updateAllWidgets(appContext)
        }
    }

    private fun dispatchToggleForState(context: Context, state: BaseService.State) {
        when {
            state == BaseService.State.Suspended -> {
                if (DataStore.serviceMode == Key.MODE_VPN && AndroidVpnService.prepare(context) != null) {
                    SagerNet.stopService()
                    context.startActivity(
                        Intent(context, VpnRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } else {
                    SagerNet.smartResume()
                }
            }
            state.canStop -> SagerNet.stopService()
            else -> {
                if (DataStore.serviceMode == Key.MODE_VPN && AndroidVpnService.prepare(context) != null) {
                    context.startActivity(
                        Intent(context, VpnRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } else {
                    SagerNet.startService()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun isBgServiceForegroundRunning(context: Context): Boolean {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val targetNames = setOf(VpnService::class.java.name, ProxyService::class.java.name)
            am.getRunningServices(Int.MAX_VALUE).any { info ->
                info.service.className in targetNames && info.foreground
            }
        }.getOrDefault(false)
    }

    private fun resolveCrossProcessState(context: Context): BaseService.State {
        val current = DataStore.serviceState
        val fgRunning = isBgServiceForegroundRunning(context)
        return when {
            current == BaseService.State.Idle -> {
                if (fgRunning) {
                    BaseService.State.Connected
                } else {
                    BaseService.State.Stopped
                }
            }
            current.canStop && !fgRunning && current != BaseService.State.Connecting -> {
                BaseService.State.Stopped
            }
            else -> current
        }
    }

    fun updateAllWidgets(context: Context, speedData: SpeedDisplayData? = null) {
        if (speedData != null) {
            lastSpeedDisplayData = speedData
        }
        val appWidgetManager = AppWidgetManager.getInstance(context)

        update1x1(context, appWidgetManager)
        update2x2(context, appWidgetManager)
        update4x1(context, appWidgetManager)
        update4x2(context, appWidgetManager)
        updateClassic(context, appWidgetManager)
    }

    private fun getPendingIntents(context: Context): Triple<PendingIntent, PendingIntent, PendingIntent> {
        val toggleIntent = Intent(context, OwnBoxWidgetProvider::class.java).apply {
            action = ACTION_TOGGLE
        }
        val togglePending = PendingIntent.getBroadcast(
            context, 1001, toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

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

    private fun getCommonData(context: Context): WidgetCommonData {
        val state = resolveCrossProcessState(context)
        val isConnected = state == BaseService.State.Connected
        val isConnecting = state == BaseService.State.Connecting
        val isSuspended = state == BaseService.State.Suspended

        val currentProfile = ProfileManager.getProfile(DataStore.selectedProxy)
        val profileTitle = currentProfile?.displayName() ?: context.getString(R.string.app_name)
        val profileType = currentProfile?.displayType() ?: ""

        val statusText = when {
            isConnected -> context.getString(R.string.vpn_connected)
            isConnecting -> context.getString(R.string.connecting)
            isSuspended -> context.getString(R.string.service_suspended_short)
            state.canStop -> context.getString(R.string.stopping)
            else -> context.getString(R.string.not_connected)
        }

        val planeIcon = if (isConnected) {
            R.drawable.ic_widget_plane_connected
        } else {
            R.drawable.ic_widget_plane_disconnected
        }

        val dotColor = when {
            isConnected -> Color.parseColor("#10B981")
            isConnecting || isSuspended -> Color.parseColor("#F59E0B")
            else -> Color.parseColor("#94A3B8")
        }

        val latencyText = when {
            currentProfile == null -> "-- ms"
            currentProfile.status == 1 && currentProfile.ping > 0 -> "🟢 ${currentProfile.ping} ms"
            currentProfile.status == 3 || currentProfile.status < 0 -> "🔴 失败"
            currentProfile.status == 2 -> "⚠️ 插件缺失"
            else -> "-- ms"
        }

        val speed = lastSpeedDisplayData
        val speedText = if (isConnected && speed != null) {
            val txStr = Formatter.formatFileSize(context, speed.txRateProxy) + "/s"
            val rxStr = Formatter.formatFileSize(context, speed.rxRateProxy) + "/s"
            "↑ $txStr  ↓ $rxStr"
        } else {
            "↑ 0 B/s  ↓ 0 B/s"
        }

        val trafficTotalText = if (isConnected && speed != null && (speed.txTotal > 0 || speed.rxTotal > 0)) {
            "总计: " + Formatter.formatFileSize(context, speed.txTotal + speed.rxTotal)
        } else {
            "总流量: 0 B"
        }

        return WidgetCommonData(
            title = profileTitle,
            type = profileType,
            statusText = statusText,
            planeIcon = planeIcon,
            dotColor = dotColor,
            latencyText = latencyText,
            speedText = speedText,
            trafficTotalText = trafficTotalText,
            isConnected = isConnected,
            isConnecting = isConnecting,
        )
    }

    data class WidgetCommonData(
        val title: String,
        val type: String,
        val statusText: String,
        val planeIcon: Int,
        val dotColor: Int,
        val latencyText: String,
        val speedText: String,
        val trafficTotalText: String,
        val isConnected: Boolean,
        val isConnecting: Boolean,
    )

    private fun update1x1(context: Context, manager: AppWidgetManager) {
        try {
            val ids = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidget1x1::class.java))
            if (ids.isEmpty()) return
            val (togglePending, _, _) = getPendingIntents(context)
            val data = getCommonData(context)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_1x1).apply {
                    setImageViewResource(R.id.widget_icon, data.planeIcon)
                    setInt(R.id.widget_status_dot, "setColorFilter", data.dotColor)
                    setOnClickPendingIntent(R.id.widget_toggle_btn, togglePending)
                }
                manager.updateAppWidget(id, views)
            }
        } catch (e: Throwable) {
            Logs.w("Failed to update 1x1 widget: ${e.message}")
        }
    }

    private fun update2x2(context: Context, manager: AppWidgetManager) {
        try {
            val ids = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidget2x2::class.java))
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)
            val data = getCommonData(context)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_2x2).apply {
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setTextViewText(R.id.widget_latency, data.latencyText)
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

    private fun update4x1(context: Context, manager: AppWidgetManager) {
        try {
            val ids = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidget4x1::class.java))
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)
            val data = getCommonData(context)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_4x1).apply {
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setInt(R.id.widget_status_dot, "setColorFilter", data.dotColor)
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

    private fun update4x2(context: Context, manager: AppWidgetManager) {
        try {
            val ids = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidget4x2::class.java))
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)
            val data = getCommonData(context)

            val (statusBg, statusTextColor) = when {
                data.isConnected -> Pair(R.drawable.bg_chip_status_connected, Color.parseColor("#34D399"))
                data.isConnecting -> Pair(R.drawable.bg_chip_status_connecting, Color.parseColor("#FBBF24"))
                else -> Pair(R.drawable.bg_chip_status_disconnected, Color.parseColor("#94A3B8"))
            }

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_proxy_4x2).apply {
                    setImageViewResource(R.id.widget_icon, R.drawable.ic_widget_brand_logo)
                    setTextViewText(R.id.widget_title, data.title)
                    setTextViewText(R.id.widget_status, data.statusText)
                    setInt(R.id.widget_status, "setBackgroundResource", statusBg)
                    setTextColor(R.id.widget_status, statusTextColor)

                    setTextViewText(R.id.widget_type, data.type)
                    setViewVisibility(R.id.widget_type, if (data.type.isNotEmpty()) View.VISIBLE else View.GONE)

                    setTextViewText(R.id.widget_latency, data.latencyText)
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

    private fun updateClassic(context: Context, manager: AppWidgetManager) {
        try {
            val ids = manager.getAppWidgetIds(ComponentName(context, OwnBoxWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val (togglePending, switchPending, launchPending) = getPendingIntents(context)
            val data = getCommonData(context)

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

class OwnBoxWidget1x1 : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == OwnBoxWidgetHelper.ACTION_TOGGLE) {
            OwnBoxWidgetHelper.handleToggle(context)
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        OwnBoxWidgetHelper.updateAllWidgets(context)
    }
}

class OwnBoxWidget2x2 : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == OwnBoxWidgetHelper.ACTION_TOGGLE) {
            OwnBoxWidgetHelper.handleToggle(context)
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        OwnBoxWidgetHelper.updateAllWidgets(context)
    }
}

class OwnBoxWidget4x1 : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == OwnBoxWidgetHelper.ACTION_TOGGLE) {
            OwnBoxWidgetHelper.handleToggle(context)
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        OwnBoxWidgetHelper.updateAllWidgets(context)
    }
}

class OwnBoxWidget4x2 : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == OwnBoxWidgetHelper.ACTION_TOGGLE) {
            OwnBoxWidgetHelper.handleToggle(context)
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        OwnBoxWidgetHelper.updateAllWidgets(context)
    }
}
