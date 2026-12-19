package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.widget.ListListener

class SettingsFragment : ToolbarFragment(R.layout.layout_config_settings),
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
            childFragmentManager.popBackStack()
        }
    }

    private val backStackListener = FragmentManager.OnBackStackChangedListener { syncToolbar() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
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
        backCallback.isEnabled = nested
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
