package io.nekohasekai.sagernet.bg

import android.graphics.drawable.Icon
import android.os.SystemClock
import android.service.quicksettings.Tile
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.AppIcon
import io.nekohasekai.sagernet.AppIconManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.utils.CustomIconManager
import android.service.quicksettings.TileService as BaseTileService

@RequiresApi(24)
class TileService : BaseTileService(), SagerConnection.Callback {
    private val defaultIcon by lazy { Icon.createWithResource(this, R.drawable.ic_throne_tile) }
    private var tapPending = false
    private var lastToggleElapsedMs = 0L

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
    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) =
        updateTile(state, profileName)

    override fun onServiceConnected(service: ISagerNetService) {
        val states = BaseService.State.values()
        val state = runCatching { states.getOrElse(service.state) { BaseService.State.Idle } }
            .getOrDefault(BaseService.State.Idle)
        val profileName = runCatching { service.profileName }.getOrNull()
        updateTile(state, profileName)
        if (tapPending) {
            tapPending = false
            onClick()
        }
    }

    override fun onBinderDied() {
        updateTile(BaseService.State.Idle, null)
        connection.disconnect(this)
        connection.connect(this, this)
    }

    override fun cbSelectorUpdate(id: Long) {
        val profile = SagerDatabase.proxyDao.getById(id) ?: return
        updateTile(BaseService.State.Connected, profile.displayName())
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile(DataStore.serviceState, null)
        connection.connect(this, this)
    }

    override fun onStopListening() {
        connection.disconnect(this)
        super.onStopListening()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun(this::toggle) else toggle()
    }

    private fun updateTile(serviceState: BaseService.State, profileName: String?) {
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
                    state = Tile.STATE_ACTIVE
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
                    else -> null
                })
            } else {
                // Pre-Q: no subtitle API; label already shows node name from Connected branch above
            }
            updateTile()
        }
    }

    private fun toggle() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastToggleElapsedMs < 500L) return
        lastToggleElapsedMs = now

        val service = connection.service
        if (service == null) {
            if (DataStore.serviceState.canStop) {
                SagerNet.stopService()
                updateTile(BaseService.State.Stopped, null)
            } else {
                SagerNet.startService()
            }
            return
        }

        val states = BaseService.State.values()
        val state = runCatching { states.getOrElse(service.state) { BaseService.State.Idle } }
            .getOrNull()
        if (state == null) {
            SagerNet.stopService()
            updateTile(BaseService.State.Idle, null)
            return
        }

        when {
            state == BaseService.State.Suspended -> SagerNet.smartResume()
            state == BaseService.State.Stopping -> SagerNet.stopService()
            state.canStop -> SagerNet.stopService()
            state == BaseService.State.Stopped || state == BaseService.State.Idle -> SagerNet.startService()
        }
    }
}
