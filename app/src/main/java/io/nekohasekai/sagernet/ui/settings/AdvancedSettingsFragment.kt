package io.nekohasekai.sagernet.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.SmartAutoStopMatcher
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.triggerFullRestart
import io.nekohasekai.sagernet.ui.MainActivity
import moe.matsuri.nb4a.ui.EditConfigPreference
import moe.matsuri.nb4a.ui.LongClickListPreference
import io.nekohasekai.sagernet.databinding.DialogClearCacheBinding
import libcore.Libcore
import java.io.File
import java.io.IOException

class AdvancedSettingsFragment : BaseSettingsPreferenceFragment() {

    override val preferenceResId = R.xml.settings_advanced

    private var globalCustomConfig: EditConfigPreference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)

        findPreference<ListPreference>(Key.SUBSCRIPTION_UPDATE_CONNECTION_MODE)?.summaryProvider =
            Preference.SummaryProvider<ListPreference> { pref ->
                pref.context.getString(R.string.subscription_update_scope, pref.entry ?: "")
            }

        findPreference<SwitchPreferenceCompat>(Key.ENABLE_CLASH_API)?.setOnPreferenceChangeListener { _, newValue ->
            (activity as? MainActivity)?.refreshNavMenu(newValue as Boolean)
            reloadListener.onPreferenceChange(findPreference(Key.ENABLE_CLASH_API)!!, newValue)
        }

        findPreference<SwitchPreferenceCompat>(Key.ENABLE_CONNECTIONS_MONITOR)?.setOnPreferenceChangeListener { _, newValue ->
            (activity as? MainActivity)?.refreshNavMenu(
                clashApi = DataStore.enableClashAPI,
                connectionsMonitor = newValue as Boolean,
            )
            true
        }

        findPreference<SwitchPreferenceCompat>(Key.TRAFFIC_HISTORY)?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            SagerNet.updateTrafficHistoryEnabled(enabled)
            (activity as? MainActivity)?.refreshNavMenu(
                clashApi = DataStore.enableClashAPI,
                connectionsMonitor = DataStore.enableConnectionsMonitor,
                trafficCharts = enabled,
            )
            true
        }

        findPreference<Preference>(Key.NETWORK_CHANGE_RESET_CONNECTIONS)?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.WAKE_RESET_CONNECTIONS)?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.GLOBAL_ALLOW_INSECURE)?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.ALLOW_INSECURE_ON_REQUEST)?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.APP_TLS_VERSION)?.onPreferenceChangeListener = reloadListener

        findPreference<SwitchPreferenceCompat>(Key.PERFORMANCE_PRIORITY_MODE)?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            SagerNet.updatePerformancePriorityMode(enabled)
            true
        }

        findPreference<SwitchPreferenceCompat>(Key.ACQUIRE_WAKE_LOCK)?.setOnPreferenceChangeListener { pref, newValue ->
            val result = reloadListener.onPreferenceChange(pref, newValue)
            if (newValue as? Boolean == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val ctx = context ?: return@setOnPreferenceChangeListener result
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null && !pm.isIgnoringBatteryOptimizations(ctx.packageName)) {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.ignore_battery_optimizations)
                        .setMessage(R.string.acquire_wake_lock_battery_opt_message)
                        .setPositiveButton(R.string.acquire_wake_lock_battery_opt_action) { _, _ ->
                            openBatteryOptimizationSettings(ctx)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            result
        }

        val smartAutoStopPref = findPreference<SwitchPreferenceCompat>(Key.SMART_AUTO_STOP)
        val smartAutoStopNetworksPref = findPreference<Preference>(Key.SMART_AUTO_STOP_NETWORKS)
        fun updateSmartAutoStopSummary() {
            val rules = DataStore.smartAutoStopNetworks.trim()
            smartAutoStopNetworksPref?.summary = if (rules.isEmpty()) {
                getString(R.string.smart_auto_stop_networks_summary_empty)
            } else {
                rules
            }
        }
        updateSmartAutoStopSummary()

        smartAutoStopPref?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            DataStore.smartAutoStop = enabled
            if (DataStore.serviceState != io.nekohasekai.sagernet.bg.BaseService.State.Stopped &&
                DataStore.serviceState != io.nekohasekai.sagernet.bg.BaseService.State.Idle
            ) {
                SagerNet.refreshSmartAutoStop()
            }
            true
        }

        smartAutoStopNetworksPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener true
            val input = EditText(ctx).apply {
                setText(DataStore.smartAutoStopNetworks)
                hint = "192.168.1.0/24, gateway:192.168.10.1"
                setSingleLine(false)
                maxLines = 4
            }
            val container = android.widget.FrameLayout(ctx).apply {
                val padH = (24 * resources.displayMetrics.density).toInt()
                val padV = (8 * resources.displayMetrics.density).toInt()
                setPadding(padH, padV, padH, 0)
                addView(input)
            }
            val dialog = MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.smart_auto_stop_networks)
                .setMessage(R.string.smart_auto_stop_networks_hint)
                .setView(container)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                    val raw = input.text?.toString().orEmpty()
                    when (val result = SmartAutoStopMatcher.validateRules(raw)) {
                        is SmartAutoStopMatcher.ValidationResult.Valid -> {
                            DataStore.smartAutoStopNetworks = result.rules.joinToString(",")
                            updateSmartAutoStopSummary()
                            if (DataStore.serviceState != io.nekohasekai.sagernet.bg.BaseService.State.Stopped &&
                                DataStore.serviceState != io.nekohasekai.sagernet.bg.BaseService.State.Idle
                            ) {
                                SagerNet.refreshSmartAutoStop()
                            }
                            dialog.dismiss()
                        }
                        is SmartAutoStopMatcher.ValidationResult.TooManyRules -> {
                            Toast.makeText(
                                ctx,
                                getString(R.string.smart_auto_stop_too_many, result.max),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        is SmartAutoStopMatcher.ValidationResult.InvalidRule -> {
                            Toast.makeText(
                                ctx,
                                getString(R.string.smart_auto_stop_invalid_rule, result.rule),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
            dialog.show()
            true
        }

        findPreference<SwitchPreferenceCompat>(Key.HIDE_FROM_RECENT_APPS)?.setOnPreferenceChangeListener { _, newValue ->
            (activity as? MainActivity)?.applyHideFromRecentApps(newValue as Boolean)
            true
        }

        val logLevel = findPreference<LongClickListPreference>(Key.LOG_LEVEL)
        logLevel?.dialogLayoutResource = R.layout.layout_loglevel_help
        logLevel?.onPreferenceChangeListener = restartListener
        logLevel?.setOnLongClickListener {
            if (context == null) return@setOnLongClickListener true

            val view = EditText(context).apply {
                inputType = EditorInfo.TYPE_CLASS_NUMBER
                var size = DataStore.logBufSize
                if (size == 0) size = 50
                setText(size.toString())
            }

            MaterialAlertDialogBuilder(requireContext()).setTitle(getString(R.string.msg_log_buffer))
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    DataStore.logBufSize = view.text.toString().trim().toIntOrNull() ?: 50
                    if (DataStore.logBufSize <= 0) DataStore.logBufSize = 50
                    restartListener.onPreferenceChange(logLevel, DataStore.logLevel)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        globalCustomConfig = findPreference(Key.GLOBAL_CUSTOM_CONFIG)
        globalCustomConfig?.useConfigStore(Key.GLOBAL_CUSTOM_CONFIG)

        findPreference<Preference>(Key.CLEAR_CACHE)?.setOnPreferenceClickListener {
            val form = DialogClearCacheBinding.inflate(layoutInflater)
            if (DataStore.serviceState.started) form.ruleHint.setText(R.string.clear_remote_rules_connected)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.clear_cache)
                .setView(form.root)
                .setPositiveButton(R.string.clear_cache_action) { _, _ -> clearAppCache(form.includeRules.isChecked) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        findPreference<Preference>("resetSettings")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext()).apply {
                setTitle(R.string.confirm)
                setMessage(R.string.reset_settings_message)
                setNegativeButton(R.string.no, null)
                setPositiveButton(R.string.yes) { _, _ ->
                    DataStore.configurationStore.reset()
                    triggerFullRestart(requireContext())
                }
            }.show()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        globalCustomConfig?.notifyChanged()
    }

    private fun clearAppCache(includeRules: Boolean) {
        val app = SagerNet.application
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    clearFiles(app.cacheDir)
                    when {
                        !includeRules -> R.string.clear_cache_success
                        Libcore.clearRemoteRuleCache(DataStore.serviceState.started) -> R.string.clear_remote_rules_done
                        else -> R.string.clear_remote_rules_pending
                    }
                }
            }
            val message = result.fold({ app.getString(it) }, {
                app.getString(R.string.clear_cache_failed, it.message ?: it.javaClass.simpleName)
            })
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun clearFiles(dir: File) {
        val files = dir.listFiles() ?: throw IOException(dir.name)
        for (file in files) {
            when {
                file.name.startsWith("cache.db") -> continue
                file.name == "neko.log" -> file.writeText("")
                file.isDirectory -> clearFiles(file)
                !file.delete() && file.exists() -> throw IOException(file.name)
            }
        }
    }

    private fun openBatteryOptimizationSettings(ctx: Context) {
        val packageUri = Uri.fromParts("package", ctx.packageName, null)
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri))
                add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))
        }
        for (intent in candidates) {
            if (runCatching { ctx.startActivity(intent) }.isSuccess) {
                return
            }
        }
    }
}
