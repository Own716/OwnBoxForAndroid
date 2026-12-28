package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.SubscriptionBean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import javax.net.ssl.SSLException

/** Shared by manual, launch and scheduled network updates. Local file imports do not dial. */
internal enum class SubscriptionMode {
    AUTO, PROXY, DIRECT;

    companion object {
        fun fromSetting(value: Int) = when (value) {
            1 -> PROXY
            2 -> DIRECT
            else -> AUTO
        }
    }

    fun route(connected: Boolean, connectedOnly: Boolean, confirmedDirect: Boolean = false): SubscriptionRoute? {
        if (!connected && (this == PROXY || (connectedOnly && !confirmedDirect))) return null
        if (this == DIRECT || !connected) return SubscriptionRoute.DIRECT
        return if (this == PROXY || connectedOnly) SubscriptionRoute.PROXY else SubscriptionRoute.PROXY_FIRST
    }
}

// Store the override, never a snapshot of the global choice.
internal fun SubscriptionBean.updateMode(globalSetting: Int): SubscriptionMode =
    SubscriptionMode.fromSetting(if (updateModeOverride in 1..2) updateModeOverride else globalSetting)

internal fun SubscriptionBean.canUpdateAutomatically(
    globalSetting: Int,
    connected: Boolean,
    onReconnect: Boolean = false,
): Boolean {
    val mode = updateMode(globalSetting)
    val connectedOnly = updateWhenConnectedOnly == true
    // On reconnect, only catch up subscriptions that needed the connection.
    if (onReconnect && mode != SubscriptionMode.PROXY && !connectedOnly) return false
    return mode.route(connected, connectedOnly) != null
}

internal enum class SubscriptionRoute { DIRECT, PROXY, PROXY_FIRST }

/** One download may negotiate several User-Agents. Once the proxy fails, do not repeat
 * the same failing dial for every User-Agent. A new update always starts from its settings.
 */
internal class SubscriptionDownload(private var route: SubscriptionRoute) {
    suspend fun <T> fetch(onFallback: () -> Unit, request: suspend (useProxy: Boolean) -> T): T {
        currentCoroutineContext().ensureActive()
        if (route != SubscriptionRoute.PROXY_FIRST) return request(route == SubscriptionRoute.PROXY)
        return try {
            request(true)
        } catch (e: TransportFailure) {
            currentCoroutineContext().ensureActive()
            route = SubscriptionRoute.DIRECT
            onFallback()
            request(false)
        }
    }

    class TransportFailure(cause: Exception) : IOException("Subscription transport failed", cause)

    companion object {
        // A transport error ("HTTP request failed") cannot be fixed by cycling User-Agents.
        private val httpStatus = Regex("""(?:^|: )HTTP [45]\d\d(?: |$)""")
        fun isHttpStatus(error: Throwable): Boolean = httpStatus.containsMatchIn(error.message.orEmpty())

        // libcore removes URLs (which can contain credentials) from transport errors.
        // Do not turn authentication, HWID, cancellation or parsing failures into direct requests.
        fun isTransportFailure(error: Exception): Boolean {
            if (error is CancellationException || error is SSLException) return false
            val message = error.message.orEmpty()
            if (message.contains("x-hwid-", ignoreCase = true) ||
                message.contains("cancel", ignoreCase = true)
            ) return false
            return when (message) {
                "HTTP request failed", "fail connect socks5", "proxy handshake rejected",
                "HTTP 408", "HTTP 502", "HTTP 503", "HTTP 504" -> true
                else -> error is IOException && !message.startsWith("HTTP ")
            }
        }
    }
}
