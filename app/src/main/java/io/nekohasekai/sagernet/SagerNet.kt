package io.nekohasekai.sagernet

import android.annotation.SuppressLint
import android.app.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.StrictMode
import android.os.UserManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import go.Seq
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.isOss
import io.nekohasekai.sagernet.ktx.isPreview
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.ui.about.ContributorRepository
import io.nekohasekai.sagernet.utils.*
import kotlinx.coroutines.DEBUG_PROPERTY_NAME
import kotlinx.coroutines.DEBUG_PROPERTY_VALUE_ON
import kotlinx.coroutines.Job
import libcore.Libcore
import moe.matsuri.nb4a.NativeInterface
import moe.matsuri.nb4a.net.LocalResolverImpl
import moe.matsuri.nb4a.utils.JavaUtil
import moe.matsuri.nb4a.utils.cleanWebview
import java.io.File
import androidx.work.Configuration as WorkConfiguration

class SagerNet : Application(),
    WorkConfiguration.Provider {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)

        application = this
    }

    private val nativeInterface = NativeInterface()

    val externalAssets: File by lazy { getExternalFilesDir(null) ?: filesDir }
    val process: String = JavaUtil.getProcessName()
    private val isMainProcess = process == BuildConfig.APPLICATION_ID
    val isBgProcess = process.endsWith(":bg")
    internal var subscriptionStartup: Job? = null
        private set

    private val mainProcessNetworkKey = Any()
    private val mainNetworkToggleMutex = kotlinx.coroutines.sync.Mutex()
    private var startedActivityCount = 0
    @Volatile
    private var mainNetworkDesired = false
    private var mainNetworkStopJob: Job? = null

    private fun scheduleMainNetworkListener(active: Boolean) {
        if (active) {
            mainNetworkStopJob?.cancel()
            mainNetworkStopJob = null
            synchronized(this@SagerNet) {
                if (mainNetworkDesired) return
                mainNetworkDesired = true
            }
            runOnDefaultDispatcher {
                mainNetworkToggleMutex.lock()
                try {
                    if (mainNetworkDesired) {
                        DefaultNetworkListener.start(mainProcessNetworkKey) {
                            val prev = underlyingNetwork
                            underlyingNetwork = it
                            if (prev != it) {
                                runCatching { Libcore.resetUrlTestDNSCache() }
                            }
                        }
                    }
                } finally {
                    mainNetworkToggleMutex.unlock()
                }
            }
        } else {
            mainNetworkStopJob?.cancel()
            mainNetworkStopJob = runOnDefaultDispatcher {
                kotlinx.coroutines.delay(2_000L)
                mainNetworkToggleMutex.lock()
                try {
                    val shouldStop = synchronized(this@SagerNet) {
                        if (mainNetworkDesired && startedActivityCount == 0) {
                            mainNetworkDesired = false
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldStop) {
                        DefaultNetworkListener.stop(mainProcessNetworkKey)
                        underlyingNetwork = null
                        runCatching { Libcore.resetUrlTestDNSCache() }
                    }
                } finally {
                    mainNetworkToggleMutex.unlock()
                }
            }
        }
    }

    private fun registerMainNetworkLifecycle() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                synchronized(this@SagerNet) { startedActivityCount++ }
                scheduleMainNetworkListener(active = true)
            }
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                val count = synchronized(this@SagerNet) {
                    startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                    startedActivityCount
                }
                if (count == 0) {
                    scheduleMainNetworkListener(active = false)
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override fun onCreate() {
        super.onCreate()

        Thread.setDefaultUncaughtExceptionHandler(CrashHandler)

        if (isMainProcess || isBgProcess) {
            externalAssets.mkdirs()
            // 官方内核在 PlatformLogWriter != nil 时会为每个 box 强制创建 CacheFile，
            // 无显式 path 时共用工作目录（no_backup）下的 cache.db。主进程批量测速的
            // 并发 TestInstance 曾共享该文件导致 bbolt freelist 损坏（"page already freed"
            // panic 在异步 batch goroutine 中无法 recover → SIGABRT 闪退），且损坏文件
            // 能正常打开、提交时才崩，官方 Open 阶段的校验发现不了。
            // 现测试实例已从 Go 侧彻底不创建 cache（libcore NewTestSingBoxInstance），
            // 这里在进程启动、尚无 box 打开时清扫存量损坏文件及历史残留，实现老用户自愈。
            runCatching {
                File(noBackupFilesDir, "cache.db").delete()
                noBackupFilesDir.listFiles { file -> file.name.startsWith("urltest_") }
                    ?.forEach { it.delete() }
            }
            io.nekohasekai.sagernet.database.RestoreGuard.recoverIfNeeded()
            DataStore.migrateLandingIpMode()
            DataStore.initTilePanelPreference()
            Seq.setContext(this)
            // Write performance mode flag and adaptive Go memory limit so Go's InitCore
            // can apply device-appropriate GC/SoftMemoryLimit settings across Android 9..17+.
            runCatching {
                File(noBackupFilesDir, "perf_mode").apply {
                    if (DataStore.performancePriorityMode) writeText("1") else delete()
                }
                File(noBackupFilesDir, "mem_limit_mb").writeText(
                    computeBalancedGoMemoryLimitMb().toString()
                )
            }
            Libcore.initCore(
                process,
                cacheDir.absolutePath + "/",
                filesDir.absolutePath + "/",
                externalAssets.absolutePath + "/",
                DataStore.logBufSize,
                DataStore.logLevel > 0,
                nativeInterface, nativeInterface, LocalResolverImpl
            )

            if (isBgProcess) {
                // 常驻注册默认网络监听：预热 DefaultNetworkListener 的 network 缓存，
                // 使本进程 box 的接口监视器 Start 即同步拿到默认接口
                // （竞态背景见 NativeInterface.startDefaultInterfaceMonitor 批注）。
                runOnDefaultDispatcher {
                    DefaultNetworkListener.start(this@SagerNet) {
                        underlyingNetwork = it
                    }
                    updateNotificationChannels()
                }
            }

            // fix multi process issue in Android 9+
            JavaUtil.handleWebviewDir(this)

            runOnDefaultDispatcher {
                PackageCache.register()
                cleanWebview()
            }
        }

        if (isMainProcess) {
            if (!Theme.isValidTheme(DataStore.appTheme)) {
                DataStore.appTheme = Theme.LIGHT_GRAY
            }
            Theme.applyNightTheme()
            Theme.apply(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && DataStore.useSystemTheme) {
                com.google.android.material.color.DynamicColors.applyToActivitiesIfAvailable(this)
            }
            AppLocale.apply()
            AppIconManager.init(this)
            registerMainNetworkLifecycle()
            subscriptionStartup = runOnDefaultDispatcher {
                runCatching {
                    // Reconcile only a now-missing ID after interruption between
                    // the profile transaction and the independent selection store.
                    DataStore.clearRemovedSelection(DataStore.selectedProxy)
                    DataStore.migrateProfilesOnAppUpdate()
                }.onFailure { Logs.w(it) }

                updateNotificationChannels()
                runCatching {
                    SubscriptionUpdater.reconfigureUpdater()
                    // An opted-in launch covers due subscriptions too. Only the UI can start it.
                    if (!DataStore.updateSubscriptionsOnLaunch) {
                        SubscriptionUpdater.checkPendingUpdates(onlyIfConnected = false)
                    }
                }
            }
        }

        if (BuildConfig.DEBUG) {
            System.setProperty(DEBUG_PROPERTY_NAME, DEBUG_PROPERTY_VALUE_ON)
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build()
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateNotificationChannels()
    }

    override fun getWorkManagerConfiguration(): WorkConfiguration {
        return WorkConfiguration.Builder()
            .setDefaultProcessName(BuildConfig.APPLICATION_ID)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)

        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && isMainProcess) {
            cleanWebview()
            ContributorRepository.trimAvatarCache()
            io.nekohasekai.sagernet.ui.HomeWallpaper.trim()
            // The UI being hidden is not a memory pressure signal. Avoid
            // forcing two heaps to collect every time the user changes apps.
            if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            PackageCache.clearLabelCache()
        }
        // Keep the existing native trim policy for memory pressure.
        // In high-performance mode, still compact Go heap when backgrounded/pressured
        // (e.g. Android 17 MemoryLimiter:AnonSwap) so the OS does not kill the tunnel.
        if (!DataStore.performancePriorityMode || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            Libcore.forceGc()
        }
    }

    private fun computeBalancedGoMemoryLimitMb(): Int {
        val totalMemBytes = runCatching {
            val am = getSystemService<ActivityManager>() ?: return@runCatching 0L
            ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        }.getOrDefault(0L)
        if (totalMemBytes <= 0L) return 256
        val totalMiB = totalMemBytes / (1024L * 1024L)
        return when {
            totalMiB <= 4096L -> 192
            totalMiB <= 8192L -> 384
            else -> 512
        }
    }

    @SuppressLint("InlinedApi")
    companion object {

        lateinit var application: SagerNet

        fun isInitialized(): Boolean = ::application.isInitialized

        val isTv by lazy {
            uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        }

        val configureIntent: (Context) -> PendingIntent by lazy {
            {
                PendingIntent.getActivity(
                    it,
                    0,
                    Intent(
                        application, MainActivity::class.java
                    ).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
                )
            }
        }
        val activity by lazy { application.getSystemService<ActivityManager>()!! }
        val clipboard by lazy { application.getSystemService<ClipboardManager>()!! }
        val connectivity by lazy { application.getSystemService<ConnectivityManager>()!! }
        val notification by lazy { application.getSystemService<NotificationManager>()!! }
        val user by lazy { application.getSystemService<UserManager>()!! }
        val uiMode by lazy { application.getSystemService<UiModeManager>()!! }
        val power by lazy { application.getSystemService<PowerManager>()!! }

        fun getClipboardText(): String {
            return clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.text?.toString() ?: ""
        }

        fun trySetPrimaryClip(clip: String) = try {
            clipboard.setPrimaryClip(ClipData.newPlainText(null, clip))
            true
        } catch (e: RuntimeException) {
            Logs.w(e)
            false
        }

        fun updateNotificationChannels() {
            if (Build.VERSION.SDK_INT >= 26) @RequiresApi(26) {
                runCatching { notification.deleteNotificationChannel("service-vpn") }
                notification.createNotificationChannels(
                    listOf(
                        NotificationChannel(
                            "service-live-update",
                            application.getText(R.string.live_update_channel),
                            NotificationManager.IMPORTANCE_LOW
                        ),
                        NotificationChannel(
                            "service-vpn-v2",
                            application.getText(R.string.service_vpn),
                            NotificationManager.IMPORTANCE_LOW
                        ),
                        NotificationChannel(
                            "service-proxy",
                            application.getText(R.string.service_proxy),
                            NotificationManager.IMPORTANCE_LOW
                        ), NotificationChannel(
                            "service-subscription",
                            application.getText(R.string.service_subscription),
                            NotificationManager.IMPORTANCE_DEFAULT
                        ), NotificationChannel(
                            "connection-test",
                            application.getText(R.string.connection_test),
                            NotificationManager.IMPORTANCE_DEFAULT
                        )
                    )
                )
            }
        }

        fun startService() = ContextCompat.startForegroundService(
            application, Intent(application, SagerConnection.serviceClass)
        )

        fun reloadService() =
            application.sendBroadcast(Intent(Action.RELOAD).setPackage(application.packageName))

        fun switchProfileService(profileId: Long) =
            application.sendBroadcast(
                Intent(Action.SWITCH_PROFILE)
                    .setPackage(application.packageName)
                    .putExtra(Action.EXTRA_PROFILE_ID, profileId)
            )

        fun restartService() =
            application.sendBroadcast(Intent(Action.RESTART).setPackage(application.packageName))

        fun stopService() =
            application.sendBroadcast(Intent(Action.CLOSE).setPackage(application.packageName))

        fun smartResume() =
            application.sendBroadcast(Intent(Action.SMART_RESUME).setPackage(application.packageName))

        fun refreshSmartAutoStop() =
            application.sendBroadcast(Intent(Action.REFRESH_SMART_AUTO_STOP).setPackage(application.packageName))

        fun updatePerformancePriorityMode(enabled: Boolean) {
            DataStore.performancePriorityMode = enabled
            runCatching {
                val file = File(application.noBackupFilesDir, "perf_mode")
                if (enabled) file.writeText("1") else file.delete()
            }
            if (!enabled) {
                Libcore.forceGc()
                System.gc()
            }
            application.sendBroadcast(
                Intent(Action.SWITCH_PERFORMANCE_MODE).setPackage(application.packageName)
            )
        }

        fun updateTrafficHistoryEnabled(enabled: Boolean) {
            DataStore.trafficHistoryEnabled = enabled
            application.sendBroadcast(
                Intent(Action.SWITCH_TRAFFIC_HISTORY)
                    .setPackage(application.packageName)
                    .putExtra(Action.EXTRA_ENABLED, enabled)
            )
        }

        var underlyingNetwork: Network? = null

        fun resolveActivePhysicalNetwork(): Network? {
            if (!isInitialized()) return null
            val cm = runCatching { connectivity }.getOrNull() ?: return null
            fun isPhysicalInternet(net: Network): Boolean {
                val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: return false
                return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
            underlyingNetwork?.let { cached ->
                if (isPhysicalInternet(cached)) return cached
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { cm.activeNetwork }.getOrNull()?.let { active ->
                    if (isPhysicalInternet(active)) return active
                }
            }
            var fallbackCandidate: Network? = null
            val networks = runCatching { cm.allNetworks }.getOrNull().orEmpty()
            for (net in networks) {
                val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    return net
                }
                if (fallbackCandidate == null) {
                    fallbackCandidate = net
                }
            }
            return fallbackCandidate
        }

        var appVersionNameForDisplay = {
            var n = if (isPreview && BuildConfig.PRE_VERSION_NAME.isNotBlank()) {
                BuildConfig.PRE_VERSION_NAME
            } else {
                BuildConfig.VERSION_NAME
            }
            if (!isPreview && !isOss) {
                n += " ${BuildConfig.FLAVOR}"
            }
            if (BuildConfig.DEBUG) {
                n += " DEBUG"
            }
            n
        }()
    }

}
