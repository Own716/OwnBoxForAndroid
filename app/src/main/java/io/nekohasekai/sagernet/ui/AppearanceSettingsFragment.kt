package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.settings.enableMultiLineTitles
import io.nekohasekai.sagernet.ui.settings.revealSearchTarget
import io.nekohasekai.sagernet.ui.settings.SEARCH_TARGET

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.preference.EditTextPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.TwoStatePreference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.AppIconManager
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.LiveUpdateCard
import io.nekohasekai.sagernet.bg.LiveUpdateFormatter
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.LandingIpMode
import io.nekohasekai.sagernet.ui.settings.ProfileDisplayChoice
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.needReload
import io.nekohasekai.sagernet.utils.AppLocale
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.UiScaleManager
import moe.matsuri.nb4a.ui.ColorPickerPreference
import moe.matsuri.nb4a.ui.SimpleMenuPreference
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration
import io.nekohasekai.sagernet.ui.motion.MotionIntensityDialog
import io.nekohasekai.sagernet.ui.motion.SmoothMotion.showSmooth

internal fun android.content.Context.applyLandingIpMode(mode: LandingIpMode) {
    if (mode == DataStore.landingIpMode) return
    DataStore.landingIpMode = mode
    if (!mode.automatic) LandingIpManager.clearCache(resetBackoff = true)
    runCatching { sendBroadcast(Intent(Action.REFRESH_NOTIFICATION).setPackage(packageName)) }
}

internal enum class LiveUpdateMode {
    STANDARD, CARD, CAPSULE;

    companion object {
        fun read(enabled: Boolean, capsule: Boolean) = when {
            !enabled -> STANDARD
            capsule -> CAPSULE
            else -> CARD
        }
    }
}

class AppearanceSettingsFragment : PreferenceFragmentCompat() {

    private lateinit var notificationPermission: Preference

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.layoutManager = FixedLinearLayoutManager(listView)
        setDivider(null)
        setDividerHeight(0)
        listView.clipToPadding = false
        listView.setPadding(0, dp2px(8), 0, dp2px(120))
        view.setBackgroundColor(TelegramGroupedPreferenceDecoration.resolvedBgColor(view.context))
        TelegramGroupedPreferenceDecoration.applyTo(listView)
        // A search hit may be inside a collapsed section. Reveal its controlling menu.
        arguments?.getString(SEARCH_TARGET)?.let { key ->
            if (findPreference<Preference>(key)?.isVisible == false) {
                val target = if (DataStore.liveUpdateEnabled) Key.LIVE_UPDATE_PRESET else Key.LIVE_UPDATE_ENABLED
                arguments?.putString(SEARCH_TARGET, target)
            }
        }
        revealSearchTarget()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        setPreferencesFromResource(R.xml.settings_appearance, rootKey)
        preferenceScreen.enableMultiLineTitles()
        tintPreferenceIcons(preferenceScreen, Theme.resolveReadableThemeColor(requireContext(), Theme.getPrimaryColor(requireContext()), minimumContrast = 3.0))

        fun notifyNotificationUpdate() {
            try {
                val intent = Intent(Action.REFRESH_NOTIFICATION)
                intent.setPackage(requireContext().packageName)
                requireContext().sendBroadcast(intent)
            } catch (_: Throwable) {}
        }

        findPreference<Preference>("homeWallpaper")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), WallpaperSettingsActivity::class.java))
            true
        }
        findPreference<SimpleMenuPreference>(Key.PROFILE_VIEW_MODE)?.apply {
            // Only the menu uses the combined key. Keep all stored types and per-tab overrides intact.
            value = ProfileDisplayChoice.read(
                DataStore.compactProfileRows, DataStore.profileViewMode, DataStore.showProfileTraffic,
            ).key
            setOnPreferenceChangeListener { _, selected ->
                if (value == selected) return@setOnPreferenceChangeListener true
                val choice = ProfileDisplayChoice.values().firstOrNull { it.key == selected }
                    ?: return@setOnPreferenceChangeListener false
                val mode = DataStore.profileViewMode
                val traffic = DataStore.showProfileTraffic
                if (mode != choice.mode(mode)) DataStore.profileViewMode = choice.mode(mode)
                if (DataStore.compactProfileRows != choice.singleLine()) DataStore.compactProfileRows = choice.singleLine()
                if (traffic != choice.traffic(traffic)) DataStore.showProfileTraffic = choice.traffic(traffic)
                true
            }
        }
        val appIconPref = findPreference<Preference>("appIconSettings")
        fun updateAppIconSummary() {
            val current = AppIconManager.current(requireContext())
            appIconPref?.summary = getString(current.titleRes)
        }
        updateAppIconSummary()
        appIconPref?.setOnPreferenceClickListener {
            AppIconDialog.show(requireContext()) {
                updateAppIconSummary()
                view?.post { notifyNotificationUpdate() }
            }
            true
        }

        findPreference<SimpleMenuPreference>(Key.SPEED_INTERVAL)?.setOnPreferenceChangeListener { _, _ ->
            needReload()
            true
        }

        val motionPref = findPreference<Preference>(Key.MOTION_EFFECT_LEVEL)
        motionPref?.summary = MotionIntensityDialog.formatSummary(requireContext(), DataStore.motionEffectLevel)
        motionPref?.setOnPreferenceClickListener {
            MotionIntensityDialog.show(requireContext()) { lvl ->
                DataStore.motionEffectLevel = lvl
                motionPref.summary = MotionIntensityDialog.formatSummary(requireContext(), lvl)
            }
            true
        }

        findPreference<Preference>("uiScaleSettings")?.apply {
            summary = UiScaleManager.formatSummary(requireContext())
            setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), UiScaleSettingsActivity::class.java))
                true
            }
        }

        val appTheme = findPreference<ColorPickerPreference>(Key.APP_THEME)
        val nightTheme = findPreference<SimpleMenuPreference>(Key.NIGHT_THEME)
        appTheme?.setOnPreferenceChangeListener { _, newValue ->
            DataStore.appTheme = (newValue as Number).toInt()
            nightTheme?.value = DataStore.nightTheme.toString()
            Theme.applyNightTheme()
            (activity as? ThemedActivity)?.requestRecreateOnce() ?: activity?.recreate()
            true
        }

        nightTheme?.setOnPreferenceChangeListener { _, newTheme ->
            val mode = (newTheme as String).toInt()
            DataStore.nightTheme = mode
            Theme.currentNightMode = mode
            Theme.applyNightTheme()
            view?.post { notifyNotificationUpdate() }
            (activity as? ThemedActivity)?.requestRecreateOnce() ?: activity?.recreate()
            true
        }

        val appLanguage = findPreference<SimpleMenuPreference>(Key.APP_LANGUAGE)
        appLanguage?.setOnPreferenceChangeListener { _, newValue ->
            AppLocale.apply(newValue as String)
            true
        }

        val liveUpdateMode = findPreference<SimpleMenuPreference>(Key.LIVE_UPDATE_ENABLED)!!
        val preset = findPreference<SimpleMenuPreference>(Key.LIVE_UPDATE_PRESET)!!
        val liveUpdatePreview = findPreference<Preference>("liveUpdatePreview")!!
        val fields = listOf(
            Key.LIVE_UPDATE_COLLAPSED_FORMAT, Key.LIVE_UPDATE_TITLE_FORMAT,
            Key.LIVE_UPDATE_CONTENT_FORMAT, Key.LIVE_UPDATE_SUBTEXT_FORMAT,
        ).map { findPreference<EditTextPreference>(it)!! }

        fun previewCard(): LiveUpdateCard {
            val city = getString(R.string.ui_preview_hong_kong)
            val group = if (DataStore.showGroupInNotification) getString(R.string.balancer_settings_autoselect) else ""
            val exitMode = DataStore.landingIpMode
            val mock = LiveUpdateFormatter.getMockInfo(requireContext())
            val info = mock.copy(
                profileName = "$city 01", groupName = group,
                ip = if (exitMode == LandingIpMode.ADDRESS) mock.ip else "",
                country = if (exitMode.automatic) city else "",
                countryCode = if (exitMode.automatic) mock.countryCode else "",
                countryEn = if (exitMode.automatic) mock.countryEn else "",
                countryFlag = if (exitMode.automatic) mock.countryFlag else "",
            )
            val fallback = if (group.isEmpty()) info.profileName else "$group · ${info.profileName}"
            return LiveUpdateFormatter.getTemplates().render(info, fallback)
        }

        fun updateLiveUpdatePreview() {
            val enabled = liveUpdateMode.value != LiveUpdateMode.STANDARD.ordinal.toString()
            preset.isVisible = enabled
            liveUpdatePreview.isVisible = enabled
            val custom = enabled && preset.value == LiveUpdateFormatter.PRESET_CUSTOM
            fields.forEach { it.isVisible = custom }
            if (!enabled) return
            val (collapsed, title, content, summary) = previewCard()
            val expanded = listOf(title, content, summary).filter { it.isNotBlank() }.joinToString(" · ")
            liveUpdatePreview.summary = getString(R.string.ui_preview_summary, collapsed, expanded)
        }

        findPreference<SimpleMenuPreference>(Key.LANDING_IP_MODE)?.apply {
            value = DataStore.landingIpMode.value
            setOnPreferenceChangeListener { _, selected ->
                val mode = LandingIpMode.entries.first { it.value == selected }
                requireContext().applyLandingIpMode(mode)
                view?.post { if (view != null) updateLiveUpdatePreview() }
                true
            }
        }

        fun refreshNotification() {
            view?.post {
                if (view == null) return@post
                updateLiveUpdatePreview()
                notifyNotificationUpdate()
            }
        }

        // The menu is transient. Keep the original Boolean keys, including the last capsule choice.
        liveUpdateMode.value = LiveUpdateMode.read(
            DataStore.liveUpdateEnabled, DataStore.liveUpdateShowCapsule,
        ).ordinal.toString()
        liveUpdateMode.setOnPreferenceChangeListener { _, value ->
            if (liveUpdateMode.value == value) return@setOnPreferenceChangeListener true
            val mode = LiveUpdateMode.entries[(value as String).toInt()]
            val enabled = mode != LiveUpdateMode.STANDARD
            if (enabled) DataStore.liveUpdateShowCapsule = mode == LiveUpdateMode.CAPSULE
            if (enabled != DataStore.liveUpdateEnabled) {
                DataStore.liveUpdateEnabled = enabled
                needReload()
            }
            refreshNotification()
            true
        }

        updateLiveUpdatePreview()
        preset.setOnPreferenceChangeListener { _, value ->
            if (preset.value == value) return@setOnPreferenceChangeListener true
            if (value != LiveUpdateFormatter.PRESET_CUSTOM) {
                val t = LiveUpdateFormatter.getPresetTemplates(value as String)
                fields.zip(listOf(t.collapsed, t.title, t.content, t.subText)) { field, text ->
                    field.text = text
                }
            }
            refreshNotification()
            needReload()
            true
        }

        fields.forEach { field ->
            field.dialogMessage = getString(R.string.ui_template_variables)
            field.setOnPreferenceChangeListener { _, value ->
                val normalized = (value as? String).orEmpty().trim().replace('｛', '{').replace('｝', '}')
                if (field.text != normalized) {
                    field.text = normalized
                    refreshNotification()
                    needReload()
                }
                false // Already saved the normalized value. Do not persist the raw input again.
            }
        }

        liveUpdatePreview.setOnPreferenceClickListener {
            val (renderedCollapsed, renderedTitle, renderedContent, summary) =
                previewCard()
            val renderedSub = summary.ifEmpty {
                getString(androidx.preference.R.string.not_set)
            }

            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.live_update_preview_dialog_title)
                .setMessage(
                    getString(
                        R.string.live_update_preview_dialog_message,
                        renderedCollapsed.ifBlank { getString(R.string.ui_unset) },
                        renderedTitle.ifBlank { getString(R.string.ui_unset) },
                        renderedContent.ifBlank { getString(R.string.ui_unset) },
                        renderedSub
                    )
                )
                .setPositiveButton(android.R.string.ok, null)
                .showSmooth()
            true
        }

        findPreference<TwoStatePreference>("showDirectSpeed")?.setOnPreferenceChangeListener { _, _ ->
            needReload()
            refreshNotification()
            true
        }

        findPreference<TwoStatePreference>("showGroupInNotification")?.setOnPreferenceChangeListener { _, _ ->
            refreshNotification()
            true
        }

        findPreference<MultiSelectListPreference>(Key.NOTIFICATION_ACTIONS)?.apply {
            summaryProvider = Preference.SummaryProvider<MultiSelectListPreference> { p ->
                val chosen = p.values
                p.entryValues.indices.filter { p.entryValues[it].toString() in chosen }
                    .joinToString(", ") { p.entries[it] }
                    .ifEmpty { getString(androidx.preference.R.string.not_set) }
            }
            setOnPreferenceChangeListener { _, newValue ->
                val set = (newValue as Set<*>).map { it.toString() }.toMutableSet()
                if (set.size > 3) {
                    Toast.makeText(requireContext(), R.string.notification_actions_too_many, Toast.LENGTH_SHORT).show()
                    false
                } else {
                    DataStore.configurationStore.putStringSet(Key.NOTIFICATION_ACTIONS, set)
                    view?.post { notifyNotificationUpdate() }
                    true
                }
            }
        }

        notificationPermission = findPreference("notificationPermission")!!
        notificationPermission.setOnPreferenceClickListener {
            openNotificationSettings()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        findPreference<Preference>("homeWallpaper")?.setSummary(
            if (HomeWallpaper.read(requireContext()).enabled) R.string.wallpaper_on else R.string.wallpaper_off
        )
        findPreference<Preference>(Key.MOTION_EFFECT_LEVEL)?.summary =
            MotionIntensityDialog.formatSummary(requireContext(), DataStore.motionEffectLevel)
        findPreference<Preference>("uiScaleSettings")?.summary = UiScaleManager.formatSummary(requireContext())
        if (::notificationPermission.isInitialized) {
            notificationPermission.setSummary(
                if (NotificationManagerCompat.from(requireContext()).areNotificationsEnabled()) {
                    R.string.notification_permission_allowed
                } else {
                    R.string.notification_permission_blocked
                }
            )
        }
    }

    private fun openNotificationSettings() {
        val context = requireContext()
        val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        val intent = if (Build.VERSION.SDK_INT >= 26) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        } else {
            app
        }
        for (candidate in listOf(intent, app)) {
            try {
                startActivity(candidate)
                return
            } catch (_: Exception) {}
        }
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

    companion object {
        const val ARG_TITLE = "title"
    }
}
