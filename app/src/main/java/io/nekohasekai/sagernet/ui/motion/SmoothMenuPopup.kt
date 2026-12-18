package io.nekohasekai.sagernet.ui.motion

import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.animatePopupBloomIn
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress

/**
 * Anchored smooth floating popup menu preserving OwnBox Method A appearance:
 * - Uniform diffused soft shadow (zero elongated top-light tail)
 * - Soft cloud surface + 1dp fine border (@drawable/bg_popup_menu)
 * - True button-origin expand & shrink-back collapse on every dismiss path
 * - In-place submenu morphing & unified single-choice preference picker
 */
object SmoothMenuPopup {

    private val mainHandler = Handler(Looper.getMainLooper())

    class Handle internal constructor(
        private val dismissAction: () -> Unit,
    ) {
        fun dismiss() = dismissAction()
    }

    private val HEADER_IDS = intArrayOf(
        R.id.action_header_order,
        R.id.action_header_layout,
        R.id.action_header_card_style,
        R.id.action_header_card_view_mode,
    )

    private data class MenuEntry(
        val item: MenuItem,
        val isHeader: Boolean,
    )

    private data class MenuLevel(
        val backTitle: CharSequence?,
        val menu: Menu,
    )

    fun showFromMenu(
        context: Context,
        anchor: View,
        menu: Menu,
        gravity: Int = Gravity.END,
        onItemSelected: ((MenuItem) -> Boolean)? = null,
        preferDirectCallback: Boolean = false,
        onDismiss: (() -> Unit)? = null,
    ): Handle? = showFromMenuInternal(
        context = context,
        anchor = anchor,
        menu = menu,
        anchorGravity = gravity,
        onItemSelected = onItemSelected,
        preferDirectCallback = preferDirectCallback,
        onDismiss = onDismiss,
    )

    fun showSingleChoice(
        context: Context,
        anchor: View,
        entries: Array<CharSequence>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit,
        onDismiss: (() -> Unit)? = null,
    ): Handle? {
        if (!anchor.isAttachedToWindow || entries.isEmpty()) return null

        val dm = context.resources.displayMetrics
        val density = dm.density
        val popupWidthPx = (224f * density).toInt().coerceAtMost((dm.widthPixels * 0.78f).toInt())
        val cornerRadiusPx = 18f * density
        val maxCardHeightPx = (dm.heightPixels * 0.58f).toInt()

        val primaryColor = context.getColorAttr(R.attr.colorPrimary)
        val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
        val rippleColor = context.getColorAttr(R.attr.colorControlHighlight)
        val surfaceColor = context.getColorAttr(R.attr.popupMenuSurfaceColor)
        val isDark = ColorUtils.calculateLuminance(surfaceColor) < 0.5
        val selectedPillBg = ColorUtils.compositeColors(
            ColorUtils.setAlphaComponent(primaryColor, if (isDark) 43 else 22),
            surfaceColor,
        )

        val card = buildPopupCard(context, cornerRadiusPx)
        val popupState = PopupDismissController(card)
        val popup = createAnimatedPopupWindow(card, popupWidthPx, popupState)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val padH = (16f * density).toInt()
        val padV = (10f * density).toInt()
        val pillMarginH = (8f * density).toInt()
        val pillMarginV = (2f * density).toInt()
        var actionDispatched = false

        for (index in entries.indices) {
            val isSelected = index == selectedIndex
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(padH - pillMarginH, padV, padH - pillMarginH, padV)
                minimumHeight = (40f * density).toInt()
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(pillMarginH, pillMarginV, pillMarginH, pillMarginV)
                }
                val itemBg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    setColor(if (isSelected) selectedPillBg else Color.TRANSPARENT)
                }
                val mask = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    setColor(Color.WHITE)
                }
                background = RippleDrawable(ColorStateList.valueOf(rippleColor), itemBg, mask)
                attachSmoothPress(isCompactButton = false)
                setOnClickListener {
                    if (actionDispatched) return@setOnClickListener
                    actionDispatched = true
                    popup.dismiss()
                    mainHandler.post { onSelect(index) }
                }
            }

            val label = TextView(context).apply {
                text = entries[index].ifBlank { context.getString(R.string.ui_unset) }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (isSelected) io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(context, primaryColor, selectedPillBg) else textPrimary)
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
            }
            row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (isSelected) {
                val check = TextView(context).apply {
                    text = "✓"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(context, primaryColor, context.getColorAttr(R.attr.popupMenuSurfaceColor)))
                    setPaddingRelative((8f * density).toInt(), 0, 0, 0)
                }
                row.addView(check)
            }
            container.addView(row)
        }

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((8f * density).toInt())
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(container)
        }
        val cappedWrapper = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(maxCardHeightPx, View.MeasureSpec.AT_MOST),
                )
            }
        }.apply {
            addView(
                scroll,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        card.addView(
            cappedWrapper,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        showPositionedWithBloom(popup, card, container, anchor, Gravity.END, popupWidthPx, maxCardHeightPx, popupState, onDismiss)
        return Handle { popup.dismiss() }
    }

    private fun showFromMenuInternal(
        context: Context,
        anchor: View,
        menu: Menu,
        anchorGravity: Int,
        onItemSelected: ((MenuItem) -> Boolean)?,
        preferDirectCallback: Boolean,
        onDismiss: (() -> Unit)?,
    ): Handle? {
        if (!anchor.isAttachedToWindow) return null
        val entries = collectVisibleEntries(menu)
        if (entries.isEmpty()) return null

        val dm = context.resources.displayMetrics
        val density = dm.density
        val homeMenuWidthDp = when {
            menu.findItem(R.id.action_hide_unavailable) != null -> 184
            menu.findItem(R.id.action_scan_qr_code) != null -> 144
            menu.findItem(R.id.action_test_profile_speed) != null -> 160
            else -> null
        }
        val maxWidthPx = (dm.widthPixels * 0.78f).toInt()
        val minWidthPx = ((homeMenuWidthDp ?: 224) * density).toInt().coerceAtMost(maxWidthPx)
        var popupWidthPx = minWidthPx
        val cornerRadiusPx = 18f * density
        val maxCardHeightPx = (dm.heightPixels * 0.62f).toInt()

        val primaryColor = context.getColorAttr(R.attr.colorPrimary)
        val textPrimary = context.getColorAttr(android.R.attr.textColorPrimary)
        val textSecondary = context.getColorAttr(android.R.attr.textColorSecondary)
        val strokeColor = context.getColorAttr(R.attr.popupMenuStrokeColor)
        val rippleColor = context.getColorAttr(R.attr.colorControlHighlight)
        val dividerColor = ColorUtils.setAlphaComponent(
            strokeColor,
            ((Color.alpha(strokeColor) * 0.65f).toInt()).coerceIn(28, 160),
        )

        val card = buildPopupCard(context, cornerRadiusPx)
        val contentSlot = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = false
        }
        card.addView(
            contentSlot,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val popupState = PopupDismissController(card)
        val popup = createAnimatedPopupWindow(card, popupWidthPx, popupState)

        val stack = ArrayList<MenuLevel>().apply {
            add(MenuLevel(backTitle = null, menu = menu))
        }

        fun makeRowRipple(): RippleDrawable {
            val r = cornerRadiusPx * 0.45f
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = r
                setColor(Color.WHITE)
            }
            return RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask)
        }

        fun createDividerView(): View = View(context).apply {
            setBackgroundColor(dividerColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (0.75f * density).toInt().coerceAtLeast(1),
            ).apply {
                val marginH = (16f * density).toInt()
                val marginV = (3f * density).toInt()
                setMargins(marginH, marginV, marginH, marginV)
            }
        }

        fun createCheckBadge(item: MenuItem): View? {
            if (!item.isCheckable) return null
            val isCheckbox = item.itemId == R.id.action_hide_unavailable
            if (isCheckbox) {
                val boxSize = (18f * density).toInt()
                return TextView(context).apply {
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(null, Typeface.BOLD)
                    includeFontPadding = false
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 5f * density
                        if (item.isChecked) {
                            setColor(primaryColor)
                            setStroke((1f * density).toInt().coerceAtLeast(1), primaryColor)
                        } else {
                            setColor(Color.TRANSPARENT)
                            setStroke((1.4f * density).toInt().coerceAtLeast(1), textSecondary)
                        }
                    }
                    if (item.isChecked) {
                        text = "✓"
                        val onPrimary = if (ColorUtils.calculateLuminance(primaryColor) > 0.55) Color.BLACK else Color.WHITE
                        setTextColor(onPrimary)
                    } else {
                        text = ""
                    }
                    layoutParams = LinearLayout.LayoutParams(boxSize, boxSize).apply {
                        marginStart = (10f * density).toInt()
                    }
                }
            }
            return TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(context, primaryColor, context.getColorAttr(R.attr.popupMenuSurfaceColor)))
                text = if (item.isChecked) "✓" else ""
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    (20f * density).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    // The right-aligned check already leaves space inside its 20dp slot.
                    val gapDp = if (item.itemId == R.id.action_show_hidden_profiles) 2f else 8f
                    marginStart = (gapDp * density).toInt()
                }
            }
        }

        lateinit var renderCurrentLevel: (slideDir: Int) -> Unit
        var actionDispatched = false

        fun dispatchLeafClick(levelMenu: Menu, item: MenuItem) {
            if (actionDispatched) return
            actionDispatched = true
            popup.dismiss()
            mainHandler.post {
                if (preferDirectCallback && onItemSelected != null) {
                    onItemSelected.invoke(item)
                    return@post
                }
                val handledByMenu = if (item.itemId != Menu.NONE) {
                    runCatching { levelMenu.performIdentifierAction(item.itemId, 0) }.getOrDefault(false)
                } else {
                    false
                }
                if (!handledByMenu) {
                    onItemSelected?.invoke(item)
                }
            }
        }

        fun buildLevelView(level: MenuLevel): Pair<View, LinearLayout> {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }

            val header = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            if (level.backTitle != null) {
                val backRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val padH = (16f * density).toInt()
                    val padV = (9f * density).toInt()
                    setPadding(padH, padV, padH, padV)
                    minimumHeight = (38f * density).toInt()
                    background = makeRowRipple()
                    isClickable = true
                    isFocusable = true
                    attachSmoothPress(isCompactButton = false)
                    setOnClickListener {
                        if (stack.size > 1) {
                            stack.removeAt(stack.lastIndex)
                            renderCurrentLevel(-1)
                        }
                    }
                }
                val arrow = TextView(context).apply {
                    text = "‹"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTextColor(textSecondary)
                    includeFontPadding = false
                    setPadding(0, 0, (8f * density).toInt(), (1f * density).toInt())
                }
                val label = TextView(context).apply {
                    text = level.backTitle
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(textPrimary)
                    if (homeMenuWidthDp == null) {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }
                backRow.addView(arrow)
                backRow.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                header.addView(backRow)
                header.addView(createDividerView())
            }

            val levelEntries = collectVisibleEntries(level.menu)
            var lastGroupId: Int? = null
            for (entry in levelEntries) {
                val item = entry.item
                val gid = item.groupId
                if (lastGroupId != null && lastGroupId != gid) {
                    container.addView(createDividerView())
                }
                lastGroupId = gid

                if (entry.isHeader) {
                    val headerTv = TextView(context).apply {
                        text = item.title
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(context, primaryColor, context.getColorAttr(R.attr.popupMenuSurfaceColor)))
                        val padH = (16f * density).toInt()
                        setPadding(padH, (8f * density).toInt(), padH, (4f * density).toInt())
                    }
                    container.addView(headerTv)
                    continue
                }

                val hasSub = item.hasSubMenu() && (item.subMenu?.size() ?: 0) > 0
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val padH = (16f * density).toInt()
                    val padV = (9f * density).toInt()
                    setPadding(padH, padV, padH, padV)
                    minimumHeight = (39f * density).toInt()
                    background = makeRowRipple()
                    isClickable = item.isEnabled
                    isFocusable = item.isEnabled
                    alpha = if (item.isEnabled) 1f else 0.45f
                    if (item.isEnabled) {
                        attachSmoothPress(isCompactButton = false)
                        setOnClickListener {
                            val sub = item.subMenu
                            if (hasSub && sub != null) {
                                stack.add(MenuLevel(backTitle = item.title, menu = sub))
                                renderCurrentLevel(1)
                            } else {
                                dispatchLeafClick(level.menu, item)
                            }
                        }
                    }
                }

                val titleTv = TextView(context).apply {
                    text = item.title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(textPrimary)
                    if (homeMenuWidthDp == null) {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }
                row.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                if (hasSub) {
                    val chevron = TextView(context).apply {
                        text = "▸"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTextColor(textSecondary)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply {
                            marginStart = (10f * density).toInt()
                        }
                    }
                    row.addView(chevron)
                } else {
                    createCheckBadge(item)?.let { row.addView(it) }
                }

                container.addView(row)
            }

            val scroll = object : ScrollView(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val available = (maxCardHeightPx - header.measuredHeight).coerceAtLeast(1)
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
                    if (container.measuredHeight <= available) return
                    var used = container.paddingTop + container.paddingBottom
                    var lastRow = 0
                    for (index in 0 until container.childCount) {
                        val child = container.getChildAt(index)
                        val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
                        used += child.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
                        if (used > available) break
                        if (child is LinearLayout) lastRow = used
                    }
                    if (lastRow > 0) setMeasuredDimension(measuredWidth, lastRow)
                }
            }.apply {
                isVerticalScrollBarEnabled = true
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(container)
            }
            val wrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(header, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(scroll, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return wrapper to container
        }

        var initialRowsContainer: LinearLayout? = null
        renderCurrentLevel = { slideDir ->
            val level = stack.last()
            val (newContent, rowsContainer) = buildLevelView(level)
            if (homeMenuWidthDp != null) {
                // Measure the actual labels, check marks and arrows before imposing the screen limit.
                newContent.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val naturalWidth = newContent.measuredWidth + card.paddingLeft + card.paddingRight
                val width = naturalWidth.coerceIn(minWidthPx, maxWidthPx)
                if (width != popupWidthPx) {
                    popupWidthPx = width
                    val inset = popupShadowInset(card)
                    val windowWidth = width + 2 * inset
                    if (popup.isShowing) {
                        // Submenus share the same anchor, including when returning to a narrower parent.
                        val loc = IntArray(2)
                        anchor.getLocationOnScreen(loc)
                        val x = popupLeft(anchor, anchorGravity, loc[0], width, inset)
                        popup.update(x - inset, popupState.windowY, windowWidth, -1)
                    } else {
                        popup.width = windowWidth
                    }
                }
            }
            if (slideDir == 0) initialRowsContainer = rowsContainer
            val oldHeight = contentSlot.height

            popupState.activeHeightAnim?.cancel()
            contentSlot.removeAllViews()
            contentSlot.addView(
                newContent,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )

            if (slideDir != 0 && SmoothMotion.isEnabled() && oldHeight > 0) {
                val wSpec = View.MeasureSpec.makeMeasureSpec(
                    popupWidthPx - card.paddingLeft - card.paddingRight,
                    View.MeasureSpec.EXACTLY,
                )
                val hSpec = View.MeasureSpec.makeMeasureSpec(maxCardHeightPx, View.MeasureSpec.AT_MOST)
                newContent.measure(wSpec, hSpec)
                val targetHeight = newContent.measuredHeight

                contentSlot.layoutParams = contentSlot.layoutParams.apply {
                    height = oldHeight
                }
                popupState.activeHeightAnim = ValueAnimator.ofInt(oldHeight, targetHeight).apply {
                    duration = 210L
                    interpolator = SmoothMotion.smoothOutInterpolator
                    addUpdateListener { anim ->
                        contentSlot.layoutParams = contentSlot.layoutParams.apply {
                            height = anim.animatedValue as Int
                        }
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            contentSlot.layoutParams = contentSlot.layoutParams.apply {
                                height = ViewGroup.LayoutParams.WRAP_CONTENT
                            }
                        }
                    })
                    start()
                }

                val shiftPx = slideDir * 22f * density
                newContent.translationX = shiftPx
                newContent.alpha = 0f
                newContent.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(SmoothMotion.smoothOutInterpolator)
                    .start()
            } else {
                contentSlot.layoutParams = contentSlot.layoutParams.apply {
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                }
            }
        }

        renderCurrentLevel(0)
        showPositionedWithBloom(
            popup,
            card,
            initialRowsContainer,
            anchor,
            anchorGravity,
            popupWidthPx,
            maxCardHeightPx,
            popupState,
            onDismiss,
        )

        return Handle { popup.dismiss() }
    }

    private class PopupDismissController(val card: View) {
        var animTarget: View = card
        var windowY: Int = 0
        var pivotXRatio: Float = 0.88f
        var pivotYRatio: Float = 0.06f
        var isDismissing: Boolean = false
        var activeHeightAnim: ValueAnimator? = null
        var dismissNow: (() -> Unit)? = null
    }

    private fun buildPopupCard(context: Context, cornerRadiusPx: Float): FrameLayout {
        return FrameLayout(context).apply {
            setBackgroundResource(R.drawable.bg_popup_menu)
            elevation = 0f
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                }
            }
            clipToOutline = true
            clipChildren = true
            clipToPadding = true
        }
    }

    private fun createAnimatedPopupWindow(
        card: View,
        popupWidthPx: Int,
        state: PopupDismissController,
    ): PopupWindow {
        val density = card.resources.displayMetrics.density
        val surfaceColor = card.context.getColorAttr(R.attr.popupMenuSurfaceColor)
        val isDark = ColorUtils.calculateLuminance(surfaceColor) < 0.5
        val shadowSpec = PopupShadowPolicy.forTheme(isDark)
        val shadowInset = popupShadowInset(card)
        val cornerRadiusPx = 18f * card.resources.displayMetrics.density
        val shadowHost = FrameLayout(card.context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(shadowInset, shadowInset, shadowInset, shadowInset)
            background = UniformSoftShadowDrawable(
                cornerRadiusPx = cornerRadiusPx,
                insetPx = shadowInset.toFloat(),
                density = density,
                spec = shadowSpec,
            )
            addView(card, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        state.animTarget = shadowHost
        var allowSuperDismiss = false
        val popup = object : PopupWindow(
            shadowHost,
            popupWidthPx + 2 * shadowInset,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        ) {
            override fun dismiss() {
                val animTarget = state.animTarget
                if (allowSuperDismiss || !SmoothMotion.isEnabled() || !animTarget.isAttachedToWindow) {
                    allowSuperDismiss = true
                    super.dismiss()
                    return
                }
                if (state.isDismissing) return
                state.isDismissing = true
                state.activeHeightAnim?.cancel()
                val p = SmoothMotion.params()
                animTarget.animate().cancel()
                animTarget.pivotX = animTarget.width * state.pivotXRatio
                animTarget.pivotY = animTarget.height * state.pivotYRatio
                animTarget.animate()
                    .alpha(0f)
                    .scaleX(p.popupCollapseScale)
                    .scaleY(p.popupCollapseScale)
                    .setDuration(p.popupCollapseDurationMs)
                    .setInterpolator(SmoothMotion.smoothInInterpolator)
                    .withEndAction {
                        allowSuperDismiss = true
                        try {
                            if (isShowing) super.dismiss()
                        } catch (_: Throwable) {}
                    }
                    .start()
            }
        }
        state.dismissNow = {
            allowSuperDismiss = true
            state.animTarget.animate().cancel()
            state.activeHeightAnim?.cancel()
            try {
                if (popup.isShowing) popup.dismiss()
            } catch (_: Throwable) {}
        }
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = 0f
        popup.setTouchInterceptor { _, event ->
            val outsideCard = event.x < card.left || event.x >= card.right ||
                event.y < card.top || event.y >= card.bottom
            if (event.actionMasked == MotionEvent.ACTION_DOWN && outsideCard) {
                popup.dismiss()
                true
            } else {
                false
            }
        }
        popup.animationStyle = 0
        return popup
    }

    private fun popupShadowInset(card: View): Int =
        (PopupShadowPolicy.forTheme(false).insetDp * card.resources.displayMetrics.density).toInt()

    private class UniformSoftShadowDrawable(
        private val cornerRadiusPx: Float,
        private val insetPx: Float,
        private val density: Float,
        private val spec: PopupShadowSpec,
    ) : Drawable() {

        private val rect = RectF()
        private var masterAlpha: Int = 255
        private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ambientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(spec.ambientAlpha, 0, 0, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                maskFilter = BlurMaskFilter(
                    (spec.ambientBlurDp * density).coerceAtLeast(1f),
                    BlurMaskFilter.Blur.NORMAL,
                )
            }
        }
        private val contactPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(spec.contactAlpha, 0, 0, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                maskFilter = BlurMaskFilter(
                    (spec.contactBlurDp * density).coerceAtLeast(1f),
                    BlurMaskFilter.Blur.NORMAL,
                )
            }
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            val pad = insetPx + 0.5f * density
            if (w <= pad * 2f || h <= pad * 2f) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val ambientOffsetY = spec.ambientOffsetYDp * density
                rect.set(pad, pad + ambientOffsetY, w - pad, h - pad + ambientOffsetY)
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, ambientPaint)

                val contactOffsetY = spec.contactOffsetYDp * density
                rect.set(pad, pad + contactOffsetY, w - pad, h - pad + contactOffsetY)
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, contactPaint)
            } else {
                val layers = 8
                val maxSpreadPx = 8f * density
                val offsetY = 1f * density
                val totalAlpha = ((spec.ambientAlpha + spec.contactAlpha) * masterAlpha) / 255f
                for (i in layers downTo 1) {
                    val t = i / layers.toFloat()
                    val spread = maxSpreadPx * t
                    val falloff = (1f - t * 0.85f)
                    val layerAlpha = ((totalAlpha / layers) * falloff * falloff * 1.8f).toInt().coerceIn(0, 255)
                    if (layerAlpha <= 0) continue
                    fallbackPaint.color = Color.argb(layerAlpha, 0, 0, 0)
                    rect.set(
                        pad - spread,
                        pad - spread + offsetY,
                        w - pad + spread,
                        h - pad + spread + offsetY,
                    )
                    val r = cornerRadiusPx + spread * 0.7f
                    canvas.drawRoundRect(rect, r, r, fallbackPaint)
                }
            }
        }

        override fun setAlpha(alpha: Int) {
            masterAlpha = alpha.coerceIn(0, 255)
            ambientPaint.alpha = (spec.ambientAlpha * masterAlpha) / 255
            contactPaint.alpha = (spec.contactAlpha * masterAlpha) / 255
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            ambientPaint.colorFilter = colorFilter
            contactPaint.colorFilter = colorFilter
            fallbackPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun popupLeft(anchor: View, gravity: Int, anchorX: Int, width: Int, margin: Int): Int {
        val screenWidth = anchor.resources.displayMetrics.widthPixels
        val alignEnd = (gravity and Gravity.END) == Gravity.END ||
            (gravity and Gravity.RIGHT) == Gravity.RIGHT ||
            (anchorX + anchor.width * 0.5f > screenWidth * 0.5f)
        val x = if (alignEnd) anchorX + anchor.width - width else anchorX
        return x.coerceIn(margin, (screenWidth - width - margin).coerceAtLeast(margin))
    }

    private fun showPositionedWithBloom(
        popup: PopupWindow,
        card: FrameLayout,
        rowsContainer: LinearLayout?,
        anchor: View,
        anchorGravity: Int,
        popupWidthPx: Int,
        maxCardHeightPx: Int,
        state: PopupDismissController,
        onDismiss: (() -> Unit)?,
    ) {
        val dm = card.context.resources.displayMetrics
        val density = dm.density
        card.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxCardHeightPx, View.MeasureSpec.AT_MOST),
        )
        val measuredW = card.measuredWidth.coerceAtLeast(1)
        val measuredH = card.measuredHeight.coerceAtLeast(1)

        val anchorLoc = IntArray(2)
        anchor.getLocationOnScreen(anchorLoc)
        val shadowInset = popupShadowInset(card)
        val statusPad = (34f * density).toInt()
        val bottomPad = (20f * density).toInt()

        val clampedX = popupLeft(anchor, anchorGravity, anchorLoc[0], measuredW, shadowInset)

        val preferTop = (anchorGravity and Gravity.TOP) == Gravity.TOP
        val spaceBelow = dm.heightPixels - bottomPad - (anchorLoc[1] + anchor.height)
        val spaceAbove = anchorLoc[1] - statusPad
        val openAbove = if (preferTop) spaceAbove >= measuredH * 0.6f || spaceAbove > spaceBelow
        else (spaceBelow < measuredH && spaceAbove > spaceBelow)

        val rawY = if (openAbove) {
            anchorLoc[1] - measuredH + (6f * density).toInt()
        } else {
            anchorLoc[1] + anchor.height + (4f * density).toInt()
        }
        val clampedY = rawY.coerceIn(statusPad, (dm.heightPixels - measuredH - bottomPad).coerceAtLeast(statusPad))

        val anchorCenterX = anchorLoc[0] + anchor.width * 0.5f
        val anchorCenterY = anchorLoc[1] + anchor.height * 0.5f
        state.pivotXRatio = PopupShadowPolicy.hostPivotRatio(
            anchorCenterPx = anchorCenterX,
            cardStartPx = clampedX,
            cardSizePx = measuredW,
            insetPx = shadowInset,
            minRatio = 0.06f,
            maxRatio = 0.94f,
        )
        state.pivotYRatio = PopupShadowPolicy.hostPivotRatio(
            anchorCenterPx = anchorCenterY,
            cardStartPx = clampedY,
            cardSizePx = measuredH,
            insetPx = shadowInset,
            minRatio = 0.04f,
            maxRatio = 0.96f,
        )

        state.animTarget.doOnPreDraw {
            it.animatePopupBloomIn(state.pivotXRatio, state.pivotYRatio)
            if (SmoothMotion.isEnabled() && rowsContainer != null) {
                var rowIdx = 0
                for (i in 0 until rowsContainer.childCount) {
                    val child = rowsContainer.getChildAt(i)
                    if (child.visibility != View.VISIBLE) continue
                    val targetAlpha = child.alpha
                    val delay = (rowIdx * 14L).coerceAtMost(90L)
                    rowIdx++
                    child.alpha = 0f
                    child.translationY = 10f * density
                    child.animate()
                        .alpha(targetAlpha)
                        .translationY(0f)
                        .setStartDelay(delay)
                        .setDuration(180L)
                        .setInterpolator(SmoothMotion.smoothOutInterpolator)
                        .start()
                }
            }
        }

        val anchorDetachGuard = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                state.dismissNow?.invoke()
            }
        }
        anchor.addOnAttachStateChangeListener(anchorDetachGuard)
        popup.setOnDismissListener {
            state.activeHeightAnim?.cancel()
            anchor.removeOnAttachStateChangeListener(anchorDetachGuard)
            onDismiss?.invoke()
        }
        state.windowY = clampedY - shadowInset
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, clampedX - shadowInset, state.windowY)
    }

    private fun collectVisibleEntries(menu: Menu): List<MenuEntry> {
        val list = ArrayList<MenuEntry>(menu.size())
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            if (!item.isVisible) continue
            list.add(MenuEntry(item = item, isHeader = item.itemId in HEADER_IDS))
        }
        return list
    }
}
