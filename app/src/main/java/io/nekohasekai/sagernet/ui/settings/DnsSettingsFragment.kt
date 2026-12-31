package io.nekohasekai.sagernet.ui.settings

import android.os.Bundle
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ui.SettingsPreferenceFragment.ListSummaryProvider

class DnsSettingsFragment : BaseSettingsPreferenceFragment() {

    override val preferenceResId = R.xml.settings_dns

    private val remotePresets get() = listOf(
        "Google DoH (8.8.8.8)" to "https://dns.google/dns-query",
        "Cloudflare DoH (1.1.1.1)" to "https://1.1.1.1/dns-query",
        "Cloudflare HTTP/3 (DoH3)" to "h3://cloudflare-dns.com/dns-query",
        getString(R.string.dns_adguard_preset) to "quic://dns.adguard-dns.com",
        getString(R.string.dns_quad9_preset) to "https://dns.quad9.net/dns-query",
        "OpenDNS DoH" to "https://doh.opendns.com/dns-query"
    )

    private val directPresets get() = listOf(
        getString(R.string.dns_ali_doh_preset) to "https://223.5.5.5/dns-query",
        getString(R.string.dns_ali_doq_preset) to "quic://dns.alidns.com",
        getString(R.string.dns_dnspod_preset) to "https://doh.pub/dns-query",
        getString(R.string.dns_360_preset) to "https://doh.360.cn/dns-query",
        getString(R.string.dns_114_preset) to "udp://114.114.114.114:53",
        getString(R.string.dns_ali_udp_preset) to "udp://223.5.5.5:53"
    )

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)

        val remoteDnsPref = findPreference<EditTextPreference>(Key.REMOTE_DNS)
        remoteDnsPref?.onPreferenceChangeListener = reloadListener

        val directDnsPref = findPreference<EditTextPreference>(Key.DIRECT_DNS)
        directDnsPref?.onPreferenceChangeListener = reloadListener

        findPreference<Preference>("domain_strategy_for_remote")?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>("domain_strategy_for_direct")?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>("domain_strategy_for_server")?.onPreferenceChangeListener = reloadListener

        findPreference<Preference>(Key.ENABLE_DNS_ROUTING)?.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.ENABLE_FAKEDNS)?.onPreferenceChangeListener = reloadListener

        val dnsHosts = findPreference<EditTextPreference>(Key.DNS_HOSTS)
        dnsHosts?.setOnBindEditTextListener(EditTextPreferenceModifiers.Hosts)
        dnsHosts?.summaryProvider = ListSummaryProvider(maxLines = 1)
        dnsHosts?.onPreferenceChangeListener = reloadListener

        findPreference<Preference>("remoteDnsPresets")?.setOnPreferenceClickListener {
            val presets = remotePresets
            val names = presets.map { "${it.first}\n${it.second}" }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.remote_dns_presets)
                .setItems(names) { _, which ->
                    val chosen = presets[which].second
                    remoteDnsPref?.text = chosen
                    remoteDnsPref?.let { reloadListener.onPreferenceChange(it, chosen) }
                    Toast.makeText(requireContext(), getString(R.string.dns_preset_applied, chosen), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        findPreference<Preference>("directDnsPresets")?.setOnPreferenceClickListener {
            val presets = directPresets
            val names = presets.map { "${it.first}\n${it.second}" }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.direct_dns_presets)
                .setItems(names) { _, which ->
                    val chosen = presets[which].second
                    directDnsPref?.text = chosen
                    directDnsPref?.let { reloadListener.onPreferenceChange(it, chosen) }
                    Toast.makeText(requireContext(), getString(R.string.dns_preset_applied, chosen), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }
}
