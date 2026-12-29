package io.nekohasekai.sagernet.utils

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.listenForPackageChanges
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.matsuri.nb4a.plugin.Plugins
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal fun shouldIncludeSelectablePackage(
    packageName: String?,
    hasApplicationInfo: Boolean,
    isApex: Boolean,
    isResourceOverlay: Boolean,
): Boolean {
    if (packageName.isNullOrBlank() || !hasApplicationInfo) return false
    if (isApex || isResourceOverlay) return false
    return true
}

internal fun hasInternetPermissionOrSystem(
    packageName: String,
    requestedPermissions: Array<String>?,
    permissionsLoaded: Boolean,
): Boolean {
    if (!permissionsLoaded) return true
    return packageName == "android" || requestedPermissions?.contains(Manifest.permission.INTERNET) == true
}

object PackageCache {

    @Volatile
    var allInstalledPackages: Map<String, PackageInfo> = emptyMap()

    @Volatile
    var installedPackages: Map<String, PackageInfo> = emptyMap()

    @Volatile
    var installedPluginPackages: Map<String, PackageInfo> = emptyMap()

    @Volatile
    var installedApps: Map<String, ApplicationInfo> = emptyMap()

    @Volatile
    var packageMap: Map<String, Int> = emptyMap()

    @Volatile
    private var hasLoaded = false

    private val stale = AtomicBoolean(false)
    private val reloadLock = Any()
    private val bgReloadLock = Any()
    private var bgReloadJob: kotlinx.coroutines.Job? = null

    internal fun isStale(): Boolean = stale.get()

    val uidMap = HashMap<Int, HashSet<String>>()
    val loaded = Mutex(true)
    var registerd = AtomicBoolean(false)

    // called from init (suspend)
    fun register() {
        if (registerd.getAndSet(true)) return
        reload()
        app.listenForPackageChanges(false) {
            labelCache.clear()
            if (SagerNet.application.isBgProcess) {
                synchronized(bgReloadLock) {
                    bgReloadJob?.cancel()
                    bgReloadJob = io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher {
                        kotlinx.coroutines.delay(2_000L)
                        reload()
                    }
                }
            } else {
                // Defer full PackageManager scans until the main process actually needs fresh package info.
                stale.set(true)
            }
        }
        loaded.unlock()
    }

    internal fun isSelectablePackage(pkgInfo: PackageInfo): Boolean {
        val appInfo = pkgInfo.applicationInfo
        val isApex = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pkgInfo.isApex else false
        val isResourceOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && appInfo != null) {
            appInfo.isResourceOverlay
        } else {
            false
        }
        return shouldIncludeSelectablePackage(
            packageName = pkgInfo.packageName,
            hasApplicationInfo = appInfo != null,
            isApex = isApex,
            isResourceOverlay = isResourceOverlay,
        )
    }

    @SuppressLint("InlinedApi")
    fun loadSelectablePackageNames(pm: PackageManager, excludePackage: String? = null): List<String> {
        val raw = try {
            pm.getInstalledPackages(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (t: Throwable) {
            Logs.e(t)
            try {
                pm.getInstalledPackages(0)
            } catch (t2: Throwable) {
                Logs.e(t2)
                emptyList()
            }
        }
        return raw.filter { pkg ->
            pkg.packageName != excludePackage && isSelectablePackage(pkg)
        }.map { it.packageName }
    }

    @SuppressLint("InlinedApi")
    private fun loadRawInstalledPackages(): Pair<List<PackageInfo>, Boolean> {
        val attempts = listOf(
            (PackageManager.MATCH_UNINSTALLED_PACKAGES
                or PackageManager.GET_PERMISSIONS
                or PackageManager.GET_PROVIDERS
                or PackageManager.GET_META_DATA) to true,
            (PackageManager.MATCH_UNINSTALLED_PACKAGES
                or PackageManager.GET_PERMISSIONS) to true,
            PackageManager.MATCH_UNINSTALLED_PACKAGES to false,
            0 to false,
        )
        for ((flags, hasPermissions) in attempts) {
            try {
                return app.packageManager.getInstalledPackages(flags) to hasPermissions
            } catch (t: Throwable) {
                Logs.e(t)
            }
        }
        return emptyList<PackageInfo>() to false
    }

    @SuppressLint("InlinedApi")
    fun reload() {
        synchronized(reloadLock) {
            stale.set(false)
            val installed = if (SagerNet.application.isBgProcess) {
                allInstalledPackages = emptyMap()
                installedPackages = emptyMap()
                installedPluginPackages = emptyMap()
                try {
                    app.packageManager.getInstalledApplications(0)
                } catch (t: Throwable) {
                    Logs.e(t)
                    emptyList()
                }
            } else {
                val (rawPackageInfo, permissionsLoaded) = loadRawInstalledPackages()

                val selectable = rawPackageInfo.filter { isSelectablePackage(it) }
                    .associateBy { it.packageName }
                allInstalledPackages = selectable

                installedPackages = selectable.filterValues {
                    hasInternetPermissionOrSystem(
                        packageName = it.packageName,
                        requestedPermissions = it.requestedPermissions,
                        permissionsLoaded = permissionsLoaded,
                    )
                }

                installedPluginPackages = rawPackageInfo.filter {
                    Plugins.isExe(it)
                }.associateBy { it.packageName }

                try {
                    app.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                } catch (t: Throwable) {
                    Logs.e(t)
                    try {
                        app.packageManager.getInstalledApplications(0)
                    } catch (t2: Throwable) {
                        Logs.e(t2)
                        emptyList()
                    }
                }
            }
            installedApps = installed.associateBy { it.packageName }
            packageMap = installed.associate { it.packageName to it.uid }
            uidMap.clear()
            for (info in installed) {
                val uid = info.uid
                uidMap.getOrPut(uid) { HashSet() }.add(info.packageName)
            }
            hasLoaded = true
        }
    }

    operator fun get(uid: Int) = uidMap[uid]
    operator fun get(packageName: String) = packageMap[packageName]

    fun awaitLoadSync() {
        if (hasLoaded) {
            if (stale.get()) {
                synchronized(reloadLock) {
                    if (stale.get()) reload()
                }
            }
            return
        }
        if (!registerd.get()) {
            if (SagerNet.application.isBgProcess) {
                register()
                return
            }
            register()
            return
        }
        runBlocking {
            if (SagerNet.application.isBgProcess) {
                kotlinx.coroutines.withTimeoutOrNull(2000L) {
                    loaded.withLock {
                        // await background init with bounded timeout in :bg
                    }
                }
            } else {
                loaded.withLock {
                    // just await
                }
            }
        }
        if (stale.get()) {
            synchronized(reloadLock) {
                if (stale.get()) reload()
            }
        }
    }

    private val labelCache = ConcurrentHashMap<String, String>()

    fun clearLabelCache() {
        labelCache.clear()
    }

    fun loadLabel(info: ApplicationInfo, pm: PackageManager = app.packageManager): CharSequence {
        val packageName = info.packageName
        labelCache[packageName]?.let { return it }

        // Fast path: nonLocalizedLabel doesn't trigger HyperOS ThemeZipFile / resource loading threads
        try {
            info.nonLocalizedLabel?.let {
                val str = it.toString()
                if (str.isNotBlank()) {
                    labelCache[packageName] = str
                    return str
                }
            }
        } catch (_: Throwable) {
        }

        val label = try {
            info.loadLabel(pm).toString()
        } catch (_: Throwable) {
            packageName
        }
        labelCache[packageName] = label
        return label
    }

    fun loadLabel(packageName: String): String {
        labelCache[packageName]?.let { return it }
        val info = installedApps[packageName]
            ?: allInstalledPackages[packageName]?.applicationInfo
            ?: installedPackages[packageName]?.applicationInfo
            ?: installedPluginPackages[packageName]?.applicationInfo
            ?: return packageName
        return loadLabel(info).toString()
    }

    fun loadIcon(info: ApplicationInfo, pm: PackageManager = app.packageManager): Drawable {
        return try {
            info.loadIcon(pm)
        } catch (_: Throwable) {
            try {
                pm.defaultActivityIcon
            } catch (_: Throwable) {
                ColorDrawable(Color.TRANSPARENT)
            }
        }
    }

}