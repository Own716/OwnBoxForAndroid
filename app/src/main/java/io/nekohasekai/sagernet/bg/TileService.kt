package io.nekohasekai.sagernet.bg

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.net.VpnService as AndroidVpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.service.quicksettings.Tile
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.AppIcon
import io.nekohasekai.sagernet.AppIconManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.ui.VpnRequestActivity
import io.nekohasekai.sagernet.utils.CustomIconManager
import android.service.quicksettings.TileService as BaseTileService

@RequiresApi(24)
class TileService : BaseTileService(), SagerConnection.Callback {
    private var listening = false

    private fun getTileIcon(): Icon {
        val customTileBitmap = if (CustomIconManager.isTileApplied(this)) {
            CustomIconManager.loadTileAlphaBitmap(this)
        } else null
        if (customTileBitmap != null) {
            return Icon.createWithBitmap(customTileBitmap)
        }
        val activeIcon = AppIcon.fromName(DataStore.selectedAppIcon) ?: AppIconManager.current(this)
        return Icon.createWithResource(this, activeIcon.tileIconRes)
    }

    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_TILE)
    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) = refreshTile()
    override fun onServiceConnected(service: ISagerNetService) = refreshTile()
    override fun cbSelectorUpdate(id: Long) = refreshTile()

    override fun onBinderDied() {
        connection.disconnect(this)
        if (listening) {
            refreshTile()
            connection.connect(this, this)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        refreshTile()
        connection.connect(this, this)
    }

    override fun onStopListening() {
        listening = false
        connection.disconnect(this)
        super.onStopListening()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(this::toggle) else toggle()
    }

    private fun refreshTile() {
        if (!listening) return
        val serviceState = DataStore.liveServiceState
        val profileName = DataStore.baseService?.data?.proxy?.profile?.displayName()
        qsTile?.apply {
            val currentIcon = getTileIcon()
            icon = currentIcon

            // 防御性空值与空白字符串过滤
            val validProfileName = profileName?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

            when (serviceState) {
                BaseService.State.Idle, BaseService.State.Stopped -> {
                    state = Tile.STATE_INACTIVE
                    label = getString(R.string.app_name)
                }
                BaseService.State.Connecting -> {
                    state = Tile.STATE_INACTIVE
                    label = getString(R.string.connecting)
                }

                BaseService.State.Connected -> {
                    state = Tile.STATE_ACTIVE
                    // Primary label = node name so single-line devices (ColorOS etc.) show the node.
                    // If profile name is unavailable, fall back to "已连接".
                    label = validProfileName ?: getString(R.string.tile_connected)
                }

                BaseService.State.Stopping -> {
                    state = Tile.STATE_INACTIVE
                    label = getString(R.string.stopping)
                }

                BaseService.State.Suspended -> {
                    state = Tile.STATE_INACTIVE
                    label = getString(R.string.service_suspended_short)
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                setSubtitle(when (serviceState) {
                    // Subtitle = connection status text (secondary row, shown on double-line devices)
                    BaseService.State.Connected -> getString(R.string.tile_connected)
                    BaseService.State.Connecting -> validProfileName
                    BaseService.State.Suspended -> validProfileName ?: getString(R.string.service_suspended)
                    BaseService.State.Stopping -> null
                    BaseService.State.Stopped, BaseService.State.Idle -> getString(R.string.not_connected)
                })
            }
            if (Build.VERSION.SDK_INT >= 30) {
                stateDescription = when (serviceState) {
                    BaseService.State.Connected -> getString(R.string.tile_connected)
                    BaseService.State.Idle, BaseService.State.Stopped -> getString(R.string.not_connected)
                    else -> label
                }
            }
            updateTile()
        }
    }

    @Suppress("DEPRECATION")
    private fun toggle() {
        if (!DataStore.collapseTilePanel) {
            ServiceToggleActivity.toggle(this) { intent ->
                // System consent and restricted background starts need a visible activity.
                if (Build.VERSION.SDK_INT >= 34) {
                    startActivityAndCollapse(PendingIntent.getActivity(
                        this, 1004, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    ))
                } else {
                    startActivityAndCollapse(intent)
                }
            }
        } else if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(ServiceToggleActivity.pendingIntent(this))
        } else {
            startActivityAndCollapse(ServiceToggleActivity.intentFor(this))
        }
    }
}

class ServiceToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (savedInstanceState == null) toggle(this, fromWidget = intent.action == WIDGET_TOGGLE)
        } finally {
            finish()
        }
    }

    companion object {
        private const val WIDGET_TOGGLE = "com.ownbox.app.widget.ACTION_TOGGLE"
        private var lastToggle = -500L

        fun intentFor(context: Context) = Intent(context, ServiceToggleActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        fun pendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 1001, intentFor(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Separate PendingIntent identity keeps Quick Settings feedback unchanged.
        fun widgetPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 1003, intentFor(context).setAction(WIDGET_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        @Suppress("DEPRECATION")
        private fun widgetFeedback(context: Context) {
            // Theme.NoDisplay has no attached view on which to perform haptic feedback.
            if (!DataStore.hapticFeedback || Settings.System.getInt(
                    context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1
                ) == 0
            ) return
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (!vibrator.hasVibrator()) return
            val touch = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            when {
                Build.VERSION.SDK_INT >= 33 -> vibrator.vibrate(
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK),
                    VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build()
                )
                Build.VERSION.SDK_INT >= 26 -> vibrator.vibrate(
                    VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE), touch
                )
                else -> vibrator.vibrate(18L, touch)
            }
        }

        // Both entry points run on the main thread of :bg, including legacy widget broadcasts.
        fun toggle(
            context: Context,
            fromWidget: Boolean = false,
            launchRequest: (Intent) -> Unit = { context.startActivity(it) },
        ) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastToggle < 500L) return
            lastToggle = now
            if (fromWidget) runCatching { widgetFeedback(context) }
            val state = DataStore.liveServiceState
            fun requestStart() = launchRequest(
                Intent(context, VpnRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            when {
                state == BaseService.State.Stopping -> SagerNet.stopService()
                state.started -> SagerNet.stopService()
                DataStore.serviceMode == Key.MODE_VPN && AndroidVpnService.prepare(context) != null -> {
                    if (state == BaseService.State.Suspended) SagerNet.stopService()
                    requestStart()
                }
                state == BaseService.State.Suspended -> SagerNet.smartResume()
                else -> try {
                    SagerNet.startService()
                } catch (e: IllegalStateException) {
                    // Some systems do not grant a tile a foreground-service start exemption.
                    // The activity retries only the requested start, never a second toggle.
                    if (context !is TileService) throw e
                    requestStart()
                }
            }
        }
    }
}
