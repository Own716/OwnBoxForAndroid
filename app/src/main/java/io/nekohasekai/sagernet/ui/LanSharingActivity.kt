package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.ActivityLanSharingBinding
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class LanSharingActivity : ThemedActivity(), SagerConnection.Callback {

    companion object {
        private const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }

    private val requestLocalNetworkPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                this,
                R.string.lan_sharing_local_network_permission_denied,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun ensureLocalNetworkPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 37) return
        if (ContextCompat.checkSelfPermission(this, PERMISSION_ACCESS_LOCAL_NETWORK)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestLocalNetworkPermission.launch(PERMISSION_ACCESS_LOCAL_NETWORK)
        }
    }

    private lateinit var binding: ActivityLanSharingBinding

    private var detectedWifiIp: String? = null
    private var detectedHotspotIp: String? = null
    private var isHotspotCurrentlyActive = false
    private var isRestarting = false

    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    private val clientAggregator = LanClientAggregator()
    private val pollGeneration = AtomicLong(0L)
    private var pollJob: Job? = null
    private val lastHotspotProbeAt = ConcurrentHashMap<String, Long>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLanSharingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.toolbar.setNavigationOnClickListener {
            finish()
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            binding.root.updatePadding(bottom = navBars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)

        setupViews()
        if (DataStore.allowAccess) {
            ensureLocalNetworkPermissionIfNeeded()
        }
        connection.connect(this, this)
        refreshNetworkInfo()

        // 启动后台轮询监听正在使用的代理设备 (Clash API & 本机网络连接)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    pollClientDevices()
                    delay(2000)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        connection.disconnect(this)
    }

    override fun onResume() {
        super.onResume()
        refreshNetworkInfo()
        updateUIState()
        pollClientDevices()
    }

    // --- SagerConnection.Callback ---
    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        if (state == BaseService.State.Connected || state == BaseService.State.Stopped) {
            isRestarting = false
        }
        updateUIState()
        pollClientDevices()
    }

    override fun onServiceConnected(service: ISagerNetService) {
        updateUIState()
        pollClientDevices()
    }

    private fun setupViews() {
        // 主开关监听
        binding.switchLanSharing.isChecked = DataStore.allowAccess
        binding.switchLanSharing.setOnCheckedChangeListener { _, isChecked ->
            if (DataStore.allowAccess != isChecked) {
                if (isChecked && !DataStore.mixedInboundNeedsAuth) {
                    binding.switchLanSharing.isChecked = false
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.lan_sharing_no_auth_confirm_title)
                        .setMessage(R.string.lan_sharing_no_auth_confirm_msg)
                        .setPositiveButton(R.string.lan_sharing_configure_auth) { _, _ ->
                            showAuthDialog()
                        }
                        .setNeutralButton(R.string.lan_sharing_enable_anyway) { _, _ ->
                            enableLanSharing()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    applyLanSharingEnabled(isChecked)
                }
            }
        }

        binding.rowSwitchLanSharing.setOnClickListener {
            binding.switchLanSharing.toggle()
        }

        // 热点主机名 (IP) 复制
        val copyHotspotHostAction = {
            if (isHotspotCurrentlyActive) {
                val ip = detectedHotspotIp ?: "192.168.43.1"
                copyToClipboard(ip, getString(R.string.lan_sharing_copied_ip, ip))
            }
        }
        binding.btnCopyHotspotIp.setOnClickListener { copyHotspotHostAction() }

        // 热点端口复制
        val copyHotspotPortAction = {
            val port = DataStore.mixedPort
            copyToClipboard(port.toString(), getString(R.string.lan_sharing_copied_port, port))
        }
        binding.btnCopyHotspotPort.setOnClickListener { copyHotspotPortAction() }

        // 同 Wi-Fi 主机名 (IP) 复制
        val copyWifiHostAction = {
            val ip = detectedWifiIp
            if (!ip.isNullOrBlank()) {
                copyToClipboard(ip, getString(R.string.lan_sharing_copied_ip, ip))
            } else {
                Toast.makeText(this, R.string.lan_sharing_wifi_not_connected_tip, Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnCopyWifiIp.setOnClickListener { copyWifiHostAction() }

        // 同 Wi-Fi 端口复制
        val copyWifiPortAction = {
            val port = DataStore.mixedPort
            copyToClipboard(port.toString(), getString(R.string.lan_sharing_copied_port, port))
        }
        binding.btnCopyWifiPort.setOnClickListener { copyWifiPortAction() }

        // 访问认证配置
        val authAction = {
            showAuthDialog()
        }
        binding.rowAuth.setOnClickListener { authAction() }
        binding.btnAuthAction.setOnClickListener { authAction() }

        // 刷新活跃设备按钮
        binding.btnRefreshDevices.setOnClickListener {
            pollClientDevices(forceRefresh = true)
            Toast.makeText(this, R.string.action_refresh, Toast.LENGTH_SHORT).show()
        }

        // 快捷教程卡片点击
        binding.cardTutorialShortcut.setOnClickListener {
            showTutorialDialog()
        }
    }

    private fun restartServiceIfNeeded(fallbackToastRes: Int? = null) {
        if (DataStore.serviceState.canStop) {
            Toast.makeText(this, R.string.lan_sharing_restarting_service, Toast.LENGTH_SHORT).show()
            isRestarting = true
            updateUIState()
            // 发送 Action.RESTART 广播，BaseService 执行 stopRunner(restart = true)
            // 完整释放旧核心后再启动新核心，确保 100% 重新生成并绑定 0.0.0.0 端口
            SagerNet.restartService()
        } else {
            fallbackToastRes?.let {
                Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isHotspotActive(): Boolean {
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager != null) {
            val isEnabled = runCatching {
                val method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
                method.isAccessible = true
                method.invoke(wifiManager) as? Boolean == true
            }.getOrNull()
            if (isEnabled == true) return true

            val apState = runCatching {
                val method = wifiManager.javaClass.getDeclaredMethod("getWifiApState")
                method.isAccessible = true
                method.invoke(wifiManager) as? Int ?: 0
            }.getOrNull()
            // 12 = WIFI_AP_STATE_ENABLING, 13 = WIFI_AP_STATE_ENABLED
            if (apState == 13 || apState == 12) return true
        }

        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            val tetheredIfaces = runCatching {
                val method = cm.javaClass.getDeclaredMethod("getTetheredIfaces")
                method.isAccessible = true
                (method.invoke(cm) as? Array<*>)?.filterIsInstance<String>().orEmpty()
            }.getOrDefault(emptyList())
            if (tetheredIfaces.isNotEmpty()) return true
        }

        return false
    }

    private fun isHotspotIpPattern(ip: String): Boolean {
        return ip.startsWith("192.168.43.") ||
                ip.startsWith("192.168.44.") ||
                ip.startsWith("192.168.49.") ||
                ip.startsWith("192.168.50.") ||
                ip.startsWith("172.20.10.")
    }

    private fun isCellularOrVirtualInterface(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("rmnet") || n.startsWith("v4-") || n.startsWith("r_") ||
                n.startsWith("ccmni") || n.startsWith("pdp") || n.startsWith("wwan") ||
                n.startsWith("dummy") || n.startsWith("tun") || n.startsWith("sit") ||
                n.startsWith("ip6") || n.startsWith("clat") || n.startsWith("seth") ||
                n.startsWith("ipa") || n.startsWith("epdg") || n.startsWith("bond")
    }

    private fun isValidHotspotIp(ip: String): Boolean {
        if (ip == "127.0.0.1" || ip == "0.0.0.0" || ip.startsWith("169.254.") || ip.startsWith("172.19.")) {
            return false
        }
        return true
    }

    private fun isHotspotInterface(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("ap") || n.startsWith("wlan1") || n.startsWith("swlan") ||
                n.startsWith("softap") || n.startsWith("wigig") || n.contains("hotspot")
    }

    private fun refreshNetworkInfo() {
        var wifiIp: String? = null
        var isWifiConnected = false
        val hotspotActive = isHotspotActive()
        var hotspotIp: String? = null

        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val isWifiEnabled = runCatching { wifiManager?.isWifiEnabled == true }.getOrDefault(false)

        // 1. Wi-Fi 状态与 IP 检测（仅当系统 Wi-Fi 功能已打开时才检测，彻底杜绝 Wi-Fi 关闭时误显）
        if (isWifiEnabled && cm != null) {
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    val linkProps = cm.getLinkProperties(network) ?: continue
                    val ip = linkProps.linkAddresses
                        .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
                        .firstOrNull { !it.startsWith("127.") && !it.startsWith("169.254.") }
                    if (!ip.isNullOrBlank()) {
                        wifiIp = ip
                        isWifiConnected = true
                        break
                    }
                }
            }

            if (!isWifiConnected && wifiManager != null) {
                val info = runCatching { wifiManager.connectionInfo }.getOrNull()
                val ipInt = info?.ipAddress ?: 0
                if (ipInt != 0 && info?.networkId != -1) {
                    val ip = String.format(
                        Locale.US,
                        "%d.%d.%d.%d",
                        ipInt and 0xff,
                        ipInt shr 8 and 0xff,
                        ipInt shr 16 and 0xff,
                        ipInt shr 24 and 0xff
                    )
                    if (ip != "0.0.0.0") {
                        wifiIp = ip
                        isWifiConnected = true
                    }
                }
            }
        }

        // 2. 手机热点 IP 检测（方案 A）
        if (hotspotActive) {
            val tetheredIfaces = runCatching {
                val method = cm?.javaClass?.getDeclaredMethod("getTetheredIfaces")
                method?.isAccessible = true
                (method?.invoke(cm) as? Array<*>)?.filterIsInstance<String>().orEmpty()
            }.getOrDefault(emptyList())

            val interfaces = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            }.getOrDefault(emptyList())

            // 优先检查 tethered 明确指定的网卡
            for (tetherName in tetheredIfaces) {
                val intf = interfaces.firstOrNull { it.name.equals(tetherName, ignoreCase = true) } ?: continue
                val ipList = intf.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }
                    .filter { isValidHotspotIp(it) }

                val matchedIp = ipList.firstOrNull { isHotspotIpPattern(it) } ?: ipList.firstOrNull()
                if (matchedIp != null) {
                    hotspotIp = matchedIp
                    break
                }
            }

            // 若未找到，遍历活跃网卡匹配热点专用接口名称 (如 ap0, swlan0 等)
            if (hotspotIp == null) {
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = intf.name.lowercase()
                    if (isCellularOrVirtualInterface(name)) continue

                    if (isHotspotInterface(name)) {
                        val ipList = intf.inetAddresses.toList()
                            .filterIsInstance<Inet4Address>()
                            .mapNotNull { it.hostAddress }
                            .filter { isValidHotspotIp(it) }
                        val matchedIp = ipList.firstOrNull { isHotspotIpPattern(it) } ?: ipList.firstOrNull()
                        if (matchedIp != null) {
                            hotspotIp = matchedIp
                            break
                        }
                    }
                }
            }

            // 再次回退检查标准 192.168.43.x 网段
            if (hotspotIp == null) {
                for (intf in interfaces) {
                    if (!intf.isUp || intf.isLoopback) continue
                    val name = intf.name.lowercase()
                    if (isCellularOrVirtualInterface(name)) continue

                    val ip = intf.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .mapNotNull { it.hostAddress }
                        .firstOrNull { isHotspotIpPattern(it) }
                    if (ip != null) {
                        hotspotIp = ip
                        break
                    }
                }
            }

            // 若系统沙箱隔离无权限读取，回退为黄金标准 192.168.43.1
            if (hotspotIp.isNullOrBlank()) {
                hotspotIp = "192.168.43.1"
            }
        } else {
            hotspotIp = "192.168.43.1"
        }

        detectedWifiIp = if (isWifiConnected) wifiIp else null
        detectedHotspotIp = hotspotIp
        isHotspotCurrentlyActive = hotspotActive
        val port = DataStore.mixedPort

        val primaryColor = getColorAttr(R.attr.colorPrimary)
        val secondaryColor = getColorAttr(android.R.attr.textColorSecondary)

        // 更新方案 A：手机热点展示
        if (hotspotActive) {
            val ip = detectedHotspotIp ?: "192.168.43.1"
            binding.textHotspotIp.text = ip
            binding.badgeHotspotStatus.text = getString(R.string.lan_sharing_hotspot_detected)
            binding.badgeHotspotStatus.setTextColor(primaryColor)
            binding.btnCopyHotspotIp.isEnabled = true
            binding.btnCopyHotspotIp.alpha = 1.0f
            if (ip != "192.168.43.1") {
                binding.textHotspotDesc.text = getString(R.string.lan_sharing_hotspot_ip_hint, ip)
            } else {
                binding.textHotspotDesc.text = getString(R.string.lan_sharing_hotspot_desc)
            }
        } else {
            binding.textHotspotIp.text = getString(R.string.lan_sharing_hotspot_inactive_default)
            binding.badgeHotspotStatus.text = getString(R.string.lan_sharing_hotspot_not_active)
            binding.badgeHotspotStatus.setTextColor(secondaryColor)
            binding.textHotspotDesc.text = getString(R.string.lan_sharing_hotspot_hint_off)
            binding.btnCopyHotspotIp.isEnabled = false
            binding.btnCopyHotspotIp.alpha = 0.5f
        }
        binding.textHotspotPort.text = port.toString()

        // 更新方案 B：同 Wi-Fi 局域网展示
        if (isWifiConnected && !detectedWifiIp.isNullOrBlank()) {
            binding.textWifiIp.text = detectedWifiIp
            binding.badgeWifiStatus.text = getString(R.string.lan_sharing_wifi_detected)
            binding.badgeWifiStatus.setTextColor(primaryColor)
            binding.textWifiDesc.text = getString(R.string.lan_sharing_wifi_desc)
        } else {
            binding.textWifiIp.text = getString(R.string.lan_sharing_not_connected)
            binding.badgeWifiStatus.text = getString(R.string.lan_sharing_wifi_not_connected)
            binding.badgeWifiStatus.setTextColor(secondaryColor)
            binding.textWifiDesc.text = getString(R.string.lan_sharing_wifi_hint_off)
        }
        binding.textWifiPort.text = port.toString()

        updateUIState()
    }

    private fun enableLanSharing() {
        binding.switchLanSharing.isChecked = true
        applyLanSharingEnabled(true)
    }

    private fun applyLanSharingEnabled(isChecked: Boolean) {
        DataStore.allowAccess = isChecked
        if (isChecked) {
            ensureLocalNetworkPermissionIfNeeded()
        } else {
            clientAggregator.clear()
            pollClientDevices()
        }
        updateUIState()
        restartServiceIfNeeded(
            if (isChecked) R.string.lan_sharing_turn_on else R.string.lan_sharing_turn_off,
        )
    }

    private fun updateUIState() {
        val enabled = DataStore.allowAccess
        val port = DataStore.mixedPort
        val proxyOnlyMode = DataStore.serviceMode == Key.MODE_PROXY
        val hasCreds = DataStore.mixedUsername.isNotBlank() && DataStore.mixedPassword.isNotBlank()
        val effectiveAuth = DataStore.mixedInboundNeedsAuth
        val isStarted = DataStore.serviceState.started
        val isConnecting = DataStore.serviceState == BaseService.State.Connecting || isRestarting

        binding.switchLanSharing.isChecked = enabled

        val primary = getColorAttr(R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)

        if (isConnecting) {
            binding.textHeroTitle.text = getString(R.string.lan_sharing_service_restarting)
            binding.textHeroTitle.setTextColor(primary)
            binding.badgeServiceStatus.text = getString(R.string.connecting)
            binding.badgeServiceStatus.setTextColor(primary)
            binding.imgHeroStatus.setColorFilter(primary)
        } else if (enabled) {
            binding.textHeroTitle.text = getString(R.string.lan_sharing_active)
            binding.textHeroTitle.setTextColor(primary)
            binding.badgeServiceStatus.text = if (isStarted) getString(R.string.lan_sharing_status_running) else getString(R.string.lan_sharing_status_stopped)
            binding.badgeServiceStatus.setTextColor(if (isStarted) primary else secondary)
            binding.imgHeroStatus.setColorFilter(primary)
        } else {
            binding.textHeroTitle.text = getString(R.string.lan_sharing_inactive)
            binding.textHeroTitle.setTextColor(secondary)
            binding.badgeServiceStatus.text = getString(R.string.lan_sharing_status_stopped)
            binding.badgeServiceStatus.setTextColor(secondary)
            binding.imgHeroStatus.setColorFilter(secondary)
        }

        val authSummary = when {
            effectiveAuth -> getString(R.string.lan_sharing_auth_enabled)
            proxyOnlyMode && hasCreds -> getString(R.string.lan_sharing_auth_proxy_mode_inactive)
            else -> getString(R.string.lan_sharing_auth_none)
        }
        binding.textHeroSubtitle.text = getString(R.string.lan_sharing_status_sub, port, authSummary)

        // 认证行
        binding.textAuthStatus.text = when {
            effectiveAuth -> "${DataStore.mixedUsername} : ••••••"
            proxyOnlyMode && hasCreds -> getString(R.string.lan_sharing_auth_proxy_mode_inactive)
            else -> getString(R.string.lan_sharing_auth_none)
        }
        binding.btnAuthAction.text = if (hasCreds) getString(R.string.action_edit) else getString(R.string.settings)
    }

    // --- 活跃代理设备监控核心逻辑 ---
    private fun collectLocalInterfaceIps(): Set<String> {
        val localIps = HashSet<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (intf in interfaces) {
                for (addr in intf.inetAddresses) {
                    val hostAddr = addr.hostAddress ?: continue
                    val normalized = LanSharingClientTracker.normalizeIp(hostAddr)
                    if (normalized.isNotEmpty()) {
                        localIps.add(normalized)
                    }
                }
            }
        }
        return localIps
    }

    private fun fetchClientsFromArp(localIps: Set<String>): Set<String> {
        val arpContent = runCatching {
            val file = File("/proc/net/arp")
            if (file.exists() && file.canRead()) file.readText() else ""
        }.getOrDefault("")
        return LanSharingClientTracker.parseValidArpClients(
            arpContent = arpContent,
            localIps = localIps,
            detectedWifiIp = detectedWifiIp,
            detectedHotspotIp = detectedHotspotIp,
        )
    }

    private fun fetchNeighborStatus(localIps: Set<String>): Pair<Set<String>, Set<String>> {
        val arpClients = fetchClientsFromArp(localIps)
        val ipNeighOutput = runCatching {
            val proc = ProcessBuilder("ip", "neigh", "show")
                .redirectErrorStream(true)
                .start()
            proc.inputStream.bufferedReader().use { it.readText() }
        }.getOrDefault("")
        val (neighReachable, neighUnreachable) = LanSharingClientTracker.parseIpNeighbors(
            ipNeighOutput = ipNeighOutput,
            localIps = localIps,
            detectedWifiIp = detectedWifiIp,
            detectedHotspotIp = detectedHotspotIp,
        )
        return (arpClients + neighReachable) to neighUnreachable
    }

    private fun fetchLanConnections(nowMs: Long): List<ParsedLanConnection> {
        val rawNative = runCatching { connection.service?.getActiveConnectionsJson() }.getOrNull().orEmpty()
        if (rawNative.isNotBlank()) {
            return LanSharingClientTracker.parseNativeConnectionsJson(rawNative, nowMs)
        }
        if (!DataStore.enableClashAPI && !DataStore.allowAccess) {
            return emptyList()
        }
        return try {
            val reqBuilder = Request.Builder().url("http://127.0.0.1:9090/connections")
            val secret = DataStore.clashApiSecret
            if (secret.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $secret")
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val bodyStr = resp.body?.string() ?: return emptyList()
                LanSharingClientTracker.parseClashConnectionsJson(bodyStr, nowMs)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun pollClientDevices(forceRefresh: Boolean = false) {
        if (!DataStore.serviceState.connected || !DataStore.allowAccess) {
            pollGeneration.incrementAndGet()
            pollJob?.cancel()
            pollJob = null
            lastHotspotProbeAt.clear()
            clientAggregator.clear()
            binding.badgeDevicesCount.text = getString(R.string.lan_sharing_no_devices)
            binding.layoutNoDevices.visibility = View.VISIBLE
            binding.layoutDevicesList.visibility = View.GONE
            binding.textNoDevicesHint.text = getString(
                if (!DataStore.serviceState.connected) {
                    R.string.lan_sharing_service_not_connected
                } else {
                    R.string.lan_sharing_turn_off
                }
            )
            return
        }

        val generation = pollGeneration.incrementAndGet()
        pollJob?.cancel()
        pollJob = lifecycleScope.launch(Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            val liveHotspotActive = isHotspotActive()
            val prevHotspotActive = isHotspotCurrentlyActive
            val localIps = collectLocalInterfaceIps()
            val connections = fetchLanConnections(nowMs)
            val (arpClients, neighUnreachable) = fetchNeighborStatus(localIps)

            val wifiIp = detectedWifiIp
            val hotspotIp = detectedHotspotIp

            val displayList = withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || generation != pollGeneration.get()) return@withContext emptyList()
                if (liveHotspotActive != prevHotspotActive) {
                    refreshNetworkInfo()
                }
                val list = clientAggregator.update(
                    connections = connections,
                    arpClients = if (liveHotspotActive && !forceRefresh) arpClients else emptySet(),
                    hotspotActive = liveHotspotActive,
                    detectedHotspotIp = hotspotIp,
                    detectedWifiIp = wifiIp,
                    localIps = localIps,
                    nowMs = nowMs,
                    forceRefresh = forceRefresh,
                    unreachableIps = neighUnreachable,
                )
                renderClientDevices(list)
                list
            }

            if (isFinishing || isDestroyed || generation != pollGeneration.get() || displayList.isEmpty()) {
                return@launch
            }

            // Probe silent hotspot peers (>= 8s without byte growth) to reap half-open zombie sockets quickly.
            val confirmedUnreachable = HashSet(neighUnreachable)
            if (liveHotspotActive) {
                for (snap in displayList) {
                    if (!snap.isHotspot || snap.activeConnectionIds.isEmpty()) continue
                    if (snap.isTrafficActive || (nowMs - snap.lastTrafficTimeMs) < 8_000L) continue
                    if (snap.ip in confirmedUnreachable) continue
                    val prevProbe = lastHotspotProbeAt[snap.ip] ?: 0L
                    if (!forceRefresh && (nowMs - prevProbe) < 4_000L) continue
                    lastHotspotProbeAt[snap.ip] = nowMs

                    val reachable = runCatching { InetAddress.getByName(snap.ip).isReachable(450) }.getOrDefault(false)
                    if (!reachable) {
                        val (refreshedArp, refreshedUnreachable) = fetchNeighborStatus(localIps)
                        if (snap.ip in refreshedUnreachable || snap.ip !in refreshedArp) {
                            confirmedUnreachable.add(snap.ip)
                        }
                    }
                }
            }

            val zombieMap = LanSharingClientTracker.findStaleHotspotZombieConnectionIds(
                snapshots = displayList,
                hotspotActive = liveHotspotActive,
                detectedHotspotIp = hotspotIp,
                detectedWifiIp = wifiIp,
                unreachableHotspotIps = confirmedUnreachable,
                nowMs = nowMs,
            )
            if (zombieMap.isEmpty()) return@launch

            val svc = connection.service
            var closedAny = false
            for ((ip, ids) in zombieMap) {
                for (id in ids) {
                    if (runCatching { svc?.closeActiveConnection(id) == true }.getOrDefault(false)) {
                        closedAny = true
                    }
                }
                lastHotspotProbeAt.remove(ip)
            }
            if (!closedAny) return@launch

            val freshAfterClose = fetchLanConnections(System.currentTimeMillis())
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || generation != pollGeneration.get()) return@withContext
                val nowAfter = System.currentTimeMillis()
                for (ip in zombieMap.keys) {
                    clientAggregator.markDeviceDisconnected(ip, nowAfter)
                }
                val updatedList = clientAggregator.update(
                    connections = freshAfterClose,
                    arpClients = emptySet(),
                    hotspotActive = liveHotspotActive,
                    detectedHotspotIp = hotspotIp,
                    detectedWifiIp = wifiIp,
                    localIps = localIps,
                    nowMs = nowAfter,
                    forceRefresh = true,
                    unreachableIps = confirmedUnreachable,
                )
                renderClientDevices(updatedList)
            }
        }
    }

    private fun disconnectClientDevice(dev: LanClientSnapshot) {
        lifecycleScope.launch(Dispatchers.IO) {
            val nowMs = System.currentTimeMillis()
            val freshConns = fetchLanConnections(nowMs)
            val idsToClose = LinkedHashSet<String>(dev.activeConnectionIds)
            for (c in freshConns) {
                if (c.active &&
                    LanSharingClientTracker.normalizeIp(c.sourceIp) == dev.ip &&
                    LanSharingClientTracker.isSharedProxyInbound(c.inbound, c.inboundType) &&
                    c.id.isNotBlank()
                ) {
                    idsToClose.add(c.id)
                }
            }
            val svc = connection.service
            var closedCount = 0
            for (id in idsToClose) {
                if (runCatching { svc?.closeActiveConnection(id) == true }.getOrDefault(false)) {
                    closedCount++
                }
            }
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                clientAggregator.markDeviceDisconnected(dev.ip, System.currentTimeMillis())
                Toast.makeText(
                    this@LanSharingActivity,
                    if (closedCount > 0) {
                        getString(R.string.lan_sharing_device_disconnected_toast, dev.ip, closedCount)
                    } else {
                        getString(R.string.lan_sharing_device_disconnected_empty_toast, dev.ip)
                    },
                    Toast.LENGTH_SHORT,
                ).show()
                pollClientDevices(forceRefresh = true)
            }
        }
    }

    private fun renderClientDevices(displayList: List<LanClientSnapshot>) {

        if (displayList.isEmpty()) {
            binding.badgeDevicesCount.text = getString(R.string.lan_sharing_no_devices)
            binding.layoutNoDevices.visibility = View.VISIBLE
            binding.layoutDevicesList.visibility = View.GONE
            binding.textNoDevicesHint.text = getString(R.string.lan_sharing_no_devices_hint)
        } else {
            val isNight = Theme.usingNightMode(this)
            val disconnectRed = if (isNight) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
            val density = resources.displayMetrics.density

            binding.badgeDevicesCount.text = getString(R.string.lan_sharing_devices_count, displayList.size)
            binding.layoutNoDevices.visibility = View.GONE
            binding.layoutDevicesList.visibility = View.VISIBLE
            binding.layoutDevicesList.removeAllViews()

            for (dev in displayList) {
                val itemView = layoutInflater.inflate(R.layout.item_lan_client_device, binding.layoutDevicesList, false)
                val textIp = itemView.findViewById<TextView>(R.id.text_device_ip)
                val badgeType = itemView.findViewById<TextView>(R.id.badge_device_type)
                val textDetail = itemView.findViewById<TextView>(R.id.text_device_status_detail)
                val textTraffic = itemView.findViewById<TextView>(R.id.text_device_traffic)
                val dotStatus = itemView.findViewById<View>(R.id.dot_device_status)
                val btnDisconnect = itemView.findViewById<TextView>(R.id.btn_disconnect_device)

                textIp.text = dev.ip
                badgeType.text = if (dev.isHotspot) getString(R.string.lan_sharing_device_hotspot) else getString(R.string.lan_sharing_device_wifi)

                dotStatus.setBackgroundResource(
                    if (dev.isTrafficActive) R.drawable.bg_status_dot_green else R.drawable.bg_status_dot_gray
                )
                val statusSegment = when {
                    dev.isTrafficActive -> getString(R.string.lan_sharing_device_active, dev.activeConnections)
                    dev.activeConnections > 0 -> getString(R.string.lan_sharing_device_idle_connected, dev.activeConnections)
                    dev.isStandbyOnly -> getString(R.string.lan_sharing_device_standby)
                    else -> getString(R.string.lan_sharing_device_idle)
                }
                val detailParts = ArrayList<String>(3)
                detailParts.add(statusSegment)
                val totalTrafficBytes = dev.uploadBytes + dev.downloadBytes
                if (totalTrafficBytes > 0L) {
                    detailParts.add(
                        getString(R.string.lan_sharing_device_total, Formatter.formatFileSize(this, totalTrafficBytes))
                    )
                }
                if (dev.lastHost.isNotBlank()) {
                    detailParts.add(getString(R.string.lan_sharing_device_recent, dev.lastHost))
                }
                textDetail.text = detailParts.joinToString(" · ")

                val upSpeed = getString(R.string.speed, Formatter.formatFileSize(this, dev.uploadSpeedBps))
                val downSpeed = getString(R.string.speed, Formatter.formatFileSize(this, dev.downloadSpeedBps))
                textTraffic.text = "▲ $upSpeed\n▼ $downSpeed"

                if (dev.activeConnections > 0) {
                    btnDisconnect.visibility = View.VISIBLE
                    btnDisconnect.setTextColor(disconnectRed)
                    btnDisconnect.background = GradientDrawable().apply {
                        cornerRadius = 8f * density
                        setColor(ColorUtils.setAlphaComponent(disconnectRed, (255 * 0.12).toInt()))
                    }
                    btnDisconnect.setOnClickListener {
                        it.isEnabled = false
                        disconnectClientDevice(dev)
                    }
                } else {
                    btnDisconnect.visibility = View.GONE
                }

                binding.layoutDevicesList.addView(itemView)
            }
        }
    }

    private fun copyToClipboard(text: String, toastMessage: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("IP", text)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
    }

    private fun showAuthDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 20, 60, 0)
        }

        val userEdit = EditText(this).apply {
            hint = getString(R.string.username)
            setText(DataStore.mixedUsername)
        }
        val passEdit = EditText(this).apply {
            hint = getString(R.string.password)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(DataStore.mixedPassword)
        }

        container.addView(userEdit)
        container.addView(passEdit)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lan_sharing_auth_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val user = userEdit.text.toString().trim()
                val pass = passEdit.text.toString().trim()
                if ((user.isNotEmpty() && pass.isEmpty()) || (user.isEmpty() && pass.isNotEmpty())) {
                    Toast.makeText(this, R.string.lan_sharing_auth_need_password, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                DataStore.mixedUsername = user
                DataStore.mixedPassword = pass
                updateUIState()
                restartServiceIfNeeded(R.string.saved)
            }
            .setNeutralButton(R.string.clear) { _, _ ->
                DataStore.mixedUsername = ""
                DataStore.mixedPassword = ""
                updateUIState()
                restartServiceIfNeeded(R.string.saved)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showPortDialog() {
        val editText = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(DataStore.mixedPort.toString())
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 20, 60, 0)
            addView(editText)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lan_sharing_menu_port)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val port = editText.text.toString().toIntOrNull()
                if (port != null && port in 1024..65535) {
                    DataStore.mixedPort = port
                    refreshNetworkInfo()
                    restartServiceIfNeeded(R.string.saved)
                } else {
                    Toast.makeText(this, R.string.lan_sharing_invalid_port, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showTutorialDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.lan_sharing_tutorial_title)
            .setMessage(R.string.lan_sharing_tutorial_content)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.lan_sharing_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_refresh -> {
                refreshNetworkInfo()
                pollClientDevices(forceRefresh = true)
                Toast.makeText(this, R.string.action_refresh, Toast.LENGTH_SHORT).show()
                true
            }
            R.id.action_tutorial -> {
                showTutorialDialog()
                true
            }
            R.id.action_port -> {
                showPortDialog()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
