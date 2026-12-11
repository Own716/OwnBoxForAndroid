package io.nekohasekai.sagernet.utils

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import org.json.JSONArray
import java.net.Inet4Address
import java.util.Locale
import java.nio.charset.StandardCharsets

data class LocalNetworkEndpoints(
    val gateway: String?,
    val dnsServers: List<String>,
    val interfaceName: String? = null,
)

object ToolboxUiHelper {

    fun clearHistoryWithUndo(
        anchor: View,
        key: String,
        limit: Int,
        ignoreCase: Boolean = false,
        refresh: () -> Unit,
    ) {
        val store = DataStore.profileCacheStore
        fun read(): List<String> = runCatching {
            val array = JSONArray(store.getString(key).orEmpty())
            List(array.length()) { array.optString(it).trim() }.filter(String::isNotEmpty)
        }.getOrDefault(emptyList())
        val cleared = read()
        if (cleared.isEmpty()) return
        store.putString(key, "[]")
        refresh()
        Snackbar.make(anchor, R.string.toolbox_history_cleared, Snackbar.LENGTH_LONG)
            .setAction(R.string.undo) {
                val restored = (read() + cleared)
                    .distinctBy { if (ignoreCase) it.lowercase(Locale.ROOT) else it }
                    .take(limit)
                store.putString(key, JSONArray(restored).toString())
                refresh()
            }
            .show()
    }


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

            val dnsV4 = ArrayList<String>(2)
            val dnsV6 = ArrayList<String>(2)
            for (addr in chosenLp.dnsServers) {
                if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                val ip = addr.hostAddress?.substringBefore('%') ?: continue
                if (ip.startsWith("198.18.") || ip.startsWith("fc00:")) continue
                if (addr is Inet4Address) {
                    if (!dnsV4.contains(ip) && dnsV4.size < 2) dnsV4.add(ip)
                } else {
                    if (!dnsV6.contains(ip) && dnsV6.size < 2) dnsV6.add(ip)
                }
            }
            val dns = (dnsV4 + dnsV6).take(4)

            LocalNetworkEndpoints(
                gateway = gatewayV4 ?: gatewayV6,
                dnsServers = dns,
                interfaceName = chosenLp.interfaceName?.takeIf { it.isNotBlank() },
            )
        }.getOrElse { LocalNetworkEndpoints(null, emptyList(), null) }
    }

    fun createQrBitmap(content: String, sizePx: Int, fgColor: Int = Color.BLACK, bgColor: Int = Color.WHITE): Bitmap? {
        return runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to StandardCharsets.UTF_8.name(),
                EncodeHintType.MARGIN to 1,
            )
            val matrix = MultiFormatWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val offset = y * w
                for (x in 0 until w) {
                    pixels[offset + x] = if (matrix.get(x, y)) fgColor else bgColor
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        }.getOrNull()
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

    fun makeCircleDrawable(
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthPx: Int = 0,
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            if (strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
    }

    fun setEditIconOrText(
        view: TextView,
        customText: String?,
        selected: Boolean,
        context: Context,
    ) {
        val textValue = customText?.trim().orEmpty()
        if (textValue.isNotEmpty()) {
            view.text = textValue
            return
        }
        val raw = ContextCompat.getDrawable(context, R.drawable.ic_image_edit)?.mutate()
        if (raw == null) {
            view.setText(R.string.toolbox_custom_short)
            return
        }
        val tint = if (selected) {
            context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
        } else {
            context.getColorAttr(android.R.attr.textColorSecondary)
        }
        val wrapped = DrawableCompat.wrap(raw)
        DrawableCompat.setTint(wrapped, tint)
        val size = dp2px(15)
        wrapped.setBounds(0, 0, size, size)
        val span = SpannableString(" ")
        span.setSpan(ImageSpan(wrapped, ImageSpan.ALIGN_BOTTOM), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        view.text = span
    }

    fun resolveHighContrastForeground(backgroundArgb: Int): Int {
        val opaqueBg = backgroundArgb or (0xFF shl 24)
        val blackContrast = ColorUtils.calculateContrast(Color.BLACK, opaqueBg)
        val whiteContrast = ColorUtils.calculateContrast(Color.WHITE, opaqueBg)
        return if (blackContrast >= whiteContrast) Color.BLACK else Color.WHITE
    }

    fun resolveReadableAccentTextColor(context: Context, accentColor: Int): Int {
        val surfaceColor = context.getColorAttr(com.google.android.material.R.attr.colorSurface)
        val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
        val opaqueAccent = accentColor or (0xFF shl 24)
        val opaqueSurface = surfaceColor or (0xFF shl 24)
        return if (ColorUtils.calculateContrast(opaqueAccent, opaqueSurface) >= 4.5) {
            opaqueAccent
        } else {
            textPrimary
        }
    }

    fun styleActionButton(
        button: MaterialButton,
        isRunning: Boolean,
        idleBgColor: Int,
        idleText: CharSequence,
        stopText: CharSequence,
    ) {
        val stopRed = Color.parseColor("#C62828")
        if (isRunning) {
            button.backgroundTintList = ColorStateList.valueOf(stopRed)
            button.setTextColor(Color.WHITE)
            button.iconTint = ColorStateList.valueOf(Color.WHITE)
            button.text = stopText
        } else {
            val fg = resolveHighContrastForeground(idleBgColor)
            button.backgroundTintList = ColorStateList.valueOf(idleBgColor)
            button.setTextColor(fg)
            button.iconTint = ColorStateList.valueOf(fg)
            button.text = idleText
        }
    }

    fun styleSegmentedGroup(buttons: List<TextView>, selectedIndex: Int, context: Context) {
        val primary = context.getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val accentText = resolveReadableAccentTextColor(context, primary)
        val secondary = context.getColorAttr(android.R.attr.textColorSecondary)
        buttons.forEachIndexed { idx, view ->
            val selected = (idx == selectedIndex)
            view.isSelected = selected
            if (selected) {
                view.background = makeSegmentActiveDrawable(context)
                view.setTextColor(accentText)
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
        val accentText = resolveReadableAccentTextColor(context, primary)
        val secondary = context.getColorAttr(android.R.attr.textColorSecondary)
        val activeBg = ColorUtils.setAlphaComponent(primary, 34)
        buttons.forEachIndexed { idx, view ->
            val selected = (idx == selectedIndex)
            view.isSelected = selected
            if (selected) {
                view.background = makePillDrawable(activeBg, dp2px(10).toFloat())
                view.setTextColor(accentText)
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
