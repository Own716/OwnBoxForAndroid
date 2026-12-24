package io.nekohasekai.sagernet.ui.profile

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.normalizeHysteriaPinSha256
import io.nekohasekai.sagernet.group.GroupUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import libcore.Libcore
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class PinProblem(val reason: Int) : Exception()
internal enum class PinMatch { NEW, SAME, CHANGED }

/** Capture the unsaved form, never the selected proxy. Do not read the login password. */
internal class PinTarget {
    private val id = DataStore.editingId
    private val group = DataStore.editingGroup
    private val host = DataStore.serverAddress.trim().removeSurrounding("[", "]")
    private val ports = DataStore.serverPorts
    private val obfs = DataStore.serverObfs
    private val obfsType = DataStore.serverObfsType
    private val alpn = DataStore.serverALPN
    private val disableMtu = DataStore.serverDisableMtuDiscovery
    private val protocol = DataStore.serverProtocolInt
    val oldPin = DataStore.serverPinSha256
    val skipsVerification = DataStore.serverAllowInsecure
    val customChain = DataStore.serverCertificates.isNotBlank()
    val globalSkip = DataStore.globalAllowInsecure
    val title = DataStore.profileName.ifBlank { host }
    val serverName = DataStore.serverSNI.trim().ifBlank { host }
    val port = ports.substringBefore(',').substringBefore('-').substringBefore(':')
        .trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 0
    val address = if (':' in host) "[$host]:$port" else "$host:$port"

    fun isCurrent(): Boolean {
        if (DataStore.protocolVersion != 2) return false
        val now = PinTarget()
        return id == now.id && group == now.group && host == now.host && ports == now.ports &&
            serverName == now.serverName && obfs == now.obfs && obfsType == now.obfsType &&
            alpn == now.alpn && disableMtu == now.disableMtu && protocol == now.protocol &&
            oldPin == now.oldPin && skipsVerification == now.skipsVerification &&
            customChain == now.customChain && globalSkip == now.globalSkip
    }

    suspend fun fetch(): PinResult = withContext(Dispatchers.IO) {
        if (!isCurrent()) throw PinProblem(R.string.hy2_pin_conflict)
        if (group in GroupUpdater.updating) throw PinProblem(R.string.hy2_pin_busy)
        if (host.isBlank() || port == 0 || protocol != HysteriaBean.PROTOCOL_UDP ||
            (obfs.isNotBlank() && obfsType.isNotBlank() && obfsType != "salamander")
        ) throw PinProblem(R.string.hy2_pin_config)
        val owner = SagerDatabase.groupDao.getById(group)
        if ((owner?.frontProxy ?: 0L) > 0L || (owner?.landingProxy ?: 0L) > 0L) {
            throw PinProblem(R.string.hy2_pin_override)
        }
        if (id != 0L) {
            val stored = SagerDatabase.proxyDao.getById(id)?.takeIf { it.groupId == group }
                ?.hysteriaBean ?: throw PinProblem(R.string.hy2_pin_conflict)
            if (!stored.customConfigJson.isNullOrBlank() || !stored.customOutboundJson.isNullOrBlank()) {
                throw PinProblem(R.string.hy2_pin_override)
            }
        }
        val payload = suspendCancellableCoroutine<String> { continuation ->
            val probe = Libcore.newCertificateProbe()
            continuation.invokeOnCancellation { probe.cancel() }
            try {
                continuation.resume(probe.fetch(host, port, serverName, alpn, obfs.ifBlank { "" }, disableMtu))
            } catch (_: Exception) {
                continuation.resumeWithException(PinProblem(R.string.hy2_pin_network))
            } finally {
                probe.cancel()
            }
        }
        val json = JSONObject(payload)
        if (json.getInt("Port") != port || !isCurrent()) throw PinProblem(R.string.hy2_pin_conflict)
        PinResult(this@PinTarget, json.getString("SHA256"), json.getLong("Expires"),
            json.getBoolean("ValidNow"), json.getBoolean("Verified"))
    }
}

internal class PinResult(
    val target: PinTarget, val hex: String, val expires: Long, val valid: Boolean, val verified: Boolean,
) {
    init { require(hex.matches(Regex("[0-9A-Fa-f]{64}"))) }
    val skipsVerification get() = target.skipsVerification
    val match = when {
        target.oldPin.isBlank() -> PinMatch.NEW
        normalizeHysteriaPinSha256(hex).single() in normalizeHysteriaPinSha256(target.oldPin) -> PinMatch.SAME
        else -> PinMatch.CHANGED
    }
    val blocked: Int?
        get() = when {
            !valid || expires <= System.currentTimeMillis() / 1000L -> R.string.hy2_pin_invalid_msg
            target.customChain -> R.string.hy2_pin_ca
            target.globalSkip -> R.string.hy2_pin_disabled
            else -> null
        }
    val needsCheck get() = match == PinMatch.CHANGED || !verified
    // Keep any rotation pins already on this node when the observation matches.
    val valueToFill get() = if (match == PinMatch.SAME) target.oldPin else hex
}
