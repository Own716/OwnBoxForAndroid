package io.nekohasekai.sagernet.widget

import android.content.Context
import android.content.Intent
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager

// The home page and RemoteViews live in separate processes. Only the private receiver
// accepts these snapshots. They are never persisted or used to start a lookup.
internal data class WidgetExit(
    val profileId: Long,
    val outboundId: Long,
    val timestamp: Long,
    val flag: String,
    val address: String,
    val masked: String,
) {
    companion object {
        private val state = WidgetExitState()

        fun publish(context: Context, lookupId: Long, info: LandingIpInfo) {
            if (info.ip.isBlank() || !DataStore.showLandingIp || !DataStore.serviceState.connected) return
            val profile = DataStore.currentProfile
            val outbound = DataStore.activeLeafProfileId.takeIf { it > 0L } ?: profile
            if (profile <= 0L || (lookupId != profile && lookupId != outbound)) return
            if (!OwnBoxWidgetHelper.hasWidgets(context)) return
            val flag = info.countryFlag.ifBlank { LandingIpManager.countryCodeToFlagEmoji(info.countryCode) }
            context.sendBroadcast(
                Intent(context, OwnBoxWidgetActionReceiver::class.java)
                    .setAction(OwnBoxWidgetProvider.ACTION_REFRESH)
                    .putExtra("profile", profile)
                    .putExtra("outbound", outbound)
                    .putExtra("timestamp", info.queryTimestamp)
                    .putExtra("flag", flag)
                    .putExtra("address", info.ip)
                    .putExtra("masked", info.getMaskedIp())
            )
        }

        fun from(intent: Intent?): WidgetExit? {
            val address = intent?.getStringExtra("address") ?: return null
            return WidgetExit(
                intent.getLongExtra("profile", 0L), intent.getLongExtra("outbound", 0L),
                intent.getLongExtra("timestamp", 0L), intent.getStringExtra("flag").orEmpty(),
                address, intent.getStringExtra("masked").orEmpty()
            )
        }

        fun invalidate(context: Context) {
            if (state.clear(System.currentTimeMillis())) {
                runOnDefaultDispatcher { runCatching { OwnBoxWidgetProvider.updateWidgets(context) } }
            }
        }

        fun resolve(
            incoming: WidgetExit?, profile: Long, leaf: Long, connected: Boolean, enabled: Boolean, hide: Boolean
        ) = state.resolve(incoming, profile, leaf, connected, enabled, hide)
    }
}

internal class WidgetExitState {
    private var current: WidgetExit? = null
    private var invalidatedAt = 0L

    @Synchronized
    fun clear(now: Long): Boolean {
        val changed = current != null
        current = null
        invalidatedAt = now
        return changed
    }

    @Synchronized
    fun resolve(
        incoming: WidgetExit?, profile: Long, leaf: Long, connected: Boolean, enabled: Boolean, hide: Boolean
    ): String {
        if (!connected || !enabled || profile <= 0L) {
            current = null
            return ""
        }
        val outbound = leaf.takeIf { it > 0L } ?: profile
        fun WidgetExit.matches() = profileId == profile && outboundId == outbound && timestamp >= invalidatedAt
        val previous = current?.takeIf { it.matches() }
        val next = incoming?.takeIf { it.matches() && it.timestamp >= (previous?.timestamp ?: 0L) } ?: previous
        current = next
        if (next == null) return ""
        val ip = if (hide) next.masked else next.address
        return "${next.flag} $ip".trim()
    }
}
