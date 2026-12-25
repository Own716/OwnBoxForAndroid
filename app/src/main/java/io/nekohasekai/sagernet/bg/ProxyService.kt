package io.nekohasekai.sagernet.bg

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.PowerManager
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs

class ProxyService : Service(), BaseService.Interface {
    override val data = BaseService.Data(this)
    override val tag: String get() = "SagerNetProxyService"

    override fun createNotification(profileName: String): ServiceNotification =
        ServiceNotification(
            this, profileName,
            if (DataStore.liveUpdateEnabled) "service-live-update" else "service-proxy",
            true
        )

    override var wakeLock: PowerManager.WakeLock? = null
    override var wifiLock: WifiManager.WifiLock? = null
    override var upstreamInterfaceName: String? = null

    @SuppressLint("WakelockTimeout")
    override fun acquireWakeLock() {
        wakeLock = WakeLockHelper.acquireCpuWakeLock(wakeLock, "sagernet:proxy")
        wifiLock = WakeLockHelper.acquireWifiLock(this, wifiLock, "sagernet:proxy_wifi")
    }

    override fun onBind(intent: Intent) = super.onBind(intent)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        super<BaseService.Interface>.onStartCommand(intent, flags, startId)

    override fun onDestroy() {
        detachService()
        releaseWakeLock()
        runCatching { data.smartAutoStopController?.stop() }
        data.smartAutoStopController = null
        super.onDestroy()
        data.binder.close()
    }
}
