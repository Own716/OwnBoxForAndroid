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

    fun route(connected: Boolean): SubscriptionRoute? = when (this) {
        AUTO -> if (connected) SubscriptionRoute.PROXY_FIRST else SubscriptionRoute.DIRECT
        PROXY -> if (connected) SubscriptionRoute.PROXY else null
        DIRECT -> SubscriptionRoute.DIRECT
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
    // On reconnect, catch up subscriptions that require the proxy.
    if (onReconnect && mode != SubscriptionMode.PROXY) return false
    return mode.route(connected) != null
}

internal enum class SubscriptionRoute { DIRECT, PROXY, PROXY_FIRST }

/** One download may negotiate several User-Agents. Once the proxy fails, do not repeat
 * the same failing dial for every User-Agent. A new update always starts from its settings.
 */
internal class SubscriptionDownload(private var route: SubscriptionRoute) {
    private var plainProxyRefusals = 0

    // Only count actual HTTP responses from the proxy route, never parser or setup errors.
    fun <T> execute(useProxy: Boolean, request: () -> T): T {
        try {
            return request()
        } catch (e: Exception) {
            if (useProxy && route == SubscriptionRoute.PROXY_FIRST) {
                if (e is CancellationException || e is SSLException) throw e
                if (isTransportFailure(e)) throw TransportFailure(e)
                // libcore appends HWID details to device rejections. Match the plain status only.
                if (e.message == "HTTP 403") plainProxyRefusals++
            }
            throw e
        }
    }

    // Finish proxy UA negotiation before allowing one direct attempt with the preferred UA.
    suspend fun retryIfAllForbidden(userAgents: Set<String>, direct: suspend (String) -> Unit) {
        if (route != SubscriptionRoute.PROXY_FIRST || userAgents.isEmpty() ||
            plainProxyRefusals != userAgents.size
        ) return
        currentCoroutineContext().ensureActive()
        route = SubscriptionRoute.DIRECT
        direct(userAgents.first())
    }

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
