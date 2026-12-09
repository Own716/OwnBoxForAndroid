package io.nekohasekai.sagernet.utils

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import java.net.Inet4Address

data class LocalNetworkEndpoints(
    val gateway: String?,
    val dnsServers: List<String>,
)

object ToolboxUiHelper {

    fun isServiceConnected(service: ISagerNetService?): Boolean {
        if (service != null) {
            val remoteConnected = runCatching {
                service.state == BaseService.State.Connected.ordinal
            }.getOrNull()
            if (remoteConnected != null) return remoteConnected
        }
        return DataStore.serviceState.connected
    }

    fun detectLocalNetworkEndpoints(context: Context): LocalNetworkEndpoints {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return LocalNetworkEndpoints(null, emptyList())

            @Suppress("DEPRECATION")
            val candidates = cm.allNetworks.mapNotNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
                net to cm.getLinkProperties(net)
            }

            val chosenLp = candidates.firstOrNull { (_, lp) -> lp != null }?.second
                ?: cm.activeNetwork?.let { active ->
                    val caps = cm.getNetworkCapabilities(active)
                    if (caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        cm.getLinkProperties(active)
                    } else {
                        null
                    }
                }
                ?: return LocalNetworkEndpoints(null, emptyList())

            var gatewayV4: String? = null
            var gatewayV6: String? = null
            for (route in chosenLp.routes) {
                val gw = route.gateway ?: continue
                if (gw.isAnyLocalAddress || gw.isLoopbackAddress) continue
                if (!route.isDefaultRoute && route.destination.prefixLength != 0) continue
                val ip = gw.hostAddress?.substringBefore('%') ?: continue
                if (gw is Inet4Address) {
                    if (gatewayV4 == null) gatewayV4 = ip
                } else {
                    if (gatewayV6 == null) gatewayV6 = ip
                }
            }

            val dns = ArrayList<String>(2)
            for (addr in chosenLp.dnsServers) {
                if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                val ip = addr.hostAddress?.substringBefore('%') ?: continue
                if (ip.startsWith("198.18.") || ip.startsWith("fc00:")) continue
                if (!dns.contains(ip)) {
                    dns.add(ip)
                    if (dns.size >= 2) break
                }
            }

            LocalNetworkEndpoints(gateway = gatewayV4 ?: gatewayV6, dnsServers = dns)
        }.getOrElse { LocalNetworkEndpoints(null, emptyList()) }
    }

    fun detectLocalLanIp(context: Context): String? {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            @Suppress("DEPRECATION")
            val candidateLps = cm.allNetworks.mapNotNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                cm.getLinkProperties(net)?.let { isWifi to it }
            }.sortedByDescending { it.first }

            for ((_, lp) in candidateLps) {
                for (la in lp.linkAddresses) {
                    val addr = la.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isAnyLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("198.18.")) return ip
                    }
                }
            }
            null
        }.getOrNull()
    }

    fun makePillDrawable(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthPx: Int = 0,
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
    }

    fun makeSegmentedTrackDrawable(context: Context): GradientDrawable {
        val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
        return makePillDrawable(
            fillColor = ColorUtils.setAlphaComponent(textPrimary, 16),
            radiusPx = dp2px(14).toFloat(),
        )
    }

    fun makeSegmentActiveDrawable(context: Context): GradientDrawable {
        val primary = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
        return makePillDrawable(
            fillColor = ColorUtils.setAlphaComponent(primary, 36),
            radiusPx = dp2px(11).toFloat(),
        )
    }

    fun makeIconBadgeDrawable(tintColor: Int, radiusPx: Float): GradientDrawable {
        return makePillDrawable(
            fillColor = ColorUtils.setAlphaComponent(tintColor, 30),
            radiusPx = radiusPx,
        )
    }

    fun styleSegmentedGroup(buttons: List<TextView>, selectedIndex: Int, context: Context) {
        val primary = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = context.getColorAttr(android.R.attr.textColorSecondary)
        buttons.forEachIndexed { idx, view ->
            if (idx == selectedIndex) {
                view.background = makeSegmentActiveDrawable(context)
                view.setTextColor(primary)
                view.setTypeface(null, Typeface.BOLD)
            } else {
                view.background = null
                view.setTextColor(secondary)
                view.setTypeface(null, Typeface.NORMAL)
            }
        }
    }

    fun stylePresetRow(
        buttons: List<TextView>,
        selectedIndex: Int,
        context: Context,
    ) {
        val primary = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = context.getColorAttr(android.R.attr.textColorSecondary)
        val activeBg = ColorUtils.setAlphaComponent(primary, 34)
        buttons.forEachIndexed { idx, view ->
            if (idx == selectedIndex) {
                view.background = makePillDrawable(activeBg, dp2px(10).toFloat())
                view.setTextColor(primary)
                view.setTypeface(null, Typeface.BOLD)
            } else {
                view.background = null
                view.setTextColor(secondary)
                view.setTypeface(null, Typeface.NORMAL)
            }
        }
    }

    fun showNumberInputDialog(
        context: Context,
        title: String,
        hint: String,
        currentValue: Int,
        min: Int,
        max: Int,
        onConfirm: (Int) -> Unit,
    ) {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentValue.toString())
            setSelection(text.length)
            this.hint = hint
        }
        val container = FrameLayout(context).apply {
            val hPad = dp2px(22)
            val vPad = dp2px(8)
            setPadding(hPad, vPad, hPad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val v = input.text?.toString()?.trim()?.toIntOrNull()
                if (v != null && v in min..max) {
                    onConfirm(v)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
