package io.nekohasekai.sagernet.bg

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.AppIcon
import io.nekohasekai.sagernet.AppIconManager
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileOrder
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.IpRiskParser
import io.nekohasekai.sagernet.widget.OwnBoxWidgetHelper
import kotlinx.coroutines.channels.Channel
import io.nekohasekai.sagernet.ui.SwitchActivity
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * User can customize visibility of notification since Android 8.
 */
class ServiceNotification(
    private val service: BaseService.Interface,
    private val title: String,
    channel: String,
    visible: Boolean = false,
) : BroadcastReceiver() {

    private val liveUpdates = LiveUpdateNotification(service as Context)
    private val channelId = channel
    private val isVisible = visible

    companion object {
        const val notificationId = 1
        val flags =
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT

        const val ACTION_STOP = "stop"
        const val ACTION_PREVIOUS = "previous"
        const val ACTION_NEXT = "next"
        const val ACTION_SWITCH = "switch"
        const val ACTION_RESET = "reset"
        val DEFAULT_ACTIONS = listOf(ACTION_STOP, ACTION_NEXT, ACTION_SWITCH)
        private val ACTION_ORDER = listOf(ACTION_STOP, ACTION_PREVIOUS, ACTION_NEXT, ACTION_SWITCH, ACTION_RESET)

        fun notificationActions(): List<String> {
            val stored = DataStore.configurationStore.getStringSet(Key.NOTIFICATION_ACTIONS)
                ?: DataStore.notificationActions
            if (stored.isEmpty()) return DEFAULT_ACTIONS
            return ACTION_ORDER.filter { it in stored }.take(3)
        }

        fun genTitle(ent: ProxyEntity): String {
            val gn = if (DataStore.showGroupInNotification)
                runCatching { SagerDatabase.groupDao.getById(ent.groupId)?.displayName() }.getOrNull() else null
            val profileName = ent.displayName()
            return if (!gn.isNullOrBlank() && !profileName.startsWith("$gn · ")) {
                "$gn · $profileName"
            } else {
                profileName
            }
        }

        internal fun shouldNotifyStandard(
            last: StandardNotificationRender?,
            next: StandardNotificationRender,
            elapsedMs: Long,
            refreshIntervalMs: Long = 30_000L,
        ): Boolean = last == null || last != next || elapsedMs >= refreshIntervalMs

        internal fun shouldNotifyLive(
            last: LiveNotificationRender?,
            next: LiveNotificationRender,
        ): Boolean = last == null || last != next
    }

    internal data class StandardNotificationRender(
        val title: String,
        val contentText: String,
        val subText: String,
        val showDirect: Boolean,
    )

    internal data class LiveNotificationRender(
        val title: String,
        val card: LiveUpdateCard,
        val showCapsule: Boolean,
        val focusAllowed: Boolean = false,
    )

    @Volatile var listenPostSpeed = true

    private val connectStartTime = System.currentTimeMillis()
    private var lastStats: SpeedDisplayData = SpeedDisplayData()
    @Volatile private var lastStandardRender: StandardNotificationRender? = null
    @Volatile private var lastLiveRender: LiveNotificationRender? = null
    private var lastStandardAt = 0L
    private data class ToolboxSpeed(val requestId: String, val direct: Boolean, val tx: Long, val rx: Long)
    private var toolboxSpeed: ToolboxSpeed? = null
    private var toolboxSpeedExpiry: Job? = null
    @Volatile
    private var currentTitle: String = title
    @Volatile
    private var currentEgressIp: String? = null
    @Volatile
    private var currentEgressCountry: String? = null
    @Volatile
    private var currentEgressCountryCode: String? = null
    @Volatile
    private var lastCollapsedText: String? = null
    @Volatile
    private var lastShowCapsule: Boolean? = null
    private val egressProbeGeneration = AtomicLong(0L)
    @Volatile
    private var egressProbeJob: Job? = null

    @Volatile private var cachedLiveUpdateEnabled = DataStore.liveUpdateEnabled
    @Volatile private var cachedLiveUpdateShowCapsule = DataStore.liveUpdateShowCapsule
    @Volatile private var cachedShowDirectSpeed = DataStore.showDirectSpeed
    @Volatile private var cachedSelectedAppIcon = DataStore.selectedAppIcon
    @Volatile private var cachedLiveTemplates = LiveUpdateFormatter.getTemplates()
    @Volatile private var cachedSpeedInterval = DataStore.speedInterval
    @Volatile private var cachedLandingIpAuto = DataStore.landingIpMode.automatic

    private fun reloadPreferences() {
        cachedLiveUpdateEnabled = DataStore.liveUpdateEnabled
        cachedLiveUpdateShowCapsule = DataStore.liveUpdateShowCapsule
        cachedShowDirectSpeed = DataStore.showDirectSpeed
        cachedSelectedAppIcon = DataStore.selectedAppIcon
        cachedLiveTemplates = LiveUpdateFormatter.getTemplates()
        cachedSpeedInterval = DataStore.speedInterval
        cachedLandingIpAuto = DataStore.landingIpMode.automatic
        OwnBoxWidgetHelper.refreshPreferences()
    }

    private fun resolveActiveAppIcon(ctx: Context): AppIcon =
        AppIcon.fromName(cachedSelectedAppIcon) ?: AppIconManager.current(ctx)

    private fun resolveLiveUpdateDarkMode(ctx: Context): Boolean {
        return when (resolveActiveAppIcon(ctx)) {
            AppIcon.LIGHT_MODE, AppIcon.CAT_LIGHT -> false
            AppIcon.DARK_MODE, AppIcon.CAT_DARK, AppIcon.PHANTOM_CAT, AppIcon.TEXT -> true
            else -> {
                val uiMode = runCatching { Resources.getSystem().configuration.uiMode }
                    .getOrDefault(ctx.resources.configuration.uiMode)
                (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun resolveLiveUpdateIconRes(ctx: Context): Int {
        val active = resolveActiveAppIcon(ctx)
        return if (active == AppIcon.NEKOBOX_PLUS) {
            if (resolveLiveUpdateDarkMode(ctx)) R.drawable.ic_live_update_dark else R.drawable.ic_live_update_light
        } else {
            active.islandIconRes
        }
    }

    private fun resolveNotificationAccentColor(ctx: Context): Int {
        val active = resolveActiveAppIcon(ctx)
        return if (active == AppIcon.NEKOBOX_PLUS) {
            if (resolveLiveUpdateDarkMode(ctx)) Color.parseColor("#3B82F6") else Color.parseColor("#2563EB")
        } else {
            active.accentColor
        }
    }

    private fun resolveSmallIconRes(ctx: Context): Int {
        val active = resolveActiveAppIcon(ctx)
        return active.tileIconRes
    }

    private fun applyNotificationBranding(target: NotificationCompat.Builder) {
        val ctx = service as Context
        target.setSmallIcon(resolveSmallIconRes(ctx))
        target.setColor(resolveNotificationAccentColor(ctx))
        target.setLargeIcon(null as Bitmap?)
    }

    suspend fun postStateUpdate(state: BaseService.State) {
        if (state == BaseService.State.Suspended || service.data.isSmartStopped) return
        if (cachedLiveUpdateEnabled) {
            postNotificationSpeedUpdate(lastStats)
            if (state == BaseService.State.Connected) {
                probeEgress()
            }
        }
    }

    suspend fun postSuspendedState(matchedDetail: String) {
        listenPostSpeed = false
        val ctx = service as Context
        val content = if (matchedDetail.isNotBlank()) {
            ctx.getString(R.string.service_suspended_detail, matchedDetail)
        } else {
            ctx.getString(R.string.service_suspended)
        }
        useBuilder {
            it.setContentTitle(ctx.getString(R.string.app_name))
            it.setContentText(content)
            it.setSubText(null)
            it.setStyle(null)
            it.priority = NotificationCompat.PRIORITY_LOW
            it.clearActions()
            it.addAction(
                broadcastAction(
                    R.drawable.ic_notification_next,
                    ctx.getText(R.string.smart_auto_stop_resume),
                    Action.SMART_RESUME,
                    6,
                )
            )
            it.addAction(
                broadcastAction(
                    R.drawable.ic_notification_stop,
                    ctx.getText(R.string.stop),
                    Action.CLOSE,
                    1,
                )
            )
            liveUpdates.clear(it)
        }
        update()
    }

    private fun buildLiveUpdateInfo(stats: SpeedDisplayData): LiveUpdateFormatter.LiveUpdateInfo {
        val profileId = service.data.proxy?.profile?.id ?: DataStore.selectedProxy
        val profile = service.data.proxy?.profile ?: SagerDatabase.proxyDao.getById(profileId)
        return LiveUpdateFormatter.buildInfo(
            service as Context,
            profile,
            withToolboxSpeed(stats),
            connectStartTime,
            currentEgressIp,
            currentEgressCountry,
            currentEgressCountryCode,
        )
    }

    private fun applyFormattedLiveUpdate(
        target: NotificationCompat.Builder,
        card: LiveUpdateCard,
        showCapsule: Boolean,
    ) {
        applyNotificationBranding(target)
        liveUpdates.apply(target, card, showCapsule)
        lastCollapsedText = card.collapsed
        lastShowCapsule = showCapsule
    }

    private fun formatStandardSpeedContent(stats: SpeedDisplayData, direct: Boolean): StandardNotificationRender {
        val ctx = service as Context
        val subText = ctx.getString(
            R.string.traffic,
            Formatter.formatFileSize(ctx, stats.txTotal),
            Formatter.formatFileSize(ctx, stats.rxTotal),
        )
        val contentText = if (direct) {
            ctx.getString(
                R.string.speed_detail, ctx.getString(
                    R.string.speed, Formatter.formatFileSize(ctx, stats.txRateProxy)
                ), ctx.getString(
                    R.string.speed, Formatter.formatFileSize(ctx, stats.rxRateProxy)
                ), ctx.getString(
                    R.string.speed,
                    Formatter.formatFileSize(ctx, stats.txRateDirect)
                ), ctx.getString(
                    R.string.speed,
                    Formatter.formatFileSize(ctx, stats.rxRateDirect)
                )
            )
        } else {
            ctx.getString(
                R.string.traffic, ctx.getString(
                    R.string.speed, Formatter.formatFileSize(ctx, stats.txRateProxy)
                ), ctx.getString(
                    R.string.speed, Formatter.formatFileSize(ctx, stats.rxRateProxy)
                )
            )
        }
        return StandardNotificationRender(
            title = currentTitle,
            contentText = contentText,
            subText = subText,
            showDirect = direct,
        )
    }

    private fun applyStandardSpeedContent(target: NotificationCompat.Builder, rendered: StandardNotificationRender) {
        if (rendered.showDirect) {
            target.setStyle(NotificationCompat.BigTextStyle().bigText(rendered.contentText))
        } else {
            target.setStyle(null)
        }
        target.setContentText(rendered.contentText)
        target.setSubText(rendered.subText)
    }

    // Toolbox dials do not pass through the router's counters. Add their rate for display only.
    private fun withToolboxSpeed(stats: SpeedDisplayData): SpeedDisplayData {
        val sample = toolboxSpeed ?: return stats
        if (cachedSpeedInterval <= 0) return stats
        return if (sample.direct) stats.copy(
            txRateDirect = stats.txRateDirect + sample.tx,
            rxRateDirect = stats.rxRateDirect + sample.rx,
        ) else stats.copy(
            txRateProxy = stats.txRateProxy + sample.tx,
            rxRateProxy = stats.rxRateProxy + sample.rx,
        )
    }

    internal suspend fun updateToolboxSpeed(requestId: String, direct: Boolean, txRate: Long, rxRate: Long) {
        buildLock.withLock {
            val interval = cachedSpeedInterval
            if (interval <= 0 || !canRenderToolboxSpeed()) return
            val sample = ToolboxSpeed(requestId, direct, txRate, rxRate)
            toolboxSpeed = sample
            toolboxSpeedExpiry?.cancel()
            // Restore ordinary rates even if the activity process disappears without clearing its sample.
            toolboxSpeedExpiry = runOnDefaultDispatcher {
                delay(maxOf(interval * 3L, 3000L))
                buildLock.withLock {
                    if (toolboxSpeed === sample) clearToolboxSpeedLocked()
                }
            }
            if (listenPostSpeed) renderSpeedLocked(lastStats)
        }
    }

    internal suspend fun clearToolboxSpeed(requestId: String) {
        buildLock.withLock {
            if (toolboxSpeed?.requestId == requestId) clearToolboxSpeedLocked()
        }
    }

    private fun clearToolboxSpeedLocked() {
        toolboxSpeed = null
        toolboxSpeedExpiry?.cancel()
        toolboxSpeedExpiry = null
        if (canRenderToolboxSpeed() && listenPostSpeed) renderSpeedLocked(lastStats)
    }

    private fun canRenderToolboxSpeed(): Boolean =
        service.data.notification === this && service.data.state == BaseService.State.Connected &&
            !service.data.isSmartStopped

    suspend fun postNotificationSpeedUpdate(stats: SpeedDisplayData) {
        if (service.data.state == BaseService.State.Suspended || service.data.isSmartStopped) return
        buildLock.withLock {
            lastStats = stats
            renderSpeedLocked(stats)
        }
    }

    // Coalesce bursts without dropping the final zero when a speed test ends.
    private val widgetSamples = Channel<Pair<Long, SpeedDisplayData>>(Channel.CONFLATED)
    private var widgetJob: Job? = null

    private fun renderSpeedLocked(stats: SpeedDisplayData) {
        if (OwnBoxWidgetHelper.hasSpeedWidgets && canRenderToolboxSpeed() && listenPostSpeed) {
            service.data.proxy?.profile?.id?.let { id ->
                if (widgetJob == null) widgetJob = runOnDefaultDispatcher {
                    for ((profileId, speed) in widgetSamples) {
                        runCatching { OwnBoxWidgetHelper.updateSpeed(this@ServiceNotification, profileId, speed) }
                        delay(1000L)
                    }
                }
                widgetSamples.trySend(id to withToolboxSpeed(stats).copy())
            }
        }
        if (cachedLiveUpdateEnabled) {
            val showCapsule = cachedLiveUpdateShowCapsule
            val info = buildLiveUpdateInfo(stats)
            val card = cachedLiveTemplates.render(info, currentTitle)
            val rendered = LiveNotificationRender(
                title = currentTitle,
                card = card,
                showCapsule = showCapsule,
                focusAllowed = liveUpdates.isFocusAllowed,
            )
            if (!shouldNotifyLive(lastLiveRender, rendered)) return
            val target = if (card.collapsed != lastCollapsedText || lastShowCapsule != showCapsule) {
                rebuildBuilderLocked(currentTitle)
            } else {
                builder
            }
            applyFormattedLiveUpdate(target, card, showCapsule)
            notifyLocked(builder, clearRenderCache = false)
            lastLiveRender = rendered
            lastStandardRender = null
        } else {
            if (lastShowCapsule != null) {
                liveUpdates.reset()
                lastShowCapsule = null
                lastCollapsedText = null
                rebuildBuilderLocked(currentTitle)
            }
            val display = withToolboxSpeed(stats)
            val now = android.os.SystemClock.elapsedRealtime()
            val direct = showDirectSpeed
            val rendered = formatStandardSpeedContent(display, direct)
            if (!shouldNotifyStandard(lastStandardRender, rendered, now - lastStandardAt)) return
            applyStandardSpeedContent(builder, rendered)
            notifyLocked(builder, clearRenderCache = false)
            lastStandardAt = now
            lastStandardRender = rendered
            lastLiveRender = null
        }
    }

    suspend fun postNotificationTitle(newTitle: String) {
        if (cachedLiveUpdateEnabled) {
            refresh(newTitle)
            return
        }
        currentTitle = newTitle
        buildLock.withLock {
            builder.setContentTitle(newTitle)
            notifyLocked(builder)
        }
    }

    suspend fun refresh(newTitle: String) {
        reloadPreferences()
        currentTitle = newTitle
        currentEgressIp = null
        currentEgressCountry = null
        currentEgressCountryCode = null
        lastCollapsedText = null
        lastShowCapsule = null
        lastLiveRender = null
        lastStandardRender = null
        egressProbeGeneration.incrementAndGet()
        LandingIpManager.clearCache()
        buildLock.withLock {
            val target = rebuildBuilderLocked(newTitle)
            if (cachedLiveUpdateEnabled) {
                val showCapsule = cachedLiveUpdateShowCapsule
                val info = buildLiveUpdateInfo(lastStats)
                val card = cachedLiveTemplates.render(info, newTitle)
                val rendered = LiveNotificationRender(
                    title = newTitle,
                    card = card,
                    showCapsule = showCapsule,
                    focusAllowed = liveUpdates.isFocusAllowed,
                )
                applyFormattedLiveUpdate(target, card, showCapsule)
                notifyLocked(target, clearRenderCache = false)
                lastLiveRender = rendered
            } else {
                liveUpdates.reset()
                target.setContentTitle(newTitle)
                target.setContentText(null)
                target.setSubText(null)
                target.setStyle(null)
                notifyLocked(target)
            }
        }
        if (cachedLiveUpdateEnabled) {
            probeEgress(forceRefresh = true, debounceMs = 350L, isAutoRefresh = true)
        }
    }

    suspend fun refreshLiveUpdate() {
        reloadPreferences()
        if (!cachedLandingIpAuto) {
            egressProbeGeneration.incrementAndGet()
            egressProbeJob?.cancel()
            currentEgressIp = null
            currentEgressCountry = null
            currentEgressCountryCode = null
            LandingIpManager.clearCache(resetBackoff = true)
        }
        lastCollapsedText = null
        lastShowCapsule = null
        lastLiveRender = null
        lastStandardRender = null
        buildLock.withLock {
            liveUpdates.reset()
            rebuildBuilderLocked(currentTitle)
        }
        postNotificationSpeedUpdate(lastStats)
    }

    suspend fun applyExternalEgressUpdate(
        ip: String?,
        country: String?,
        profileId: Long = -1L,
        countryCode: String? = null,
    ) {
        if (!cachedLandingIpAuto || !cachedLiveUpdateEnabled || service.data.state != BaseService.State.Connected) return
        if (profileId > 0L) {
            val activeProfile = service.data.proxy?.profile
                ?: runCatching { SagerDatabase.proxyDao.getById(DataStore.selectedProxy) }.getOrNull()
            val effectiveId = LiveUpdateFormatter.resolveEffectiveProfileId(activeProfile, DataStore.selectedProxy)
            val activeRawId = activeProfile?.id ?: -1L
            if (profileId != activeRawId && profileId != effectiveId && profileId != DataStore.selectedProxy) {
                return
            }
        }
        var changed = false
        val cleanIp = ip?.trim().orEmpty()
        if (cleanIp.isNotEmpty() && cleanIp != currentEgressIp) {
            currentEgressIp = cleanIp
            changed = true
        }
        val cleanCountry = country?.let { LiveUpdateFormatter.cleanCountryName(it) }.orEmpty()
        if (cleanCountry.isNotEmpty() && cleanCountry != currentEgressCountry) {
            currentEgressCountry = cleanCountry
            changed = true
        }
        val cleanCode = IpRiskParser.normalizeCountryCode(countryCode)
        if (cleanCode.isNotEmpty()) {
            val targetProfileId = if (profileId > 0L) profileId else {
                val activeProfile = service.data.proxy?.profile
                    ?: runCatching { SagerDatabase.proxyDao.getById(DataStore.selectedProxy) }.getOrNull()
                LiveUpdateFormatter.resolveEffectiveProfileId(activeProfile, DataStore.selectedProxy)
            }
            if (targetProfileId > 0L) {
                LandingIpManager.recordProfileCountry(targetProfileId, cleanCode)
            }
            if (cleanCode != currentEgressCountryCode) {
                currentEgressCountryCode = cleanCode
                changed = true
            }
        }
        if (changed) {
            postNotificationSpeedUpdate(lastStats)
        }
    }

    suspend fun postConnected() {
        reloadPreferences()
        updateActions()
        useBuilder { it.priority = NotificationCompat.PRIORITY_LOW }
        update()
        if (cachedLiveUpdateEnabled) {
            probeEgress(forceRefresh = false, debounceMs = 0L, isAutoRefresh = true)
        }
    }

    suspend fun postNotificationWakeLockStatus(acquired: Boolean) {
        updateActions()
        useBuilder {
            it.priority =
                if (acquired) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW
        }
        update()
    }

    private fun applyProbeResult(info: LandingIpInfo, generation: Long, effectiveProfileId: Long): Boolean {
        if (egressProbeGeneration.get() != generation || !DataStore.landingIpMode.automatic) return false
        val latestProfile = service.data.proxy?.profile
            ?: runCatching { SagerDatabase.proxyDao.getById(DataStore.selectedProxy) }.getOrNull()
        if (LiveUpdateFormatter.resolveEffectiveProfileId(latestProfile, DataStore.selectedProxy) != effectiveProfileId) {
            return false
        }
        var changed = false
        if (info.ip.isNotEmpty() && info.ip != currentEgressIp) {
            currentEgressIp = info.ip
            changed = true
        }
        val c = LiveUpdateFormatter.cleanCountryName(info.country)
        if (c.isNotEmpty() && c != currentEgressCountry) {
            currentEgressCountry = c
            changed = true
        }
        val cc = IpRiskParser.normalizeCountryCode(info.countryCode)
        if (cc.isNotEmpty() && cc != currentEgressCountryCode) {
            currentEgressCountryCode = cc
            changed = true
        }
        if (changed) {
            runOnDefaultDispatcher {
                if (egressProbeGeneration.get() == generation) {
                    postNotificationSpeedUpdate(lastStats)
                }
            }
        }
        return changed
    }

    private fun probeEgress(
        forceRefresh: Boolean = false,
        debounceMs: Long = 0L,
        isAutoRefresh: Boolean = true,
    ) {
        if (!DataStore.landingIpMode.automatic || !DataStore.liveUpdateEnabled || service.data.state == BaseService.State.Suspended || service.data.isSmartStopped) return
        val templates = LiveUpdateFormatter.getTemplates()
        if (!LiveUpdateFormatter.requiresEgressProbe(templates)) return
        val generation = egressProbeGeneration.incrementAndGet()
        egressProbeJob?.cancel()
        egressProbeJob = runOnDefaultDispatcher {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            if (egressProbeGeneration.get() != generation) return@runOnDefaultDispatcher
            val profile = service.data.proxy?.profile
                ?: runCatching { SagerDatabase.proxyDao.getById(DataStore.selectedProxy) }.getOrNull()
            val effectiveProfileId = LiveUpdateFormatter.resolveEffectiveProfileId(profile, DataStore.selectedProxy)
            if (effectiveProfileId <= 0L) return@runOnDefaultDispatcher

            val cached = if (forceRefresh) null else LandingIpManager.getCachedInfo(expectedProfileId = effectiveProfileId)
            if (cached != null && cached.ip.isNotEmpty()) {
                applyProbeResult(cached, generation, effectiveProfileId)
            } else if (service.data.state == BaseService.State.Connected) {
                val retrySchedule = listOf(
                    0L to isAutoRefresh,
                    2_000L to false,
                    (LandingIpManager.AUTO_FAILURE_BACKOFF_MS + 250L) to true,
                )
                for ((attempt, spec) in retrySchedule.withIndex()) {
                    val (waitMs, autoRefresh) = spec
                    if (attempt > 0) {
                        delay(waitMs)
                        if (egressProbeGeneration.get() != generation) return@runOnDefaultDispatcher
                        if (service.data.state != BaseService.State.Connected || service.data.isSmartStopped) return@runOnDefaultDispatcher
                        if (!currentEgressCountry.isNullOrEmpty()) return@runOnDefaultDispatcher
                    }
                    if (!DataStore.landingIpMode.automatic) return@runOnDefaultDispatcher
                    val result = LandingIpManager.queryLandingIp(
                        profileId = effectiveProfileId,
                        forceRefresh = forceRefresh && attempt == 0,
                        isAutoRefresh = autoRefresh,
                    ) { info ->
                        applyProbeResult(info, generation, effectiveProfileId)
                    }
                    if (result.isSuccess) {
                        applyProbeResult(result.getOrThrow(), generation, effectiveProfileId)
                        if (!currentEgressCountry.isNullOrEmpty()) return@runOnDefaultDispatcher
                    } else {
                        val failure = result.exceptionOrNull()
                        if (failure is CancellationException) throw failure
                        if (failure?.message == "Landing IP query superseded") return@runOnDefaultDispatcher
                        if (egressProbeGeneration.get() != generation) return@runOnDefaultDispatcher
                        if (service.data.state != BaseService.State.Connected || service.data.isSmartStopped) return@runOnDefaultDispatcher
                        if (!currentEgressCountry.isNullOrEmpty()) return@runOnDefaultDispatcher
                    }
                }
            }
        }
    }

    private val showDirectSpeed get() = cachedShowDirectSpeed

    private fun createBaseBuilder(baseTitle: String): NotificationCompat.Builder {
        return NotificationCompat.Builder(service as Context, channelId)
            .setWhen(0)
            .setTicker(service.getString(R.string.forward_success))
            .setContentTitle(baseTitle)
            .setOnlyAlertOnce(true)
            .setContentIntent(SagerNet.configureIntent(service))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(if (isVisible) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { applyNotificationBranding(this) }
    }

    private fun rebuildBuilderLocked(baseTitle: String): NotificationCompat.Builder {
        lastStandardRender = null
        lastLiveRender = null
        val fresh = createBaseBuilder(baseTitle)
        applyActionsLocked(fresh)
        builder = fresh
        return fresh
    }

    private var builder = createBaseBuilder(title)

    private val buildLock = Mutex()

    private suspend fun useBuilder(f: (NotificationCompat.Builder) -> Unit) {
        buildLock.withLock {
            f(builder)
        }
    }

    init {
        service as Context

        reloadPreferences()
        Theme.apply(app)
        Theme.apply(service)

        service.registerReceiver(this, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
        })

        runOnMainDispatcher {
            buildLock.withLock {
                applyActionsLocked(builder)
                if (cachedLiveUpdateEnabled) {
                    val showCapsule = cachedLiveUpdateShowCapsule
                    val info = buildLiveUpdateInfo(lastStats)
                    val card = cachedLiveTemplates.render(info, currentTitle)
                    applyFormattedLiveUpdate(builder, card, showCapsule)
                    lastLiveRender = LiveNotificationRender(
                        title = currentTitle,
                        card = card,
                        showCapsule = showCapsule,
                        focusAllowed = liveUpdates.isFocusAllowed,
                    )
                }
            }
            show()
        }
    }

    private suspend fun updateActions() {
        useBuilder {
            applyActionsLocked(it)
        }
    }

    private fun applyActionsLocked(target: NotificationCompat.Builder) {
        service as Context
        val actions = notificationActions()
        val compact = liveUpdates.xiaomi && cachedLiveUpdateEnabled && cachedLiveUpdateShowCapsule
        val profileId = service.data.proxy?.profile?.id ?: DataStore.selectedProxy
        val canCycle = (ACTION_NEXT in actions || ACTION_PREVIOUS in actions) && ProfileOrder.canCycle(profileId)

        target.clearActions()
        for (action in actions) when (action) {
            ACTION_STOP -> target.addAction(
                broadcastAction(R.drawable.ic_notification_stop, service.getText(R.string.stop), Action.CLOSE, 1)
            )

            ACTION_PREVIOUS -> if (canCycle) target.addAction(
                broadcastAction(
                    R.drawable.ic_notification_previous, service.getText(R.string.notification_previous),
                    Action.SWITCH_PREVIOUS, 2,
                )
            )

            ACTION_NEXT -> if (canCycle) target.addAction(
                broadcastAction(
                    R.drawable.ic_notification_next, service.getText(R.string.notification_next),
                    Action.SWITCH_NEXT, 3,
                )
            )

            ACTION_SWITCH -> target.addAction(
                NotificationCompat.Action.Builder(
                    R.drawable.ic_notification_switch,
                    service.getText(if (compact) R.string.action_switch else R.string.notification_switch),
                    PendingIntent.getActivity(
                        service, 4,
                        Intent(service, SwitchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        flags,
                    )
                ).setShowsUserInterface(true).build()
            )

            ACTION_RESET -> target.addAction(
                broadcastAction(
                    R.drawable.ic_notification_reset,
                    service.getText(if (compact) R.string.action_reset else R.string.reset_connections),
                    Action.RESET_UPSTREAM_CONNECTIONS, 5,
                )
            )
        }
    }

    private fun broadcastAction(icon: Int, title: CharSequence, action: String, requestCode: Int) =
        NotificationCompat.Action.Builder(
            icon, title, PendingIntent.getBroadcast(
                service as Context, requestCode, Intent(action).setPackage(service.packageName), flags
            )
        ).setShowsUserInterface(false).build()

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SCREEN_ON -> {
                lastStandardRender = null
                lastLiveRender = null
                listenPostSpeed = true
                // Signal after enabling delivery, even on two screen wakes within five seconds.
                if (service.data.state.started && !service.data.isSmartStopped) {
                    service.data.proxy?.looper?.triggerWakeup()
                }
                if (cachedLiveUpdateEnabled &&
                    LiveUpdateFormatter.requiresEgressProbe(cachedLiveTemplates) &&
                    (currentEgressIp.isNullOrEmpty() || currentEgressCountry.isNullOrEmpty())
                ) {
                    probeEgress()
                }
            }
            Intent.ACTION_SCREEN_OFF -> {
                listenPostSpeed = false
            }
            Intent.ACTION_CONFIGURATION_CHANGED -> {
                runOnMainDispatcher {
                    reloadPreferences()
                    Theme.apply(app)
                    Theme.apply(service as Context)
                    if (cachedLiveUpdateEnabled) {
                        refreshLiveUpdate()
                    } else {
                        updateActions()
                        useBuilder {
                            applyNotificationBranding(it)
                        }
                        update()
                    }
                }
            }
        }
    }

    private suspend fun show() =
        useBuilder {
            try {
                val notification = liveUpdates.build(it) { resolveLiveUpdateIconRes(service as Context) }
                if (Build.VERSION.SDK_INT >= 34) {
                    (service as Service).startForeground(
                        notificationId,
                        notification,
                        FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                    )
                } else {
                    (service as Service).startForeground(notificationId, notification)
                }
                liveUpdates.posted(notificationId, ::onFocusReady)
            } catch (e: Exception) {
                Toast.makeText(
                    SagerNet.application,
                    "startForeground: $e",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private fun onFocusReady() {
        runOnDefaultDispatcher {
            buildLock.withLock {
                if (cachedLiveUpdateEnabled && canRenderToolboxSpeed() && listenPostSpeed) {
                    renderSpeedLocked(lastStats)
                }
            }
        }
    }

    private fun notifyLocked(target: NotificationCompat.Builder, clearRenderCache: Boolean = true) {
        if (clearRenderCache) {
            lastStandardRender = null
            lastLiveRender = null
        }
        val notification = liveUpdates.build(target) { resolveLiveUpdateIconRes(service as Context) }
        NotificationManagerCompat.from(service as Service).notify(notificationId, notification)
        liveUpdates.posted(notificationId, ::onFocusReady)
    }

    private suspend fun update() = useBuilder { notifyLocked(it) }

    fun detachWithoutCancel() {
        liveUpdates.reset()
        listenPostSpeed = false
        egressProbeGeneration.incrementAndGet()
        egressProbeJob?.cancel()
        egressProbeJob = null
        try {
            (service as Context).unregisterReceiver(this)
        } catch (_: Throwable) {
        }
    }

    fun destroy() {
        liveUpdates.reset()
        widgetSamples.close()
        widgetJob?.cancel()
        listenPostSpeed = false
        egressProbeGeneration.incrementAndGet()
        egressProbeJob?.cancel()
        egressProbeJob = null
        val s = service as? Service
        if (s != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                s.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                s.stopForeground(true)
            }
            NotificationManagerCompat.from(s).cancel(notificationId)
        }
        SagerNet.notification.cancel(notificationId)
        try {
            (service as Context).unregisterReceiver(this)
        } catch (_: Throwable) {
        }
    }
}
