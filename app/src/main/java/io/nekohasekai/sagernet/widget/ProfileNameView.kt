// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.AttributeSet
import android.util.LruCache
import android.view.View
import com.google.android.material.textview.MaterialTextView

/** Keep the card's original text style and one-line width allocation. Only fit the label. */
class ProfileNameView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : MaterialTextView(context, attrs) {
    private data class LabelKey(
        val name: String, val hint: Int, val width: Int, val size: Float,
        val face: Typeface?, val spacing: Float,
    )

    private companion object {
        val labels = LruCache<LabelKey, String>(256)
        const val GROUP_SCALE = 0.86f
    }

    private val widths = object : ProfileNameFitter.Width {
        override fun measure(text: String) = paint.measureText(text)
        override fun prefix(text: String, width: Float) = paint.breakText(text, true, width, null)
    }
    private var bound = false
    private var formatting = false
    private var name = ""
    private var difference = -1
    private var group: String? = null
    private var groupColor = 0
    private var lastWidth = Int.MIN_VALUE
    private var lastSize = 0f

    fun bindName(raw: String, hint: Int, groupLabel: String?, color: Int) {
        if (bound && name == raw && difference == hint && group == groupLabel && groupColor == color) return
        bound = true
        name = raw
        difference = hint
        group = groupLabel
        groupColor = color
        lastWidth = Int.MIN_VALUE
        contentDescription = if (groupLabel == null) raw else "$raw · $groupLabel"
        requestLayout()
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        if (!formatting && bound) {
            bound = false
            name = ""
            difference = -1
            group = null
            groupColor = 0
            lastWidth = Int.MIN_VALUE
            contentDescription = null
        }
        super.setText(text, type)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Both layouts give this weighted child the remaining width, after the result and controls.
        if (bound) {
            val available = View.MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            if (lastWidth != available || lastSize != textSize) {
                val label = formatName(available)
                if (label !is String || text != label) {
                    formatting = true
                    try {
                        text = label
                    } finally {
                        formatting = false
                    }
                }
                lastWidth = available
                lastSize = textSize
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun formatName(available: Int): CharSequence {
        val suffix = group?.let { "  · $it" }
        val reserved = if (suffix == null) 0 else
            (widths.measure(suffix) * GROUP_SCALE + 1).toInt().coerceAtMost(available / 3)
        val width = available - reserved
        val label = if (difference < 0 || width <= 0 || name.length > ProfileNameFitter.LIMIT) name else {
            val key = LabelKey(name, difference, width, textSize, typeface, letterSpacing)
            labels.get(key) ?: ProfileNameFitter.fit(name, difference, width, widths).also { labels.put(key, it) }
        }
        if (suffix == null) return label
        // Preserve the existing styled group suffix on the compact All Groups page.
        return SpannableStringBuilder(label).apply {
            val start = length
            val tail = if (difference < 0 || reserved <= 0 || widths.measure(label) > width) suffix else
                TextUtils.ellipsize(suffix, paint, (available - widths.measure(label)) / GROUP_SCALE, TextUtils.TruncateAt.END)
            append(tail)
            setSpan(ForegroundColorSpan(groupColor), start, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(GROUP_SCALE), start, length, SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
