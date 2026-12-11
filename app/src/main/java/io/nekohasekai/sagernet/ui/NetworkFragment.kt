package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutNetworkBinding
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.BackupHelper
import io.nekohasekai.sagernet.utils.DnsLeakTester
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import moe.matsuri.nb4a.utils.SendLog

class NetworkFragment : NamedFragment(R.layout.layout_network) {

    override fun name0() = app.getString(R.string.tools_network)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val binding = LayoutNetworkBinding.bind(view)
        val primary = requireContext().getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val badgeRadius = dp2px(12).toFloat()

        listOf(
            binding.iconLocalPing,
            binding.iconTraceroute,
            binding.iconDnsQuery,
            binding.iconStun,
            binding.iconSpeedTest,
            binding.iconIperf,
            binding.iconAgeTool,
            binding.iconIpLookup,
            binding.iconRouteTrace,
            binding.iconRulesetLookup,
            binding.iconLanSharing,
            binding.iconDnsLeak,
            binding.iconCrashLog,
            binding.iconLocalBackup,
        ).forEach { badge ->
            badge.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, badgeRadius)
        }

        binding.localPingCard.setOnClickListener {
            startActivity(Intent(requireContext(), LocalPingActivity::class.java))
        }

        binding.tracerouteCard.setOnClickListener {
            startActivity(Intent(requireContext(), TracerouteActivity::class.java))
        }

        binding.dnsQueryCard.setOnClickListener {
            startActivity(Intent(requireContext(), DnsQueryActivity::class.java))
        }

        binding.stunCard.setOnClickListener {
            startActivity(Intent(requireContext(), StunActivity::class.java))
        }

        binding.speedTestCard.setOnClickListener {
            startActivity(Intent(requireContext(), ToolboxSpeedTestActivity::class.java))
        }

        binding.iperfCard.setOnClickListener {
            startActivity(Intent(requireContext(), IperfActivity::class.java))
        }

        binding.ageToolCard.setOnClickListener {
            startActivity(Intent(requireContext(), AgeToolActivity::class.java))
        }

        binding.ipLookupCard.setOnClickListener {
            startActivity(Intent(requireContext(), IpLookupActivity::class.java))
        }

        binding.routeTraceCard.setOnClickListener {
            startActivity(Intent(requireContext(), RouteTraceActivity::class.java))
        }

        binding.rulesetLookupCard.setOnClickListener {
            startActivity(Intent(requireContext(), RuleSetLookupActivity::class.java))
        }

        binding.lanSharingCard.setOnClickListener {
            startActivity(Intent(requireContext(), LanSharingActivity::class.java))
        }

        binding.dnsLeakTest.setOnClickListener {
            binding.dnsLeakResult.visibility = View.VISIBLE
            binding.dnsLeakResult.text = getString(R.string.testing_dns)
            binding.dnsLeakTest.isEnabled = false

            runOnDefaultDispatcher {
                val reportText = try {
                    DnsLeakTester.formatReport(requireContext(), DnsLeakTester.runFullCheck())
                } catch (e: Exception) {
                    getString(R.string.dns_leak_failed_format, e.message ?: e.javaClass.simpleName)
                }

                onMainDispatcher {
                    if (!isAdded || getView() == null) return@onMainDispatcher
                    binding.dnsLeakResult.text = reportText
                    binding.dnsLeakTest.isEnabled = true
                }
            }
        }

        binding.exportCrashLogCard.setOnClickListener {
            val context = requireContext()
            binding.exportCrashLogCard.isEnabled = false
            val progress = Snackbar.make(view, R.string.diagnostics_log_exporting, Snackbar.LENGTH_INDEFINITE)
            val job = viewLifecycleOwner.lifecycleScope.launch {
                try {
                    SendLog.sendLog(context, "OWN_Diagnostics")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    Snackbar.make(view, R.string.diagnostics_log_export_failed, Snackbar.LENGTH_LONG).show()
                } finally {
                    progress.dismiss()
                    binding.exportCrashLogCard.isEnabled = true
                }
            }
            progress.setAction(android.R.string.cancel) { job.cancel() }.show()
        }

        binding.localBackupCard.setOnClickListener {
            runOnDefaultDispatcher {
                val success = BackupHelper.autoBackupLocal()
                onMainDispatcher {
                    if (!isAdded || getView() == null) return@onMainDispatcher
                    val message = if (success) {
                        getString(R.string.backup_local_success)
                    } else {
                        getString(R.string.backup_local_failed)
                    }
                    val hostActivity = activity as? MainActivity
                    if (hostActivity != null) {
                        hostActivity.snackbar(message).setDuration(Snackbar.LENGTH_SHORT).show()
                    } else {
                        Snackbar.make(binding.root, message, Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}
