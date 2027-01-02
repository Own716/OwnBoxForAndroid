// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.UiScaleManager
import io.nekohasekai.sagernet.widget.AdaptiveActionRow
import kotlin.math.roundToInt

class UiScaleSettingsActivity : ThemedActivity() {

    private lateinit var previewCard: View
    private lateinit var previewTopBar: LinearLayout
    private lateinit var previewTabs: LinearLayout
    private lateinit var previewBottom: LinearLayout
    private lateinit var trackingPanel: LinearLayout
    private lateinit var activePreview: TextView
    private lateinit var mirror: View
    private var mirrorSource: View? = null
    private var trackingSlider: SeekBar? = null
    private lateinit var previewToolbarTitle: TextView
    private val previewToolbarIcons = mutableListOf<ImageView>()
    private lateinit var previewTabText1: TextView
    private lateinit var previewTabText2: TextView
    private lateinit var previewDrawerIcon: ImageView
    private lateinit var previewDrawerText: TextView
    private lateinit var previewDrawerRow: LinearLayout
    private lateinit var previewNodeName: TextView
    private lateinit var previewNodeType: TextView
    private lateinit var previewNodePing: TextView
    private lateinit var previewNodeMenu: ImageView
    private lateinit var previewNodeContainer: LinearLayout
    private lateinit var previewBottomTxRx: TextView
    private lateinit var previewBottomFab: ImageView
    private lateinit var previewBottomLatencyTitle: TextView
    private lateinit var previewBottomLatencyValue: TextView

    private lateinit var ignoreSysFontSwitch: SwitchMaterial
    private val sliderUpdaters = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val primaryColor = io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(this, getColorAttr(R.attr.colorPrimary))
        val surfaceColor = getColorAttr(R.attr.colorSurface)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val bgColor = getColorAttr(android.R.attr.colorBackground)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(bgColor)
        }

        val appBar = AppBarLayout(this).apply {
            id = R.id.appbar
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(bgColor)
            elevation = 0f
        }

        val toolbar = Toolbar(this).apply {
            id = R.id.toolbar
            layoutParams = AppBarLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp2px(52)
            )
            title = getString(R.string.ui_scale_settings_title)
            setTitleTextColor(textPrimary)
        }
        appBar.addView(toolbar)
        root.addView(appBar)

        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.ui_scale_settings_title)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }
        toolbar.navigationIcon?.setTint(textPrimary)

        activePreview = TextView(this).apply {
            setTextColor(textPrimary)
            setBackgroundColor(surfaceColor)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            maxLines = 2
            visibility = View.GONE
            setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
        }
        val viewport = FrameLayout(this)
        root.addView(viewport, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val scroll = NestedScrollView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipToPadding = false
            setPadding(dp2px(14), dp2px(10), dp2px(14), dp2px(28))
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        scroll.addView(content)
        viewport.addView(scroll)
        // Mirror the actual row, without inflating a second set of controls or shifting the slider.
        mirror = object : View(this) {
            override fun onDraw(canvas: Canvas) {
                val source = mirrorSource ?: return
                canvas.save()
                canvas.translate((width - source.width) / 2f, 0f)
                source.draw(canvas)
                canvas.restore()
            }
        }
        trackingPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceColor)
            visibility = View.GONE
            elevation = dp2px(4).toFloat()
            addView(activePreview)
            addView(mirror, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        }
        viewport.addView(trackingPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // 1. Live Preview Card
        content.addView(buildSectionTitle(getString(R.string.ui_size_preview), primaryColor))
        previewCard = buildLivePreviewCard(surfaceColor, textPrimary, textSecondary)
        content.addView(previewCard)

        // 2. Global Control Section
        content.addView(buildSectionTitle(getString(R.string.ui_size_global), primaryColor))
        val globalCard = buildCard(surfaceColor)
        val globalBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
        }

        // Ignore System Font Scale Switch
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp2px(2), 0, dp2px(10))
        }
        val switchTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        switchTextCol.addView(TextView(this).apply {
            text = getString(R.string.ui_size_ignore)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
        })
        switchTextCol.addView(TextView(this).apply {
            text = getString(R.string.ui_size_ignore_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(textSecondary)
            setPadding(0, dp2px(2), dp2px(8), 0)
        })
        ignoreSysFontSwitch = SwitchMaterial(this).apply {
            isChecked = UiScaleManager.ignoreSystemFontScale()
            setOnCheckedChangeListener { _, isChecked ->
                DataStore.uiIgnoreSystemFontScale = isChecked
                refreshLivePreview()
            }
        }
        switchRow.addView(switchTextCol)
        switchRow.addView(ignoreSysFontSwitch)
        globalBox.addView(switchRow)

        // Preset Row
        val presets = listOf(
            getString(R.string.ui_size_minimal) to 85,
            getString(R.string.ui_size_compact) to 90,
            getString(R.string.ui_size_standard) to 100,
            getString(R.string.ui_size_large) to 110
        )
        val presetPaint = android.text.TextPaint().apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f, resources.displayMetrics)
        }
        val widest = presets.maxOf { (label, _) -> label.lines().maxOf { presetPaint.measureText(it) } }
        val columns = listOf(4, 2, 1).firstOrNull { count ->
            count * (widest + dp2px(6)) + (count - 1) * dp2px(6) <= resources.displayMetrics.widthPixels - dp2px(56)
        } ?: 1
        val presetRow = GridLayout(this).apply {
            columnCount = columns
            setPadding(0, dp2px(4), 0, dp2px(10))
        }
        presets.forEachIndexed { index, (label, pct) ->
            val btn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = label
                setSingleLine(false)
                isAllCaps = false
                letterSpacing = 0f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                insetTop = 0
                insetBottom = 0
                minimumHeight = dp2px(34)
                minHeight = dp2px(34)
                setPadding(dp2px(2), dp2px(3), dp2px(2), dp2px(3))
                layoutParams = GridLayout.LayoutParams(
                    GridLayout.spec(index / columns), GridLayout.spec(index % columns, 1f)
                ).apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    if (index % columns != 0) marginStart = dp2px(6)
                    if (index >= columns) topMargin = dp2px(6)
                }
                setOnClickListener {
                    UiScaleManager.applyPreset(pct)
                    sliderUpdaters.forEach { it.invoke() }
                    refreshLivePreview()
                }
            }
            presetRow.addView(btn)
        }
        globalBox.addView(presetRow)

        globalBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_ui),
                target = previewCard,
                subtitle = getString(R.string.ui_size_ui_hint),
                minPct = 75,
                maxPct = 125,
                step = 5,
                getter = { UiScaleManager.globalScalePct() },
                setter = { DataStore.uiGlobalScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        globalBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_text),
                target = previewCard,
                subtitle = getString(R.string.ui_size_text_hint),
                minPct = 75,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.fontScalePct() },
                setter = { DataStore.uiFontScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        globalCard.addView(globalBox)
        content.addView(globalCard)

        // 3. Regional Fine-Tuning Section
        content.addView(buildSectionTitle(getString(R.string.ui_size_sections), primaryColor))
        val regionCard = buildCard(surfaceColor)
        val regionBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
        }

        regionBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_title),
                target = previewTopBar,
                subtitle = getString(R.string.ui_size_title_hint),
                minPct = 70,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.toolbarTitleScalePct() },
                setter = { DataStore.uiToolbarTitleScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        regionBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_icons),
                target = previewTopBar,
                subtitle = getString(R.string.ui_size_icons_hint),
                minPct = 70,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.toolbarIconScalePct() },
                setter = { DataStore.uiToolbarIconScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        regionBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_tabs),
                target = previewTabs,
                subtitle = getString(R.string.ui_size_tabs_hint),
                minPct = 70,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.tabBarScalePct() },
                setter = { DataStore.uiTabBarScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        regionBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_drawer),
                target = previewDrawerRow,
                subtitle = getString(R.string.ui_size_drawer_hint),
                minPct = 70,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.drawerScalePct() },
                setter = { DataStore.uiDrawerScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        regionBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_node),
                target = previewNodeContainer,
                subtitle = getString(R.string.ui_size_node_hint),
                minPct = 70,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.profileCardScalePct() },
                setter = { DataStore.uiProfileCardScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        regionBox.addView(
            buildScaleSlider(
                title = getString(R.string.ui_size_bottom),
                target = previewBottom,
                subtitle = getString(R.string.ui_size_bottom_hint),
                minPct = 70,
                maxPct = 130,
                step = 5,
                getter = { UiScaleManager.bottomBarScalePct() },
                setter = { DataStore.uiBottomBarScale = it },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                primaryColor = primaryColor
            )
        )

        regionCard.addView(regionBox)
        content.addView(regionCard)

        // 4. Bottom Action Row
        val actionRow = AdaptiveActionRow(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp2px(12), 0, dp2px(16))
        }

        val resetBtn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = getString(R.string.ui_size_reset)
            isAllCaps = false
            minimumHeight = dp2px(44)
            setPadding(dp2px(6), dp2px(6), dp2px(6), dp2px(6))
            setSingleLine(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                UiScaleManager.resetToDefaults()
                ignoreSysFontSwitch.isChecked = false
                sliderUpdaters.forEach { it.invoke() }
                refreshLivePreview()
            }
        }

        val applyBtn = MaterialButton(this).apply {
            text = getString(R.string.ui_size_apply)
            isAllCaps = false
            minimumHeight = dp2px(44)
            setPadding(dp2px(6), dp2px(6), dp2px(6), dp2px(6))
            setSingleLine(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                finish()
            }
        }

        actionRow.addView(resetBtn)
        actionRow.addView(applyBtn)
        content.addView(actionRow)

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            scroll.setPadding(dp2px(14), dp2px(10), dp2px(14), dp2px(28) + navBars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        refreshLivePreview()
    }

    private fun buildSectionTitle(title: String, color: Int): TextView {
        return TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(color)
            setPadding(dp2px(4), dp2px(10), dp2px(4), dp2px(6))
        }
    }

    private fun buildCard(surfaceColor: Int): MaterialCardView {
        return MaterialCardView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp2px(8)
            }
            radius = dp2px(14).toFloat()
            cardElevation = 0f
            strokeWidth = dp2px(1)
            strokeColor = Color.parseColor("#22888888")
            setCardBackgroundColor(surfaceColor)
        }
    }

    private fun buildLivePreviewCard(
        surfaceColor: Int,
        textPrimary: Int,
        textSecondary: Int
    ): MaterialCardView {
        val card = buildCard(surfaceColor)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
        }

        // Preview Top Toolbar Row
        val topBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp2px(4), dp2px(4), dp2px(4), dp2px(4))
        }
        val navIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_navigation_menu)
            imageTintList = ColorStateList.valueOf(textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp2px(20), dp2px(20)).apply {
                marginEnd = dp2px(10)
            }
        }
        previewToolbarIcons.add(navIcon)
        topBarRow.addView(navIcon)

        previewToolbarTitle = TextView(this).apply {
            text = "OwnBox"
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBarRow.addView(previewToolbarTitle)

        val iconResIds = listOf(
            R.drawable.ic_baseline_search_24,
            R.drawable.ic_action_note_add,
            R.drawable.ic_electric_bolt_24,
            R.drawable.ic_baseline_speed_24,
            R.drawable.ic_baseline_more_vert_24
        )
        for (resId in iconResIds) {
            val iv = ImageView(this).apply {
                setImageResource(resId)
                imageTintList = ColorStateList.valueOf(textPrimary)
                layoutParams = LinearLayout.LayoutParams(dp2px(20), dp2px(20)).apply {
                    marginStart = dp2px(6)
                }
            }
            previewToolbarIcons.add(iv)
            topBarRow.addView(iv)
        }
        previewTopBar = topBarRow
        box.addView(topBarRow)

        // Preview Tab Row
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp2px(6), dp2px(2), dp2px(6), dp2px(6))
        }
        previewTabText1 = TextView(this).apply {
            text = getString(R.string.ui_size_group)
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            setPadding(0, 0, dp2px(14), 0)
        }
        previewTabText2 = TextView(this).apply {
            text = getString(R.string.ui_size_subscription)
            setTextColor(textSecondary)
        }
        previewTabs = tabRow
        tabRow.addView(previewTabText1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f))
        tabRow.addView(previewTabText2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f))
        box.addView(tabRow)

        // Preview Drawer Row + Node Card Row
        previewDrawerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp2px(10).toFloat()
                setColor(ColorUtils.setAlphaComponent(textPrimary, 15))
            }
            setPadding(dp2px(10), dp2px(6), dp2px(10), dp2px(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp2px(6)
            }
        }
        previewDrawerIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_baseline_layers_24)
            imageTintList = ColorStateList.valueOf(textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18)).apply {
                marginEnd = dp2px(10)
            }
        }
        previewDrawerText = TextView(this).apply {
            text = getString(R.string.ui_size_routing)
            setTextColor(textPrimary)
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        }
        previewDrawerRow.addView(previewDrawerIcon)
        previewDrawerRow.addView(previewDrawerText)
        box.addView(previewDrawerRow)

        // Preview Node Card
        previewNodeContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp2px(10).toFloat()
                setStroke(dp2px(1), ColorUtils.setAlphaComponent(textPrimary, 45))
                setColor(Color.TRANSPARENT)
            }
            setPadding(dp2px(10), dp2px(8), dp2px(10), dp2px(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp2px(6)
            }
        }
        val nodeLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewNodeName = TextView(this).apply {
            text = getString(R.string.ui_size_hk)
            setTextColor(textPrimary)
            setTypeface(null, Typeface.BOLD)
        }
        previewNodeType = TextView(this).apply {
            text = "VLESS"
            setTextColor(Color.parseColor("#1E88E5"))
            setPadding(0, dp2px(2), 0, 0)
        }
        nodeLeft.addView(previewNodeName)
        nodeLeft.addView(previewNodeType)

        previewNodePing = TextView(this).apply {
            text = "32 ms"
            setTextColor(Color.parseColor("#4CAF50"))
            setTypeface(null, Typeface.BOLD)
            setPadding(dp2px(8), 0, dp2px(6), 0)
        }
        previewNodeMenu = ImageView(this).apply {
            setImageResource(R.drawable.ic_baseline_more_vert_24)
            imageTintList = ColorStateList.valueOf(textSecondary)
            layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
        }
        previewNodeContainer.addView(nodeLeft)
        previewNodeContainer.addView(previewNodePing)
        previewNodeContainer.addView(previewNodeMenu)
        box.addView(previewNodeContainer)

        // Preview Bottom Stats Bar
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp2px(10).toFloat()
                setColor(ColorUtils.setAlphaComponent(textPrimary, 14))
            }
            setPadding(dp2px(10), dp2px(6), dp2px(10), dp2px(6))
        }
        previewBottomTxRx = TextView(this).apply {
            text = "▲ 18 KB/s\n▼ 2.4 MB/s"
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewBottomFab = ImageView(this).apply {
            setImageResource(R.drawable.ic_service_idle)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#212121"))
            }
            val sz = dp2px(32)
            setPadding(dp2px(6), dp2px(6), dp2px(6), dp2px(6))
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginStart = dp2px(8)
                marginEnd = dp2px(8)
            }
        }
        val bottomRight = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewBottomLatencyTitle = TextView(this).apply {
            text = getString(R.string.ui_size_https)
            setTextColor(textSecondary)
            gravity = Gravity.END
        }
        previewBottomLatencyValue = TextView(this).apply {
            text = getString(R.string.ui_size_latency)
            setTextColor(textPrimary)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.END
        }
        bottomRight.addView(previewBottomLatencyTitle)
        bottomRight.addView(previewBottomLatencyValue)

        bottomRow.addView(previewBottomTxRx)
        bottomRow.addView(previewBottomFab)
        bottomRow.addView(bottomRight)
        previewBottom = bottomRow
        box.addView(bottomRow)

        card.addView(box)
        return card
    }

    private fun buildScaleSlider(
        title: String,
        target: View,
        subtitle: String,
        minPct: Int,
        maxPct: Int,
        step: Int,
        getter: () -> Int,
        setter: (Int) -> Unit,
        textPrimary: Int,
        textSecondary: Int,
        primaryColor: Int
    ): View {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp2px(6), 0, dp2px(8))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valueTv = TextView(this).apply {
            fontFeatureSettings = "tnum"
            text = "${getter()}%"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(primaryColor)
        }
        headerRow.addView(titleTv)
        headerRow.addView(valueTv)
        wrapper.addView(headerRow)

        val subTv = TextView(this).apply {
            text = subtitle
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(textSecondary)
            setPadding(0, dp2px(1), 0, dp2px(4))
        }
        wrapper.addView(subTv)

        val stepsCount = (maxPct - minPct) / step
        val seekBar = SeekBar(this).apply {
            max = stepsCount
            progress = ((getter() - minPct) / step).coerceIn(0, stepsCount)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val pct = minPct + progress * step
                    valueTv.text = "${pct}%"
                    if (fromUser) {
                        setter(pct)
                        refreshLivePreview()
                        updateTrackingPreview(pct)
                        if (sb != null && trackingSlider === sb) showTrackingPreview(sb, target)
                    }
                }

                private fun updateTrackingPreview(pct: Int) {
                    activePreview.text = "$title   ·   $pct%"
                    activePreview.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    updateTrackingPreview(getter())
                    trackingSlider = sb
                    if (sb != null) showTrackingPreview(sb, target)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    trackingSlider = null
                    mirrorSource = null
                    trackingPanel.visibility = View.GONE
                }
            })
        }
        sliderUpdaters.add {
            val pct = getter()
            valueTv.text = "${pct}%"
            seekBar.progress = ((pct - minPct) / step).coerceIn(0, stepsCount)
        }
        wrapper.addView(seekBar)
        return wrapper
    }

    private fun showTrackingPreview(slider: SeekBar, target: View) {
        slider.doOnPreDraw {
            if (trackingSlider !== slider) return@doOnPreDraw
            val viewport = trackingPanel.parent as View
            fun top(view: View): Int {
                val xy = IntArray(2)
                view.getLocationInWindow(xy)
                return xy[1]
            }
            val topEdge = top(viewport)
            val rowTop = top(target) - topEdge
            if (rowTop >= 0 && rowTop + target.height <= viewport.height) {
                trackingPanel.visibility = View.GONE
                return@doOnPreDraw
            }
            val above = top(slider) - topEdge
            val below = viewport.height - above - slider.height
            val space = maxOf(above, below) - dp2px(60)
            val source = if (target === previewCard && target.height > space) previewNodeContainer else target
            if (source.height > space) {
                trackingPanel.visibility = View.GONE
                return@doOnPreDraw
            }
            mirrorSource = source
            activePreview.visibility = View.VISIBLE
            val lp = trackingPanel.layoutParams as FrameLayout.LayoutParams
            val side = if (source.height + dp2px(60) <= above) Gravity.TOP else Gravity.BOTTOM
            if (lp.gravity != side) {
                lp.gravity = side
                trackingPanel.layoutParams = lp
            }
            if (mirror.layoutParams.height != source.height) {
                mirror.layoutParams = mirror.layoutParams.apply { height = source.height }
            }
            trackingPanel.visibility = View.VISIBLE
            mirror.invalidate()
        }
        slider.invalidate()
    }

    private fun refreshLivePreview() {
        val ui = UiScaleManager.globalScalePct()
        val metrics = UiScaleManager.scaledContext(
            this, UiScaleManager.ignoreSystemFontScale(), ui, UiScaleManager.fontScalePct()
        ).resources.displayMetrics
        fun TextView.previewSize(sp: Float) {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics))
        }
        fun View.scaleIcon(factor: Float) {
            scaleX = (ui / 100f * factor).coerceIn(0.6f, 1.5f)
            scaleY = scaleX
        }
        val title = UiScaleManager.toolbarTitleFactor()
        val icons = UiScaleManager.toolbarIconFactor()
        val tabs = UiScaleManager.tabBarFactor()
        val drawer = UiScaleManager.drawerFactor()
        val card = UiScaleManager.profileCardFactor()
        val bottom = UiScaleManager.bottomBarFactor()

        previewToolbarTitle.previewSize(17.5f * title)
        previewToolbarIcons.forEach { it.scaleIcon(icons) }
        previewTabText1.previewSize(13f * tabs)
        previewTabText2.previewSize(13f * tabs)
        previewDrawerText.previewSize(14.5f * drawer)
        previewDrawerIcon.scaleIcon(drawer)
        previewNodeName.previewSize(14.5f * card)
        previewNodeType.previewSize(11f * card)
        previewNodePing.previewSize(12.5f * card)
        previewNodeMenu.scaleIcon(card)
        val pad = (dp2px(8) * previewNodeMenu.scaleY).roundToInt().coerceAtLeast(dp2px(4))
        previewNodeContainer.setPadding(dp2px(10), pad, dp2px(10), pad)
        previewBottomTxRx.previewSize(11.5f * bottom)
        previewBottomLatencyTitle.previewSize(10.5f * bottom)
        previewBottomLatencyValue.previewSize(12.5f * bottom)
        previewBottomFab.scaleIcon(bottom)
        previewBottom.minimumHeight = (dp2px(32) * previewBottomFab.scaleY).roundToInt() + dp2px(12)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
