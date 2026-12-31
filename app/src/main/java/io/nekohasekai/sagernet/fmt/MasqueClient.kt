package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.getStr
import io.nekohasekai.sagernet.ktx.toStringPretty
import moe.matsuri.nb4a.SingBoxOptions.CustomSingBoxOption
import moe.matsuri.nb4a.SingBoxOptions.Endpoint
import moe.matsuri.nb4a.SingBoxOptions.SingBoxOption
import moe.matsuri.nb4a.proxy.config.ConfigBean
import org.json.JSONObject

// Store the whole client object in the existing single-node editor. In particular,
// TLS client certificates, HTTP headers and the CONNECT-IP path must round-trip.
internal const val MASQUE_CLIENT = "masque-client"

internal fun parseMasqueClient(item: JSONObject): ConfigBean? {
    if (item.getStr("type") != MASQUE_CLIENT) return null
    val host = item.getStr("server")?.trim() ?: return null
    val port = item.opt("server_port")?.toString()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return ConfigBean().apply {
        type = 1
        name = item.getStr("tag") ?: "MASQUE · $host"
        serverAddress = host
        serverPort = port
        config = item.toStringPretty()
    }.applyDefaultValues()
}

internal fun ConfigBean.singleNodeOption(forTest: Boolean): SingBoxOption {
    val raw = CustomSingBoxOption(sanitizeSingBoxConfig(config))
    if (!config.contains(MASQUE_CLIENT)) return raw
    val fields = raw.basicMap
    if (fields["type"] != MASQUE_CLIENT) return raw
    return Endpoint().apply {
        type = MASQUE_CLIENT
        _hack_config_map.putAll(fields)
        // Let the official client wait for tunnel readiness on a cold probe.
        // In normal use respect an explicit on_demand setting.
        if (forTest) _hack_config_map["on_demand"] = true
        else _hack_config_map.putIfAbsent("on_demand", true)
    }
}
