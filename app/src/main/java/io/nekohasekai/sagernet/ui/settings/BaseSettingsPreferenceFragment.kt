package io.nekohasekai.sagernet.ui.settings

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.doOnPreDraw
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.needReload
import io.nekohasekai.sagernet.ktx.needRestart
import io.nekohasekai.sagernet.utils.Theme
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration

abstract class BaseSettingsPreferenceFragment : PreferenceFragmentCompat() {

    abstract val preferenceResId: Int

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.layoutManager = FixedLinearLayoutManager(listView)
        setDivider(null)
        setDividerHeight(0)
        listView.clipToPadding = false
        listView.setPadding(0, dp2px(8), 0, dp2px(120))
        view.setBackgroundColor(TelegramGroupedPreferenceDecoration.resolvedBgColor(view.context))
        TelegramGroupedPreferenceDecoration.applyTo(listView)
        revealSearchTarget()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        setPreferencesFromResource(preferenceResId, rootKey)
        preferenceScreen.enableMultiLineTitles()
        tintPreferenceIcons(preferenceScreen, Theme.resolveReadableThemeColor(requireContext(), Theme.getPrimaryColor(requireContext()), minimumContrast = 3.0))
    }

    protected fun tintPreferenceIcons(group: PreferenceGroup, color: Int) {
        for (i in 0 until group.preferenceCount) {
            val pref = group.getPreference(i)
            if (pref is PreferenceGroup) {
                tintPreferenceIcons(pref, color)
            } else {
                pref.icon?.let { icon ->
                    val tinted = icon.mutate()
                    DrawableCompat.setTint(tinted, color)
                    pref.icon = tinted
                }
            }
        }
    }

    protected val reloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        needReload()
        true
    }

    protected val restartListener = Preference.OnPreferenceChangeListener { _, _ ->
        needRestart()
        true
    }
}

/**
 * Allows every preference title inside this group to wrap cleanly across lines instead of ellipsizing.
 */
fun PreferenceGroup.enableMultiLineTitles() {
    for (i in 0 until preferenceCount) {
        val pref = getPreference(i)
        pref.isSingleLineTitle = false
        if (pref is PreferenceGroup) {
            pref.enableMultiLineTitles()
        }
    }
}

internal const val SEARCH_TARGET = "settings.searchTarget"

/** Reveal a result without triggering the action (some rows reset settings or clear data). */
internal fun PreferenceFragmentCompat.revealSearchTarget() {
    val key = arguments?.getString(SEARCH_TARGET) ?: return
    arguments?.remove(SEARCH_TARGET)
    val list = listView
    list.post {
        if (view == null || !list.isAttachedToWindow) return@post
        val adapter = list.adapter as? PreferenceGroup.PreferencePositionCallback ?: return@post
        val position = adapter.getPreferenceAdapterPosition(key)
        if (position == RecyclerView.NO_POSITION) return@post
        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(if (position <= 3) 0 else position, if (position <= 3) 0 else dp2px(42))
        list.doOnPreDraw {
            val row = list.findViewHolderForAdapterPosition(position)?.itemView ?: return@doOnPreDraw
            val ctx = row.context
            val accent = Theme.resolveReadableThemeColor(ctx, Theme.getPrimaryColor(ctx), minimumContrast = 3.0)
            val marker = GradientDrawable().apply {
                cornerRadius = dp2px(16).toFloat()
                setColor(ColorUtils.setAlphaComponent(accent, 34))
                setStroke(dp2px(1), ColorUtils.setAlphaComponent(accent, 105))
                setBounds(dp2px(3), dp2px(1), row.width - dp2px(3), row.height - dp2px(1))
            }
            row.overlay.add(marker)
            val listener = object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) = Unit
                override fun onChildViewDetachedFromWindow(view: View) {
                    if (view == row) {
                        row.overlay.remove(marker)
                        list.removeOnChildAttachStateChangeListener(this)
                    }
                }
            }
            list.addOnChildAttachStateChangeListener(listener)
            list.postDelayed({
                row.overlay.remove(marker)
                list.removeOnChildAttachStateChangeListener(listener)
            }, 1800)
        }
    }
}
