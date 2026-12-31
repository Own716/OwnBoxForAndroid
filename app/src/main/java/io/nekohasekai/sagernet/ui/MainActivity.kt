package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.RemoteException
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.annotation.IdRes
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.app.ActivityCompat
import com.google.android.material.floatingactionbutton.FloatingActionButton
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.updatePadding
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.ui.motion.SmoothMotion
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.animateFabMoveDelta
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.attachSmoothPress
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.playTapPop
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.showSmooth
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.SpeedDisplayData
import io.nekohasekai.sagernet.aidl.TrafficDataBatch
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import libcore.Libcore
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutMainBinding
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.UiScaleManager
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.PluginEntry
import io.nekohasekai.sagernet.group.GroupInterfaceAdapter
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.ktx.deduplicateProxies
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.alert
import io.nekohasekai.sagernet.ktx.isPlay
import io.nekohasekai.sagernet.ktx.isPreview
import io.nekohasekai.sagernet.ktx.launchCustomTab
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.parseProxies
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ui.MessageStore
import io.nekohasekai.sagernet.route.RouteTargetException
import io.nekohasekai.sagernet.ktx.Logs
import moe.matsuri.nb4a.utils.Util

class MainActivity : ThemedActivity(),
    SagerConnection.Callback,
    OnPreferenceDataStoreChangeListener,
    NavigationView.OnNavigationItemSelectedListener {

    lateinit var binding: LayoutMainBinding
    lateinit var navigation: NavigationView
    private lateinit var drawerSettingsButton: View
    private lateinit var drawerAboutButton: View
    private lateinit var drawerMenuItems: LinearLayout
    private lateinit var drawerMenuScroll: ScrollView
    private lateinit var drawerColors: DrawerColors
    private var currentMainFragment: ToolbarFragment? = null
    internal var lastHomeOrder: HomeProfileOrder? = null
    private var lastFabClickElapsedMs = 0L
    private var stateSyncJob: Job? = null
    private var mainControlsVisible: Boolean = true
    private var isMainResumed: Boolean = false
    internal var isActivityStarted: Boolean = false
    private var pendingReloadSnackbar: Boolean = false
    private var pendingBackgroundProfileSync: Boolean = false
    private var lastKnownProfileOnStop: Long = 0L
    private var lastKnownLeafOnStop: Long = 0L

    private val configurationReturn = ConfigurationReturn(
        drawerVisible = { binding.drawerLayout.isDrawerVisible(GravityCompat.START) },
        canNavigate = {
            isMainResumed && !isFinishing && !isDestroyed && !supportFragmentManager.isStateSaved
        },
        navigate = {
            if (!isCurrentFragment(R.id.nav_configuration)) {
                // Calling closeDrawers again would restart the native settling animation.
                displayFragment(ConfigurationFragment(), closeDrawer = false)
                setCheckedItem(R.id.nav_configuration)
            }
        },
    )

    private fun closeDrawerForNavigation(animate: Boolean = SmoothMotion.isEnabled()) {
        binding.drawerLayout.closeDrawer(GravityCompat.START, animate)
    }

    private fun requestConfiguration() {
        val animate = SmoothMotion.isEnabled()
        configurationReturn.request(
            animate = animate,
            refreshRateHz = if (animate) (binding.drawerLayout.display?.refreshRate ?: 0f) else 0f,
            closeDrawer = ::closeDrawerForNavigation,
        )
    }

    private fun scheduleConfigurationReturn() {
        if (!configurationReturn.pending) return
        binding.drawerLayout.removeCallbacks(configurationReturn)
        binding.drawerLayout.post(configurationReturn)
    }

    private fun cancelConfigurationReturn() {
        if (!configurationReturn.pending) return
        configurationReturn.cancel()
        binding.drawerLayout.removeCallbacks(configurationReturn)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MessageStore.setCurrentActivity(this)
        val animateInitialControls = savedInstanceState == null

        binding = LayoutMainBinding.inflate(layoutInflater)
        binding.drawerLayout.canStartFromList = { x, y ->
            val page = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ConfigurationFragment
            page?.canOpenDrawerFromList(x, y) == true && !binding.menuScrimOverlay.isShown
        }
        binding.fab.initProgress(binding.fabProgress)
        io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
            binding.fab.attachSmoothPress(0.92f)
            binding.stats.attachSmoothPress(0.975f)
        }
        binding.stats.onVisualBoundsChanged = {
            if (!isDestroyed && !isFinishing) {
                syncFabPositionForBottomBar()
            }
        }
        binding.stats.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (!isDestroyed && !isFinishing && (top != oldTop || bottom != oldBottom)) {
                syncSnackbarAnchorPosition()
            }
        }
        binding.fabContainer.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (!isDestroyed && !isFinishing && (top != oldTop || bottom != oldBottom)) {
                syncSnackbarAnchorPosition()
            }
        }
        val bottomFactor = UiScaleManager.bottomBarFactor()
        if (bottomFactor != 1.0f) {
            binding.fabContainer.scaleX = bottomFactor
            binding.fabContainer.scaleY = bottomFactor
        }
        val isNight = Theme.usingNightMode(this)
        val fabBgColor = when {
            Theme.isBlackTheme(this) -> Color.BLACK
            Theme.isWhiteTheme(this) -> Color.parseColor("#212121")
            Theme.isLightGrayTheme(this) -> Color.parseColor("#1F2937")
            else -> {
                val bg = getColorAttr(R.attr.fabColorBackground)
                if (isNight && ColorUtils.calculateLuminance(bg) > 0.75) {
                    val primary = getColorAttr(R.attr.colorPrimary)
                    if (ColorUtils.calculateLuminance(primary) > 0.75) {
                        Color.parseColor("#2C2C2E")
                    } else {
                        primary
                    }
                } else {
                    bg
                }
            }
        }
        binding.fab.backgroundTintList = ColorStateList.valueOf(fabBgColor)
        binding.fab.imageTintList = ColorStateList.valueOf(Color.WHITE)
        val drawerRoot: View
        if (themeResId !in intArrayOf(
                R.style.Theme_SagerNet_Black
            )
        ) {
            drawerRoot = binding.navView
            navigation = drawerRoot.findViewById(R.id.nav_menu_view)
            drawerSettingsButton = drawerRoot.findViewById(R.id.drawer_settings_button)
            drawerAboutButton = drawerRoot.findViewById(R.id.drawer_about_button)
            drawerMenuItems = drawerRoot.findViewById(R.id.drawer_menu_items)
            drawerMenuScroll = drawerRoot.findViewById(R.id.drawer_menu_scroll)
            binding.drawerLayout.removeView(binding.navViewBlack)
        } else {
            drawerRoot = binding.navViewBlack
            navigation = drawerRoot.findViewById(R.id.nav_menu_view_black)
            drawerSettingsButton = drawerRoot.findViewById(R.id.drawer_settings_button_black)
            drawerAboutButton = drawerRoot.findViewById(R.id.drawer_about_button_black)
            drawerMenuItems = drawerRoot.findViewById(R.id.drawer_menu_items_black)
            drawerMenuScroll = drawerRoot.findViewById(R.id.drawer_menu_scroll_black)
            binding.drawerLayout.removeView(binding.navView)
        }
        val drawerFactor = UiScaleManager.drawerFactor()
        val baseDrawerWidthDp = 265f
        val drawerWidth = minOf(
            (baseDrawerWidthDp * resources.displayMetrics.density * drawerFactor.coerceIn(0.8f, 1.15f)).toInt(),
            resources.displayMetrics.widthPixels - (72 * resources.displayMetrics.density).toInt(),
        )
        drawerRoot.layoutParams = drawerRoot.layoutParams.apply { width = drawerWidth }
        val drawerRadius = resources.getDimension(R.dimen.drawer_corner_radius)
        drawerRoot.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    outline.setRoundRect(0, 0, view.width + drawerRadius.toInt(), view.height, drawerRadius)
                } else {
                    outline.setRoundRect(-drawerRadius.toInt(), 0, view.width, view.height, drawerRadius)
                }
            }
        }
        drawerRoot.clipToOutline = true
        drawerRoot.elevation = dp(8).toFloat()
        if (drawerFactor != 1.0f) {
            // Scale the contents before measurement so the buttons cannot overlap.
            (drawerSettingsButton as com.google.android.material.button.MaterialButton).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textSize * drawerFactor)
                iconSize = (dp(24) * drawerFactor).toInt()
            }
            val inset = ((dp(48) - dp(24) * drawerFactor) / 2).toInt()
            drawerAboutButton.setPadding(inset, inset, inset, inset)
        }
        navigation.setNavigationItemSelectedListener(this)
        refreshNavMenu()
        var drawerCascadeArmed = true
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                if (configurationReturn.pending && configurationReturn.onSlide(slideOffset, drawerView.drawingTime)) {
                    scheduleConfigurationReturn()
                }
                if (slideOffset <= 0.01f) {
                    drawerCascadeArmed = true
                } else if (drawerCascadeArmed && slideOffset > 0.04f) {
                    drawerCascadeArmed = false
                    if (SmoothMotion.isEnabled()) {
                        val shiftX = -dp(16).toFloat()
                        val dur = 220L
                        var step = 0
                        for (i in 0 until drawerMenuItems.childCount) {
                            val child = drawerMenuItems.getChildAt(i)
                            if (child.visibility != View.VISIBLE || child.height <= 4) continue
                            val delay = (step * 15L).coerceAtMost(110L)
                            step++
                            child.animate().cancel()
                            child.translationX = shiftX
                            child.alpha = 0.35f
                            child.animate()
                                .translationX(0f)
                                .alpha(1f)
                                .setStartDelay(delay)
                                .setDuration(dur)
                                .setInterpolator(SmoothMotion.smoothOutInterpolator)
                                .start()
                        }
                        listOf(drawerSettingsButton, drawerAboutButton).forEach { btn ->
                            val delay = (step * 15L).coerceAtMost(120L)
                            step++
                            btn.animate().cancel()
                            btn.translationX = shiftX
                            btn.alpha = 0.35f
                            btn.animate()
                                .translationX(0f)
                                .alpha(1f)
                                .setStartDelay(delay)
                                .setDuration(dur)
                                .setInterpolator(SmoothMotion.smoothOutInterpolator)
                                .start()
                        }
                    }
                }
            }

            override fun onDrawerOpened(drawerView: View) {
                cancelConfigurationReturn()
                updateProxyModeCard()
            }

            override fun onDrawerClosed(drawerView: View) {
                scheduleConfigurationReturn()
            }

            override fun onDrawerStateChanged(newState: Int) {
                if (newState == DrawerLayout.STATE_DRAGGING) {
                    cancelConfigurationReturn()
                    updateProxyModeCard()
                }
                // Closing a partially opened drawer may only deliver STATE_IDLE.
                if (newState != DrawerLayout.STATE_IDLE || !configurationReturn.pending) return
                if (binding.drawerLayout.isDrawerVisible(GravityCompat.START)) {
                    cancelConfigurationReturn()
                } else {
                    scheduleConfigurationReturn()
                }
            }
        })
        drawerSettingsButton.setOnClickListener {
            cancelConfigurationReturn()
            if (isCurrentFragment(R.id.nav_settings)) {
                closeDrawerForNavigation()
            } else {
                displayFragmentWithId(R.id.nav_settings)
            }
        }
        drawerAboutButton.setOnClickListener {
            cancelConfigurationReturn()
            if (isCurrentFragment(R.id.nav_about)) {
                closeDrawerForNavigation()
            } else {
                displayFragmentWithId(R.id.nav_about)
            }
        }
        io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
            drawerSettingsButton.attachSmoothPress(0.95f)
            drawerAboutButton.attachSmoothPress(0.94f)
        }
        ViewCompat.setOnApplyWindowInsetsListener(drawerRoot) { view, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(top = systemBars.top, bottom = systemBars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(drawerRoot)
        attachDrawerScrollFades(
            drawerRoot,
            if (themeResId !in intArrayOf(R.style.Theme_SagerNet_Black)) R.id.drawer_top_fade else R.id.drawer_top_fade_black,
            if (themeResId !in intArrayOf(R.style.Theme_SagerNet_Black)) R.id.drawer_bottom_fade else R.id.drawer_bottom_fade_black,
        )

        if (savedInstanceState == null) {
            displayFragmentWithId(R.id.nav_configuration)
        } else {
            currentMainFragment =
                supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
            val currentNavigationItem = when (currentMainFragment) {
                is ConfigurationFragment -> R.id.nav_configuration
                is GroupFragment -> R.id.nav_group
                is RouteFragment -> R.id.nav_route
                is SettingsFragment -> R.id.nav_settings
                is WebviewFragment -> R.id.nav_dashboard
                is DiagnosticsFragment -> R.id.nav_diagnostics
                is ConnectionsFragment -> R.id.nav_connections
                is ToolsFragment -> R.id.nav_tools
                is LogcatFragment -> R.id.nav_logcat
                is LiveGraphsFragment -> R.id.nav_live_graphs
                is DocsFragment -> R.id.nav_docs
                is AboutFragment -> R.id.nav_about
                else -> null
            }
            currentNavigationItem?.let { setCheckedItem(it) }
        }
        onBackPressedDispatcher.addCallback {
            if (binding.drawerLayout.isDrawerVisible(GravityCompat.START)) {
                cancelConfigurationReturn()
                binding.drawerLayout.closeDrawers()
                return@addCallback
            }
            if (binding.menuScrimOverlay?.visibility == View.VISIBLE) {
                hideMenuScrim()
                val fragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
                if (fragment?.isToolbarInitialized == true) {
                    try {
                        fragment.toolbar.dismissPopupMenus()
                    } catch (_: Throwable) {}
                }
                return@addCallback
            }
            val fragment = supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
            if (fragment?.onBackPressed() == true) return@addCallback
            if (fragment is ConfigurationFragment) {
                moveTaskToBack(true)
            } else {
                requestConfiguration()
            }
        }

        binding.fab.setOnClickListener {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFabClickElapsedMs < 400L) return@setOnClickListener
            lastFabClickElapsedMs = now

            if (DataStore.hapticFeedback) it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            val state = DataStore.serviceState
            when {
                state == BaseService.State.Suspended -> {
                    if (DataStore.serviceMode == Key.MODE_VPN && android.net.VpnService.prepare(this) != null) {
                        SagerNet.stopService()
                        connect.launch(null)
                    } else {
                        SagerNet.smartResume()
                    }
                }
                state == BaseService.State.Stopping -> {
                    SagerNet.stopService()
                    resyncServiceStateAsync()
                }
                state.canStop -> {
                    SagerNet.stopService()
                    if (connection.service == null) {
                        changeState(BaseService.State.Stopped, animate = true)
                        connection.disconnect(this)
                        connection.connect(this, this)
                    } else {
                        resyncServiceStateAsync(initialDelayMs = 300L)
                    }
                }
                else -> connect.launch(null)
            }
        }
        binding.stats.setOnClickListener {
            if (DataStore.hapticFeedback) it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            if (DataStore.serviceState.connected) binding.stats.onIpDetailClicked()
        }

        setContentView(binding.root)
        applyBottomBarLayoutStyle()
        currentMainFragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
                ?: currentMainFragment
        if (!animateInitialControls) {
            syncMainControls(showWhenConnected = false, animate = false)
        }
        changeState(
            BaseService.State.Idle,
            animate = false,
            animateControls = false,
        )
        connection.connect(this, this)
        DataStore.configurationStore.registerChangeListener(this)
        GroupManager.userInterface = GroupInterfaceAdapter(this)

        // A new task can be opened while the VPN process is still running.
        if (savedInstanceState == null) {
            SubscriptionUpdater.updateOnLaunch()
        }

        if (intent?.action == Intent.ACTION_VIEW) {
            onNewIntent(intent)
        }

        // sdk 33 notification
        if (Build.VERSION.SDK_INT >= 33) {
            val checkPermission =
                ContextCompat.checkSelfPermission(this@MainActivity, POST_NOTIFICATIONS)
            if (checkPermission != PackageManager.PERMISSION_GRANTED) {
                //动态申请
                ActivityCompat.requestPermissions(
                    this@MainActivity, arrayOf(POST_NOTIFICATIONS), 0
                )
            }
        }

        val isPreRelease = isPreview && (BuildConfig.PRE_VERSION_NAME.contains("preview", true) || BuildConfig.PRE_VERSION_NAME.contains("beta", true) || BuildConfig.PRE_VERSION_NAME.contains("alpha", true))
        if (savedInstanceState == null && isPreRelease && DataStore.previewHintDismissedVersion != BuildConfig.PRE_VERSION_NAME) {
            MaterialAlertDialogBuilder(this)
                .setTitle(BuildConfig.PRE_VERSION_NAME)
                .setMessage(R.string.preview_version_hint)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.preview_hint_dont_show_again) { _, _ ->
                    DataStore.previewHintDismissedVersion = BuildConfig.PRE_VERSION_NAME
                }
                .showSmooth()
        }
    }

    override fun onResume() {
        super.onResume()
        isMainResumed = true
        MessageStore.setCurrentActivity(this)

        if (DataStore.hideFromRecentApps) {
            applyHideFromRecentApps(DataStore.hideFromRecentApps)
        }

        checkClipboardOnResume()
        binding.stats.refreshDisplay()
        applyBottomBarLayoutStyle()
        refreshNavMenu(
            DataStore.enableClashAPI,
            DataStore.enableConnectionsMonitor,
            DataStore.trafficHistoryEnabled,
        )
        resyncServiceStateAsync()
        syncSnackbarAnchorPosition()
        flushPendingReloadSnackbarIfNeeded()
    }

    override fun onPause() {
        isMainResumed = false
        super.onPause()
    }

    private fun flushPendingReloadSnackbarIfNeeded() {
        if (!pendingReloadSnackbar) return
        pendingReloadSnackbar = false
        if (!DataStore.serviceState.canStop) return
        binding.coordinator.post {
            if (isDestroyed || isFinishing || !isMainResumed || !DataStore.serviceState.canStop) return@post
            syncSnackbarAnchorPosition()
            snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                SagerNet.reloadService()
            }.show()
        }
    }

    private var lastPromptedClipboard: String = ""

    private fun checkClipboardOnResume() {
        try {
            val text = SagerNet.getClipboardText().trim()
            if (text.isBlank() || text == lastPromptedClipboard || text.length < 8) return
            val looksLikeProxy = text.startsWith("vless://", ignoreCase = true) ||
                    text.startsWith("xhttp://", ignoreCase = true) ||
                    text.startsWith("splithttp://", ignoreCase = true) ||
                    text.startsWith("vmess://", ignoreCase = true) ||
                    text.startsWith("ss://", ignoreCase = true) ||
                    text.startsWith("ssr://", ignoreCase = true) ||
                    text.startsWith("trojan://", ignoreCase = true) ||
                    text.startsWith("hysteria://", ignoreCase = true) ||
                    text.startsWith("hysteria2://", ignoreCase = true) ||
                    text.startsWith("hy2://", ignoreCase = true) ||
                    text.startsWith("tuic://", ignoreCase = true) ||
                    text.startsWith("juicity://", ignoreCase = true) ||
                    text.startsWith("snell://", ignoreCase = true) ||
                    text.startsWith("anytls://", ignoreCase = true) ||
                    text.startsWith("mierus://", ignoreCase = true) ||
                    text.startsWith("wireguard://", ignoreCase = true) ||
                    text.startsWith("awg://", ignoreCase = true) ||
                    text.startsWith("sn://", ignoreCase = true) ||
                    text.startsWith("clash://", ignoreCase = true)

            if (!looksLikeProxy) return
            lastPromptedClipboard = text

            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.action_import)
                .setMessage(R.string.import_clipboard_prompt)
                .setPositiveButton(R.string.action_import) { _, _ ->
                    runOnDefaultDispatcher {
                        try {
                            val rawProxies = io.nekohasekai.sagernet.group.RawUpdater.parseRaw(text)
                            val currentGroup = DataStore.currentGroup()
                            val targetId = DataStore.selectedGroupForImport()
                            val targetGroup = io.nekohasekai.sagernet.database.SagerDatabase.groupDao.getById(targetId)
                            val shouldDeduplicate = (targetGroup?.subscription?.deduplication == true) || (currentGroup.subscription?.deduplication == true)
                            val proxies = if (shouldDeduplicate) rawProxies?.deduplicateProxies() else rawProxies
                            if (!proxies.isNullOrEmpty()) {
                                proxies.forEach { profile ->
                                    ProfileManager.createProfile(targetId, profile)
                                }
                                onMainDispatcher {
                                    displayFragmentWithId(R.id.nav_configuration)
                                    snackbar(resources.getQuantityString(R.plurals.added, proxies.size, proxies.size)).show()
                                }
                            }
                        } catch (e: io.nekohasekai.sagernet.ktx.SubscriptionFoundException) {
                            if (e.link.startsWith("sn://")) {
                                importSubscription(android.net.Uri.parse(e.link))
                            } else {
                                onMainDispatcher {
                                    val subscriptionLink = android.net.Uri.parse(e.link).getQueryParameter("url") ?: e.link
                                    startActivity(Intent(this@MainActivity, GroupSettingsActivity::class.java).apply {
                                        putExtra(GroupSettingsActivity.EXTRA_FROM_CLIPBOARD, true)
                                        putExtra(GroupSettingsActivity.EXTRA_GROUP_SUBSCRIPTION_LINK, subscriptionLink)
                                    })
                                }
                            }
                        } catch (e: Exception) {
                            io.nekohasekai.sagernet.ktx.Logs.w(e)
                            onMainDispatcher {
                                snackbar(e.readableMessage).show()
                            }
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .showSmooth()
        } catch (e: Exception) {
            io.nekohasekai.sagernet.ktx.Logs.w(e)
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        scheduleConfigurationReturn()
        val restoredFragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        if (restoredFragment != null && restoredFragment !== currentMainFragment) {
            currentMainFragment = restoredFragment
            syncMainControls(
                fragment = restoredFragment,
                showWhenConnected = DataStore.serviceState == BaseService.State.Connected,
                animate = false,
            )
        }
    }

    fun applyHideFromRecentApps(hide: Boolean) {
        try {
            val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val tasks = activityManager.appTasks
            if (tasks.isNotEmpty()) {
                val task = tasks[0]
                task.setExcludeFromRecents(hide)
            }
        } catch (e: Exception) {
            Logs.w("Failed to set excludeFromRecents: ${e.message}")
        }
    }

    fun refreshNavMenu(
        clashApi: Boolean = DataStore.enableClashAPI,
        connectionsMonitor: Boolean = DataStore.enableConnectionsMonitor,
        trafficCharts: Boolean = DataStore.trafficHistoryEnabled,
    ) {
        val dashboard = navigation.menu.findItem(R.id.nav_dashboard)
        val connections = navigation.menu.findItem(R.id.nav_connections)
        val liveGraphs = navigation.menu.findItem(R.id.nav_live_graphs)
        // A new theme or UI scale recreates this activity. Reuse the rows on normal resume.
        if (drawerMenuItems.childCount != 0 && dashboard?.isVisible == clashApi &&
            connections?.isVisible == connectionsMonitor &&
            liveGraphs?.isVisible == trafficCharts) {
            updateProxyModeCard()
            return
        }
        dashboard?.isVisible = clashApi
        connections?.isVisible = connectionsMonitor
        liveGraphs?.isVisible = trafficCharts
        rebuildDrawerItems()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelConfigurationReturn()

        val uri = intent.data ?: return

        runOnDefaultDispatcher {
            if (uri.scheme == "sn" && uri.host == "subscription" || uri.scheme == "clash") {
                importSubscription(uri)
            } else {
                importProfile(uri)
            }
        }
    }

    fun urlTest(): Int {
        if (!DataStore.serviceState.connected || connection.service == null) {
            error("not started")
        }
        return connection.service!!.urlTest()
    }

    suspend fun importSubscription(uri: Uri) {
        val group: ProxyGroup

        val url = uri.getQueryParameter("url")
        if (!url.isNullOrBlank()) {
            group = ProxyGroup(type = GroupType.SUBSCRIPTION)
            val subscription = SubscriptionBean()
            group.subscription = subscription

            // cleartext format
            subscription.link = url
            group.name = uri.getQueryParameter("name")
        } else {
            val data = uri.encodedQuery.takeIf { !it.isNullOrBlank() } ?: return
            try {
                group = KryoConverters.deserialize(
                    ProxyGroup().apply { export = true }, Util.zlibDecompress(Util.b64Decode(data))
                ).apply {
                    export = false
                }
            } catch (e: Exception) {
                onMainDispatcher {
                    alert(e.readableMessage).show()
                }
                return
            }
        }

        val name = group.name.takeIf { !it.isNullOrBlank() } ?: group.subscription?.link
        ?: group.subscription?.token
        if (name.isNullOrBlank()) return

        if (group.name.isNullOrBlank()) {
            val candidate = group.subscription?.link?.takeIf { it.isNotBlank() }?.let {
                io.nekohasekai.sagernet.group.RawUpdater.extractAirportName(it)
            }
            group.name = candidate ?: ("Subscription #" + System.currentTimeMillis())
        }

        onMainDispatcher {

            displayFragmentWithId(R.id.nav_group)

            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.subscription_import)
                .setMessage(getString(R.string.subscription_import_message, name))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportSubscription(group)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()

        }

    }

    private suspend fun finishImportSubscription(subscription: ProxyGroup) {
        GroupManager.createGroup(subscription)
        GroupUpdater.startUpdate(subscription, true)
    }

    suspend fun importProfile(uri: Uri) {
        val profile = try {
            parseProxies(uri.toString()).getOrNull(0) ?: error(getString(R.string.no_proxies_found))
        } catch (e: Exception) {
            onMainDispatcher {
                alert(e.readableMessage).show()
            }
            return
        }

        onMainDispatcher {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(R.string.profile_import)
                .setMessage(getString(R.string.profile_import_message, profile.displayName()))
                .setPositiveButton(R.string.yes) { _, _ ->
                    runOnDefaultDispatcher {
                        finishImportProfile(profile)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

    }

    private suspend fun finishImportProfile(profile: AbstractBean) {
        val targetId = DataStore.selectedGroupForImport()

        ProfileManager.createProfile(targetId, profile)

        onMainDispatcher {
            displayFragmentWithId(R.id.nav_configuration)

            snackbar(resources.getQuantityString(R.plurals.added, 1, 1)).show()
        }
    }

    override fun missingPlugin(profileName: String, pluginName: String) {
        val pluginEntity = PluginEntry.find(pluginName)

        // unknown exe or neko plugin
        if (pluginEntity == null) {
            snackbar(getString(R.string.plugin_unknown, pluginName)).show()
            return
        }

        // official exe

        MaterialAlertDialogBuilder(this).setTitle(R.string.missing_plugin)
            .setMessage(
                getString(
                    R.string.profile_requiring_plugin, profileName, pluginEntity.displayName
                )
            )
            .setPositiveButton(R.string.action_download) { _, _ ->
                showDownloadDialog(pluginEntity)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.action_learn_more) { _, _ ->
                launchCustomTab("https://t.me/OwnBoxs")
            }
            .showSmooth()
    }

    private fun showDownloadDialog(pluginEntry: PluginEntry) {
        var index = 0
        var playIndex = -1
        var fdroidIndex = -1

        val items = mutableListOf<String>()
        if (pluginEntry.downloadSource.playStore) {
            items.add(getString(R.string.install_from_play_store))
            playIndex = index++
        }
        if (pluginEntry.downloadSource.fdroid) {
            items.add(getString(R.string.install_from_fdroid))
            fdroidIndex = index++
        }

        items.add(getString(R.string.download))
        val downloadIndex = index

        MaterialAlertDialogBuilder(this).setTitle(pluginEntry.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    playIndex -> launchCustomTab("https://play.google.com/store/apps/details?id=${pluginEntry.packageName}")
                    fdroidIndex -> launchCustomTab("https://f-droid.org/packages/${pluginEntry.packageName}/")
                    downloadIndex -> launchCustomTab(pluginEntry.downloadSource.downloadLink)
                }
            }
            .showSmooth()
    }

    fun isCurrentFragment(@IdRes id: Int): Boolean {
        val current = currentMainFragment
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)
        return when (id) {
            R.id.nav_configuration -> current is ConfigurationFragment
            R.id.nav_group -> current is GroupFragment
            R.id.nav_route -> current is RouteFragment
            R.id.nav_settings -> current is SettingsFragment
            R.id.nav_dashboard -> current is WebviewFragment
            R.id.nav_diagnostics -> current is DiagnosticsFragment
            R.id.nav_connections -> current is ConnectionsFragment
            R.id.nav_tools -> current is ToolsFragment
            R.id.nav_logcat -> current is LogcatFragment
            R.id.nav_live_graphs -> current is LiveGraphsFragment
            R.id.nav_docs -> current is DocsFragment
            R.id.nav_about -> current is AboutFragment
            else -> false
        }
    }

    fun setCheckedItem(@IdRes id: Int) {
        val menu = navigation.menu
        fun uncheckAll(m: Menu) {
            for (i in 0 until m.size()) {
                val item = m.getItem(i)
                if (item.hasSubMenu()) {
                    item.subMenu?.let { uncheckAll(it) }
                }
                if (item.isChecked && item.itemId != id) item.isChecked = false
            }
        }
        uncheckAll(menu)
        menu.findItem(id)?.let { if (!it.isChecked) it.isChecked = true }
        updateDrawerItemSelection(id)
        drawerSettingsButton.isSelected = id == R.id.nav_settings
        drawerAboutButton.isSelected = id == R.id.nav_about
    }

    private fun attachDrawerScrollFades(drawerRoot: View, topFadeId: Int, bottomFadeId: Int) {
        val topFade = drawerRoot.findViewById<View>(topFadeId)
        val bottomFade = drawerRoot.findViewById<View>(bottomFadeId)
        val surface = getColorAttr(R.attr.colorSurface)
        val transparentSurface = ColorUtils.setAlphaComponent(surface, 0)
        topFade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(surface, transparentSurface),
        )
        bottomFade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(transparentSurface, surface),
        )

        fun updateFades() {
            val scrollable = drawerMenuItems.height > drawerMenuScroll.height + 1
            topFade.visibility = if (scrollable && drawerMenuScroll.canScrollVertically(-1)) View.VISIBLE else View.GONE
            bottomFade.visibility = if (scrollable && drawerMenuScroll.canScrollVertically(1)) View.VISIBLE else View.GONE
        }

        drawerMenuScroll.viewTreeObserver.addOnScrollChangedListener { updateFades() }
        drawerMenuItems.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateFades() }
        drawerMenuScroll.post { updateFades() }
    }

    private fun rebuildDrawerItems() {
        drawerColors = readDrawerColors()
        drawerMenuItems.removeAllViews()
        val drawerFactor = UiScaleManager.drawerFactor()
        val rowHeight = (dp(45) * drawerFactor).toInt().coerceIn(dp(36), dp(64))
        val iconSize = (dp(22) * drawerFactor).toInt().coerceIn(dp(16), dp(30))
        val groupGap = (dp(10) * drawerFactor).toInt().coerceAtLeast(dp(6))
        val titleGap = (dp(14) * drawerFactor).toInt().coerceAtLeast(dp(10))
        var previousGroup: Int? = null
        val menu = navigation.menu
        for (index in 0 until menu.size()) {
            val item = menu.getItem(index)
            if (!item.isVisible) continue

            if (previousGroup != null && previousGroup != item.groupId) {
                if (previousGroup == 0) {
                    addProxyModeCard()
                }
                drawerMenuItems.addView(View(this), LinearLayout.LayoutParams(1, groupGap))
            }
            previousGroup = item.groupId

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = rowHeight
                setPadding(dp(14), dp(6), dp(14), dp(6))
                isClickable = true
                isFocusable = true
                tag = item.itemId
                isSelected = item.isChecked
                contentDescription = item.title
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            }
            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
                bottomMargin = dp(5)
            }
            row.background = drawerRowBackground(selected = item.isChecked)
            val contentColor = drawerColors.content(item.isChecked)

            val icon = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                val iconDrawable = item.icon?.mutate()
                iconDrawable?.setTint(contentColor)
                setImageDrawable(iconDrawable)
            }
            row.addView(icon, LinearLayout.LayoutParams(iconSize, iconSize))

            val title = TextView(this).apply {
                text = item.title
                textSize = 16f * drawerFactor
                setTextColor(contentColor)
                typeface = Typeface.create("sans-serif-medium", if (item.isChecked) Typeface.BOLD else Typeface.NORMAL)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = titleGap
            })
            row.setOnClickListener { onNavigationItemSelected(item) }
            io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                row.attachSmoothPress(0.97f)
            }
            drawerMenuItems.addView(row, rowParams)
        }
        drawerMenuItems.post { drawerMenuScroll.requestLayout() }
    }

    private data class DrawerColors(
        val normal: Int,
        val selected: Int,
        val selectedFill: Int,
        val ripple: Int,
    ) {
        fun content(checked: Boolean) = if (checked) selected else normal
    }

    // Resolve once when rebuilding the drawer, never per row.
    private fun readDrawerColors(): DrawerColors {
        val night = Theme.usingNightMode(this)
        val themeId = Theme.resolveEffectiveThemeId(DataStore.appTheme, night)
        val black = themeId == Theme.BLACK
        val normal = when {
            black -> Color.parseColor("#A1A1AA")
            night -> Color.parseColor("#94A3B8")
            else -> Color.parseColor("#475569")
        }
        val selected = when {
            black -> Color.WHITE
            night -> Color.parseColor("#E2E8F0")
            else -> normal
        }
        val fill = when (themeId) {
            Theme.BLACK -> Color.parseColor("#27272A")
            Theme.WHITE, Theme.LIGHT_GRAY -> getColorAttr(R.attr.colorSurfaceVariant)
            else -> {
                val primary = Theme.getPrimaryColor(this)
                if (night) ColorUtils.setAlphaComponent(primary, 48)
                else ColorUtils.blendARGB(Color.WHITE, primary, 0.13f)
            }
        }
        val ripple = ColorUtils.setAlphaComponent(getColorAttr(R.attr.colorOnSurface), 20)
        return DrawerColors(normal, selected, fill, ripple)
    }

    private fun updateDrawerItemSelection(selectedId: Int) {
        for (index in 0 until drawerMenuItems.childCount) {
            val row = drawerMenuItems.getChildAt(index) as? LinearLayout ?: continue
            val itemId = row.tag as? Int ?: continue
            val selected = itemId == selectedId
            if (row.isSelected == selected) continue
            row.isSelected = selected
            row.background = drawerRowBackground(selected)
            val contentColor = drawerColors.content(selected)
            (row.getChildAt(0) as? ImageView)?.drawable?.setTint(contentColor)
            val titleView = row.getChildAt(1) as? TextView
            titleView?.setTextColor(contentColor)
            titleView?.typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private var proxyModeCardView: View? = null
    private data class ProxyModeRenderState(
        val isGlobal: Boolean,
        val isSmart: Boolean,
        val isAppProxyEnabled: Boolean,
        val hasEnabledCustomRules: Boolean,
    )

    private var renderedModes: ProxyModeRenderState? = null
    private var cachedHasEnabledCustomRules: Boolean = true
    private var customRuleCountJob: Job? = null

    private fun addProxyModeCard() {
        val proxyModeView = layoutInflater.inflate(R.layout.layout_drawer_proxy_mode, drawerMenuItems, false)
        proxyModeCardView = proxyModeView
        renderedModes = null

        val btnSmart = proxyModeView.findViewById<View>(R.id.btn_mode_smart)
        val btnGlobal = proxyModeView.findViewById<View>(R.id.btn_mode_global)
        val btnAppProxy = proxyModeView.findViewById<View>(R.id.btn_app_proxy)
        val btnCustomRoute = proxyModeView.findViewById<View>(R.id.btn_custom_route)

        btnSmart.attachSmoothPress(isCompactButton = true)
        btnGlobal.attachSmoothPress(isCompactButton = true)
        btnAppProxy.attachSmoothPress(isCompactButton = true)
        btnCustomRoute.attachSmoothPress(isCompactButton = true)

        btnSmart.setOnClickListener {
            cancelConfigurationReturn()
            it.playTapPop(0.88f)
            if (DataStore.smartMode && !DataStore.globalMode) {
                DataStore.smartMode = false
            } else {
                DataStore.smartMode = true
                DataStore.globalMode = false
            }
            updateProxyModeCard(proxyModeView)
            if (DataStore.serviceState.canStop) {
                runCatching { SagerNet.reloadService() }
            }
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        }

        btnGlobal.setOnClickListener {
            cancelConfigurationReturn()
            it.playTapPop(0.88f)
            if (DataStore.globalMode) {
                DataStore.globalMode = false
            } else {
                DataStore.globalMode = true
                DataStore.smartMode = false
            }
            updateProxyModeCard(proxyModeView)
            if (DataStore.serviceState.canStop) {
                runCatching { SagerNet.reloadService() }
            }
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        }

        btnAppProxy.setOnClickListener {
            cancelConfigurationReturn()
            startActivity(Intent(this, AppManagerActivity::class.java))
            closeDrawerForNavigation()
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        }

        btnCustomRoute.setOnClickListener {
            displayFragmentWithId(R.id.nav_route)
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        }

        updateProxyModeCard(proxyModeView)
        drawerMenuItems.addView(proxyModeView)
    }

    private fun createActiveModeToggleBackground(accentColor: Int, isDark: Boolean): RippleDrawable {
        val density = resources.displayMetrics.density
        val strokePx = (1.5f * density).toInt().coerceAtLeast(1)
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(ColorUtils.setAlphaComponent(accentColor, if (isDark) 36 else 22))
            setStroke(strokePx, accentColor)
        }
        val ripple = ColorUtils.setAlphaComponent(accentColor, 32)
        return RippleDrawable(ColorStateList.valueOf(ripple), fill, null)
    }

    private fun createThemeStatusChipBackground(accentColor: Int, isDark: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(ColorUtils.setAlphaComponent(accentColor, if (isDark) 46 else 36))
            setStroke(dp(1), ColorUtils.setAlphaComponent(accentColor, if (isDark) 130 else 115))
        }
    }

    fun refreshProxyModeCard(enabledRuleCount: Int? = null) {
        updateProxyModeCard(enabledRuleCountOverride = enabledRuleCount)
    }

    private fun updateProxyModeCard(root: View? = proxyModeCardView, enabledRuleCountOverride: Int? = null) {
        val view = root ?: return
        val isGlobal = DataStore.globalMode
        val isSmart = !isGlobal && DataStore.smartMode
        val isAppProxyEnabled = DataStore.proxyApps
        if (enabledRuleCountOverride != null) {
            cachedHasEnabledCustomRules = enabledRuleCountOverride > 0
        }
        if (!isGlobal && !isSmart && enabledRuleCountOverride == null) {
            customRuleCountJob?.cancel()
            customRuleCountJob = lifecycleScope.launch {
                val count = withContext(Dispatchers.IO) {
                    runCatching { SagerDatabase.rulesDao.enabledRuleCount() }.getOrDefault(0)
                }
                val hasEnabled = count > 0
                if (hasEnabled != cachedHasEnabledCustomRules) {
                    updateProxyModeCard(proxyModeCardView, enabledRuleCountOverride = count)
                }
            }
        }
        val hasEnabledCustomRules = cachedHasEnabledCustomRules
        val modes = ProxyModeRenderState(isGlobal, isSmart, isAppProxyEnabled, hasEnabledCustomRules)
        if (modes == renderedModes) return
        renderedModes = modes
        val btnSmart = view.findViewById<LinearLayout>(R.id.btn_mode_smart) ?: return
        val btnGlobal = view.findViewById<LinearLayout>(R.id.btn_mode_global) ?: return
        val iconSmart = view.findViewById<ImageView>(R.id.icon_mode_smart)
        val iconGlobal = view.findViewById<ImageView>(R.id.icon_mode_global)
        val textSmart = view.findViewById<TextView>(R.id.text_mode_smart)
        val textGlobal = view.findViewById<TextView>(R.id.text_mode_global)

        val isBlack = Theme.isBlackTheme(this)
        val isNight = Theme.usingNightMode(this)
        val isDark = isBlack || isNight
        val themeColor = Theme.getPrimaryColor(this)
        val accentTextColor = when {
            isBlack -> Color.WHITE
            isNight -> ColorUtils.blendARGB(themeColor, Color.WHITE, 0.25f)
            ColorUtils.calculateLuminance(themeColor) > 0.50 -> ColorUtils.blendARGB(themeColor, Color.BLACK, 0.35f)
            else -> themeColor
        }
        val onSurfaceColor = getColorAttr(R.attr.colorOnSurface)
        val onSurfaceVariantColor = getColorAttr(R.attr.colorOnSurfaceVariant)

        // 3A: Selected mode button uses theme color border + soft theme fill + theme icon/text
        if (isSmart) {
            btnSmart.background = createActiveModeToggleBackground(themeColor, isDark)
            iconSmart.drawable?.mutate()?.setTint(accentTextColor)
            textSmart.setTextColor(accentTextColor)
        } else {
            btnSmart.setBackgroundResource(R.drawable.bg_proxy_mode_btn_inactive)
            iconSmart.drawable?.mutate()?.setTint(onSurfaceVariantColor)
            textSmart.setTextColor(onSurfaceVariantColor)
        }

        if (isGlobal) {
            btnGlobal.background = createActiveModeToggleBackground(themeColor, isDark)
            iconGlobal.drawable?.mutate()?.setTint(accentTextColor)
            textGlobal.setTextColor(accentTextColor)
        } else {
            btnGlobal.setBackgroundResource(R.drawable.bg_proxy_mode_btn_inactive)
            iconGlobal.drawable?.mutate()?.setTint(onSurfaceVariantColor)
            textGlobal.setTextColor(onSurfaceVariantColor)
        }

        // 4A: App proxy keeps borderless row, only inner "已开启 ●" status pill uses user theme color
        val btnAppProxy = view.findViewById<LinearLayout>(R.id.btn_app_proxy)
        val chipAppProxy = view.findViewById<LinearLayout>(R.id.chip_app_proxy)
        val textStatusAppProxy = view.findViewById<TextView>(R.id.status_text_app_proxy)
        val dotStatusAppProxy = view.findViewById<View>(R.id.status_dot_app_proxy)

        btnAppProxy?.setBackgroundResource(R.drawable.bg_proxy_mode_row)
        if (chipAppProxy != null && textStatusAppProxy != null && dotStatusAppProxy != null) {
            if (isAppProxyEnabled) {
                chipAppProxy.background = createThemeStatusChipBackground(themeColor, isDark)
                textStatusAppProxy.text = getString(R.string.status_enabled)
                textStatusAppProxy.setTextColor(accentTextColor)
                dotStatusAppProxy.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentTextColor)
                }
            } else {
                chipAppProxy.setBackgroundResource(R.drawable.bg_chip_status_disconnected)
                textStatusAppProxy.text = getString(R.string.status_disabled)
                textStatusAppProxy.setTextColor(Color.parseColor("#94A3B8"))
                dotStatusAppProxy.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#94A3B8"))
                }
            }
        }

        // 5A: Custom route indicator: 走智能分流 / 全局生效中 / 按规则运行 / 未启用规则
        val btnCustomRoute = view.findViewById<LinearLayout>(R.id.btn_custom_route)
        val iconCustomRoute = view.findViewById<ImageView>(R.id.icon_custom_route)
        val chipCustomRoute = view.findViewById<LinearLayout>(R.id.chip_custom_route)
        val textStatusCustomRoute = view.findViewById<TextView>(R.id.status_text_custom_route)
        val dotStatusCustomRoute = view.findViewById<View>(R.id.status_dot_custom_route)

        if (chipCustomRoute != null && textStatusCustomRoute != null && dotStatusCustomRoute != null) {
            when {
                isSmart -> {
                    btnCustomRoute?.setBackgroundResource(R.drawable.bg_proxy_mode_row)
                    iconCustomRoute?.drawable?.mutate()?.setTint(onSurfaceColor)
                    chipCustomRoute.background = createThemeStatusChipBackground(themeColor, isDark)
                    textStatusCustomRoute.text = getString(R.string.status_smart_routing)
                    textStatusCustomRoute.setTextColor(accentTextColor)
                    dotStatusCustomRoute.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accentTextColor)
                    }
                }
                isGlobal -> {
                    btnCustomRoute?.setBackgroundResource(R.drawable.bg_proxy_mode_row)
                    iconCustomRoute?.drawable?.mutate()?.setTint(onSurfaceColor)
                    chipCustomRoute.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(999).toFloat()
                        setColor(Color.parseColor("#2694A3B8"))
                        setStroke(dp(1), Color.parseColor("#4D94A3B8"))
                    }
                    textStatusCustomRoute.text = getString(R.string.status_global_active)
                    textStatusCustomRoute.setTextColor(Color.parseColor("#94A3B8"))
                    dotStatusCustomRoute.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#94A3B8"))
                    }
                }
                hasEnabledCustomRules -> {
                    val density = resources.displayMetrics.density
                    val strokePx = (1.2f * density).toInt().coerceAtLeast(1)
                    btnCustomRoute?.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(14).toFloat()
                        setColor(ColorUtils.setAlphaComponent(themeColor, if (isDark) 32 else 20))
                        setStroke(strokePx, ColorUtils.setAlphaComponent(themeColor, if (isDark) 130 else 105))
                    }
                    iconCustomRoute?.drawable?.mutate()?.setTint(accentTextColor)
                    chipCustomRoute.background = createThemeStatusChipBackground(themeColor, isDark)
                    textStatusCustomRoute.text = getString(R.string.status_rule_active)
                    textStatusCustomRoute.setTextColor(accentTextColor)
                    dotStatusCustomRoute.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(accentTextColor)
                    }
                }
                else -> {
                    btnCustomRoute?.setBackgroundResource(R.drawable.bg_proxy_mode_row)
                    iconCustomRoute?.drawable?.mutate()?.setTint(onSurfaceColor)
                    chipCustomRoute.setBackgroundResource(R.drawable.bg_chip_status_disconnected)
                    textStatusCustomRoute.text = getString(R.string.status_rule_inactive)
                    textStatusCustomRoute.setTextColor(Color.parseColor("#94A3B8"))
                    dotStatusCustomRoute.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#94A3B8"))
                    }
                }
            }
        }
    }

    private fun drawerRowBackground(selected: Boolean): RippleDrawable {
        val fillColor = if (selected) drawerColors.selectedFill else Color.TRANSPARENT
        val fill = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(fillColor)
        }
        return RippleDrawable(ColorStateList.valueOf(drawerColors.ripple), fill, null)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onNavigationItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.nav_configuration && !isCurrentFragment(item.itemId)) {
            requestConfiguration()
            return true
        }
        cancelConfigurationReturn()
        if (isCurrentFragment(item.itemId)) {
            closeDrawerForNavigation()
            return true
        }
        return displayFragmentWithId(item.itemId)
    }


    @SuppressLint("CommitTransaction")
    fun displayFragment(fragment: ToolbarFragment, closeDrawer: Boolean = true) {
        cancelConfigurationReturn()
        val hadPrevious = currentMainFragment != null
        currentMainFragment = fragment
        val tx = supportFragmentManager.beginTransaction()
        val animate = hadPrevious && SmoothMotion.isEnabled()
        if (animate) {
            tx.setCustomAnimations(R.anim.smooth_page_enter, R.anim.smooth_page_exit)
        }
        // Reveal hidden controls with the incoming view. Service state callbacks
        // can still update them immediately while the transaction is pending.
        val returningHome = hadPrevious && fragment is ConfigurationFragment && !mainControlsVisible
        fun syncDestination() {
            if (currentMainFragment !== fragment || isFinishing || isDestroyed) return
            syncMainControls(
                fragment,
                showWhenConnected = DataStore.serviceState == BaseService.State.Connected,
                animate = true,
            )
        }
        tx.replace(R.id.fragment_holder, fragment)
        if (returningHome) {
            tx.runOnCommit {
                if (currentMainFragment === fragment) {
                    val target = fragment.view
                    if (target == null) syncDestination()
                    else target.doOnPreDraw {
                        if (fragment.view === target && !mainControlsVisible) syncDestination()
                    }
                }
            }
        }
        tx.commitAllowingStateLoss()
        if (closeDrawer && binding.drawerLayout.isDrawerVisible(GravityCompat.START)) {
            closeDrawerForNavigation(animate)
        }
        if (!returningHome) syncDestination()
    }

    private var lastFabScrollTransY: Float = 0f

    private fun applyBottomBarLayoutStyle() {
        val style = DataStore.bottomBarStyle.coerceIn(0, 2)
        binding.stats.applyStyleMode(style)
        syncFabPositionForBottomBar(style)
    }

    private fun syncFabPositionForBottomBar(style: Int = binding.stats.bottomBarStyle) {
        val fabLp = binding.fabContainer.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        val prevTop = binding.fabContainer.top
        val prevLeft = binding.fabContainer.left
        val wasLaidOut = binding.fabContainer.isLaidOut && binding.fabContainer.visibility == View.VISIBLE
        var lpChanged = false

        fun updateLp(
            anchorId: Int,
            anchorGravity: Int,
            gravity: Int,
            leftMargin: Int,
            rightMargin: Int,
            bottomMargin: Int,
        ) {
            if (fabLp.anchorId != anchorId) {
                fabLp.anchorId = anchorId
                lpChanged = true
            }
            if (fabLp.anchorGravity != anchorGravity) {
                fabLp.anchorGravity = anchorGravity
                lpChanged = true
            }
            if (fabLp.gravity != gravity) {
                fabLp.gravity = gravity
                lpChanged = true
            }
            if (fabLp.leftMargin != leftMargin || fabLp.rightMargin != rightMargin || fabLp.bottomMargin != bottomMargin || fabLp.topMargin != 0) {
                fabLp.setMargins(leftMargin, 0, rightMargin, bottomMargin)
                lpChanged = true
            }
        }

        val ringWidthPx = dp(8)
        val ringHalf = ringWidthPx / 2

        if (style == 2) {
            if (binding.fab.customSize != FloatingActionButton.NO_CUSTOM_SIZE) {
                binding.fab.customSize = FloatingActionButton.NO_CUSTOM_SIZE
            }
            binding.fab.syncProgressSize(dp(56), ringWidthPx)
            val targetContainerElev = dp(7).toFloat()
            if (binding.fabContainer.elevation != targetContainerElev) binding.fabContainer.elevation = targetContainerElev
            val targetFabElev = dp(6).toFloat()
            if (binding.fab.compatElevation != targetFabElev) binding.fab.compatElevation = targetFabElev
            val targetProgElev = dp(1).toFloat()
            if (binding.fabProgress.elevation != targetProgElev) binding.fabProgress.elevation = targetProgElev
            updateLp(
                anchorId = R.id.stats,
                anchorGravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                gravity = Gravity.NO_GRAVITY,
                leftMargin = 0,
                rightMargin = 0,
                // Keep the anchored notch when the bar is visible. CoordinatorLayout
                // also clamps the hidden-bar position above the navigation inset.
                bottomMargin = binding.stats.currentNavBottomInsetPx() + dp(18) - ringHalf,
            )
            if (lastFabScrollTransY != 0f || binding.fabContainer.translationY != 0f) {
                lastFabScrollTransY = 0f
                binding.fabContainer.animate().cancel()
                binding.fabContainer.translationY = 0f
                binding.fab.translationY = 0f
                binding.fabProgress.translationY = 0f
            }
        } else {
            val statsActive = binding.stats.isConnectedAndAllowed()
            val statsScrollHidden = binding.stats.isScrollHiddenState()
            val navInset = binding.stats.currentNavBottomInsetPx()
            val statsBottom = binding.stats.currentBottomMarginPx()
            val targetSize = when {
                style == 0 && statsActive -> dp(46)
                style == 0 -> dp(54)
                statsActive -> dp(52)
                else -> dp(56)
            }
            if (binding.fab.customSize != targetSize) {
                binding.fab.customSize = targetSize
            }
            binding.fab.syncProgressSize(targetSize, ringWidthPx)
            val targetContainerElev = dp(11).toFloat()
            if (binding.fabContainer.elevation != targetContainerElev) binding.fabContainer.elevation = targetContainerElev
            val targetFabElev = dp(10).toFloat()
            if (binding.fab.compatElevation != targetFabElev) binding.fab.compatElevation = targetFabElev
            val targetProgElev = dp(1).toFloat()
            if (binding.fabProgress.elevation != targetProgElev) binding.fabProgress.elevation = targetProgElev

            val targetGravity = if (style == 0) Gravity.BOTTOM or Gravity.END else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            val rawRightMargin = when {
                style == 0 && statsActive -> dp(24)
                style == 0 -> dp(20)
                else -> 0
            }
            val targetRightMargin = if (style == 0) (rawRightMargin - ringHalf).coerceAtLeast(0) else 0
            val statsHeight = binding.stats.height.takeIf { it > 0 } ?: dp(if (style == 0) 64 else 60)
            val restBottom = dp(18) + navInset
            val activeBottom = if (style == 0) {
                statsBottom + ((statsHeight - targetSize) / 2).coerceAtLeast(dp(6))
            } else {
                statsBottom + statsHeight - dp(22)
            }
            val rawBottomMargin = if (statsActive) activeBottom else restBottom
            val targetBottomMargin = (rawBottomMargin - ringHalf).coerceAtLeast(0)

            updateLp(
                anchorId = View.NO_ID,
                anchorGravity = Gravity.NO_GRAVITY,
                gravity = targetGravity,
                leftMargin = 0,
                rightMargin = targetRightMargin,
                bottomMargin = targetBottomMargin,
            )

            val desiredTransY = if (statsActive && statsScrollHidden) {
                (rawBottomMargin - restBottom).toFloat().coerceAtLeast(0f)
            } else {
                0f
            }
            if (kotlin.math.abs(lastFabScrollTransY - desiredTransY) > 0.5f) {
                lastFabScrollTransY = desiredTransY
                binding.fabContainer.animate().cancel()
                if (SmoothMotion.isEnabled()) {
                    binding.fabContainer.animateFabMoveDelta(0f, binding.fabContainer.translationY, desiredTransY)
                } else {
                    binding.fabContainer.translationY = desiredTransY
                }
            }
        }

        if (lpChanged) {
            binding.fabContainer.layoutParams = fabLp
            if (wasLaidOut && style != 2 && SmoothMotion.isEnabled()) {
                binding.fabContainer.doOnPreDraw {
                    val dx = (prevLeft - it.left).toFloat()
                    val dy = (prevTop - it.top).toFloat()
                    if (kotlin.math.abs(dx) > 1f || kotlin.math.abs(dy) > 1f) {
                        it.animateFabMoveDelta(dx, dy, lastFabScrollTransY)
                    }
                }
            }
        }
        syncSnackbarAnchorPosition()
    }

    private fun syncSnackbarAnchorPosition() {
        if (!this::binding.isInitialized) return
        val style = binding.stats.bottomBarStyle
        val anchorLp = binding.snackbarAnchor.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        val coordinatorHeight = binding.coordinator.height
        val navInset = binding.stats.currentNavBottomInsetPx()
        val statsVisible = mainControlsVisible && binding.stats.isVisuallyShowing()
        val statsFallbackHeight = binding.stats.height.takeIf { it > 0 } ?: dp(if (style == 0) 64 else 60)
        val statsFallbackBottomMargin = binding.stats.currentBottomMarginPx()
        val statsVisualTop = if (binding.stats.isLaidOut && binding.stats.height > 0 && coordinatorHeight > 0) {
            binding.stats.top
        } else {
            null
        }

        val fabVisible = mainControlsVisible &&
            binding.fabContainer.visibility == View.VISIBLE &&
            binding.fab.visibility == View.VISIBLE
        val fabLp = binding.fabContainer.layoutParams as? CoordinatorLayout.LayoutParams
        val fabHeight = binding.fabContainer.height.takeIf { it > 0 } ?: dp(64)
        val fabScaleExtraTop = (fabHeight * ((binding.fabContainer.scaleY - 1f).coerceAtLeast(0f) / 2f)).toInt()
        val fabFallbackHeight = fabHeight + fabScaleExtraTop
        val fabFallbackBottomMargin = if (style == 2) {
            if (statsVisible) {
                (statsFallbackBottomMargin + statsFallbackHeight - (fabHeight / 2)).coerceAtLeast(0)
            } else {
                navInset + dp(18)
            }
        } else {
            ((fabLp?.bottomMargin ?: (dp(18) + navInset)) - lastFabScrollTransY.toInt()).coerceAtLeast(0)
        }
        val fabVisualTop = if (style == 2 &&
            binding.fabContainer.isLaidOut &&
            binding.fabContainer.height > 0 &&
            coordinatorHeight > 0 &&
            fabLp?.anchorId == R.id.stats
        ) {
            (binding.fabContainer.top + binding.fabContainer.translationY - fabScaleExtraTop).toInt()
        } else {
            null
        }

        val targetBottomMargin = MainSnackbarLayoutPolicy.anchorBottomMarginPx(
            coordinatorHeightPx = coordinatorHeight,
            statsVisible = statsVisible,
            statsVisualTopPx = statsVisualTop,
            statsFallbackBottomMarginPx = statsFallbackBottomMargin,
            statsFallbackHeightPx = statsFallbackHeight,
            fabVisible = fabVisible,
            fabVisualTopPx = fabVisualTop,
            fabFallbackBottomMarginPx = fabFallbackBottomMargin,
            fabFallbackHeightPx = fabFallbackHeight,
            navBottomInsetPx = navInset,
            gapAboveOverlayPx = dp(8),
            baseBottomGapPx = dp(12),
        )
        if (anchorLp.bottomMargin != targetBottomMargin) {
            anchorLp.bottomMargin = targetBottomMargin
            binding.snackbarAnchor.layoutParams = anchorLp
        }
    }

    internal fun syncStatsBarWallpaper() {
        val fragment = currentMainFragment
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)
        val effective = (fragment as? ConfigurationFragment)
            ?.takeUnless { it.select }
            ?.wallpaperStyle
        binding.stats.setHomeWallpaperStyle(effective)
    }

    private fun syncMainControls(
        fragment: Any? = currentMainFragment
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder),
        showWhenConnected: Boolean,
        animate: Boolean,
    ) {
        val showControls = fragment is ConfigurationFragment || DataStore.showBottomBar
        mainControlsVisible = showControls
        binding.stats.useExternalScrollDriver = fragment is ConfigurationFragment
        binding.stats.syncMainControls(
            showControls,
            DataStore.serviceState,
            showWhenConnected,
            animate,
        )
        val effectiveWallpaper = (fragment as? ConfigurationFragment)
            ?.takeUnless { it.select }
            ?.wallpaperStyle
        binding.stats.setHomeWallpaperStyle(effectiveWallpaper)
        syncFabPositionForBottomBar()
        binding.fabContainer.animate().cancel()
        binding.fab.animate().cancel()
        if (showControls) {
            binding.fabContainer.translationX = 0f
            binding.fabContainer.visibility = View.VISIBLE
            binding.fab.show()
        } else {
            binding.fab.hideProgress(false)
            if (animate && binding.fab.isLaidOut) {
                binding.fab.hide()
            } else {
                binding.fab.visibility = View.INVISIBLE
            }
        }
        syncSnackbarAnchorPosition()
    }

    private fun refreshConfigurationProfileState() {
        val fragment = currentMainFragment
            ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)
        (fragment as? ConfigurationFragment)?.refreshProfileState()
    }

    fun driveBottomBar(scrollDy: Int) {
        binding.stats.onListScrolled(scrollDy)
    }

    fun openConnectionsWithSearch(query: String) {
        val fragment = ConnectionsFragment().apply {
            if (query.isNotBlank()) {
                arguments = Bundle().apply {
                    putString(ConnectionsFragment.ARG_INITIAL_SEARCH, query)
                }
            }
        }
        displayFragment(fragment)
        setCheckedItem(R.id.nav_connections)
    }

    fun displayFragmentWithId(@IdRes id: Int): Boolean {
        when (id) {
            R.id.nav_configuration -> {
                displayFragment(ConfigurationFragment())
            }

            R.id.nav_group -> displayFragment(GroupFragment())
            R.id.nav_route -> displayFragment(RouteFragment())
            R.id.nav_settings -> displayFragment(SettingsFragment())
            R.id.nav_dashboard -> displayFragment(WebviewFragment())
            R.id.nav_diagnostics -> displayFragment(DiagnosticsFragment())
            R.id.nav_connections -> displayFragment(ConnectionsFragment())
            R.id.nav_apps -> {
                startActivity(Intent(this, AppManagerActivity::class.java))
                closeDrawerForNavigation()
                return false
            }
            R.id.nav_tools -> displayFragment(ToolsFragment())
            R.id.nav_logcat -> displayFragment(LogcatFragment())
            R.id.nav_live_graphs -> {
                if (!DataStore.trafficHistoryEnabled) {
                    displayFragment(SettingsFragment())
                    setCheckedItem(R.id.nav_settings)
                    return true
                }
                displayFragment(LiveGraphsFragment())
            }
            R.id.nav_faq -> {
                launchCustomTab("https://t.me/OwnBoxs")
                return false
            }

            R.id.nav_docs -> displayFragment(DocsFragment())

            R.id.nav_about -> displayFragment(AboutFragment())

            else -> return false
        }
        setCheckedItem(id)
        return true
    }

    private var phaseJob: Job? = null
    private var renderedPhase: BaseService.State? = null

    private fun showServicePhase(state: BaseService.State, failed: Boolean) {
        if (renderedPhase == state && !failed) return
        val cancelling = !failed && renderedPhase == BaseService.State.Connecting
        renderedPhase = state
        phaseJob?.cancel()
        binding.servicePhase.visibility = View.GONE
        if (state != BaseService.State.Connecting && state != BaseService.State.Stopping) return
        phaseJob = lifecycleScope.launch {
            delay(350)
            val label = if (state == BaseService.State.Stopping) {
                if (cancelling) R.string.ui_canceling else R.string.ui_disconnecting
            } else {
                val awg = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching {
                        io.nekohasekai.sagernet.database.SagerDatabase.proxyDao
                            .getById(DataStore.selectedProxy)?.wgBean?.isAwg == true
                    }.getOrDefault(false)
                }
                if (awg) R.string.ui_handshake else R.string.connecting
            }
            binding.servicePhase.setText(label)
            binding.servicePhase.visibility = View.VISIBLE
        }
    }

    private fun changeState(
        state: BaseService.State,
        msg: String? = null,
        animate: Boolean = false,
        animateControls: Boolean = animate,
    ) {
        val previousState = DataStore.serviceState
        DataStore.serviceState = state
        refreshConfigurationProfileState()

        showServicePhase(state, msg != null)
        binding.fab.changeState(state, previousState, animate)
        binding.stats.changeState(state)
        syncMainControls(
            showWhenConnected = state == BaseService.State.Connected,
            animate = animateControls,
        )
        if (msg != null) {
            val target = RouteTargetException.decode(msg)
            if (target == null) {
                snackbar(getString(R.string.vpn_error, msg)).show()
            } else {
                snackbar(target.second).apply {
                    duration = Snackbar.LENGTH_INDEFINITE
                    val label = view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
                    setActionTextColor(label.currentTextColor)
                    setAction(R.string.route_target_edit) {
                        startActivity(Intent(this@MainActivity, RouteSettingsActivity::class.java).apply {
                            putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, target.first)
                        })
                    }
                }.show()
            }
        }
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        syncSnackbarAnchorPosition()
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG).apply {
            anchorView = binding.snackbarAnchor
            isAnchorViewLayoutListenerEnabled = true
            view.elevation = dp(16).toFloat()
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        changeState(state, msg, true)
    }

    val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND, true)
    override fun onServiceConnected(service: ISagerNetService) = changeState(
        try {
            BaseService.State.values()[service.state]
        } catch (_: RemoteException) {
            BaseService.State.Idle
        }
    )

    override fun onServiceDisconnected() = changeState(BaseService.State.Idle)
    override fun onBinderDied() {
        changeState(BaseService.State.Idle, animate = false)
        connection.disconnect(this)
        connection.connect(this, this)
    }

    private fun resyncServiceStateAsync(initialDelayMs: Long = 0L) {
        stateSyncJob?.cancel()
        stateSyncJob = lifecycleScope.launch {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            val svc = connection.service
            if (svc == null) {
                if (!isDestroyed && !isFinishing &&
                    (DataStore.serviceState.canStop || DataStore.serviceState == BaseService.State.Stopping)
                ) {
                    connection.disconnect(this@MainActivity)
                    connection.connect(this@MainActivity, this@MainActivity)
                    delay(400L)
                    if (!isDestroyed && !isFinishing && connection.service == null &&
                        (DataStore.serviceState.canStop || DataStore.serviceState == BaseService.State.Stopping)
                    ) {
                        changeState(BaseService.State.Stopped, animate = false)
                    }
                }
                return@launch
            }
            val stateDone = CompletableDeferred<BaseService.State?>()
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                stateDone.complete(
                    runCatching {
                        val states = BaseService.State.values()
                        states.getOrElse(svc.state) { BaseService.State.Idle }
                    }.getOrNull()
                )
            }
            val liveState = withTimeoutOrNull(1500L) { stateDone.await() }
            if (!isDestroyed && !isFinishing && liveState != null && liveState != DataStore.serviceState) {
                changeState(liveState, animate = false)
            }
        }
    }

    private val connect = registerForActivityResult(VpnRequestActivity.StartService()) {
        if (it) snackbar(R.string.vpn_permission_denied).show()
    }

    // may NOT called when app is in background
    // ONLY do UI update here, write DB in bg process
    override fun cbSpeedUpdate(stats: SpeedDisplayData) {
        binding.stats.updateSpeed(stats.txRateProxy, stats.rxRateProxy)
    }

    override suspend fun cbTrafficUpdate(data: TrafficDataBatch) {
        ProfileManager.postUpdate(data.items)
    }

    private fun isUiStarted(): Boolean =
        isActivityStarted || lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private fun syncBackgroundProfileChangeIfNeeded() {
        val prevProfile = lastKnownProfileOnStop
        val prevLeaf = lastKnownLeafOnStop
        val curProfile = DataStore.currentProfile
        val curLeaf = DataStore.activeLeafProfileId
        val selectedMismatch = DataStore.serviceState.connected &&
            curProfile > 0L && DataStore.selectedProxy != curProfile
        if (selectedMismatch) {
            DataStore.selectedProxy = curProfile
        }
        val changed = selectedMismatch ||
            (prevProfile > 0L && prevProfile != curProfile) ||
            (prevLeaf != curLeaf && (prevLeaf > 0L || curLeaf > 0L))
        if (!pendingBackgroundProfileSync && !changed) return
        pendingBackgroundProfileSync = false
        lastKnownProfileOnStop = 0L
        lastKnownLeafOnStop = 0L
        if (changed) {
            LandingIpManager.clearCache(resetBackoff = true)
            binding.stats.resetForPendingSwitch()
            runOnDefaultDispatcher {
                if (prevProfile > 0L) ProfileManager.postUpdate(prevProfile, true)
                if (curProfile > 0L && curProfile != prevProfile) ProfileManager.postUpdate(curProfile, true)
            }
        }
        refreshConfigurationProfileState()
        binding.stats.refreshDisplay()
    }

    override fun cbSelectorUpdate(id: Long) {
        if (!isUiStarted()) {
            pendingBackgroundProfileSync = true
            return
        }
        val old = DataStore.selectedProxy
        if (old != id) {
            DataStore.selectedProxy = id
        }
        DataStore.currentProfile = id
        refreshConfigurationProfileState()
        runOnDefaultDispatcher {
            ProfileManager.postUpdate(old, true)
            ProfileManager.postUpdate(id, true)
        }
        if (DataStore.landingIpMode.shouldQueryHome(mainControlsVisible)) {
            LandingIpManager.clearCache(resetBackoff = true)
            binding.stats.refreshLandingIp(forceRefresh = true, isAutoRefresh = true)
        }
        binding.stats.testConnection(silent = true)
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnMainDispatcher {
            if (isDestroyed || isFinishing) return@runOnMainDispatcher
            if (key == Key.LANDING_IP_MODE || key == Key.SHOW_LANDING_IP || key == Key.HIDE_LANDING_IP_ADDRESS) {
                runOnDefaultDispatcher {
                    io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider.updateWidgets(applicationContext)
                }
            }
            when (key) {
                Key.SERVICE_MODE -> onBinderDied()
                Key.ENABLE_CLASH_API, Key.ENABLE_CONNECTIONS_MONITOR, Key.TRAFFIC_HISTORY -> {
                    refreshNavMenu(
                        DataStore.enableClashAPI,
                        DataStore.enableConnectionsMonitor,
                        DataStore.trafficHistoryEnabled,
                    )
                }
                Key.PROFILE_ID -> {
                    runOnDefaultDispatcher {
                        io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider.updateWidgets(applicationContext)
                    }
                    if (!isUiStarted()) {
                        pendingBackgroundProfileSync = true
                        return@runOnMainDispatcher
                    }
                    refreshConfigurationProfileState()
                    LandingIpManager.clearCache(resetBackoff = true)
                    binding.stats.resetAutoTestBackoff()
                    if (DataStore.serviceState.connected) {
                        val switchPending = DataStore.selectedProxy > 0L && DataStore.selectedProxy != DataStore.currentProfile
                        if (switchPending) {
                            binding.stats.resetForPendingSwitch()
                        } else {
                            if (DataStore.landingIpMode.shouldQueryHome(mainControlsVisible)) {
                                binding.stats.refreshLandingIp(forceRefresh = true, isAutoRefresh = false)
                            }
                            binding.stats.testConnection(silent = true)
                        }
                    }
                }
                "activeLeafProfileId" -> {
                    if (!isUiStarted()) {
                        pendingBackgroundProfileSync = true
                        return@runOnMainDispatcher
                    }
                    if (DataStore.serviceState.connected && DataStore.activeBalancerId > 0L &&
                        DataStore.activeLeafProfileId > 0L && DataStore.currentProfile == DataStore.selectedProxy
                    ) {
                        LandingIpManager.clearCache(resetBackoff = true)
                        binding.stats.resetForPendingSwitch()
                        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            binding.stats.refreshDisplay()
                        }
                    }
                }
                Key.LANDING_IP_MODE, Key.HIDE_LANDING_IP_ADDRESS, Key.SHOW_LANDING_IP -> {
                    binding.stats.refreshDisplay()
                }
                Key.BOTTOM_BAR_STYLE -> {
                    applyBottomBarLayoutStyle()
                }
                Key.SHOW_BOTTOM_BAR -> {
                    syncMainControls(
                        showWhenConnected = DataStore.showBottomBar,
                        animate = true,
                    )
                    when (val fragment = currentMainFragment
                        ?: supportFragmentManager.findFragmentById(R.id.fragment_holder)
                    ) {
                        is GroupFragment -> fragment.updateBottomPadding()
                        is RouteFragment -> fragment.updateBottomPadding()
                    }
                }
                Key.PROXY_APPS, Key.BYPASS_MODE, Key.INDIVIDUAL -> {
                    if (DataStore.serviceState.canStop) {
                        if (isMainResumed) {
                            snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                                SagerNet.reloadService()
                            }.show()
                        } else {
                            pendingReloadSnackbar = true
                        }
                    }
                }
                Key.SMART_AUTO_STOP, Key.SMART_AUTO_STOP_NETWORKS -> {
                    if (DataStore.serviceState != BaseService.State.Stopped && DataStore.serviceState != BaseService.State.Idle) {
                        SagerNet.refreshSmartAutoStop()
                    }
                }
            }
        }
    }

    override fun onStart() {
        isActivityStarted = true
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_FOREGROUND)
        super.onStart()
        syncBackgroundProfileChangeIfNeeded()
    }

    override fun onStop() {
        isActivityStarted = false
        lastKnownProfileOnStop = DataStore.currentProfile
        lastKnownLeafOnStop = DataStore.activeLeafProfileId
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        binding.stats.pauseBackgroundChecks()
        super.onStop()
    }

    override fun onDestroy() {
        cancelConfigurationReturn()
        super.onDestroy()
        GroupManager.userInterface = null
        DataStore.configurationStore.unregisterChangeListener(this)
        connection.disconnect(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (super.onKeyDown(keyCode, event)) return true
                binding.drawerLayout.open()
                drawerMenuItems.getChildAt(0)?.requestFocus()
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (binding.drawerLayout.isOpen) {
                    binding.drawerLayout.close()
                    return true
                }
            }
        }

        if (super.onKeyDown(keyCode, event)) return true
        if (binding.drawerLayout.isOpen) return false

        val fragment =
            supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ToolbarFragment
        return fragment != null && fragment.onKeyDown(keyCode, event)
    }

    private var activeMenuToken: Any? = null

    fun showMenuScrim(token: Any? = null, onScrimClick: (() -> Unit)? = null) {
        val scrim = binding.menuScrimOverlay ?: return
        activeMenuToken = token ?: Any()
        scrim.visibility = View.VISIBLE
        scrim.animate().cancel()
        scrim.animate().alpha(1f).setDuration(200).start()
        scrim.setOnClickListener {
            onScrimClick?.invoke()
            hideMenuScrim(token)
        }
    }

    fun hideMenuScrim(token: Any? = null) {
        moe.matsuri.nb4a.ui.MenuScrimHelper.dismissActive()
        if (token != null && activeMenuToken != null && token != activeMenuToken) {
            return
        }
        activeMenuToken = null
        val scrim = binding.menuScrimOverlay ?: return
        scrim.animate().cancel()
        scrim.animate().alpha(0f).setDuration(200).withEndAction {
            if (activeMenuToken == null) {
                scrim.visibility = View.GONE
                scrim.setOnClickListener(null)
            }
        }.start()
    }

}
