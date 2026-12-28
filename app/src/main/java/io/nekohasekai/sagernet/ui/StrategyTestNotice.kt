package io.nekohasekai.sagernet.ui

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme

/** Use the same anchor as the home screen so the connection button stays accessible. */
internal fun MainActivity.strategyTestNotice(speed: Boolean): Snackbar {
    val surface = getColorAttr(com.google.android.material.R.attr.colorSurface)
    val ink = getColorAttr(android.R.attr.textColorPrimary)
    val secondary = getColorAttr(android.R.attr.textColorSecondary)
    val title = getString(R.string.strategy_manual_test_title)
    val message = SpannableStringBuilder(title).apply {
        setSpan(StyleSpan(Typeface.BOLD), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(RelativeSizeSpan(1.18f), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(ForegroundColorSpan(ink), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
        append('\n')
        append(getString(if (speed) R.string.strategy_speed_test_hint else R.string.strategy_latency_test_hint))
    }
    val bar = snackbar(message).setDuration(5_000).setTextColor(secondary)
    bar.view.background = GradientDrawable().apply {
        setColor(surface)
        cornerRadius = dp2px(23).toFloat()
        setStroke(dp2px(1), ColorUtils.blendARGB(surface, ink, .12f))
    }
    bar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).apply {
        val info = ContextCompat.getDrawable(context, R.drawable.ic_baseline_info_24)?.mutate()
        info?.setTint(Theme.resolveReadableThemeColor(context, 0xFF2563EB.toInt(), surface, 3.0))
        setCompoundDrawablesRelativeWithIntrinsicBounds(info, null, null, null)
        compoundDrawablePadding = dp2px(12)
    }
    bar.setAction(R.string.close) { }
    bar.view.findViewById<TextView>(com.google.android.material.R.id.snackbar_action).apply {
        contentDescription = text
        text = ""
        val close = ContextCompat.getDrawable(context, R.drawable.ic_navigation_close)?.mutate()
        close?.setTint(secondary)
        setCompoundDrawablesRelativeWithIntrinsicBounds(close, null, null, null)
        minWidth = dp2px(48)
    }
    return bar
}
