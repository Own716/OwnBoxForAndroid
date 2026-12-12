package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.constraintlayout.helper.widget.Flow
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.ItemAboutLinkBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.showSmooth

internal fun LinearLayout.addAboutLink(
    @DrawableRes icon: Int,
    title: String,
    detail: String = "",
    external: Boolean = false,
    action: (View) -> Unit,
) {
    if (childCount > 0) {
        val line = View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.about_line))
        }
        addView(line, LinearLayout.LayoutParams(MATCH_PARENT, dp2px(1)).apply {
            marginStart = dp2px(50)
            marginEnd = dp2px(16)
        })
    }
    val row = ItemAboutLinkBinding.inflate(LayoutInflater.from(context), this, false)
    row.icon.setImageResource(icon)
    row.label.text = title
    row.detail.text = detail
    row.detail.isVisible = detail.isNotBlank()
    if (external) {
        row.arrow.setImageResource(R.drawable.ic_about_external)
        row.arrow.setPadding(dp2px(2), dp2px(2), dp2px(2), dp2px(2))
    } else if (layoutDirection == View.LAYOUT_DIRECTION_RTL) {
        row.arrow.scaleX = -1f
    }
    row.root.setOnClickListener(action)
    row.root.attachSmoothPress(0.975f)
    addView(row.root)
}

internal fun Context.showAboutSheet(anchor: View, body: View, heading: String? = null): AlertDialog {
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp2px(21), dp2px(21), dp2px(21), dp2px(21))
    }
    if (heading != null) container.addView(TextView(this).apply {
        text = heading
        textSize = 19f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setTextColor(context.getColorAttr(android.R.attr.textColorPrimary))
        setPadding(0, 0, 0, dp2px(15))
    })
    val scroll = object : ScrollView(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = (resources.displayMetrics.heightPixels * 0.52f).toInt()
            val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cap
                else MeasureSpec.getSize(heightMeasureSpec).coerceAtMost(cap)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
        }
    }
    scroll.addView(body, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    container.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
    val close = MaterialButton(this).apply {
        setText(R.string.close)
        isAllCaps = false
        textSize = 15f
        backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.about_close_bg))
        setTextColor(ContextCompat.getColor(context, R.color.about_close_text))
        cornerRadius = dp2px(16)
        stateListAnimator = null
        elevation = 0f
        insetTop = 0
        insetBottom = 0
        minHeight = dp2px(48)
        attachSmoothPress(0.97f)
    }
    container.addView(close, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = dp2px(18)
    })
    val dialog = MaterialAlertDialogBuilder(this).setView(container).showSmooth(anchor)
    close.setOnClickListener { dialog.dismiss() }
    return dialog
}

private fun Context.coreBackground(radius: Int) = GradientDrawable().apply {
    cornerRadius = dp2px(radius).toFloat()
    setColor(ContextCompat.getColor(this@coreBackground, R.color.about_inset))
}

internal fun Context.showCoreDetails(anchor: View, versionInfo: String) {
    val lines = versionInfo.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val fields = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = coreBackground(16)
        setPadding(dp2px(15), dp2px(9), dp2px(15), dp2px(9))
    }
    body.addView(fields)
    fun field(label: String, value: String) {
        if (value.isBlank()) return
        val row = LinearLayout(this).apply {
            setPadding(0, dp2px(5), 0, dp2px(5))
            gravity = Gravity.CENTER_VERTICAL
        }
        if (label.isNotBlank()) row.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(context.getColorAttr(android.R.attr.textColorSecondary))
        })
        row.addView(TextView(this).apply {
            text = value
            textSize = 14f
            gravity = Gravity.END
            setTextColor(context.getColorAttr(android.R.attr.textColorPrimary))
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp2px(8) })
        fields.addView(row)
    }
    field(getString(R.string.about_version), lines.firstOrNull().orEmpty().substringAfter(":").trim())
    for (line in lines.drop(1)) {
        when {
            line.startsWith("go") && '@' in line -> {
                field("Go", line.substringBefore('@').removePrefix("go"))
                field(getString(R.string.about_platform),
                    line.substringAfter('@').replace("android/", "Android / "))
            }
            line.startsWith("with_") -> {
                val chips = ConstraintLayout(this)
                val labels = line.split(',').map { tag ->
                    val label = when (val key = tag.trim().removePrefix("with_")) {
                        "quic" -> "QUIC"
                        "wireguard" -> "WireGuard"
                        "utls" -> "uTLS"
                        "clash_api" -> "Clash API"
                        else -> key
                    }
                    val chip = TextView(this).apply {
                        id = View.generateViewId()
                        text = label
                        textSize = 12f
                        background = coreBackground(8)
                        setTextColor(context.getColorAttr(android.R.attr.textColorPrimary))
                        setPadding(dp2px(8), dp2px(5), dp2px(8), dp2px(5))
                    }
                    chips.addView(chip, WRAP_CONTENT, WRAP_CONTENT)
                    chip.id
                }
                val flow = Flow(this).apply {
                    referencedIds = labels.toIntArray()
                    setWrapMode(Flow.WRAP_CHAIN)
                    setHorizontalStyle(Flow.CHAIN_PACKED)
                    setHorizontalBias(0f)
                    setHorizontalGap(dp2px(6))
                    setVerticalGap(dp2px(6))
                }
                chips.addView(flow, ConstraintLayout.LayoutParams(0, WRAP_CONTENT).apply {
                    startToStart = 0
                    endToEnd = 0
                    topToTop = 0
                    bottomToBottom = 0
                })
                body.addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = dp2px(14)
                })
            }
            else -> field("", line)
        }
    }
    showAboutSheet(anchor, body, getString(R.string.about_core))
}
