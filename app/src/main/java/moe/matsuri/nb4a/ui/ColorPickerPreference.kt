package moe.matsuri.nb4a.ui

import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.content.res.TypedArrayUtils
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.setPadding
import androidx.core.widget.NestedScrollView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme
import kotlin.math.roundToInt

class ColorPickerPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = TypedArrayUtils.getAttr(
        context,
        androidx.preference.R.attr.editTextPreferenceStyle,
        android.R.attr.editTextPreferenceStyle
    )
) : Preference(context, attrs, defStyle) {

    data class PresetTheme(
        val id: Int,
        val name: String,
        val color: Int,
        val subtitle: String? = null
    )

    private fun themeName(themeId: Int): String = context.getString(when (themeId) {
        Theme.BLACK -> R.string.ui_theme_black
        Theme.WHITE -> R.string.ui_theme_white
        Theme.LIGHT_GRAY -> R.string.ui_theme_light_gray
        Theme.MONET -> R.string.ui_theme_monet
        Theme.VERDANT_MINT -> R.string.ui_theme_verdant_mint
        Theme.BLUE -> R.string.ui_theme_blue
        Theme.INDIGO -> R.string.ui_theme_indigo
        Theme.LIGHT_BLUE -> R.string.ui_theme_light_blue
        Theme.CYAN -> R.string.ui_theme_cyan
        Theme.TEAL -> R.string.ui_theme_teal
        Theme.GREEN -> R.string.ui_theme_green
        Theme.DEEP_PURPLE -> R.string.ui_theme_deep_purple
        Theme.PURPLE -> R.string.ui_theme_purple
        Theme.PINK_SSR -> R.string.ui_theme_pink_ssr
        Theme.PINK -> R.string.ui_theme_pink
        Theme.RED -> R.string.ui_theme_red
        Theme.DEEP_ORANGE -> R.string.ui_theme_deep_orange
        Theme.ORANGE -> R.string.ui_theme_orange
        Theme.AMBER -> R.string.ui_theme_amber
        Theme.BROWN -> R.string.ui_theme_brown
        Theme.BLUE_GREY -> R.string.ui_theme_blue_grey
        Theme.GREY -> R.string.ui_theme_grey
        else -> R.string.ui_theme_accent
    })

    private fun resolveSwatchColor(themeId: Int): Int {
        return when (themeId) {
            Theme.BLACK -> Color.BLACK
            Theme.WHITE -> Color.WHITE
            Theme.LIGHT_GRAY -> Color.parseColor("#F5F5F7")
            Theme.MONET -> Theme.getSystemWallpaperColor(context) ?: Color.parseColor("#3664E8")
            Theme.VERDANT_MINT -> Color.parseColor("#00B96B")
            Theme.BLUE -> Color.parseColor("#2196F3")
            Theme.INDIGO -> Color.parseColor("#3F51B5")
            Theme.LIGHT_BLUE -> Color.parseColor("#03A9F4")
            Theme.CYAN -> Color.parseColor("#00BCD4")
            Theme.TEAL -> Color.parseColor("#009688")
            Theme.GREEN -> Color.parseColor("#4CAF50")
            Theme.LIGHT_GREEN -> Color.parseColor("#8BC34A")
            Theme.LIME -> Color.parseColor("#CDDC39")
            Theme.YELLOW -> Color.parseColor("#FFEB3B")
            Theme.AMBER -> Color.parseColor("#FFC107")
            Theme.ORANGE -> Color.parseColor("#FF9800")
            Theme.DEEP_ORANGE -> Color.parseColor("#FF5722")
            Theme.RED -> Color.parseColor("#F44336")
            Theme.PINK_SSR -> Color.parseColor("#FB7299")
            Theme.PINK -> Color.parseColor("#E91E63")
            Theme.PURPLE -> Color.parseColor("#9C27B0")
            Theme.DEEP_PURPLE -> Color.parseColor("#673AB7")
            Theme.BROWN -> Color.parseColor("#795548")
            Theme.BLUE_GREY -> Color.parseColor("#607D8B")
            Theme.GREY -> Color.parseColor("#9E9E9E")
            else -> context.getColorAttr(R.attr.colorPrimary)
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)

        val themeId = DataStore.appTheme
        (holder.findViewById(android.R.id.summary) as? TextView)?.apply {
            text = themeName(themeId)
            visibility = View.VISIBLE
        }
        val widgetFrame = holder.findViewById(android.R.id.widget_frame) as LinearLayout
        widgetFrame.removeAllViews()

        val displayColor = when (Theme.resolveEffectiveThemeId(themeId, Theme.usingNightMode(context))) {
            Theme.BLACK -> Color.BLACK
            Theme.WHITE -> Color.WHITE
            Theme.LIGHT_GRAY -> Color.parseColor("#F5F5F7")
            else -> resolveSwatchColor(themeId)
        }

        val factor = context.resources.displayMetrics.density
        val size = dp2px(26)
        val widgetIv = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp2px(6)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setImageDrawable(getColorBadgeDrawable(context.resources, displayColor, false, size))
        }
        widgetFrame.addView(widgetIv)
        widgetFrame.visibility = View.VISIBLE
    }

    private fun getColorBadgeDrawable(res: Resources, color: Int, isSelected: Boolean, badgeSize: Int = 0): Drawable {
        val factor = res.displayMetrics.density
        val strokeColor = when (color) {
            Color.WHITE -> Color.parseColor("#CBD5E1")
            Color.parseColor("#F5F5F7") -> Color.parseColor("#CBD5E1")
            Color.BLACK -> Color.parseColor("#444444")
            else -> Color.parseColor("#26000000")
        }

        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (badgeSize > 0) {
                setSize(badgeSize, badgeSize)
            }
            setStroke((1.5f * factor).roundToInt().coerceAtLeast(1), strokeColor)
        }

        if (!isSelected) {
            return circle
        }

        val checkmark = ResourcesCompat.getDrawable(res, R.drawable.ic_baseline_check_circle_24, null)!!.mutate()
        val checkTint = if (ColorUtils.calculateLuminance(color) > 0.65) {
            Color.parseColor("#212121")
        } else {
            Color.WHITE
        }
        DrawableCompat.setTint(checkmark, checkTint)

        val checkInset = (8 * factor).roundToInt()
        val layer = LayerDrawable(arrayOf(circle, checkmark))
        layer.setLayerInset(1, checkInset, checkInset, checkInset, checkInset)
        return layer
    }

    override fun onClick() {
        super.onClick()

        lateinit var dialog: AlertDialog

        val rootLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(16), dp2px(10), dp2px(16), dp2px(16))
        }

        val scroll = NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp2px(10))
            addView(rootLayout)
        }

        val currentThemeId = DataStore.appTheme

        fun applyTheme(themeId: Int) {
            persistInt(themeId)
            DataStore.appTheme = themeId
            DataStore.useSystemTheme = (themeId == Theme.MONET)
            if (themeId in setOf(Theme.WHITE, Theme.LIGHT_GRAY) && DataStore.nightTheme == 1) {
                val next = if (Theme.isSystemNight(context)) 2 else 0
                DataStore.nightTheme = next
                Theme.currentNightMode = next
            } else if (themeId == Theme.BLACK && !Theme.usingNightMode(context)) {
                DataStore.nightTheme = 1
                Theme.currentNightMode = 1
            }
            Theme.applyNightTheme()
            dialog.dismiss()
            if (!callChangeListener(themeId) || onPreferenceChangeListener == null) {
                (context as? Activity)?.let {
                    ActivityCompat.recreate(it)
                }
            }
        }

        // 1. Core Base Themes Section
        val baseTitle = TextView(context).apply {
            text = context.getString(R.string.ui_theme_base)
            textSize = 13f
            setTextColor(context.getColorAttr(R.attr.primaryOrTextSecondary))
            setTypeface(null, Typeface.BOLD)
            setPadding(dp2px(4), dp2px(4), 0, dp2px(8))
        }
        rootLayout.addView(baseTitle)

        val baseThemes = mutableListOf(
            PresetTheme(Theme.BLACK, themeName(Theme.BLACK), Color.BLACK, "#000000"),
            PresetTheme(Theme.WHITE, themeName(Theme.WHITE), Color.WHITE, "#FFFFFF"),
            PresetTheme(Theme.LIGHT_GRAY, themeName(Theme.LIGHT_GRAY), Color.parseColor("#F5F5F7"), "#F5F5F7")
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            baseThemes.add(
                PresetTheme(
                    Theme.MONET,
                    themeName(Theme.MONET),
                    resolveSwatchColor(Theme.MONET),
                    context.getString(R.string.ui_theme_system_hint)
                )
            )
        }

        for (base in baseThemes) {
            val isSelected = currentThemeId == base.id
            val card = MaterialCardView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp2px(8))
                }
                radius = dp2px(12).toFloat()
                cardElevation = 0f
                strokeWidth = if (isSelected) 0 else dp2px(1)
                strokeColor = Color.parseColor("#16888888")
                val accent = context.getColorAttr(R.attr.colorPrimary)
                setCardBackgroundColor(if (isSelected) ColorUtils.setAlphaComponent(accent, 22) else Color.TRANSPARENT)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    applyTheme(base.id)
                }

                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))

                    val iv = ImageView(context).apply {
                        val sz = dp2px(36)
                        layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                            marginEnd = dp2px(12)
                        }
                        setImageDrawable(getColorBadgeDrawable(context.resources, base.color, isSelected))
                    }
                    addView(iv)

                    val textCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

                        val titleView = TextView(context).apply {
                            text = base.name
                            textSize = 14f
                            setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                            setTextColor(context.getColorAttr(android.R.attr.textColorPrimary))
                        }
                        addView(titleView)

                        val subtitleView = TextView(context).apply {
                            text = base.subtitle
                            textSize = 11.5f
                            setTextColor(context.getColorAttr(android.R.attr.textColorSecondary))
                            setPadding(0, dp2px(2), 0, 0)
                        }
                        addView(subtitleView)
                    }
                    addView(textCol)
                }
                addView(row)
            }
            rootLayout.addView(card)
        }

        // 2. Colorful Material Themes Section
        val colorTitle = TextView(context).apply {
            text = context.getString(R.string.ui_theme_accent)
            textSize = 13f
            setTextColor(context.getColorAttr(R.attr.primaryOrTextSecondary))
            setTypeface(null, Typeface.BOLD)
            setPadding(dp2px(4), dp2px(10), 0, dp2px(8))
        }
        rootLayout.addView(colorTitle)

        val colorThemes = listOf(
            PresetTheme(Theme.VERDANT_MINT, themeName(Theme.VERDANT_MINT), resolveSwatchColor(Theme.VERDANT_MINT)),
            PresetTheme(Theme.BLUE, themeName(Theme.BLUE), resolveSwatchColor(Theme.BLUE)),
            PresetTheme(Theme.INDIGO, themeName(Theme.INDIGO), resolveSwatchColor(Theme.INDIGO)),
            PresetTheme(Theme.LIGHT_BLUE, themeName(Theme.LIGHT_BLUE), resolveSwatchColor(Theme.LIGHT_BLUE)),
            PresetTheme(Theme.CYAN, themeName(Theme.CYAN), resolveSwatchColor(Theme.CYAN)),
            PresetTheme(Theme.TEAL, themeName(Theme.TEAL), resolveSwatchColor(Theme.TEAL)),
            PresetTheme(Theme.GREEN, themeName(Theme.GREEN), resolveSwatchColor(Theme.GREEN)),
            PresetTheme(Theme.DEEP_PURPLE, themeName(Theme.DEEP_PURPLE), resolveSwatchColor(Theme.DEEP_PURPLE)),
            PresetTheme(Theme.PURPLE, themeName(Theme.PURPLE), resolveSwatchColor(Theme.PURPLE)),
            PresetTheme(Theme.PINK_SSR, themeName(Theme.PINK_SSR), resolveSwatchColor(Theme.PINK_SSR)),
            PresetTheme(Theme.PINK, themeName(Theme.PINK), resolveSwatchColor(Theme.PINK)),
            PresetTheme(Theme.RED, themeName(Theme.RED), resolveSwatchColor(Theme.RED)),
            PresetTheme(Theme.DEEP_ORANGE, themeName(Theme.DEEP_ORANGE), resolveSwatchColor(Theme.DEEP_ORANGE)),
            PresetTheme(Theme.ORANGE, themeName(Theme.ORANGE), resolveSwatchColor(Theme.ORANGE)),
            PresetTheme(Theme.AMBER, themeName(Theme.AMBER), resolveSwatchColor(Theme.AMBER)),
            PresetTheme(Theme.BROWN, themeName(Theme.BROWN), resolveSwatchColor(Theme.BROWN)),
            PresetTheme(Theme.BLUE_GREY, themeName(Theme.BLUE_GREY), resolveSwatchColor(Theme.BLUE_GREY)),
            PresetTheme(Theme.GREY, themeName(Theme.GREY), resolveSwatchColor(Theme.GREY))
        )

        val grid = GridLayout(context).apply {
            columnCount = 3
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        for (preset in colorThemes) {
            val isSelected = currentThemeId == preset.id
            val itemCard = MaterialCardView(context).apply {
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(dp2px(4), dp2px(4), dp2px(4), dp2px(4))
                }
                radius = dp2px(10).toFloat()
                cardElevation = 0f
                strokeWidth = if (isSelected) 0 else dp2px(1)
                strokeColor = Color.parseColor("#16888888")
                setCardBackgroundColor(
                    if (isSelected) ColorUtils.setAlphaComponent(preset.color, 24)
                    else Color.TRANSPARENT
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    applyTheme(preset.id)
                }

                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp2px(8), dp2px(10), dp2px(8), dp2px(10))

                    val swatch = ImageView(context).apply {
                        val sz = dp2px(32)
                        layoutParams = LinearLayout.LayoutParams(sz, sz)
                        setImageDrawable(getColorBadgeDrawable(context.resources, preset.color, isSelected))
                    }
                    addView(swatch)

                    val label = TextView(context).apply {
                        text = preset.name
                        textSize = 12f
                        gravity = Gravity.CENTER
                        setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                        setTextColor(context.getColorAttr(android.R.attr.textColorPrimary))
                        setPadding(0, dp2px(6), 0, 0)
                    }
                    addView(label)
                }
                addView(col)
            }
            grid.addView(itemCard)
        }
        rootLayout.addView(grid)

        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
