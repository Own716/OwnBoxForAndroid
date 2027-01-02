// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import android.transition.ChangeBounds
import android.transition.TransitionManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.motion.SmoothMotion
import io.nekohasekai.sagernet.utils.Theme
import kotlin.math.roundToInt

/** Non-modal batch controls. Only the node list owns individual diagnostics. */
internal class LatencyPanel(
    private val host: FrameLayout,
    private val anchor: View?,
    private val batch: LatencyBatch,
    title: String,
    initiallyExpanded: Boolean,
    private val onAction: (Action) -> Unit,
    private val animateEnter: Boolean = true,
) : ScrollView(host.context) {
    enum class Action { STOP, BACKGROUND, FASTEST, SORT, RETRY, DISMISS }

    private fun dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()
    private fun str(id: Int, vararg args: Any) = context.getString(id, *args)
    private val surface = context.getColorAttr(com.google.android.material.R.attr.colorSurface)
    private val ink = context.getColorAttr(android.R.attr.textColorPrimary)
    private val secondary = context.getColorAttr(android.R.attr.textColorSecondary)
    private val accent = Theme.getPrimaryColor(context)
    // Blending may round opaque alpha down to 254. Contrast needs the final opaque surface.
    private val tint = when {
        Theme.isBlackTheme(context) || Theme.isWhiteTheme(context) || Theme.isLightGrayTheme(context) -> 0f
        Theme.usingNightMode(context) -> .16f
        else -> .10f
    }
    private val tinted = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(surface, accent, tint), 255)
    private val dark = ColorUtils.calculateLuminance(tinted) < .4
    // Lift the floating panel off a black list without washing out tinted themes.
    private val card = if (dark) {
        val lift = if (Theme.isBlackTheme(context)) .115f else .048f
        ColorUtils.setAlphaComponent(ColorUtils.blendARGB(tinted, ink, lift), 255)
    } else tinted
    private val good = if (dark) 0xFF77E2AA.toInt() else 0xFF157347.toInt()
    private val bad = if (dark) 0xFFFF9693.toInt() else 0xFFB62C36.toInt()
    private val warm = if (dark) 0xFFFFC85C.toInt() else 0xFF995500.toInt()
    private val muted = ColorUtils.blendARGB(card, ink, .13f)
    private val actionInk = Theme.resolveReadableThemeColor(context, accent, card)
    private val primaryFill = Theme.resolveReadableThemeColor(context, accent, card, 3.0)
    private val onPrimary = Theme.resolveOnPrimaryColor(context, primaryFill)
    private var lastSince: Long? = null
    private val lastTick = object : Runnable {
        override fun run() {
            if (exiting || !batch.waitingForLast) return
            val seconds = (SystemClock.elapsedRealtime() - (lastSince ?: return)) / 1000L
            caption.text = str(R.string.latency_panel_last, batch.finished, batch.total, seconds)
            postDelayed(this, 1000)
        }
    }
    private var elapsed = 0L
    var expanded = false
        private set
    private var exiting = false
    private var refreshQueued = false
    private var maxPanelHeight = Int.MAX_VALUE
    private val root = column()
    private val body = column()
    private val actions = LinearLayout(context)
    private val header = line()
    private val caption = label("", 13f, secondary)
    private val skippedNotice = label("", 13f, secondary).apply { isVisible = false }
    private val toggle = icon(R.drawable.ic_baseline_expand_more_24, R.string.latency_panel_expand)
    private val close = icon(R.drawable.ic_navigation_close, R.string.stop)
    private val progress = View(context)
    private val progressRail = FrameLayout(context)
    private val metrics = line()
    private val counts = listOf(good, bad, secondary).map { label("0", 21f, it, true) }
    private val third = label("", 12f, secondary)
    private val refreshTask = Runnable { refreshQueued = false; render() }
    private val relayout = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> position() }
    private val chart = DistributionView(context, batch.buckets, good, if (dark) warm else 0xFFF4A528.toInt(), bad, secondary)
    private val details = column()
    private val plotHeading = line()
    private val median = label("", 12f, secondary)
    private val legend = line()
    private val latencyGroups = listOf(good, warm, bad).map { label("", 11f, it, true) }
    private val footer = column()
    private val page: View? = host.findViewById(R.id.group_pager)
    private val oldBottom = page?.paddingBottom ?: 0

    init {
        isClickable = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        elevation = dp(7).toFloat()
        background = shape(card, 24).apply {
            if (dark) setStroke(dp(1), ColorUtils.blendARGB(card, ink, .20f))
        }
        clipToOutline = true
        root.setPadding(dp(16), dp(10), dp(16), dp(14))
        addView(root, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(header)
        val watch = ImageView(context).apply {
            setImageResource(R.drawable.solar_stopwatch_linear)
            setColorFilter(actionInk)
        }
        header.addView(watch, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) })
        val text = column()
        val headline = label(title, 16f, ink, true)
        headline.maxLines = 1
        headline.ellipsize = TextUtils.TruncateAt.END
        text.addView(headline)
        text.addView(caption)
        text.setPadding(0, dp(4), 0, dp(4))
        text.setOnClickListener { toggle() }
        header.addView(text, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(close, LinearLayout.LayoutParams(dp(44), dp(48)))
        header.addView(toggle, LinearLayout.LayoutParams(dp(44), dp(48)))
        toggle.rotation = 180f
        toggle.setOnClickListener { toggle() }
        close.isVisible = false
        close.setOnClickListener { onAction(Action.DISMISS) }
        progressRail.background = shape(muted, 3)
        progress.background = shape(accent, 3)
        progress.pivotX = 0f
        progressRail.addView(progress, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(progressRail, LinearLayout.LayoutParams(MATCH_PARENT, dp(5)).apply { topMargin = dp(7) })
        root.addView(skippedNotice, space(9))
        root.addView(actions, space(12))
        root.addView(body)
        body.isVisible = false
        body.addView(metrics, space(16))
        counts.forEachIndexed { i, count ->
            val cell = column()
            cell.addView(count)
            cell.addView(when (i) {
                0 -> label(str(R.string.latency_panel_success), 12f, secondary)
                1 -> label(str(R.string.latency_panel_failure), 12f, secondary)
                else -> third
            })
            metrics.addView(cell, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        body.addView(details)
        plotHeading.addView(label(str(R.string.latency_panel_chart), 14f, actionInk, true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        plotHeading.addView(median)
        details.addView(plotHeading, space(16))
        details.addView(chart, LinearLayout.LayoutParams(MATCH_PARENT, dp(88)))
        latencyGroups.forEachIndexed { i, item ->
            item.gravity = when (i) { 0 -> Gravity.START; 1 -> Gravity.CENTER; else -> Gravity.END }
            legend.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        details.addView(legend, space(5))
        body.addView(footer)
        showActions()
        host.addView(this, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            marginStart = dp(12); marginEnd = dp(12)
        })
        host.addOnLayoutChangeListener(relayout)
        anchor?.addOnLayoutChangeListener(relayout)
        position()
        if (initiallyExpanded) toggle() else render()
        if (batch.complete) {
            completed()
        } else if (animateEnter && !initiallyExpanded && SmoothMotion.isEnabled()) {
            alpha = 0f
            translationY = dp(16).toFloat()
            animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(SmoothMotion.smoothOutInterpolator).start()
        }
    }

    private fun space(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun line() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun label(value: String, sp: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun icon(drawable: Int, description: Int) = ImageButton(context).apply {
        setImageResource(drawable)
        contentDescription = str(description)
        setColorFilter(secondary)
        background = RippleDrawable(ColorStateList.valueOf(muted), null, shape(ink, 24))
        setPadding(dp(9), dp(10), dp(9), dp(10))
    }

    private fun button(value: String, action: Action, filled: Boolean) =
        label(value, 13f, if (filled) onPrimary else actionInk, true).apply {
            gravity = Gravity.CENTER
            val bg = shape(if (filled) primaryFill else card, 26)
            if (!filled) bg.setStroke(dp(1), ColorUtils.blendARGB(card, actionInk, .55f))
            background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 36)), bg, null)
            minHeight = dp(42)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { onAction(action) }
        }

    private fun showActions() {
        actions.removeAllViews()
        val buttons = buildList {
            if (!batch.complete) {
                add(button(str(R.string.latency_panel_background), Action.BACKGROUND, false))
                add(button(str(R.string.stop), Action.STOP, true))
            } else {
                if (batch.success > 0) {
                    add(button(str(R.string.latency_panel_fastest), Action.FASTEST, true))
                    add(button(str(R.string.latency_panel_sort), Action.SORT, false))
                }
                if (batch.failures.isNotEmpty()) {
                    add(button(str(R.string.latency_panel_retry, batch.failures.size), Action.RETRY, batch.success == 0))
                }
            }
        }
        actions.isVisible = buttons.isNotEmpty()
        val maxPanelWidth = minOf(resources.displayMetrics.widthPixels, dp(560))
        val stack = buttons.sumOf { it.paint.measureText(it.text.toString()).toDouble() + dp(28) } >
            maxPanelWidth - dp(48)
        actions.orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        buttons.forEachIndexed { index, b ->
            val lp = if (stack) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                else LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
            if (index != 0) {
                if (stack) lp.topMargin = dp(6) else lp.marginStart = dp(7)
            }
            actions.addView(b, lp)
        }
    }

    private fun position() {
        if (exiting || host.height <= 0) return
        val margin = if (anchor != null && anchor.isLaidOut && anchor.top > 0) {
            val a = IntArray(2)
            val b = IntArray(2)
            anchor.getLocationInWindow(a)
            host.getLocationInWindow(b)
            (b[1] + host.height - a[1]).coerceAtLeast(dp(10))
        } else dp(104)
        val lp = layoutParams as FrameLayout.LayoutParams
        val cap = (host.height - margin - dp(8)).coerceAtLeast(dp(104))
        val clampedMargin = margin.coerceAtMost((host.height - cap).coerceAtLeast(0))
        if (lp.bottomMargin != clampedMargin || maxPanelHeight != cap) {
            maxPanelHeight = cap
            lp.bottomMargin = clampedMargin
            layoutParams = lp
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val maxWidth = dp(560)
        val widthSpec = if (widthMode != MeasureSpec.UNSPECIFIED && availableWidth > maxWidth) {
            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.EXACTLY)
        } else {
            widthMeasureSpec
        }
        val cap = minOf(maxPanelHeight, MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Keep the last node reachable behind the compact card.
        if (!exiting) {
            val reserved = if (expanded) root.top + body.top + dp(14) else h
            page?.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, oldBottom + reserved)
        }
    }

    private fun toggle() {
        if (exiting) return
        if (isLaidOut && SmoothMotion.isEnabled()) {
            TransitionManager.beginDelayedTransition(host, ChangeBounds().apply {
                addTarget(this@LatencyPanel)
                duration = 210
                interpolator = SmoothMotion.smoothOutInterpolator
            })
        }
        expanded = !expanded
        body.isVisible = expanded
        toggle.contentDescription = str(if (expanded) R.string.latency_panel_collapse else R.string.latency_panel_expand)
        val degrees = if (expanded) 0f else 180f
        if (isLaidOut && SmoothMotion.isEnabled()) toggle.animate().rotation(degrees).setDuration(200).start()
        else toggle.rotation = degrees
        scrollTo(0, 0)
        render()
    }

    fun onBack(): Boolean {
        if (expanded) toggle() else if (batch.complete) onAction(Action.DISMISS) else return false
        return true
    }

    fun refresh() {
        if (!refreshQueued && !exiting && !batch.complete) {
            refreshQueued = true
            postDelayed(refreshTask, 120)
        }
    }

    private fun render() {
        elapsed = batch.elapsedSeconds(SystemClock.elapsedRealtime())
        val first = batch.fastest.firstOrNull()
        if (batch.complete && !skippedNotice.isVisible && (batch.strategySkipped > 0 || batch.tcpUnsupported > 0)) {
            skippedNotice.text = buildList {
                if (batch.strategySkipped > 0) add(str(R.string.strategy_test_skipped, batch.strategySkipped))
                if (batch.tcpUnsupported > 0) add(str(R.string.latency_tcp_skipped_hint, batch.tcpUnsupported))
            }.joinToString("\n")
            if (batch.strategySkipped > 0) {
                val info = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_baseline_info_24)?.mutate()
                info?.setTint(secondary)
                info?.setBounds(0, 0, dp(17), dp(17))
                skippedNotice.setCompoundDrawablesRelative(info, null, null, null)
                skippedNotice.compoundDrawablePadding = dp(6)
            }
            skippedNotice.isVisible = true
        }
        caption.text = when {
            !batch.complete && batch.total == 0 -> str(R.string.connection_test_testing)
            batch.total == 0 -> str(R.string.latency_panel_empty)
            !batch.complete -> str(R.string.latency_panel_progress, batch.finished, batch.total, batch.success)
            else -> buildString {
                append(str(R.string.latency_panel_done, batch.success, batch.failures.size))
                if (batch.skipped > 0) append(" · ").append(str(R.string.latency_panel_skipped)).append(' ').append(batch.skipped + batch.strategySkipped)
                append('\n')
                append(if (elapsed == 0L) str(R.string.latency_panel_under_second) else str(R.string.latency_panel_seconds, elapsed))
                if (first != null) append(" · ").append(str(R.string.latency_panel_quickest, first.ms))
            }
        }
        progress.scaleX = if (batch.total > 0) batch.finished.toFloat() / batch.total else 0f
        if (batch.waitingForLast && lastSince == null) {
            lastSince = SystemClock.elapsedRealtime()
            postDelayed(lastTick, 1000)
        }

        if (!expanded) return
        counts[0].text = batch.success.toString()
        counts[1].text = batch.failures.size.toString()
        counts[2].text = (if (batch.complete) batch.skipped + batch.strategySkipped else batch.total - batch.finished).toString()
        third.setText(if (batch.complete) R.string.latency_panel_skipped else R.string.latency_panel_remaining)
        details.isVisible = batch.success > 0
        if (batch.success > 0) {
            chart.invalidate()
            val quick = batch.buckets[0] + batch.buckets[1]
            val medium = (2..5).sumOf { batch.buckets[it] }
            latencyGroups[0].text = str(R.string.latency_panel_range_low) + " · " + quick
            latencyGroups[1].text = str(R.string.latency_panel_range_mid) + " · " + medium
            latencyGroups[2].text = str(R.string.latency_panel_range_high) + " · " + (batch.success - quick - medium)
        }
    }

    fun completed() {
        removeCallbacks(lastTick)
        removeCallbacks(refreshTask)
        footer.removeAllViews()
        elapsed = batch.elapsedSeconds(SystemClock.elapsedRealtime())
        close.isVisible = true
        close.contentDescription = str(R.string.close)
        val highlight = when {
            batch.success > 0 -> good
            batch.failures.isNotEmpty() -> bad
            else -> secondary
        }
        (header.getChildAt(0) as ImageView).setColorFilter(highlight)
        progress.background = shape(if (batch.success > 0) primaryFill else highlight, 3)
        showActions()
        render()
        val tested = batch.success + batch.failures.size
        if (tested > 0) {
            val rate = str(R.string.latency_panel_rate, (100.0 * batch.success / tested).roundToInt())
            median.text = listOfNotNull(rate, batch.median()?.let { str(R.string.latency_panel_median, it) }).joinToString(" · ")
        }
        if (batch.failures.isNotEmpty()) {
            val names = listOf(R.string.latency_panel_timeout, R.string.latency_panel_dns,
                R.string.latency_panel_refused, R.string.latency_panel_other)
            val reasons = names.mapIndexedNotNull { i, id ->
                batch.causes[i].takeIf { it > 0 }?.let { str(id) + " " + it }
            }
            footer.addView(label(str(R.string.latency_panel_errors) + "   " + reasons.joinToString(" · "), 13f, bad), space(12))
        }
        if (batch.fastest.isNotEmpty()) {
            footer.addView(label(str(R.string.latency_panel_top), 14f, actionInk, true), space(15))
            batch.fastest.forEachIndexed { i, hit ->
                val row = line()
                row.addView(label((i + 1).toString(), 13f, secondary), LinearLayout.LayoutParams(dp(23), WRAP_CONTENT))
                row.addView(label(hit.name, 14f, ink).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.addView(label("  " + hit.ms + " ms", 14f, when {
                    hit.ms <= 100 -> good
                    hit.ms <= 300 -> warm
                    else -> bad
                }, true))
                footer.addView(row, space(10))
            }
        }
    }

    fun dismiss(animated: Boolean) {
        if (exiting) return
        exiting = true
        TransitionManager.endTransitions(host)
        removeCallbacks(lastTick)
        removeCallbacks(refreshTask)
        host.removeOnLayoutChangeListener(relayout)
        anchor?.removeOnLayoutChangeListener(relayout)
        page?.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, oldBottom)
        animate().cancel()
        if (animated && SmoothMotion.isEnabled() && isShown) {
            animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(165)
                .setInterpolator(SmoothMotion.smoothInInterpolator).withEndAction { host.removeView(this) }.start()
        } else host.removeView(this)
    }

    private class DistributionView(
        context: Context, val bins: IntArray, val low: Int, val mid: Int, val high: Int, val ink: Int,
    ) : View(context) {
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 11f * resources.displayMetrics.density
        }

        override fun onDraw(canvas: Canvas) {
            val step = width / bins.size.toFloat()
            val unit = brush.textSize
            val axis = height - unit * 1.65f
            brush.color = ink
            brush.alpha = 55
            canvas.drawLine(0f, axis, width.toFloat(), axis, brush)
            val max = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
            bins.forEachIndexed { i, n ->
                val x = step * (i + .5f)
                if (n > 0) {
                    val y = axis - (axis - unit * 1.6f) * n / max
                    brush.color = when (i) { in 0..1 -> low; in 2..5 -> mid; else -> high }
                    canvas.drawRoundRect(x - step * .32f, y, x + step * .32f, axis, unit * .25f, unit * .25f, brush)
                    brush.color = ink
                    canvas.drawText(n.toString(), x, y - unit * .25f, brush)
                }
            }
            brush.color = ink
            canvas.drawText("0", unit * .5f, height - unit * .3f, brush)
            canvas.drawText("100", step * 2, height - unit * .3f, brush)
            canvas.drawText("300", step * 6, height - unit * .3f, brush)
            canvas.drawText("1s", step * 8, height - unit * .3f, brush)
            canvas.drawText("2s+", step * 9.45f, height - unit * .3f, brush)
        }
    }
}
