package io.nekohasekai.sagernet.ui

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.settings.SEARCH_TARGET
import io.nekohasekai.sagernet.utils.Theme
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration

class SettingsFragment : ToolbarFragment(R.layout.layout_search_settings),
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val mainActivity = activity as? MainActivity
            if (mainActivity?.binding?.drawerLayout?.isDrawerOpen(GravityCompat.START) == true ||
                mainActivity?.binding?.drawerLayout?.isOpen == true
            ) {
                mainActivity.binding.drawerLayout.closeDrawers()
                return
            }
            if (childFragmentManager.backStackEntryCount == 0) {
                searchInput?.text?.clear()
                dismissInput()
            } else childFragmentManager.popBackStack()
        }
    }

    private val searchInput get() = view?.findViewById<EditText>(R.id.settings_search_input)

    private fun dismissInput() {
        searchInput?.let {
            ViewCompat.getWindowInsetsController(it)?.hide(WindowInsetsCompat.Type.ime())
            it.clearFocus()
        }
    }

    private fun bindSearch(view: View) {
        val input = view.findViewById<EditText>(R.id.settings_search_input)
        val bar = view.findViewById<View>(R.id.settings_search_bar)
        val clear = view.findViewById<ImageView>(R.id.settings_search_clear)
        val icon = view.findViewById<ImageView>(R.id.settings_search_icon)
        val ctx = view.context
        val bg = TelegramGroupedPreferenceDecoration.resolvedBgColor(ctx)
        view.setBackgroundColor(bg)
        val text = ctx.getColorAttr(android.R.attr.textColorPrimary)
        val accent = Theme.resolveReadableThemeColor(ctx, Theme.getPrimaryColor(ctx), bg, 3.0)
        val surface = ColorUtils.blendARGB(bg, text, .064f)
        val field = GradientDrawable().apply { cornerRadius = dp2px(25).toFloat() }
        bar.background = field
        clear.setColorFilter(ColorUtils.blendARGB(bg, text, .68f))
        input.setHintTextColor(ColorUtils.blendARGB(surface, text, .65f))
        fun style(focused: Boolean) {
            field.setColor(if (focused) ColorUtils.blendARGB(surface, accent, .045f) else surface)
            field.setStroke(dp2px(1), ColorUtils.setAlphaComponent(accent, if (focused) 150 else 0))
            icon.setColorFilter(if (focused) accent else ColorUtils.blendARGB(bg, text, .72f))
        }
        style(false)
        input.setOnFocusChangeListener { _, focused -> style(focused) }
        bar.setOnClickListener {
            input.requestFocus()
            ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
        }
        clear.setOnClickListener {
            input.text.clear()
            input.requestFocus()
            ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
        }
        val refresh = Runnable {
            if (this.view !== view) return@Runnable
            val root = childFragmentManager.findFragmentById(R.id.settings) as? SettingsPreferenceFragment
            root?.filterSettings(input.text.toString())
        }
        input.doAfterTextChanged {
            clear.isVisible = !it.isNullOrEmpty()
            input.removeCallbacks(refresh)
            if (clear.isVisible) input.postDelayed(refresh, 80) else refresh.run()
            backCallback.isEnabled = childFragmentManager.backStackEntryCount > 0 || clear.isVisible
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                dismissInput()
                true
            }
        }
    }

    internal fun currentSearch() = searchInput?.text?.toString().orEmpty()

    internal fun openSearchTarget(screen: Preference, key: String?) {
        val name = screen.fragment ?: return
        openScreen(name, screen.title, Bundle(screen.extras).apply { putString(SEARCH_TARGET, key) })
    }

    private val backStackListener = FragmentManager.OnBackStackChangedListener { syncToolbar() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        bindSearch(view)
        ViewCompat.setOnApplyWindowInsetsListener(view) { container, insets ->
            val nav = WindowInsetsCompat.Type.navigationBars()
            val types = if (childFragmentManager.backStackEntryCount == 0) nav or WindowInsetsCompat.Type.ime() else nav
            container.updatePadding(bottom = insets.getInsets(types).bottom)
            insets
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        childFragmentManager.addOnBackStackChangedListener(backStackListener)

        if (childFragmentManager.findFragmentById(R.id.settings) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.settings, SettingsPreferenceFragment())
                .commitAllowingStateLoss()
        }
        syncToolbar()
    }

    override fun onDestroyView() {
        childFragmentManager.removeOnBackStackChangedListener(backStackListener)
        super.onDestroyView()
    }

    override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
        val name = pref.fragment ?: return false
        openScreen(name, pref.title, pref.extras)
        return true
    }

    private fun openScreen(name: String, title: CharSequence?, extras: Bundle) {
        dismissInput()
        val fragment = childFragmentManager.fragmentFactory.instantiate(requireContext().classLoader, name)
        fragment.arguments = Bundle(extras).apply {
            putCharSequence(AppearanceSettingsFragment.ARG_TITLE, title)
        }
        val tx = childFragmentManager.beginTransaction()
        if (io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled()) {
            tx.setCustomAnimations(
                R.anim.fragment_open_enter,
                R.anim.fragment_open_exit,
                R.anim.fragment_close_enter,
                R.anim.fragment_close_exit
            )
        }
        tx.setReorderingAllowed(true)
            .replace(R.id.settings, fragment)
            .addToBackStack(null)
            .commitAllowingStateLoss()
    }

    private fun syncToolbar() {
        if (!isToolbarInitialized) return
        val nested = childFragmentManager.backStackEntryCount > 0
        view?.let {
            it.findViewById<View>(R.id.settings_search_bar).isVisible = !nested
            ViewCompat.requestApplyInsets(it)
        }
        backCallback.isEnabled = nested || currentSearch().isNotEmpty()
        val current = childFragmentManager.findFragmentById(R.id.settings)
        // Resolve the title again when the activity is recreated after a language change.
        toolbar.title = when {
            !nested -> getString(R.string.settings)
            current is AppearanceSettingsFragment -> getString(R.string.ui_settings)
            else -> current?.arguments?.getCharSequence(AppearanceSettingsFragment.ARG_TITLE)
                ?: getString(R.string.settings)
        }

        val primaryTextColor = requireContext().getColorAttr(android.R.attr.textColorPrimary)
        toolbar.setTitleTextColor(primaryTextColor)

        if (nested) {
            toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
            toolbar.setNavigationOnClickListener { childFragmentManager.popBackStack() }
        } else {
            toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
            toolbar.setNavigationOnClickListener {
                (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(GravityCompat.START)
            }
        }
        toolbar.navigationIcon?.let {
            val tinted = it.mutate()
            DrawableCompat.setTint(tinted, primaryTextColor)
            toolbar.navigationIcon = tinted
        }
        view?.post {
            if (isAdded) SeamlessAppBarHelper.refreshScrollTarget(requireView())
        }
    }
}
