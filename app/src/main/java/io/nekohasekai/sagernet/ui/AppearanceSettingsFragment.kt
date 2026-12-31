package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.settings.enableMultiLineTitles
import io.nekohasekai.sagernet.ui.settings.revealSearchTarget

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
        findPreference<SimpleMenuPreference>(Key.LANDING_IP_MODE)?.apply {
            value = DataStore.landingIpMode.value
            setOnPreferenceChangeListener { _, selected ->
                val mode = LandingIpMode.entries.first { it.value == selected }
                requireContext().applyLandingIpMode(mode)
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

        val liveUpdateEnabled = findPreference<TwoStatePreference>(Key.LIVE_UPDATE_ENABLED)
        val liveUpdateShowCapsule = findPreference<TwoStatePreference>(Key.LIVE_UPDATE_SHOW_CAPSULE)
        val liveUpdatePreset = findPreference<SimpleMenuPreference>(Key.LIVE_UPDATE_PRESET)
        val liveUpdateCollapsed = findPreference<EditTextPreference>(Key.LIVE_UPDATE_COLLAPSED_FORMAT)
        val liveUpdateTitle = findPreference<EditTextPreference>(Key.LIVE_UPDATE_TITLE_FORMAT)
        val liveUpdateContent = findPreference<EditTextPreference>(Key.LIVE_UPDATE_CONTENT_FORMAT)
        val liveUpdateSubtext = findPreference<EditTextPreference>(Key.LIVE_UPDATE_SUBTEXT_FORMAT)
        val liveUpdatePreview = findPreference<Preference>("liveUpdatePreview")

        fun previewInfo(): LiveUpdateFormatter.LiveUpdateInfo {
            val city = getString(R.string.ui_preview_hong_kong)
            return LiveUpdateFormatter.getMockInfo(requireContext()).copy(
                profileName = "$city 01",
                groupName = getString(R.string.balancer_settings_autoselect),
                country = city,
            )
        }

        fun updateLiveUpdatePreview() {
            if (liveUpdatePreview == null) return
            val (renderedCollapsed, renderedTitle, renderedContent, renderedSub) =
                LiveUpdateFormatter.getTemplates().render(previewInfo())
            val expanded = listOf(renderedTitle, renderedContent, renderedSub)
                .filter { it.isNotBlank() }.joinToString(" · ")
            val unset = getString(R.string.ui_unset)
            liveUpdatePreview.summary = getString(
                R.string.ui_preview_summary, renderedCollapsed.ifBlank { unset }, expanded.ifBlank { unset },
            )
        }

        liveUpdateEnabled?.setOnPreferenceChangeListener { _, newValue ->
            DataStore.liveUpdateEnabled = newValue as Boolean
            view?.post {
                updateLiveUpdatePreview()
                notifyNotificationUpdate()
            }
            needReload()
            true
        }

        liveUpdateShowCapsule?.setOnPreferenceChangeListener { _, newValue ->
            DataStore.liveUpdateShowCapsule = newValue as Boolean
            view?.post {
                notifyNotificationUpdate()
            }
            true
        }

        updateLiveUpdatePreview()

        liveUpdatePreset?.setOnPreferenceChangeListener { _, newValue ->
            val newPreset = newValue as String
            if (newPreset != LiveUpdateFormatter.PRESET_CUSTOM) {
                val tpls = LiveUpdateFormatter.getPresetTemplates(newPreset)
                DataStore.liveUpdateCollapsedFormat = tpls.collapsed
                DataStore.liveUpdateTitleFormat = tpls.title
                DataStore.liveUpdateContentFormat = tpls.content
                DataStore.liveUpdateSubtextFormat = tpls.subText

                liveUpdateCollapsed?.text = tpls.collapsed
                liveUpdateTitle?.text = tpls.title
                liveUpdateContent?.text = tpls.content
                liveUpdateSubtext?.text = tpls.subText
            }
            DataStore.liveUpdatePreset = newPreset
            view?.post {
                updateLiveUpdatePreview()
                notifyNotificationUpdate()
            }
            needReload()
            true
        }

        fun bindFormatField(pref: EditTextPreference?, onSave: (String) -> Unit) {
            pref?.dialogMessage = getString(R.string.ui_template_variables)
            pref?.setOnPreferenceChangeListener { _, newValue ->
                val str = (newValue as? String).orEmpty().trim().replace('｛', '{').replace('｝', '}')
                onSave(str)
                pref.text = str
                DataStore.liveUpdatePreset = LiveUpdateFormatter.PRESET_CUSTOM
                liveUpdatePreset?.value = LiveUpdateFormatter.PRESET_CUSTOM
                view?.post {
                    updateLiveUpdatePreview()
                    notifyNotificationUpdate()
                }
                needReload()
                true
            }
        }

        bindFormatField(liveUpdateCollapsed) { DataStore.liveUpdateCollapsedFormat = it }
        bindFormatField(liveUpdateTitle) { DataStore.liveUpdateTitleFormat = it }
        bindFormatField(liveUpdateContent) { DataStore.liveUpdateContentFormat = it }
        bindFormatField(liveUpdateSubtext) { DataStore.liveUpdateSubtextFormat = it }

        liveUpdatePreview?.setOnPreferenceClickListener {
            val (renderedCollapsed, renderedTitle, renderedContent, summary) =
                LiveUpdateFormatter.getTemplates().render(previewInfo())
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

        findPreference<TwoStatePreference>("showDirectSpeed")?.setOnPreferenceChangeListener { _, newValue ->
            DataStore.showDirectSpeed = newValue as Boolean
            needReload()
            view?.post {
                updateLiveUpdatePreview()
                notifyNotificationUpdate()
            }
            true
        }

        findPreference<TwoStatePreference>("showGroupInNotification")?.setOnPreferenceChangeListener { _, newValue ->
            DataStore.showGroupInNotification = newValue as Boolean
            view?.post {
                updateLiveUpdatePreview()
                notifyNotificationUpdate()
            }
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
