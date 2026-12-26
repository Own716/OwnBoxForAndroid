package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import androidx.core.graphics.drawable.DrawableCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ui.settings.SettingsIndex
import io.nekohasekai.sagernet.ui.settings.enableMultiLineTitles
import io.nekohasekai.sagernet.utils.Theme
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration

class SettingsPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var home: PreferenceScreen
    private val index by lazy { SettingsIndex(resources) }
    private var lastQuery = ""

    internal fun filterSettings(query: String) {
        if (!::home.isInitialized || view == null) return
        val text = query.trim()
        if (lastQuery == text) return
        lastQuery = text
        if (text.isEmpty()) {
            preferenceScreen = home
            return
        }
        val matches = index.find(text)
        val ctx = requireContext()
        val results = preferenceManager.createPreferenceScreen(ctx)
        results.addPreference(PreferenceCategory(ctx).apply {
            title = if (matches.isEmpty()) getString(R.string.settings_search_empty)
                else getString(R.string.settings_search_results, matches.size)
        })
        if (matches.isEmpty()) {
            results.addPreference(Preference(ctx).apply {
                isSelectable = false
                setIcon(R.drawable.ic_baseline_search_24)
                setTitle(R.string.settings_search_retry)
            })
        }
        val accent = Theme.resolveReadableThemeColor(ctx, Theme.getPrimaryColor(ctx))
        val words = text.split(Regex("""\s+""")).filter { it.isNotBlank() }
        for (result in matches) {
            val page = home.findPreference<Preference>(result.screenKey) ?: continue
            results.addPreference(Preference(ctx).apply {
                layoutResource = R.layout.layout_settings_entry
                widgetLayoutResource = R.layout.preference_widget_chevron
                isPersistent = false
                isSingleLineTitle = false
                title = SpannableString(result.title).apply {
                    for (word in words) {
                        val start = result.title.indexOf(word, ignoreCase = true)
                        if (start >= 0) setSpan(ForegroundColorSpan(accent), start, start + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                summary = result.path
                setIcon(result.icon)
                setOnPreferenceClickListener {
                    (parentFragment as? SettingsFragment)?.openSearchTarget(page, result.key)
                    true
                }
            })
        }
        tintPreferenceIcons(results, Theme.resolveReadableThemeColor(ctx, Theme.getPrimaryColor(ctx), minimumContrast = 3.0))
        preferenceScreen = results
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.layoutManager = FixedLinearLayoutManager(listView)
        setDivider(null)
        setDividerHeight(0)
        listView.clipToPadding = false
        listView.setPadding(0, dp2px(8), 0, dp2px(120))
        view.setBackgroundColor(TelegramGroupedPreferenceDecoration.resolvedBgColor(view.context))
        TelegramGroupedPreferenceDecoration.applyTo(listView)
        filterSettings((parentFragment as? SettingsFragment)?.currentSearch().orEmpty())
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        DataStore.initGlobal()
        setPreferencesFromResource(R.xml.global_preferences, rootKey)
        home = preferenceScreen
        lastQuery = ""
        preferenceScreen.enableMultiLineTitles()
        tintPreferenceIcons(preferenceScreen, Theme.getPrimaryColor(requireContext()))
    }

    override fun onResume() {
        super.onResume()
        tintPreferenceIcons(preferenceScreen, Theme.getPrimaryColor(requireContext()))
    }

    private fun tintPreferenceIcons(group: PreferenceGroup, color: Int) {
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

    class ListSummaryProvider(
        private val maxLines: Int,
    ) : Preference.SummaryProvider<EditTextPreference> {

        override fun provideSummary(preference: EditTextPreference): CharSequence {
            val lines = preference.text.orEmpty()
                .lineSequence()
                .filter { it.isNotBlank() }
                .toList()
            if (lines.isEmpty()) {
                return preference.context.getString(androidx.preference.R.string.not_set)
            }
            return if (lines.size > maxLines) {
                lines.take(maxLines).joinToString("\n", postfix = "\n...")
            } else {
                lines.joinToString("\n")
            }
        }
    }
}
