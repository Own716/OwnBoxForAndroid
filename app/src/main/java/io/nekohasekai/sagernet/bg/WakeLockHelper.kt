// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.bg

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import io.nekohasekai.sagernet.SagerNet

internal object WakeLockHelper {

    internal fun preferredWifiLockMode(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        return if (sdkInt >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
    }

    @SuppressLint("WakelockTimeout")
    fun acquireCpuWakeLock(
        existing: PowerManager.WakeLock?,
        tag: String,
        powerManager: PowerManager = SagerNet.power,
    ): PowerManager.WakeLock? {
        if (existing?.isHeld == true) return existing
        return runCatching {
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    fun acquireWifiLock(
        context: Context,
        existing: WifiManager.WifiLock?,
        tag: String,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): WifiManager.WifiLock? {
        if (existing?.isHeld == true) return existing
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return null
        val preferredMode = preferredWifiLockMode(sdkInt)
        val created = runCatching {
            wifiManager.createWifiLock(preferredMode, tag)
        }.recoverCatching { err ->
            if (sdkInt >= Build.VERSION_CODES.Q) {
                @Suppress("DEPRECATION")
                wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, tag)
            } else {
                throw err
            }
        }.getOrNull() ?: return null
        return runCatching {
            created.setReferenceCounted(false)
            created.acquire()
            created
        }.getOrNull()
    }

    fun releaseCpuWakeLock(lock: PowerManager.WakeLock?): Throwable? {
        if (lock == null) return null
        return runCatching {
            if (lock.isHeld) lock.release()
        }.exceptionOrNull()
    }

    fun releaseWifiLock(lock: WifiManager.WifiLock?): Throwable? {
        if (lock == null) return null
        return runCatching {
            if (lock.isHeld) lock.release()
        }.exceptionOrNull()
    }
}
