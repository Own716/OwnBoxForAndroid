package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PersistableBundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.fmt.NodeJson
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr

private val jsonToken = Regex("""("(?:[^"\\]++|\\.)*+")(\s*:)?|\b(?:true|false|null|-?\d+(?:\.\d+)?)\b""")

private fun highlightJson(source: String, dark: Boolean): CharSequence {
    if (source.length > 32000) return source
    val colors = if (dark) intArrayOf(0x9DCBFF, 0x92DFC2, 0xE2B7FF)
        else intArrayOf(0x235B9D, 0x137357, 0x8642A2)
    return SpannableString(source).apply {
        jsonToken.findAll(source).forEach { match ->
            val kind = when {
                match.groups[2] != null -> 0
                match.groups[1] != null -> 1
                else -> 2
            }
            val range = match.groups[1]?.range ?: match.range
            setSpan(ForegroundColorSpan(colors[kind] or Color.BLACK),
                range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

internal fun nodeClip(full: String): ClipData = ClipData.newPlainText("OwnBox JSON", full).apply {
    if (Build.VERSION.SDK_INT >= 24) {
        description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
}

internal fun showNodeJson(context: Context, name: String, json: NodeJson) {
    val fg = context.getColorAttr(android.R.attr.textColorPrimary)
    val dim = context.getColorAttr(android.R.attr.textColorSecondary)
    val dark = ColorUtils.calculateLuminance(fg) > .5
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp2px(18), dp2px(20), dp2px(18), 0)
    }
    fun label(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(color)
    }
    body.addView(label(21f, fg).apply {
        text = name
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    body.addView(label(13f, dim).apply {
        setText(R.string.node_json_hint)
        setPadding(0, dp2px(6), 0, dp2px(14))
    })
    fun mono(color: Int) = label(12f, color).apply {
        typeface = Typeface.MONOSPACE
        textDirection = TextView.TEXT_DIRECTION_LTR
        setLineSpacing(dp2px(4).toFloat(), 1f)
        includeFontPadding = false
        isSaveEnabled = false
        setPadding(dp2px(6), dp2px(12), dp2px(5), dp2px(12))
    }
    val gutter = mono(dim).apply {
        gravity = Gravity.END
        setPadding(dp2px(9), dp2px(12), dp2px(3), dp2px(12))
    }
    val code = mono(fg)
    val row = LinearLayout(context).apply {
        layoutDirection = LinearLayout.LAYOUT_DIRECTION_LTR
        addView(gutter)
        addView(HorizontalScrollView(context).apply { addView(code) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }
    val scroll = ScrollView(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp2px(16).toFloat()
            setColor(ColorUtils.setAlphaComponent(fg, 13))
        }
        addView(row)
    }
    body.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
    var revealed = false
    fun render() {
        val text = if (revealed) json.full else json.masked
        gutter.text = (1..(text.count { it == '\n' } + 1)).joinToString("\n")
        code.text = highlightJson(text, dark)
    }
    render()
    val dialog = MaterialAlertDialogBuilder(context)
        .setView(body)
        .setNegativeButton(R.string.close, null)
        .setNeutralButton(R.string.node_json_show, null)
        .setPositiveButton(R.string.node_json_copy, null)
        .show()
    dialog.window?.setLayout(minOf(context.resources.displayMetrics.widthPixels, dp2px(640)), WRAP_CONTENT)
    dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).apply {
        if (json.masked == json.full) visibility = TextView.GONE
        setOnClickListener {
            revealed = !revealed
            setText(if (revealed) R.string.node_json_hide else R.string.node_json_show)
            render()
        }
    }
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val success = runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(nodeClip(json.full))
        }.isSuccess
        Toast.makeText(context, if (success) R.string.action_export_msg else R.string.action_export_err, Toast.LENGTH_SHORT).show()
    }
}
