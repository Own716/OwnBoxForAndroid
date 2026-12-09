package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.chip.Chip
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutToolboxDnsQueryBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.DnsQueryResultModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import libcore.Libcore
import org.json.JSONObject

class DnsQueryActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutToolboxDnsQueryBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var lastResult: DnsQueryResultModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxDnsQueryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_dns_query)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        for (i in 0 until binding.dnsDomainPresets.childCount) {
            val chip = binding.dnsDomainPresets.getChildAt(i) as? Chip ?: continue
            chip.setOnClickListener {
                binding.dnsDomainInput.setText(chip.text)
            }
        }
        for (i in 0 until binding.dnsServerPresets.childCount) {
            val chip = binding.dnsServerPresets.getChildAt(i) as? Chip ?: continue
            chip.setOnClickListener {
                binding.dnsServerInput.setText(chip.text)
            }
        }

        binding.dnsModeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.chipModeFollow
            binding.dnsCustomPanel.isVisible = (checkedId == R.id.chipModeCustom)
        }
        binding.dnsCustomPanel.isVisible = (binding.dnsModeGroup.checkedChipId == R.id.chipModeCustom)

        binding.dnsDomainInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                executeQuery()
                true
            } else {
                false
            }
        }

        binding.dnsQueryBtn.setOnClickListener {
            executeQuery()
        }

        binding.dnsCopyBtn.setOnClickListener {
            val res = lastResult ?: return@setOnClickListener
            val report = ToolboxModels.formatDnsQueryReport(res)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("DnsQuery", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }

        connection.connect(this, this)
    }

    private fun selectedRecordType(): String {
        val checkedId = binding.dnsTypeGroup.checkedChipId
        val chip = binding.dnsTypeGroup.findViewById<Chip>(checkedId)
        return chip?.text?.toString()?.uppercase() ?: "A"
    }

    private fun selectedMode(): String = when (binding.dnsModeGroup.checkedChipId) {
        R.id.chipModeSystem -> "system"
        R.id.chipModeCustom -> "custom"
        else -> "follow"
    }

    private fun executeQuery() {
        val domain = binding.dnsDomainInput.text?.toString()?.trim().orEmpty()
        if (domain.isEmpty()) {
            binding.dnsDomainInput.error = getString(R.string.toolbox_error_invalid_target)
            return
        }
        val mode = selectedMode()
        val type = selectedRecordType()
        val server = binding.dnsServerInput.text?.toString()?.trim().orEmpty()
        val direct = binding.dnsDirectSwitch.isChecked

        if (mode == "custom" && server.isEmpty()) {
            binding.dnsServerInput.error = getString(R.string.toolbox_dns_error_server)
            return
        }

        binding.dnsQueryBtn.isEnabled = false
        binding.dnsResultCard.isVisible = true
        binding.dnsResultSummary.setText(R.string.testing_dns)
        binding.dnsAnswersContainer.removeAllViews()

        val paramsJson = JSONObject().apply {
            put("domain", domain)
            put("type", type)
            put("mode", mode)
            put("server", server)
            put("direct", direct)
        }.toString()

        runOnDefaultDispatcher {
            val useBgService = (mode == "follow") || (mode == "custom" && !direct)
            val svc = connection.service
            val isConnected = DataStore.serviceState.connected && svc != null
            val rawJson = if (useBgService && isConnected) {
                runCatching { svc!!.queryActiveDnsJson(paramsJson) }
                    .getOrElse { Libcore.queryDns(paramsJson) }
            } else {
                Libcore.queryDns(paramsJson)
            }
            val result = ToolboxModels.parseDnsQueryResult(rawJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                binding.dnsQueryBtn.isEnabled = true
                if (result != null) {
                    applyResult(result)
                } else {
                    binding.dnsResultSummary.setText(R.string.toolbox_error_network)
                }
            }
        }
    }

    private fun applyResult(res: DnsQueryResultModel) {
        lastResult = res
        binding.dnsCopyBtn.isEnabled = true
        binding.dnsResultCard.isVisible = true
        binding.dnsAnswersContainer.removeAllViews()

        if (res.error.isNotBlank()) {
            binding.dnsResultSummary.text = when (res.error) {
                "stopped" -> getString(R.string.toolbox_dns_error_stopped)
                "invalid" -> getString(R.string.toolbox_error_invalid_target)
                "server" -> getString(R.string.toolbox_dns_error_server)
                else -> "${getString(R.string.toolbox_error_network)}: ${res.error}"
            }
            return
        }

        val routeBadge = when (res.route) {
            "fake-ip" -> " · Fake-IP"
            "proxy" -> " · 代理 (${res.outbound.ifBlank { "PROXY" }})"
            "direct" -> " · 直连"
            "system" -> " · 系统 DNS"
            else -> if (res.outbound.isNotBlank()) " · 规则 (${res.outbound})" else ""
        }
        binding.dnsResultSummary.text =
            "${res.domain} (${res.type}) · ${res.rcode} · ${"%.1f".format(res.elapsed)} ms$routeBadge"

        if (res.answers.isEmpty()) {
            val emptyTv = TextView(this).apply {
                setText(R.string.toolbox_dns_no_answers)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2)
            }
            binding.dnsAnswersContainer.addView(emptyTv)
            return
        }

        for (ans in res.answers) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp2px(6), 0, dp2px(6))
                isClickable = true
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("DNS Record", ans.data))
                    Toast.makeText(this@DnsQueryActivity, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
                }
            }
            val valueTv = TextView(this).apply {
                text = "[${ans.type}]  ${ans.data}"
                setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Body1)
            }
            val metaTv = TextView(this).apply {
                text = "${ans.name} · TTL ${ans.ttl}s"
                setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Caption)
            }
            item.addView(valueTv)
            item.addView(metaTv)
            binding.dnsAnswersContainer.addView(item)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onServiceConnected(service: ISagerNetService) {}

    override fun onDestroy() {
        connection.disconnect(this)
        super.onDestroy()
    }
}
