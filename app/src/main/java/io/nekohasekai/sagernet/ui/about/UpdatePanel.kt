// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import io.nekohasekai.sagernet.utils.Theme

internal fun updateLines(markdown: String): List<String> {
    val lines = markdown.lines().map { it.trim() }
    return lines.asSequence().filterIndexed { index, text ->
        !(text.startsWith("|") && lines.getOrNull(index + 1)?.matches(Regex("""[| :\-]+""")) == true)
    }
    .filter { it.isNotBlank() && !it.startsWith('#') && !it.startsWith("| ---") }
    .mapNotNull { line ->
        if (line.startsWith('|')) {
            val cells = line.trim('|').split('|').map { it.trim() }
            if (cells.all { it.all { c -> c == '-' || c == ':' } }) null
            else cells.joinToString("  ·  ")
        } else line.removePrefix("- ").removePrefix("* ")
    }
    .map { it.replace("**", "").replace("\u0060", "").replace(Regex("""\[([^]]+)]\([^)]+\)"""), "$1") }
    .toList()
}

internal class UpdatePanel(context: Context) : LinearLayout(context) {
    private val ink = ContextCompat.getColor(context, R.color.about_primary)
    private val muted = ContextCompat.getColor(context, R.color.about_secondary)
    private val inset = ContextCompat.getColor(context, R.color.about_inset)
    private val accent = Theme.resolveReadableThemeColor(context, Theme.getPrimaryColor(context), inset)
    private val onAccent = if (ColorUtils.calculateContrast(Color.WHITE, accent) >= 4.5) Color.WHITE else Color.BLACK
    private val title = label(19f, ink, true)
    private val version = label(14f, muted)
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroller = object : ScrollView(context) {
        override fun onMeasure(w: Int, h: Int) {
            val limit = (resources.displayMetrics.heightPixels * .45f).toInt()
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(minOf(limit, MeasureSpec.getSize(h)
                .takeIf { it > 0 } ?: limit), MeasureSpec.AT_MOST))
        }
    }
    private val buttons = LinearLayout(context)
    private val bar = LinearProgressIndicator(context).apply {
        setIndicatorColor(accent)
        trackColor = ColorUtils.blendARGB(inset, accent, .13f)
        trackThickness = dp2px(7)
        trackCornerRadius = dp2px(4)
        max = 1000
    }
    private val info = label(13f, muted)
    private val progress = label(17f, accent, true)
    private val percent = label(17f, ink, true)

    init {
        orientation = VERTICAL
        setPadding(dp2px(22), dp2px(22), dp2px(22), dp2px(20))
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp2px(50), dp2px(50)))
        header.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title)
            addView(version, params(3))
        }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp2px(12) })
        addView(header)
        scroller.addView(body)
        addView(scroller, params(17).apply { weight = 1f })
        addView(buttons, params(18))
    }

    private fun params(top: Int = 0) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp2px(top) }

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(dp2px(2).toFloat(), 1f)
        includeFontPadding = false
    }

    fun screen(heading: Int, subtitle: String) {
        title.setText(heading)
        version.text = subtitle
        body.removeAllViews()
        buttons.removeAllViews()
        scroller.scrollTo(0, 0)
    }

    fun message(text: String) {
        body.addView(label(14f, muted).apply { this.text = text }, params(if (body.childCount == 0) 0 else 12))
    }

    fun details(item: UpdateRelease, current: String) {
        val metadata = listOfNotNull(
            context.getString(R.string.upd_current, current),
            item.abi,
            item.size.takeIf { it > 0 }?.let { size(it) }
        )
        message(metadata.joinToString("   ·   "))
        val lines = updateLines(item.notes)
        if (lines.isEmpty()) return
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            val padding = dp2px(15)
            setPadding(padding, padding, padding, padding)
            background = GradientDrawable().apply {
                cornerRadius = dp2px(17).toFloat()
                setColor(inset)
            }
        }
        card.addView(label(15f, ink, true).apply { setText(R.string.upd_notes) })
        val notes = label(14f, ink).apply { setLineSpacing(dp2px(4).toFloat(), 1f) }
        card.addView(notes, params(9))
        val more = label(14f, accent, true).apply { minHeight = dp2px(42); gravity = Gravity.CENTER_VERTICAL }
        var expanded = false
        fun render() {
            notes.text = if (expanded) lines.joinToString("\n\n") else lines.joinToString("\n")
            notes.maxLines = if (expanded) Int.MAX_VALUE else 5
            notes.ellipsize = if (expanded) null else android.text.TextUtils.TruncateAt.END
            more.setText(if (expanded) R.string.upd_less else R.string.upd_more)
        }
        render()
        if (item.notes.length > 90 || lines.size > 2) {
            card.addView(more, params(4))
            more.attachSmoothPress(.98f)
            more.setOnClickListener {
                expanded = !expanded
                render()
                if (!expanded) scroller.scrollTo(0, 0)
            }
        }
        body.addView(card, params(14))
    }

    fun busy() {
        bar.isIndeterminate = true
        body.addView(bar, params(4))
    }

    fun transfer() {
        (progress.parent as? LinearLayout)?.removeAllViews()
        body.addView(LinearLayout(context).apply {
            addView(progress, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(percent)
        }, params(5))
        body.addView(bar, params(12))
        body.addView(info, params(11))
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    fun update(done: Long, total: Long, speed: Long) {
        progress.text = if (total > 0) "${size(done)} / ${size(total)}" else size(done)
        percent.text = if (total > 0) "${done * 100 / total}%" else ""
        bar.isIndeterminate = total <= 0
        if (total > 0) bar.setProgressCompat((done * 1000 / total).toInt(), false)
        info.text = when {
            speed <= 0 -> context.getString(R.string.upd_queued)
            done >= total -> "${size(speed)}/s"
            else -> "${size(speed)}/s   ·   " + context.getString(R.string.upd_remaining,
                DateUtils.formatElapsedTime((total - done + speed - 1) / speed))
        }
    }

    fun verified() {
        body.addView(label(14f, accent, true).apply {
            text = "✓  " + context.getString(R.string.upd_verified)
        }, params(2))
        message(context.getString(R.string.upd_warning))
    }

    fun action(id: Int, primary: Boolean = false, click: () -> Unit) {
        val button = MaterialButton(context).apply {
            setText(id)
            isAllCaps = false
            textSize = 14f
            minHeight = dp2px(48)
            setPadding(dp2px(6), dp2px(9), dp2px(6), dp2px(9))
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp2px(24)
            backgroundTintList = ColorStateList.valueOf(if (primary) accent else inset)
            setTextColor(if (primary) onAccent else ink)
            stateListAnimator = null
            elevation = 0f
            attachSmoothPress(.97f)
            setOnClickListener { click() }
        }
        buttons.addView(button, LayoutParams(0, WRAP_CONTENT, 1f).apply {
            if (buttons.childCount > 0) marginStart = dp2px(10)
        })
    }
}
