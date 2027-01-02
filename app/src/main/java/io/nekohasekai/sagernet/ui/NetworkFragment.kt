package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutNetworkBinding
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.BackupHelper
import io.nekohasekai.sagernet.utils.DnsLeakTester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.utils.SendLog

class NetworkFragment : NamedFragment(R.layout.layout_network) {
    private var moreExpanded = false
    private var pendingSaveConfigPath: String? = null
    private val saveConfigLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val path = pendingSaveConfigPath
        pendingSaveConfigPath = null
        RuntimeConfigExportDialog.writeExportedFileToUri(this, path, uri)
    }

    override val nameRes = R.string.tools_network

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("moreToolsExpanded", moreExpanded)
        outState.putString("pendingSaveConfigPath", pendingSaveConfigPath)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pendingSaveConfigPath = savedInstanceState?.getString("pendingSaveConfigPath")
        val binding = LayoutNetworkBinding.bind(view)
        val context = requireContext()
        val foreground = context.getColorAttr(com.google.android.material.R.attr.colorOnSurface)
        val secondary = context.getColorAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)

        fun divider(parent: LinearLayout) {
            parent.addView(View(context).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(foreground, 24))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(1)).apply {
                marginStart = dp2px(52)
                marginEnd = dp2px(14)
            })
        }

        fun row(
            parent: LinearLayout,
            @StringRes label: Int,
            @DrawableRes icon: Int,
            index: Int = -1,
            onClick: ((View) -> Unit)? = null,
        ): ImageView {
            val item = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp2px(55)
                setPaddingRelative(dp2px(16), dp2px(8), dp2px(14), dp2px(8))
                val selectable = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)
                setBackgroundResource(selectable.resourceId)
                isFocusable = true
                onClick?.let { setOnClickListener(it) }
            }
            item.addView(ImageView(context).apply {
                setImageResource(icon)
                setColorFilter(secondary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp2px(22), dp2px(22)))
            item.addView(TextView(context).apply {
                setText(label)
                TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_MaterialComponents_Subtitle1)
                setTextColor(foreground)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp2px(14)
                marginEnd = dp2px(8)
            })
            val indicator = ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right_24)
                setColorFilter(secondary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            item.addView(indicator, LinearLayout.LayoutParams(dp2px(20), dp2px(20)))
            parent.addView(item, index)
            return indicator
        }

        fun tool(parent: LinearLayout, @StringRes label: Int, @DrawableRes icon: Int, activity: Class<*>) {
            if (parent === binding.advancedTools || parent.childCount > 0) divider(parent)
            row(parent, label, icon) { startActivity(Intent(context, activity)) }
        }

        tool(binding.commonTools, R.string.toolbox_speed_test, R.drawable.ic_baseline_speed_24, ToolboxSpeedTestActivity::class.java)
        tool(binding.commonTools, R.string.toolbox_local_ping, R.drawable.ic_baseline_show_chart_24, LocalPingActivity::class.java)
        tool(binding.commonTools, R.string.toolbox_dns_query, R.drawable.ic_action_dns, DnsQueryActivity::class.java)

        val advanced = binding.advancedTools
        fun section(@StringRes title: Int) {
            advanced.addView(TextView(context).apply {
                setText(title)
                setTextColor(secondary)
                textSize = 13f
                setPaddingRelative(dp2px(16), dp2px(16), dp2px(16), dp2px(5))
                ViewCompat.setAccessibilityHeading(this, true)
            })
        }
        section(R.string.ui_net_diagnostics)
        tool(advanced, R.string.toolbox_ip_lookup, R.drawable.ic_baseline_search_24, IpLookupActivity::class.java)
        tool(advanced, R.string.toolbox_traceroute, R.drawable.ic_baseline_multiline_chart_24, TracerouteActivity::class.java)
        tool(advanced, R.string.stun_test, R.drawable.ic_baseline_nat_24, StunActivity::class.java)
        tool(advanced, R.string.toolbox_route_trace, R.drawable.ic_baseline_add_road_24, RouteTraceActivity::class.java)
        tool(advanced, R.string.toolbox_ruleset_lookup, R.drawable.ic_baseline_rule_folder_24, RuleSetLookupActivity::class.java)
        section(R.string.ui_transfer)
        tool(advanced, R.string.toolbox_iperf, R.drawable.ic_baseline_compare_arrows_24, IperfActivity::class.java)
        tool(advanced, R.string.lan_sharing, R.drawable.ic_social_share, LanSharingActivity::class.java)
        tool(advanced, R.string.toolbox_age_tool, R.drawable.ic_baseline_lock_24, AgeToolActivity::class.java)

        divider(advanced)
        val dnsReport = TextView(context).apply {
            TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2)
            setTextColor(foreground)
            setTextIsSelectable(true)
            setPaddingRelative(dp2px(16), 0, dp2px(16), dp2px(12))
            isVisible = false
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        }
        row(advanced, R.string.tools_dns_leak, R.drawable.ic_baseline_security_24) { item ->
            dnsReport.isVisible = true
            dnsReport.setText(R.string.testing_dns)
            item.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    dnsReport.text = DnsLeakTester.formatReport(context, DnsLeakTester.runFullCheck())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    dnsReport.text = getString(R.string.dns_leak_failed_format, error.message ?: error.javaClass.simpleName)
                } finally {
                    item.isEnabled = true
                }
            }
        }
        advanced.addView(dnsReport)

        section(R.string.ui_maintenance)
        divider(advanced)
        row(advanced, R.string.export_crash_log, R.drawable.ic_baseline_bug_report_24) { item ->
            item.isEnabled = false
            val progress = Snackbar.make(view, R.string.diagnostics_log_exporting, Snackbar.LENGTH_INDEFINITE)
            val job = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    SendLog.sendLog(context, "OWN_Diagnostics")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logs.w(error)
                    Snackbar.make(view, R.string.diagnostics_log_export_failed, Snackbar.LENGTH_LONG).show()
                } finally {
                    progress.dismiss()
                    item.isEnabled = true
                }
            }
            progress.setAction(android.R.string.cancel) { job.cancel() }.show()
        }

        divider(advanced)
        row(advanced, R.string.runtime_config_export_title, R.drawable.ic_action_description) {
            RuntimeConfigExportDialog.showRuntimeConfigPreviewDialog(this) { exported ->
                pendingSaveConfigPath = exported.file.absolutePath
                saveConfigLauncher.launch("ownbox_runtime_config_redacted.json")
            }
        }

        divider(advanced)
        row(advanced, R.string.auto_backup_local, R.drawable.baseline_save_24) { item ->
            item.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val success = withContext(Dispatchers.IO) { BackupHelper.autoBackupLocal() }
                    val message = if (success) R.string.backup_local_success else R.string.backup_local_failed
                    val snackbar = (activity as? MainActivity)?.snackbar(message)
                        ?: Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT)
                    snackbar.setDuration(Snackbar.LENGTH_SHORT).show()
                } finally {
                    item.isEnabled = true
                }
            }
        }

        moreExpanded = savedInstanceState?.getBoolean("moreToolsExpanded") ?: moreExpanded
        fun updateMore(indicator: ImageView) {
            advanced.isVisible = moreExpanded
            indicator.setImageResource(R.drawable.ic_baseline_expand_more_24)
            val rotation = if (moreExpanded) 180f else 0f
            indicator.animate().cancel()
            if (indicator.isLaidOut && io.nekohasekai.sagernet.ui.motion.SmoothMotion.isEnabled()) {
                indicator.animate().rotation(rotation).setDuration(180L).start()
            } else indicator.rotation = rotation
            ViewCompat.setStateDescription(indicator.parent as View, getString(
                if (moreExpanded) R.string.details_expanded else R.string.details_collapsed
            ))
        }
        val indicator = row(binding.moreTools, R.string.toolbox_more_tools, R.drawable.ic_more_horiz, index = 0)
        (indicator.parent as View).setOnClickListener {
            moreExpanded = !moreExpanded
            updateMore(indicator)
        }
        updateMore(indicator)
    }
}
