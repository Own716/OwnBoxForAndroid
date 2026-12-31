package io.nekohasekai.sagernet.ui.profile

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.*
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.Theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** A cancellable observation. Filling only changes the editor, never the stored profile. */
internal class Hy2CertificateDialog(
    private val host: HysteriaSettingsActivity,
    private val fragment: PreferenceFragmentCompat,
    private val fill: (String) -> Unit,
) {
    private val density = host.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()
    private val dark = Theme.usingNightMode(host)
    private val surface = when {
        Theme.isBlackTheme(host) -> Color.rgb(20, 20, 22)
        dark -> Color.rgb(32, 34, 39)
        else -> Color.WHITE
    }
    private val ink = if (dark) Color.rgb(246, 247, 249) else Color.rgb(24, 30, 40)
    private val secondary = if (dark) Color.rgb(188, 194, 207) else Color.rgb(87, 97, 111)
    private val accent = Theme.resolveReadableThemeColor(host, Theme.getPrimaryColor(host), surface)
    private val soft = ColorUtils.blendARGB(surface, accent, if (dark) .14f else .075f)
    private val warning = if (dark) Color.rgb(255, 201, 116) else Color.rgb(140, 77, 0)
    private val success = if (dark) Color.rgb(112, 225, 181) else Color.rgb(0, 111, 82)
    private val onAccent = if (ColorUtils.calculateContrast(Color.WHITE, accent) >= 4.5) Color.WHITE else Color.BLACK
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var work: Job? = null
    private var sheet: Dialog? = null

    init {
        fragment.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                work?.cancel()
                sheet?.dismiss()
            }
        })
    }

    fun open() {
        if (sheet != null || host.isFinishing || host.isDestroyed || !fragment.isAdded) return
        val target = PinTarget()
        if (target.port == 0) {
            Toast.makeText(host, R.string.hy2_pin_config, Toast.LENGTH_LONG).show()
            return
        }
        val dialog = Dialog(host)
        sheet = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener {
            if (sheet === dialog) {
                sheet = null
                work?.cancel()
                work = null
            }
        }
        render(body(R.string.hy2_pin_fetching))
        dialog.show()
        dialog.window?.apply {
            setDimAmount(.42f)
            setLayout(minOf(dp(372), (host.resources.displayMetrics.widthPixels - dp(36)).coerceAtLeast(dp(200))), WRAP_CONTENT)
        }
        fetch(target)
    }

    private fun box(horizontal: Boolean = false) = LinearLayout(host).apply {
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (horizontal) gravity = Gravity.CENTER_VERTICAL
    }

    private fun shape(color: Int, radius: Int = 16) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun ripple(color: Int, radius: Int = 15) =
        RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 32)), shape(color, radius), null)

    private fun label(value: CharSequence, size: Float, color: Int = ink, bold: Boolean = false) =
        TextView(host).apply {
            text = value
            textSize = size
            setTextColor(color)
            includeFontPadding = false
            if (bold) typeface = medium
        }

    private fun icon(res: Int, color: Int, padding: Int = 0) = ImageView(host).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(color)
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    private fun LinearLayout.cell(v: View, top: Int = 0, width: Int = MATCH_PARENT, height: Int = WRAP_CONTENT, weight: Float = 0f, start: Int = 0) {
        addView(v, LinearLayout.LayoutParams(width, height, weight).apply {
            topMargin = dp(top)
            marginStart = dp(start)
        })
    }

    private fun action(id: Int, primary: Boolean = false, onTap: () -> Unit): TextView {
        return label(host.getString(id), 15f, if (primary) onAccent else accent, true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(9), dp(10), dp(9), dp(10))
            background = ripple(if (primary) accent else soft)
            setOnClickListener { onTap() }
            setAccessibilityDelegate(object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                }
            })
        }
    }

    private fun body(title: Int, glyph: Int = R.drawable.ic_baseline_fingerprint_24): LinearLayout {
        val content = box().apply { setPadding(dp(22), dp(22), dp(22), dp(20)) }
        val heading = box(true)
        heading.cell(icon(glyph, accent, 9).apply { background = shape(soft, 14) }, width = dp(44), height = dp(44))
        heading.cell(label(host.getString(title), 21f, ink, true), width = 0, weight = 1f, start = 12)
        content.cell(heading)
        return content
    }

    private fun render(content: LinearLayout) {
        val root = box().apply {
            background = shape(surface, 26)
            clipToOutline = true
        }
        root.cell(ScrollView(host).apply {
            isVerticalScrollBarEnabled = false
            addView(content, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        sheet?.setContentView(root)
    }

    private fun close() = sheet?.dismiss()

    private fun problem(reason: Int, retry: PinTarget? = null) {
        val panel = body(R.string.hy2_pin_failed, R.drawable.ic_baseline_info_24)
        panel.cell(label(host.getString(reason), 15f, secondary), 16)
        val actions = box(true)
        actions.cell(action(if (retry == null) R.string.hy2_pin_done else android.R.string.cancel) { close() }, width = 0, weight = 1f)
        if (retry != null) actions.cell(action(R.string.hy2_pin_retry, true) { fetch(retry) }, width = 0, weight = 1f, start = 10)
        panel.cell(actions, 20)
        render(panel)
    }

    private fun identity(panel: LinearLayout, target: PinTarget) {
        panel.cell(label(target.title, 17f, ink, true), 18)
        panel.cell(label(target.address, 14f, secondary).apply { textDirection = View.TEXT_DIRECTION_LTR }, 4)
        if (target.serverName != target.address.substringBeforeLast(':').removeSurrounding("[", "]")) {
            panel.cell(label(host.getString(R.string.hy2_pin_name) + " · " + target.serverName, 13f, secondary), 4)
        }
    }

    private fun fetch(target: PinTarget) {
        val dialog = sheet ?: return
        val panel = body(R.string.hy2_pin_fetching)
        identity(panel, target)
        panel.cell(ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(accent)
        }, 18, height = dp(8))
        panel.cell(label(host.getString(R.string.hy2_pin_wait), 14f, secondary), 14)
        panel.cell(action(android.R.string.cancel) { close() }, 20)
        render(panel)
        work = fragment.lifecycleScope.launch {
            try {
                val result = target.fetch()
                if (sheet === dialog && dialog.isShowing) showResult(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PinProblem) {
                if (sheet === dialog && dialog.isShowing) {
                    problem(e.reason, target.takeIf { e.reason == R.string.hy2_pin_network })
                }
            } catch (_: Exception) {
                if (sheet === dialog && dialog.isShowing) problem(R.string.hy2_pin_network, target)
            }
        }
    }

    private fun showResult(result: PinResult) {
        val panel = body(R.string.hy2_pin_title)
        identity(panel, result.target)
        val (message, tint) = when {
            !result.valid -> R.string.hy2_pin_invalid to warning
            result.match == PinMatch.CHANGED -> R.string.hy2_pin_changed to warning
            result.needsCheck -> R.string.hy2_pin_unknown to warning
            result.match == PinMatch.SAME -> R.string.hy2_pin_matched to success
            result.verified -> R.string.hy2_pin_trusted to success
            else -> R.string.hy2_pin_unknown to warning
        }
        val state = label(host.getString(message), 13f, tint, true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = shape(ColorUtils.blendARGB(surface, tint, .11f), 16)
        }
        panel.cell(state, 12, width = WRAP_CONTENT)
        val tile = box().apply {
            background = shape(soft, 18)
            setPadding(dp(16), dp(4), dp(6), dp(15))
        }
        val top = box(true)
        top.cell(label("SHA-256", 13f, accent, true).apply { letterSpacing = .06f }, width = 0, weight = 1f)
        top.cell(icon(R.drawable.ic_content_copy, accent, 14).apply {
            contentDescription = host.getString(R.string.hy2_pin_copy)
            background = ripple(Color.TRANSPARENT)
            setOnClickListener {
                val clipboard = host.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("SHA-256", result.hex))
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(host, R.string.hy2_pin_copied, Toast.LENGTH_SHORT).show()
            }
        }, width = dp(48), height = dp(48))
        tile.cell(top)
        val grouped = result.hex.uppercase(Locale.ROOT).chunked(16).joinToString("\n") {
            it.chunked(4).joinToString(" ")
        }
        tile.cell(label(grouped, 16f).apply {
            typeface = Typeface.MONOSPACE
            textDirection = View.TEXT_DIRECTION_LTR
            setLineSpacing(dp(5).toFloat(), 1f)
            setTextIsSelectable(true)
            setPadding(0, 0, dp(10), 0)
        })
        panel.cell(tile, 14)
        val expiry = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(result.expires * 1000L))
        panel.cell(label(host.getString(R.string.hy2_pin_valid_until, expiry), 13f, secondary), 10)
        val blocked = result.blocked
        if (blocked != null) {
            panel.cell(label(host.getString(blocked), 14f, secondary), 12)
            panel.cell(action(R.string.hy2_pin_done, true) { close() }, 18)
            render(panel)
            return
        }
        val notes = buildList {
            when {
                result.match == PinMatch.CHANGED -> add(R.string.hy2_pin_replace)
                result.needsCheck -> add(R.string.hy2_pin_warning)
                else -> add(R.string.hy2_pin_renew)
            }
            if (result.skipsVerification) add(R.string.hy2_pin_local)
            add(R.string.hy2_pin_hint)
        }
        panel.cell(label(notes.joinToString("\n") { host.getString(it) }, 14f, secondary).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
        }, 12)
        val fillTitle = when {
            result.match == PinMatch.CHANGED -> R.string.hy2_pin_overwrite
            result.skipsVerification -> R.string.hy2_pin_enable
            else -> R.string.hy2_pin_fill
        }
        var confirmed = false
        val fillButton = action(fillTitle, true) {
            if (result.blocked == null && (!result.needsCheck || confirmed) && result.target.isCurrent()) {
                fill(result.valueToFill)
                close()
            } else {
                problem(result.blocked ?: R.string.hy2_pin_conflict)
            }
        }
        if (result.needsCheck) {
            val inactive = ColorUtils.blendARGB(surface, secondary, .12f)
            fun setConfirmed(value: Boolean) {
                confirmed = value
                fillButton.isEnabled = value
                fillButton.background = if (value) ripple(accent) else shape(inactive, 15)
                fillButton.setTextColor(if (value) onAccent else Theme.resolveReadableThemeColor(host, secondary, inactive))
            }
            setConfirmed(false)
            panel.cell(CheckBox(host).apply {
                setText(R.string.hy2_pin_confirm)
                setTextColor(ink)
                textSize = 14f
                buttonTintList = ColorStateList.valueOf(accent)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked -> setConfirmed(checked) }
            }, 4)
        }
        val buttons = box(true)
        buttons.cell(action(android.R.string.cancel) { close() }, width = 0, weight = 1f)
        buttons.cell(fillButton, width = 0, weight = 1.55f, start = 10)
        panel.cell(buttons, if (result.needsCheck) 8 else 20)
        render(panel)
    }
}
