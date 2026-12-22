package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.UiScaleManager

abstract class ThemedActivity : AppCompatActivity {
    constructor() : super()
    constructor(contentLayoutId: Int) : super(contentLayoutId)

    var themeResId = 0
    var uiMode = 0
    open val isDialog = false
    private var lastUseSystemTheme: Boolean = false
    private var lastWallpaperColor: Int? = null
    private var lastAppTheme: Int = 0
    private var lastNightTheme: Int = 0
    private var lastUsingNight: Boolean = false
    private var lastUiScaleSignature: String = ""
    private var pendingRecreate: Boolean = false

    fun requestRecreateOnce() {
        if (pendingRecreate || isFinishing || isDestroyed) return
        pendingRecreate = true
        ActivityCompat.recreate(this)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScaleManager.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Theme.applyNightTheme()

        lastUseSystemTheme = DataStore.useSystemTheme
        lastWallpaperColor = if (lastUseSystemTheme) Theme.getSystemWallpaperColor(this) else null
        lastAppTheme = DataStore.appTheme
        lastNightTheme = DataStore.nightTheme
        lastUsingNight = Theme.usingNightMode(this)
        lastUiScaleSignature = UiScaleManager.getSignature()

        if (!isDialog) {
            Theme.apply(this)
        } else {
            Theme.applyDialog(this)
        }

        super.onCreate(savedInstanceState)

        uiMode = resources.configuration.uiMode

        window.statusBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            WindowCompat.setDecorFitsSystemWindows(window, false)

            val insetController = WindowCompat.getInsetsController(window, window.decorView)
            val isDark = Theme.isBlackTheme(this) || Theme.usingNightMode(this)
            val isLightSurface = !isDark && ColorUtils.calculateLuminance(getColorAttr(R.attr.colorSurface)) > 0.45

            insetController.isAppearanceLightStatusBars = isLightSurface
            insetController.isAppearanceLightNavigationBars = isLightSurface
        }

        applyAppBarInsets()
    }

    fun applyAppBarInsets() {
        val content = findViewById<View>(android.R.id.content) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(content) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            findViewById<AppBarLayout>(R.id.appbar)?.apply {
                updatePadding(top = bars.top)
            }
            insets
        }
        ViewCompat.requestApplyInsets(content)

        // Increase spacing between Delete and Confirm buttons on secondary toolbars (e.g. GroupSettingsActivity)
        if (findViewById<View>(R.id.toolbar_title_view) == null) {
            if (findViewById<View?>(R.id.fragment_holder) == null) {
                findViewById<AppBarLayout?>(R.id.appbar)?.let { appbar ->
                    SeamlessAppBarHelper.attach(content, appbar)
                }
            }
            findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar)?.let { tb ->
                tb.clipChildren = false
                tb.clipToPadding = false
                tb.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    for (i in 0 until tb.childCount) {
                        val child = tb.getChildAt(i)
                        if (child is androidx.appcompat.widget.ActionMenuView) {
                            child.clipChildren = false
                            child.clipToPadding = false
                            val deleteBtn = child.findViewById<View>(R.id.action_delete)
                            if (deleteBtn != null) {
                                deleteBtn.translationX = -(6f * resources.displayMetrics.density)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        applyAppBarInsets()
    }

    override fun setContentView(layoutResID: Int) {
        super.setContentView(layoutResID)
        applyAppBarInsets()
    }

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        super.setContentView(view, params)
        applyAppBarInsets()
    }

    override fun setTheme(resId: Int) {
        super.setTheme(resId)

        themeResId = resId
    }

    override fun onResume() {
        super.onResume()
        val useSystemTheme = DataStore.useSystemTheme
        val currentWallpaperColor = if (useSystemTheme) Theme.getSystemWallpaperColor(this) else null
        val currentUsingNight = Theme.usingNightMode(this)
        val currentScaleSignature = UiScaleManager.getSignature()
        if (lastUseSystemTheme != useSystemTheme ||
            (useSystemTheme && lastWallpaperColor != currentWallpaperColor) ||
            (!useSystemTheme && lastAppTheme != DataStore.appTheme) ||
            lastNightTheme != DataStore.nightTheme ||
            lastUsingNight != currentUsingNight ||
            (this !is UiScaleSettingsActivity && lastUiScaleSignature != currentScaleSignature)) {
            Theme.applyNightTheme()
            requestRecreateOnce()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        io.nekohasekai.sagernet.ui.motion.TouchOriginTracker.recordTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        if (!isDialog && io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled()) {
            overridePendingTransition(R.anim.smooth_activity_enter, R.anim.smooth_activity_exit)
        }
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        if (!isDialog && io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled()) {
            overridePendingTransition(R.anim.smooth_activity_close_enter, R.anim.smooth_activity_close_exit)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        val nightMaskChanged =
            (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) != (uiMode and Configuration.UI_MODE_NIGHT_MASK)
        val effectiveNightChanged = Theme.usingNightMode(this) != lastUsingNight
        if (nightMaskChanged || effectiveNightChanged || newConfig.uiMode != uiMode) {
            uiMode = newConfig.uiMode
            Theme.applyNightTheme()
            if (nightMaskChanged || effectiveNightChanged) {
                requestRecreateOnce()
            }
        }
    }

    fun snackbar(@StringRes resId: Int): Snackbar = snackbar("").setText(resId)
    fun snackbar(text: CharSequence): Snackbar = snackbarInternal(text).apply {
        view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).apply {
            maxLines = 10
        }
    }

    internal open fun snackbarInternal(text: CharSequence): Snackbar = throw NotImplementedError()

}
