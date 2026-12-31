package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.database.ProxyEntity
import moe.matsuri.nb4a.utils.JavaUtil.gson

internal class NodeJson(val full: String, val masked: String)

internal fun ProxyEntity.canShowNodeJson(): Boolean = when (type) {
    ProxyEntity.TYPE_CHAIN, ProxyEntity.TYPE_BALANCER -> false
    ProxyEntity.TYPE_CONFIG -> configBean?.type == 1
    else -> !needExternal()
}

// Start at the protocol builder. A generated runtime config can also contain other profiles,
// temporary localhost adapters, DNS, routes and per-group detours.
internal fun ProxyEntity.nodeJson(): NodeJson {
    require(canShowNodeJson())
    val bean = requireBean()
    val option = nodeOption(bean, forTest = false, applyGlobalTls = false)
    option._hack_config_map["tag"] = displayName()
    singMux()?.takeIf { it.enabled }?.let { option._hack_config_map["multiplex"] = it.asMap() }
    if (runCatching { bean.javaClass.getField("sUoT").get(bean) }.getOrNull() == true) {
        option._hack_config_map["udp_over_tcp"] = true
    }
    option._hack_custom_config = bean.customOutboundJson
    return formatNodeJson(gson.toJsonTree(option.asMap()).asJsonObject)
}

private val sensitiveField = Regex(
    "pass(word|phrase)?|secret|uuid|token|credential|auth|key|short_?id|user(name)?|cookie|header|certificate|private|psk|client_id|path|^id$|plugin_opts|obfs_param|^encryption$",
    RegexOption.IGNORE_CASE
)

internal fun formatNodeJson(json: JsonObject): NodeJson {
    val type = json.get("type")
    require(type?.isJsonPrimitive == true && type.asJsonPrimitive.isString && type.asString.isNotBlank())
    require(type.asString !in setOf("selector", "urltest", "loadbalance"))
    require(listOf("outbounds", "inbounds", "endpoints", "route", "dns", "log", "experimental").none(json::has))
    fun mask(value: JsonElement) {
        when {
            value.isJsonArray -> value.asJsonArray.forEach(::mask)
            value.isJsonObject -> value.asJsonObject.entrySet().forEach { (key, child) ->
                if (sensitiveField.containsMatchIn(key)) value.asJsonObject.addProperty(key, "••••••••")
                else mask(child)
            }
        }
    }
    val ordered = JsonObject()
    for (key in listOf("server", "server_port", "tag", "type")) json[key]?.let { ordered.add(key, it) }
    for ((key, value) in json.entrySet()) if (!ordered.has(key)) ordered.add(key, value)
    val full = gson.toJson(ordered)
    val redacted = ordered.deepCopy()
    mask(redacted)
    return NodeJson(full, gson.toJson(redacted))
}
