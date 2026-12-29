package io.nekohasekai.sagernet.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomappbar.BottomAppBar
import com.google.android.material.bottomsheet.BottomSheetDialog
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.*
import android.app.Activity
import android.util.TypedValue
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.ui.WallpaperGlass
import io.nekohasekai.sagernet.ui.WallpaperStyle
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.UiScaleManager
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StatsBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = R.attr.bottomAppBarStyle,
) : BottomAppBar(context, attrs, defStyleAttr) {
    companion object {
        private const val SCROLL_TOGGLE_THRESHOLD_DP = 8f
        private const val SHOW_ANIM_DURATION_MS = 225L
        private const val HIDE_ANIM_DURATION_MS = 175L
        private const val AUTO_LANDING_IP_DEBOUNCE_MS = 350L
        private const val SILENT_TEST_COOLDOWN_MS = 3_000L
        private const val SILENT_TEST_FAILURE_BACKOFF_MS = 10_000L
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private enum class Transition {
        ShowImmediate,
        ShowAnimated,
        HideImmediate,
        HideAnimated,
    }

    private lateinit var statusText: TextView
    private lateinit var statusTitleText: TextView
    private lateinit var statusIpText: TextView
    private lateinit var txText: TextView
    private lateinit var rxText: TextView
    private var btnIpDetail: View? = null

    private var statsContentContainer: View? = null
    private var statsModernContainer: View? = null
    private var modernIpText: TextView? = null
    private var modernTxText: TextView? = null
    private var modernRxText: TextView? = null
    private var modernCenterSpace: View? = null
    private var modernLatencyPill: TextView? = null
    private var modernRightGroup: View? = null
    private var modernStatusTitleText: TextView? = null
    private var modernStatusText: TextView? = null
    private var modernBtnRefresh: View? = null

    internal var bottomBarStyle: Int = DataStore.bottomBarStyle.coerceIn(0, 2)
        private set
    private var appliedStyleMode: Int = -1
    private var lastThemeSignature: String = ""
    private var modernCardDrawable: GradientDrawable? = null
    private var modernPillDrawable: GradientDrawable? = null
    private var homeWallpaperStyle: WallpaperStyle? = null
    private var wallpaperGlassDrawable: WallpaperGlass? = null
    private var wallpaperGlassSurface: Int = 0
    private var wallpaperGlassRadiusPx: Float = 0f
    private var systemNavBottomInset: Int = 0
    private var originalNotchedBackground: Drawable? = null
    private var originalNotchedElevation: Float = 0f

    internal fun setHomeWallpaperStyle(style: WallpaperStyle?) {
        if (homeWallpaperStyle == style) return
        homeWallpaperStyle = style
        updateThemeColors(force = true)
    }

    var onVisualBoundsChanged: (() -> Unit)? = null

    private var baseStatusTextSizePx = 0f
    private var baseStatusTitleTextSizePx = 0f
    private var baseStatusIpTextSizePx = 0f
    private var baseTxTextSizePx = 0f
    private var baseRxTextSizePx = 0f
    @Suppress("unused")
    private lateinit var behavior: YourBehavior
    private var currentState = BaseService.State.Idle
    private var pendingTransition: Transition? = Transition.HideImmediate
    private var isAnimatingVisibility = false
    private var pendingDisconnectedReset = false
    private var landingIpJob: Job? = null
    private var landingDetails: WeakReference<BottomSheetDialog>? = null

    private var scrollHidden = false
    private var scrollDirection = 0 // 1 = hide (dy>0), -1 = show (dy<0), 0 = none
    private var scrollAccumulatedDy = 0
    private val scrollToggleThresholdPx =
        (SCROLL_TOGGLE_THRESHOLD_DP * resources.displayMetrics.density).toInt().coerceAtLeast(8)

    var useExternalScrollDriver = false
        set(value) {
            if (field == value) return
            field = value
            syncScrollHiddenFromView()
            resetScrollDriverState()
            updateHideOnScroll()
        }

    var allowShow = false
        set(value) {
            field = value
            updateHideOnScroll()
        }

    init {
        alpha = 0f
        isClickable = false
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            if (systemNavBottomInset != bars.bottom) {
                systemNavBottomInset = bars.bottom
                applyBottomBarMarginsAndPadding()
                onVisualBoundsChanged?.invoke()
            }
            insets
        }
    }

    fun isVisuallyShowing(): Boolean = shouldShow() && !scrollHidden

    fun isConnectedAndAllowed(): Boolean = shouldShow()

    fun isScrollHiddenState(): Boolean = scrollHidden

    fun currentBottomMarginPx(): Int {
        val lp = layoutParams as? MarginLayoutParams
        return lp?.bottomMargin ?: if (bottomBarStyle == 2) 0 else (dp2px(12) + systemNavBottomInset)
    }

    fun currentNavBottomInsetPx(): Int = systemNavBottomInset

    fun applyStyleMode(style: Int) {
        val normalized = style.coerceIn(0, 2)
        bottomBarStyle = normalized
        if (!this::statusText.isInitialized) {
            if (isAttachedToWindow) initViews() else return
        }
        if (appliedStyleMode == normalized) {
            applyBottomBarMarginsAndPadding()
            updateThemeColors(force = false)
            return
        }
        appliedStyleMode = normalized
        if (normalized == 2) {
            if (statsContentContainer?.visibility != View.VISIBLE) {
                statsContentContainer?.visibility = View.VISIBLE
            }
            if (statsModernContainer?.visibility != View.GONE) {
                statsModernContainer?.visibility = View.GONE
            }
        } else {
            if (statsContentContainer?.visibility != View.GONE) {
                statsContentContainer?.visibility = View.GONE
            }
            if (statsModernContainer?.visibility != View.VISIBLE) {
                statsModernContainer?.visibility = View.VISIBLE
            }
            val isRightMode = normalized == 0
            val spaceVis = if (isRightMode) View.GONE else View.VISIBLE
            val pillVis = if (isRightMode) View.VISIBLE else View.GONE
            val rightVis = if (isRightMode) View.GONE else View.VISIBLE
            if (modernCenterSpace?.visibility != spaceVis) modernCenterSpace?.visibility = spaceVis
            if (modernLatencyPill?.visibility != pillVis) modernLatencyPill?.visibility = pillVis
            if (modernRightGroup?.visibility != rightVis) modernRightGroup?.visibility = rightVis
            statsModernContainer?.let { container ->
                val padStart = dp2px(if (isRightMode) 18 else 16)
                val padV = dp2px(if (isRightMode) 10 else 9)
                val padEnd = dp2px(if (isRightMode) 66 else 16)
                val minH = dp2px(if (isRightMode) 64 else 60)
                if (container.paddingStart != padStart || container.paddingTop != padV || container.paddingEnd != padEnd || container.paddingBottom != padV) {
                    container.setPaddingRelative(padStart, padV, padEnd, padV)
                }
                if (container.minimumHeight != minH) {
                    container.minimumHeight = minH
                }
            }
        }
        applyBottomBarMarginsAndPadding()
        updateThemeColors(force = true)
        updateStatusViews()
    }

    private fun applyBottomBarMarginsAndPadding() {
        val lp = layoutParams as? MarginLayoutParams
        if (bottomBarStyle == 2) {
            if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != systemNavBottomInset) {
                setPadding(0, 0, 0, systemNavBottomInset)
            }
            if (lp != null && (lp.leftMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != 0)) {
                lp.leftMargin = 0
                lp.rightMargin = 0
                lp.bottomMargin = 0
                layoutParams = lp
            }
        } else {
            if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
                setPadding(0, 0, 0, 0)
            }
            val marginH = dp2px(14)
            val marginB = dp2px(12) + systemNavBottomInset
            if (lp != null && (lp.leftMargin != marginH || lp.rightMargin != marginH || lp.bottomMargin != marginB)) {
                lp.leftMargin = marginH
                lp.rightMargin = marginH
                lp.bottomMargin = marginB
                layoutParams = lp
            }
        }
    }

    private fun hiddenOffset(): Float {
        val lp = layoutParams as? MarginLayoutParams
        val bottomMargin = lp?.bottomMargin ?: 0
        return (height + bottomMargin).coerceAtLeast(0).toFloat()
    }

    override fun getBehavior(): YourBehavior {
        if (!this::behavior.isInitialized) behavior = YourBehavior()
        return behavior
    }

    inner class YourBehavior : Behavior() {

        override fun onStartNestedScroll(
            coordinatorLayout: CoordinatorLayout,
            child: BottomAppBar,
            directTarget: View,
            target: View,
            nestedScrollAxes: Int,
            type: Int,
        ): Boolean {
            if (useExternalScrollDriver) return false
            return super.onStartNestedScroll(
                coordinatorLayout,
                child,
                directTarget,
                target,
                nestedScrollAxes,
                type,
            )
        }

        override fun slideUp(child: BottomAppBar) {
            if (!shouldShow()) return
            super.slideUp(child)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val transition = pendingTransition
        if (transition != null) {
            pendingTransition = null
            applyTransition(transition)
            onVisualBoundsChanged?.invoke()
            return
        }
        if (isAnimatingVisibility) {
            return
        }
        if (!shouldShow() || scrollHidden) {
            syncHiddenPosition()
        } else {
            translationY = 0f
            alpha = 1f
            isClickable = true
        }
        if (changed) {
            onVisualBoundsChanged?.invoke()
        }
    }

    private fun applyBottomBarScale() {
        val factor = UiScaleManager.bottomBarFactor()
        if (baseStatusTextSizePx > 0f) statusText.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseStatusTextSizePx * factor)
        if (baseStatusTitleTextSizePx > 0f) statusTitleText.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseStatusTitleTextSizePx * factor)
        if (baseStatusIpTextSizePx > 0f) statusIpText.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseStatusIpTextSizePx * factor)
        if (baseTxTextSizePx > 0f) txText.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseTxTextSizePx * factor)
        if (baseRxTextSizePx > 0f) rxText.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseRxTextSizePx * factor)
        btnIpDetail?.scaleX = factor
        btnIpDetail?.scaleY = factor
    }

    private fun initViews() {
        if (!this::statusText.isInitialized) {
            setContentInsetsAbsolute(0, 0)
            setContentInsetsRelative(0, 0)
            originalNotchedBackground = background
            originalNotchedElevation = elevation

            statusText = findViewById(R.id.status)
            statusText.isSelected = true
            statusTitleText = findViewById(R.id.status_title)
            statusTitleText.isSelected = true
            statusIpText = findViewById(R.id.status_ip)
            statusIpText.isSelected = true
            txText = findViewById(R.id.tx)
            rxText = findViewById(R.id.rx)
            btnIpDetail = findViewById(R.id.btn_ip_detail)

            statsContentContainer = findViewById(R.id.stats_content_container)
            statsModernContainer = findViewById(R.id.stats_modern_container)
            modernIpText = findViewById(R.id.modern_ip)
            modernIpText?.isSelected = true
            modernTxText = findViewById(R.id.modern_tx)
            modernRxText = findViewById(R.id.modern_rx)
            modernCenterSpace = findViewById(R.id.modern_center_space)
            modernLatencyPill = findViewById(R.id.modern_latency_pill)
            modernRightGroup = findViewById(R.id.modern_right_group)
            modernStatusTitleText = findViewById(R.id.modern_status_title)
            modernStatusText = findViewById(R.id.modern_status)
            modernBtnRefresh = findViewById(R.id.modern_btn_refresh)

            baseStatusTextSizePx = statusText.textSize
            baseStatusTitleTextSizePx = statusTitleText.textSize
            baseStatusIpTextSizePx = statusIpText.textSize
            baseTxTextSizePx = txText.textSize
            baseRxTextSizePx = rxText.textSize
            applyBottomBarScale()

            val onCardClick = View.OnClickListener { v ->
                if (DataStore.hapticFeedback) {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                }
                if (DataStore.serviceState.connected || currentState == BaseService.State.Connected) {
                    onIpDetailClicked()
                }
            }

            val onCardLongClick = View.OnLongClickListener { v ->
                if (DataStore.hapticFeedback) {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                }
                val activity = context as? Activity ?: return@OnLongClickListener false
                val profile = DataStore.currentProfile
                if (!DataStore.serviceState.connected || profile <= 0L || profile != DataStore.selectedProxy ||
                    activity.isFinishing || activity.isDestroyed || landingDetails?.get()?.isShowing == true
                ) return@OnLongClickListener true

                // A long press requests details explicitly, even when automatic lookups are off.
                val dialog = LandingIpBottomSheet.show(activity, cachedActiveLandingIp()) {
                    updateStatusViews()
                }
                landingDetails = WeakReference(dialog)
                true
            }

            super.setOnClickListener(onCardClick)
            super.setOnLongClickListener(onCardLongClick)
            val container = findViewById<View>(R.id.stats_content_container)
            container?.setOnClickListener(onCardClick)
            container?.setOnLongClickListener(onCardLongClick)
            statusIpText.setOnClickListener(onCardClick)
            statusIpText.setOnLongClickListener(onCardLongClick)
            statusText.setOnClickListener(onCardClick)
            statusText.setOnLongClickListener(onCardLongClick)
            statusTitleText.setOnClickListener(onCardClick)
            statusTitleText.setOnLongClickListener(onCardLongClick)
            txText.setOnClickListener(onCardClick)
            txText.setOnLongClickListener(onCardLongClick)
            rxText.setOnClickListener(onCardClick)
            rxText.setOnLongClickListener(onCardLongClick)
            btnIpDetail?.setOnClickListener(onCardClick)
            btnIpDetail?.setOnLongClickListener(onCardLongClick)

            listOfNotNull(
                statsModernContainer,
                modernIpText,
                modernTxText,
                modernRxText,
                modernLatencyPill,
                modernRightGroup,
                modernStatusTitleText,
                modernStatusText,
                modernBtnRefresh,
            ).forEach { v ->
                v.setOnClickListener(onCardClick)
                v.setOnLongClickListener(onCardLongClick)
            }
            applyStyleMode(DataStore.bottomBarStyle)
        }
    }

    fun updateThemeColors(force: Boolean = false) {
        if (!this::statusText.isInitialized) return
        val currentContext = context ?: return
        val isNight = Theme.usingNightMode(currentContext)
        val effective = Theme.resolveEffectiveThemeId(DataStore.appTheme, isNight)
        val isBlack = effective == Theme.BLACK
        val isWhite = effective == Theme.WHITE
        val isLightGray = effective == Theme.LIGHT_GRAY
        val primaryAttr = if (bottomBarStyle == 2) currentContext.getColorAttr(R.attr.colorPrimary) else 0
        val wallpaper = homeWallpaperStyle
        val wallpaperSig = wallpaper?.let { "${it.opacity}|${it.fade}" } ?: "none"
        val sig = "$bottomBarStyle|$isBlack|$isNight|$isWhite|$isLightGray|$primaryAttr|$wallpaperSig"
        val expectedBg = when {
            bottomBarStyle == 2 -> originalNotchedBackground == null || background === originalNotchedBackground
            wallpaper != null -> background === wallpaperGlassDrawable
            else -> background === modernCardDrawable
        }
        if (!force && sig == lastThemeSignature && expectedBg) {
            return
        }
        lastThemeSignature = sig

        if (bottomBarStyle == 2) {
            originalNotchedBackground?.let { orig ->
                if (background !== orig) background = orig
            }
            outlineProvider = ViewOutlineProvider.BOUNDS
            clipToOutline = false
            val baseBgColor = when {
                isBlack -> Color.BLACK
                isWhite -> Color.WHITE
                isLightGray -> Color.parseColor("#F5F5F7")
                else -> primaryAttr
            }
            if (wallpaper != null) {
                val surface = currentContext.getColorAttr(R.attr.colorSurface)
                elevation = 0f
                backgroundTintList = ColorStateList.valueOf(wallpaper.cardColor(surface))
                val isLightBg = ColorUtils.calculateLuminance(surface) > 0.45
                val contrastSurface = if (!isLightBg) 0xFF545963.toInt() else 0xFFC2C5CC.toInt()
                val primaryTextColor = if (isLightBg) Color.parseColor("#1E293B") else Color.WHITE
                val secondaryTextColor = Theme.resolveReadableThemeColor(
                    currentContext,
                    if (isLightBg) Color.parseColor("#64748B") else Color.parseColor("#CCFFFFFF"),
                    contrastSurface,
                )
                txText.setTextColor(secondaryTextColor)
                rxText.setTextColor(secondaryTextColor)
                statusIpText.setTextColor(primaryTextColor)
                statusTitleText.setTextColor(secondaryTextColor)
                statusText.setTextColor(primaryTextColor)
                (btnIpDetail as? ImageView)?.imageTintList = ColorStateList.valueOf(primaryTextColor)
            } else {
                elevation = originalNotchedElevation
                backgroundTintList = ColorStateList.valueOf(baseBgColor)
                val isLightBg = ColorUtils.calculateLuminance(baseBgColor) > 0.45
                if (isLightBg) {
                    val primaryTextColor = Color.parseColor("#1E293B")
                    val secondaryTextColor = Color.parseColor("#64748B")
                    txText.setTextColor(secondaryTextColor)
                    rxText.setTextColor(secondaryTextColor)
                    statusIpText.setTextColor(primaryTextColor)
                    statusTitleText.setTextColor(secondaryTextColor)
                    statusText.setTextColor(primaryTextColor)
                    (btnIpDetail as? ImageView)?.imageTintList = ColorStateList.valueOf(primaryTextColor)
                } else {
                    val primaryTextColor = Color.WHITE
                    val secondaryTextColor = Color.parseColor("#CCFFFFFF")
                    txText.setTextColor(secondaryTextColor)
                    rxText.setTextColor(secondaryTextColor)
                    statusIpText.setTextColor(primaryTextColor)
                    statusTitleText.setTextColor(secondaryTextColor)
                    statusText.setTextColor(primaryTextColor)
                    (btnIpDetail as? ImageView)?.imageTintList = ColorStateList.valueOf(primaryTextColor)
                }
            }
        } else {
            val isDark = isBlack || isNight
            val surfaceColor = when {
                isBlack -> Color.parseColor("#141416")
                isNight -> Color.parseColor("#1E1E22")
                else -> Color.WHITE
            }
            val strokeColor = if (isDark) Color.parseColor("#24FFFFFF") else Color.parseColor("#16000000")
            val primaryColor = if (isDark) Color.parseColor("#F3F4F6") else Color.parseColor("#121216")
            val secondaryColor = if (isDark) Color.parseColor("#9CA3AF") else Color.parseColor("#6E6E77")
            val emeraldText = if (isDark) Color.parseColor("#34D399") else Color.parseColor("#10A37F")
            val pillBg = if (isDark) Color.parseColor("#2210A37F") else Color.parseColor("#EEF8F4")

            if (originalNotchedBackground == null) {
                originalNotchedBackground = background
            }
            backgroundTintList = null
            val radiusPx = dp2px(if (bottomBarStyle == 0) 33 else 24).toFloat()

            if (wallpaper != null) {
                val baseSurface = currentContext.getColorAttr(R.attr.colorSurface)
                val glassSurface = wallpaper.cardColor(baseSurface)
                val glassDrawable = wallpaperGlassDrawable?.takeIf {
                    wallpaperGlassSurface == glassSurface && wallpaperGlassRadiusPx == radiusPx
                } ?: WallpaperGlass(glassSurface, radiusPx, resources.displayMetrics.density).also {
                    wallpaperGlassDrawable = it
                    wallpaperGlassSurface = glassSurface
                    wallpaperGlassRadiusPx = radiusPx
                }
                if (background !== glassDrawable) {
                    background = glassDrawable
                } else {
                    glassDrawable.invalidateSelf()
                }
                if (elevation != 0f) elevation = 0f

                val glassDark = ColorUtils.calculateLuminance(baseSurface) < .45
                val contrastSurface = if (glassDark) 0xFF545963.toInt() else 0xFFC2C5CC.toInt()
                fun readable(color: Int) = Theme.resolveReadableThemeColor(currentContext, color, contrastSurface)
                val readableSecondary = readable(secondaryColor)
                val readableEmerald = readable(emeraldText)

                modernIpText?.setTextColor(primaryColor)
                modernTxText?.setTextColor(readableSecondary)
                modernRxText?.setTextColor(readableSecondary)
                modernStatusTitleText?.setTextColor(readableSecondary)
                modernStatusText?.setTextColor(readableEmerald)
                (modernBtnRefresh as? ImageView)?.imageTintList = ColorStateList.valueOf(readableSecondary)

                modernLatencyPill?.apply {
                    setTextColor(readableEmerald)
                    val pillDrawable = (modernPillDrawable ?: GradientDrawable().also { modernPillDrawable = it }).apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp2px(15).toFloat()
                        setColor(wallpaper.cardColor(pillBg))
                    }
                    if (background !== pillDrawable) {
                        background = pillDrawable
                    } else {
                        pillDrawable.invalidateSelf()
                    }
                }
            } else {
                val strokePx = (0.9f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
                val cardDrawable = (modernCardDrawable ?: GradientDrawable().also { modernCardDrawable = it }).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = radiusPx
                    setColor(surfaceColor)
                    setStroke(strokePx, strokeColor)
                }
                if (background !== cardDrawable) {
                    background = cardDrawable
                } else {
                    cardDrawable.invalidateSelf()
                }
                val targetElev = dp2px(6).toFloat()
                if (elevation != targetElev) elevation = targetElev

                modernIpText?.setTextColor(primaryColor)
                modernTxText?.setTextColor(secondaryColor)
                modernRxText?.setTextColor(secondaryColor)
                modernStatusTitleText?.setTextColor(secondaryColor)
                modernStatusText?.setTextColor(emeraldText)
                (modernBtnRefresh as? ImageView)?.imageTintList = ColorStateList.valueOf(secondaryColor)

                modernLatencyPill?.apply {
                    setTextColor(emeraldText)
                    val pillDrawable = (modernPillDrawable ?: GradientDrawable().also { modernPillDrawable = it }).apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp2px(15).toFloat()
                        setColor(pillBg)
                    }
                    if (background !== pillDrawable) {
                        background = pillDrawable
                    } else {
                        pillDrawable.invalidateSelf()
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        displayedTx = Long.MIN_VALUE
        displayedRx = Long.MIN_VALUE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        initViews()
        updateThemeColors()
    }

    private fun dismissLandingDetails() {
        landingDetails?.get()?.dismiss()
        landingDetails = null
    }

    override fun onDetachedFromWindow() {
        dismissLandingDetails()
        landingIpJob?.cancel()
        landingIpJob = null
        resetLatencyState()
        super.onDetachedFromWindow()
    }

    fun onIpDetailClicked() {
        if (!DataStore.serviceState.connected && currentState != BaseService.State.Connected) return
        if (currentState != BaseService.State.Connected && DataStore.serviceState.connected) {
            currentState = BaseService.State.Connected
        }
        if (DataStore.showLandingIp) {
            (btnIpDetail as? android.widget.ImageView)?.animate()?.rotationBy(360f)?.setDuration(400)?.start()
        }
        (modernBtnRefresh as? android.widget.ImageView)?.animate()?.rotationBy(360f)?.setDuration(400)?.start()
        refreshLandingIp(forceRefresh = true)
        retestLatencyInPlace()
    }

    fun retestLatencyInPlace() {
        testConnection(silent = false)
    }

    override fun setOnClickListener(l: OnClickListener?) {
        initViews()
        super.setOnClickListener(l)
    }

    private fun setStatus(text: CharSequence) {
        initViews()
        statusText.text = text
        TooltipCompat.setTooltipText(this, text)
    }

    private fun updateHideOnScroll() {
        hideOnScroll =
            !useExternalScrollDriver && allowShow && currentState == BaseService.State.Connected
    }

    private fun shouldShow(): Boolean {
        return allowShow && currentState == BaseService.State.Connected
    }

    private fun resetScrollDriverState() {
        scrollDirection = 0
        scrollAccumulatedDy = 0
    }

    private fun syncScrollHiddenFromView() {
        if (!isLaidOut || height <= 0) return
        scrollHidden = translationY >= hiddenOffset() / 2f
    }

    fun onListScrolled(dy: Int) {
        if (!useExternalScrollDriver || !shouldShow() || dy == 0) return

        val direction = if (dy > 0) 1 else -1
        if (direction != scrollDirection) {
            scrollDirection = direction
            scrollAccumulatedDy = 0
        }
        scrollAccumulatedDy += dy

        val wantHidden = scrollAccumulatedDy > 0
        if (wantHidden == scrollHidden) {
            if (abs(scrollAccumulatedDy) > scrollToggleThresholdPx) {
                scrollAccumulatedDy = direction * scrollToggleThresholdPx
            }
            return
        }
        if (abs(scrollAccumulatedDy) < scrollToggleThresholdPx) return

        scrollHidden = wantHidden
        scrollAccumulatedDy = 0
        if (wantHidden) commitHidden(animated = true) else commitVisible(animated = true)
        onVisualBoundsChanged?.invoke()
    }

    fun syncMainControls(
        showControls: Boolean,
        state: BaseService.State,
        showWhenConnected: Boolean,
        animate: Boolean,
    ) {
        runOnUi {
            val wasShowing =
                allowShow && !scrollHidden && isLaidOut && alpha > 0f && translationY < hiddenOffset() - 1f
            val alreadyAnimatingHide = isAnimatingVisibility && scrollHidden
            val becomingVisible = showControls && !allowShow
            currentState = state
            allowShow = showControls
            if (becomingVisible && state == BaseService.State.Connected && DataStore.landingIpMode == io.nekohasekai.sagernet.database.LandingIpMode.COUNTRY) {
                refreshLandingIp(isAutoRefresh = true)
            }
            when {
                !showControls || state != BaseService.State.Connected -> {
                    if (animate && alreadyAnimatingHide) return@runOnUi
                    applyTransition(
                        if (animate && wasShowing) Transition.HideAnimated else Transition.HideImmediate
                    )
                }

                showWhenConnected -> applyTransition(
                    if (animate) Transition.ShowAnimated else Transition.ShowImmediate
                )
                !isAnimatingVisibility && !scrollHidden && isLaidOut -> commitVisible(animated = false)
            }
        }
    }

    private fun applyTransition(transition: Transition) {
        cancelPendingTransition()
        if (!isLaidOut || height == 0) {
            pendingTransition = transition
            if (transition == Transition.HideImmediate || transition == Transition.HideAnimated) {
                alpha = 0f
                isClickable = false
            } else {
                alpha = 1f
            }
            return
        }
        pendingTransition = null
        when (transition) {
            Transition.ShowImmediate -> commitVisible(animated = false)
            Transition.ShowAnimated -> commitVisible(animated = true, expandFromButton = true)
            Transition.HideImmediate -> commitHidden(animated = false)
            Transition.HideAnimated -> commitHidden(animated = true)
        }
    }

    private fun commitVisible(animated: Boolean, expandFromButton: Boolean = false) {
        scrollHidden = false
        resetScrollDriverState()
        isClickable = true
        alpha = 1f
        getBehavior().slideUp(this)
        animate().setListener(null).withEndAction(null).cancel()
        (getTag(R.id.motion_tag_spring_ty) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        (getTag(R.id.motion_tag_spring_x) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        (getTag(R.id.motion_tag_spring_y) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()

        val shouldAnimate = animated &&
            io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled() &&
            isLaidOut &&
            height > 0
        if (!shouldAnimate) {
            isAnimatingVisibility = false
            scaleX = 1f
            scaleY = 1f
            translationY = 0f
            onVisualBoundsChanged?.invoke()
            return
        }
        isAnimatingVisibility = true
        if (!expandFromButton && translationY < 1f) translationY = hiddenOffset()
        io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
            animateBarShow(
                expandFromButton = expandFromButton,
                expandFromRight = bottomBarStyle == 0,
            ) {
                isAnimatingVisibility = false
                if (shouldShow() && !scrollHidden) {
                    translationY = 0f
                    scaleX = 1f
                    scaleY = 1f
                    alpha = 1f
                    isClickable = true
                } else {
                    syncHiddenPosition()
                }
                onVisualBoundsChanged?.invoke()
            }
        }
        onVisualBoundsChanged?.invoke()
    }

    private fun commitHidden(animated: Boolean) {
        scrollHidden = true
        resetScrollDriverState()
        isClickable = false
        animate().setListener(null).withEndAction(null).cancel()
        (getTag(R.id.motion_tag_spring_ty) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        (getTag(R.id.motion_tag_spring_x) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        (getTag(R.id.motion_tag_spring_y) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()

        val shouldAnimate = animated &&
            io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled() &&
            isLaidOut &&
            height > 0
        if (!shouldAnimate) {
            scaleX = 1f
            scaleY = 1f
            syncHiddenPosition()
            onVisualBoundsChanged?.invoke()
            return
        }
        isAnimatingVisibility = true
        val p = io.nekohasekai.sagernet.ui.motion.SmoothMotion.params()
        val targetY = hiddenOffset()
        pivotX = width * 0.5f
        pivotY = height * 0.9f
        animate()
            .translationY(targetY)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .alpha(0f)
            .setDuration(p.popupCollapseDurationMs.coerceAtLeast(150L))
            .setInterpolator(io.nekohasekai.sagernet.ui.motion.SmoothMotion.smoothInInterpolator)
            .withEndAction {
                isAnimatingVisibility = false
                scaleX = 1f
                scaleY = 1f
                if (!shouldShow() || scrollHidden) {
                    syncHiddenPosition()
                } else {
                    commitVisible(animated = false)
                }
                onVisualBoundsChanged?.invoke()
            }
            .start()
        onVisualBoundsChanged?.invoke()
    }

    private fun syncHiddenPosition() {
        isAnimatingVisibility = false
        getBehavior().slideDown(this)
        animate().setListener(null).withEndAction(null).cancel()
        (getTag(R.id.motion_tag_spring_ty) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        if (scaleX != 1f) scaleX = 1f
        if (scaleY != 1f) scaleY = 1f
        if (alpha != 0f) alpha = 0f
        if (isClickable) isClickable = false
        if (pendingDisconnectedReset) resetDisconnectedViews()
        val targetY = hiddenOffset()
        if (translationY != targetY) translationY = targetY
    }

    private fun cancelPendingTransition() {
        isAnimatingVisibility = false
        animate().setListener(null).withEndAction(null).cancel()
        (getTag(R.id.motion_tag_spring_ty) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        (getTag(R.id.motion_tag_spring_x) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
        (getTag(R.id.motion_tag_spring_y) as? androidx.dynamicanimation.animation.SpringAnimation)?.cancel()
    }

    private var lastMeasuredLatency: Int = -1
    private var lastMeasureTime: Long = 0L
    private var lastSilentTestStartTime: Long = 0L
    private var lastSilentTestFailTime: Long = 0L
    private var deferredLatencyCheck = false
    private var deferredLandingIpRefresh = false
    private var activeLandingIpIsAuto = false
    private var activeLatencyIsSilent = false
    private var isTestingRealLatency = false
    private var activeLatencyJob: Job? = null
    private var latencyTestSeq: Int = 0

    fun resetAutoTestBackoff() {
        lastSilentTestStartTime = 0L
        lastSilentTestFailTime = 0L
    }

    private fun resetLatencyState() {
        deferredLatencyCheck = false
        lastMeasuredLatency = -1
        lastMeasureTime = 0L
        lastSilentTestStartTime = 0L
        lastSilentTestFailTime = 0L
        isTestingRealLatency = false
        activeLatencyIsSilent = false
        latencyTestSeq++
        activeLatencyJob?.cancel()
        activeLatencyJob = null
    }

    private fun formatStatus(latency: Int = lastMeasuredLatency): String {
        val isHttps = DataStore.connectionTestURL.startsWith("https://")
        val handshakeType = if (isHttps) "HTTPS" else "HTTP"
        return if (latency > 0) context.getString(R.string.status_handshake_latency_ms, handshakeType, latency) else context.getString(R.string.vpn_connected)
    }

    private fun cachedActiveLandingIp() = DataStore.currentProfile.takeIf {
        DataStore.serviceState.connected && it == DataStore.selectedProxy && it > 0L
    }?.let { LandingIpManager.getCachedInfo(expectedProfileId = it) }

    private val queryExit get() = DataStore.landingIpMode.shouldQueryHome(allowShow)
    private val detailVisibility get() = if (DataStore.showLandingIp) View.VISIBLE else View.GONE

    @Suppress("DEPRECATION")
    private fun exitLabel(ip: String, code: String) = homeExitLabel(
        ip, code, DataStore.showLandingIp,
        context.getString(R.string.tile_connected), resources.configuration.locale,
    )

    private fun updateStatusViews(latency: Int = lastMeasuredLatency, customStatus: CharSequence? = null) {
        runOnUi {
            initViews()
            val connected = currentState == BaseService.State.Connected || DataStore.serviceState.connected
            val showIp = connected && queryExit
            val cached = if (showIp) cachedActiveLandingIp() else null
            val ipText = when {
                !connected -> context.getString(R.string.not_connected)
                !showIp -> context.getString(R.string.tile_connected)
                cached != null -> exitLabel(cached.ip, cached.countryCode)
                !DataStore.showLandingIp -> context.getString(R.string.tile_connected)
                LandingIpManager.isCurrentlyQuerying() -> context.getString(R.string.landing_ip_querying)
                else -> context.getString(R.string.egress_ip_unavailable)
            }
            statusIpText.visibility = if (showIp) View.VISIBLE else View.GONE
            statusIpText.text = ipText
            modernIpText?.text = ipText

            val isHttps = DataStore.connectionTestURL.startsWith("https://", ignoreCase = true)
            val handshakeType = if (isHttps) "HTTPS" else "HTTP"
            if (connected) {
                val hasLatency = customStatus != null || isTestingRealLatency || latency > 0
                statusTitleText.visibility = if (hasLatency) View.VISIBLE else View.GONE
                if (hasLatency) statusTitleText.text = context.getString(R.string.status_handshake_latency, handshakeType)
                statusText.text = when {
                    customStatus != null -> customStatus
                    isTestingRealLatency -> context.getString(R.string.connection_test_testing)
                    latency > 0 -> "${latency}ms"
                    else -> context.getString(R.string.vpn_connected)
                }
            } else {
                statusTitleText.visibility = View.GONE
                statusText.text = customStatus ?: context.getText(
                    when (currentState) {
                        BaseService.State.Connecting -> R.string.connecting
                        BaseService.State.Stopping -> R.string.stopping
                        BaseService.State.Suspended -> R.string.service_suspended
                        else -> R.string.not_connected
                    }
                )
            }
            modernStatusTitleText?.text = context.getString(R.string.status_protocol_latency, handshakeType)

            val latencyBadgeText = when {
                customStatus != null -> customStatus.toString()
                isTestingRealLatency -> context.getString(R.string.connection_test_testing)
                latency > 0 -> "$latency ms"
                else -> context.getString(R.string.vpn_connected)
            }
            modernLatencyPill?.text = latencyBadgeText
            modernStatusText?.text = latencyBadgeText

            TooltipCompat.setTooltipText(this, statusText.text)
        }
    }

    fun pauseBackgroundChecks() {
        runOnUi {
            if (activeLandingIpIsAuto && landingIpJob?.isActive == true) {
                landingIpJob?.cancel()
                landingIpJob = null
                activeLandingIpIsAuto = false
                deferredLandingIpRefresh = true
            }
            if (activeLatencyIsSilent && activeLatencyJob?.isActive == true) {
                activeLatencyJob?.cancel()
                activeLatencyJob = null
                activeLatencyIsSilent = false
                isTestingRealLatency = false
                latencyTestSeq++
                deferredLatencyCheck = true
            }
        }
    }

    fun resetForPendingSwitch() {
        runOnUi {
            dismissLandingDetails()
            resetLatencyState()
            landingIpJob?.cancel()
            landingIpJob = null
            activeLandingIpIsAuto = false
            deferredLandingIpRefresh = false
            updateStatusViews()
        }
    }

    fun refreshDisplay() {
        runOnUi {
            if (!queryExit) {
                landingIpJob?.cancel()
                landingIpJob = null
                activeLandingIpIsAuto = false
                deferredLandingIpRefresh = false
            }
            updateThemeColors()
            if (currentState == BaseService.State.Connected || DataStore.serviceState.connected) {
                if (currentState != BaseService.State.Connected) {
                    currentState = BaseService.State.Connected
                }
                btnIpDetail?.visibility = detailVisibility
                updateStatusViews()
                val activity = context as? MainActivity
                val isStarted = activity == null || activity.isActivityStarted || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (!isStarted) {
                    if (queryExit && LandingIpManager.getCachedInfo(expectedProfileId = DataStore.selectedProxy) == null) {
                        deferredLandingIpRefresh = true
                    }
                    if (lastMeasuredLatency <= 0) {
                        deferredLatencyCheck = true
                    }
                    return@runOnUi
                }
                if (queryExit && (deferredLandingIpRefresh || LandingIpManager.getCachedInfo(expectedProfileId = DataStore.selectedProxy) == null)) {
                    refreshLandingIp(forceRefresh = false, isAutoRefresh = true)
                }
                if (deferredLatencyCheck || lastMeasuredLatency <= 0) {
                    testConnection(silent = true)
                }
            }
        }
    }

    private fun resetDisconnectedViews() {
        if (!pendingDisconnectedReset) return
        pendingDisconnectedReset = false
        if (currentState != BaseService.State.Connected && !DataStore.serviceState.connected) {
            btnIpDetail?.visibility = View.GONE
            updateSpeed(0, 0)
            updateStatusViews()
        }
    }

    fun changeState(state: BaseService.State) {
        runOnUi {
            currentState = state
            updateHideOnScroll()
            if (state == BaseService.State.Connected) {
                pendingDisconnectedReset = false
                btnIpDetail?.visibility = detailVisibility
                updateStatusViews()
                if (queryExit) {
                    refreshLandingIp(forceRefresh = false, isAutoRefresh = true)
                }
                testConnection(silent = true)
            } else {
                dismissLandingDetails()
                resetLatencyState()
                landingIpJob?.cancel()
                landingIpJob = null
                activeLandingIpIsAuto = false
                deferredLandingIpRefresh = false
                LandingIpManager.clearCache(resetBackoff = true)
                pendingDisconnectedReset = true
                val isVisiblyOnScreen =
                    isLaidOut && alpha > 0f && translationY < hiddenOffset() - 1f
                if (!isVisiblyOnScreen && !isAnimatingVisibility) {
                    resetDisconnectedViews()
                }
            }
        }
    }

    fun refreshLandingIp(forceRefresh: Boolean = false, isAutoRefresh: Boolean = false) {
        runOnUi {
            if (currentState != BaseService.State.Connected && !DataStore.serviceState.connected) return@runOnUi
            if (!queryExit) {
                landingIpJob?.cancel()
                landingIpJob = null
                activeLandingIpIsAuto = false
                deferredLandingIpRefresh = false
                btnIpDetail?.visibility = View.GONE
                statusIpText.visibility = View.GONE
                updateStatusViews()
                return@runOnUi
            }
            val activity = context as? MainActivity
            if (isAutoRefresh && activity != null && !activity.isActivityStarted && !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                deferredLandingIpRefresh = true
                if (activeLandingIpIsAuto) {
                    landingIpJob?.cancel()
                    landingIpJob = null
                    activeLandingIpIsAuto = false
                }
                return@runOnUi
            }
            val currentProfile = DataStore.selectedProxy
            val cached = LandingIpManager.getCachedInfo(expectedProfileId = currentProfile)
            if (!forceRefresh && cached != null) {
                deferredLandingIpRefresh = false
                btnIpDetail?.visibility = detailVisibility
                updateStatusViews()
                return@runOnUi
            }
            if (!forceRefresh && landingIpJob?.isActive == true) {
                return@runOnUi
            }

            deferredLandingIpRefresh = false
            if (forceRefresh) {
                LandingIpManager.clearCache(resetBackoff = true)
            }
            btnIpDetail?.visibility = detailVisibility
            if (forceRefresh || cached == null) {
                val queryingText = if (DataStore.showLandingIp) {
                    context.getString(R.string.landing_ip_querying)
                } else context.getString(R.string.tile_connected)
                statusIpText.text = queryingText
                statusIpText.visibility = View.VISIBLE
                modernIpText?.text = queryingText
            }

            landingIpJob?.cancel()
            activeLandingIpIsAuto = isAutoRefresh
            val scope = activity?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            landingIpJob = scope.launch {
                if (forceRefresh && isAutoRefresh) {
                    delay(AUTO_LANDING_IP_DEBOUNCE_MS)
                }
                if (currentState != BaseService.State.Connected && !DataStore.serviceState.connected) return@launch
                if (!queryExit) return@launch
                val profileForQuery = DataStore.currentProfile
                if (profileForQuery <= 0L || profileForQuery != DataStore.selectedProxy) return@launch
                val leaf = DataStore.activeLeafProfileId
                fun stillCurrent() = DataStore.serviceState.connected && queryExit &&
                    profileForQuery == DataStore.currentProfile && profileForQuery == DataStore.selectedProxy &&
                    leaf == DataStore.activeLeafProfileId
                var result = LandingIpManager.queryLandingIp(
                    profileId = profileForQuery,
                    forceRefresh = forceRefresh,
                    isAutoRefresh = isAutoRefresh,
                ) { intermediateInfo ->
                    runOnUi {
                        if (isActive && stillCurrent()) {
                            val display = exitLabel(intermediateInfo.ip, intermediateInfo.countryCode)
                            statusIpText.text = display
                            statusIpText.visibility = View.VISIBLE
                            modernIpText?.text = display
                        }
                    }
                }
                val failure = result.exceptionOrNull()
                if (failure != null && failure !is CancellationException && stillCurrent() &&
                    failure.message != "Landing IP query superseded" &&
                    failure.message != "Landing IP query already in progress" &&
                    failure.message != "Unexpected CN egress anomaly blocked"
                ) {
                    updateStatusViews()
                    // One retry only. Reuse the original job so switching or stopping cancels it.
                    delay(LandingIpManager.AUTO_FAILURE_BACKOFF_MS + 250L)
                    if (!isActive || !stillCurrent() || !isAttachedToWindow || !isShown ||
                        windowVisibility != View.VISIBLE || LandingIpManager.isCurrentlyQuerying()
                    ) return@launch
                    result = LandingIpManager.queryLandingIp(profileId = profileForQuery, isAutoRefresh = true)
                }
                if (!isActive || leaf != DataStore.activeLeafProfileId) return@launch
                if (!DataStore.serviceState.connected || profileForQuery != DataStore.currentProfile ||
                    profileForQuery != DataStore.selectedProxy
                ) return@launch
                if (!queryExit) {
                    btnIpDetail?.visibility = View.GONE
                    statusIpText.visibility = View.GONE
                    updateStatusViews()
                    return@launch
                }

                result.onSuccess {
                    btnIpDetail?.visibility = detailVisibility
                    updateStatusViews()
                }.onFailure { err ->
                    if (err is CancellationException ||
                        err.message == "Landing IP query superseded" ||
                        err.message == "Landing IP query already in progress" ||
                        err.message == "Landing IP auto-refresh in backoff"
                    ) {
                        return@launch
                    }
                    Logs.w(err)
                    btnIpDetail?.visibility = detailVisibility
                    updateStatusViews()
                }
                if (result.isSuccess && lastMeasuredLatency <= 0 && !isTestingRealLatency) {
                    testConnection(silent = true)
                }
            }
        }
    }

    private var displayedTx = Long.MIN_VALUE
    private var displayedRx = Long.MIN_VALUE

    @SuppressLint("SetTextI18n")
    fun updateSpeed(txRate: Long, rxRate: Long) {
        runOnUi {
            if (displayedTx == txRate && displayedRx == rxRate) return@runOnUi
            displayedTx = txRate
            displayedRx = rxRate
            val txFormatted = context.getString(
                R.string.speed, Formatter.formatFileSize(context, txRate)
            )
            val rxFormatted = context.getString(
                R.string.speed, Formatter.formatFileSize(context, rxRate)
            )
            txText.text = "▲ $txFormatted"
            rxText.text = "▼ $rxFormatted"
            modernTxText?.text = "↑ $txFormatted"
            modernRxText?.text = "↓ $rxFormatted"
        }
    }

    fun testConnection(silent: Boolean = false) {
        runOnUi {
            val activity = context as? MainActivity ?: return@runOnUi
            if (currentState != BaseService.State.Connected && !DataStore.serviceState.connected) return@runOnUi
            if (currentState != BaseService.State.Connected && DataStore.serviceState.connected) {
                currentState = BaseService.State.Connected
            }

            val now = android.os.SystemClock.elapsedRealtime()

            // 自动静默检测时避免并发重复请求与失败风暴；用户主动点击（silent = false）时总是立即重测并显示“正在测试…”
            if (silent) {
                // Only the status bar consumes this check. MainActivity refreshes
                // it on resume. User requests and service probes are independent.
                if (!activity.isActivityStarted && !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    deferredLatencyCheck = true
                    return@runOnUi
                }
                deferredLatencyCheck = false
                if (isTestingRealLatency) {
                    return@runOnUi
                }
                if (lastSilentTestFailTime > 0L && now - lastSilentTestFailTime < SILENT_TEST_FAILURE_BACKOFF_MS) {
                    return@runOnUi
                }
                if (now - lastSilentTestStartTime < SILENT_TEST_COOLDOWN_MS && lastMeasuredLatency > 0) {
                    return@runOnUi
                }
                lastSilentTestStartTime = now
            } else {
                deferredLatencyCheck = false
                lastSilentTestFailTime = 0L
                activeLatencyJob?.cancel()
            }

            val measuredProfile = DataStore.currentProfile
            val measuredLeaf = DataStore.activeLeafProfileId
            val seq = ++latencyTestSeq
            isTestingRealLatency = true
            activeLatencyIsSilent = silent
            if (!silent || lastMeasuredLatency <= 0) {
                updateStatusViews(customStatus = context.getText(R.string.connection_test_testing))
            }

            val scope = activity.lifecycleScope
            activeLatencyJob = scope.launch(Dispatchers.IO) {
                try {
                    val elapsed = activity.urlTest()
                    withContext(Dispatchers.Main) {
                        if (seq != latencyTestSeq) return@withContext
                        isTestingRealLatency = false
                        if (measuredProfile != DataStore.currentProfile || measuredLeaf != DataStore.activeLeafProfileId) {
                            resetLatencyState()
                            updateStatusViews()
                            return@withContext
                        }
                        if (currentState != BaseService.State.Connected && !DataStore.serviceState.connected) return@withContext
                        if (elapsed > 0) {
                            lastMeasuredLatency = elapsed
                            lastMeasureTime = android.os.SystemClock.elapsedRealtime()
                            lastSilentTestFailTime = 0L
                            LandingIpManager.updateCachedDuration(elapsed.toLong())
                            updateStatusViews(elapsed)
                        } else {
                            lastSilentTestFailTime = android.os.SystemClock.elapsedRealtime()
                            lastMeasuredLatency = -1
                            lastMeasureTime = 0L
                            updateStatusViews(customStatus = context.getText(R.string.connection_test_fail))
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    withContext(Dispatchers.Main) {
                        if (seq != latencyTestSeq) return@withContext
                        isTestingRealLatency = false
                        if (measuredProfile != DataStore.currentProfile || measuredLeaf != DataStore.activeLeafProfileId) {
                            resetLatencyState()
                            updateStatusViews()
                            return@withContext
                        }
                        if (currentState != BaseService.State.Connected && !DataStore.serviceState.connected) return@withContext
                        lastSilentTestFailTime = android.os.SystemClock.elapsedRealtime()
                        Logs.w("testConnection error: $e")
                        lastMeasuredLatency = -1
                        lastMeasureTime = 0L
                        updateStatusViews(customStatus = context.getText(R.string.connection_test_fail))
                        if (!silent) {
                            activity.snackbar(context.getString(R.string.connection_test_error, e.readableMessage)).show()
                        }
                    }
                }
            }
        }
    }

}
