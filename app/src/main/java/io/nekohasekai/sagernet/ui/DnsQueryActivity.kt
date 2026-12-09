package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.databinding.LayoutToolboxDnsQueryBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.DnsQueryResultModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import libcore.Libcore
import org.json.JSONObject

class DnsQueryActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutToolboxDnsQueryBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var lastResult: DnsQueryResultModel? = null
    private var mode = "follow"
    private var recordType = "A"
    private var customServer = "https://dns.google/dns-query"
    private var copyMenuItem: MenuItem? = null

    private val recordTypes = listOf("A", "AAAA", "CNAME", "HTTPS", "TXT", "MX", "NS", "SOA", "PTR", "SRV")
    private val presetServers = listOf(
        "https://dns.google/dns-query",
        "https://dns.alidns.com/dns-query",
        "tls://dns.google",
        "quic://dns.adguard-dns.com",
        "223.5.5.5",
        "119.29.29.29",
        "8.8.8.8",
        "1.1.1.1",
    )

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

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        setupVisualStyles()
        setupModeTabs()
        setupDomainControls()
        populateQuickDomains()
        setupRecordTypes()
        setupServerPicker()

        binding.dnsQueryBtn.setOnClickListener {
            executeQuery()
        }

        connection.connect(this, this)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_toolbox_copy, menu)
        copyMenuItem = menu.findItem(R.id.action_copy_report)
        copyMenuItem?.isVisible = (lastResult != null)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_copy_report) {
            val res = lastResult ?: return true
            val report = ToolboxModels.formatDnsQueryReport(res)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("DnsQuery", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupVisualStyles() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        binding.dnsModeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.dnsTypeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.dnsEmptyIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(12).toFloat())
    }

    private fun setupModeTabs() {
        val tabs = listOf(binding.tabModeFollow, binding.tabModeSystem, binding.tabModeCustom)
        val modes = listOf("follow", "system", "custom")

        fun selectMode(idx: Int) {
            mode = modes[idx]
            ToolboxUiHelper.styleSegmentedGroup(tabs, idx, this)
            binding.dnsCustomPanel.isVisible = (mode == "custom")
            binding.dnsTipText.setText(
                when (mode) {
                    "system" -> R.string.toolbox_dns_tip_system
                    "custom" -> R.string.toolbox_dns_tip_custom
                    else -> R.string.toolbox_dns_tip_follow
                },
            )
        }
        tabs.forEachIndexed { idx, view ->
            view.setOnClickListener { selectMode(idx) }
        }
        selectMode(0)
    }

    private fun setupDomainControls() {
        binding.dnsDomainInput.setText("example.com")
        binding.dnsClearBtn.isVisible = true
        binding.dnsDomainInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.dnsClearBtn.isVisible = !s.isNullOrEmpty()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.dnsClearBtn.setOnClickListener {
            binding.dnsDomainInput.setText("")
            binding.dnsDomainInput.requestFocus()
        }
        binding.dnsDomainInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                executeQuery()
                true
            } else {
                false
            }
        }
    }

    private fun populateQuickDomains() {
        binding.dnsQuickDomainsContainer.removeAllViews()
        val surface = getColor(R.color.md3_surface)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        listOf("google.com", "github.com", "baidu.com", "cloudflare.com", "apple.com").forEach { d ->
            val pill = TextView(this).apply {
                text = d
                textSize = 12.5f
                setTextColor(textPrimary)
                background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
                setPadding(dp2px(12), dp2px(7), dp2px(12), dp2px(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp2px(8) }
                setOnClickListener {
                    binding.dnsDomainInput.setText(d)
                    binding.dnsDomainInput.setSelection(d.length)
                }
            }
            binding.dnsQuickDomainsContainer.addView(pill)
        }
    }

    private fun setupRecordTypes() {
        binding.dnsTypeTrack.removeAllViews()
        val typeViews = ArrayList<TextView>(recordTypes.size)
        recordTypes.forEachIndexed { idx, typeName ->
            val tv = TextView(this).apply {
                text = typeName
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp2px(14), 0, dp2px(14), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                )
                setOnClickListener {
                    recordType = typeName
                    ToolboxUiHelper.stylePresetRow(typeViews, idx, this@DnsQueryActivity)
                }
            }
            typeViews.add(tv)
            binding.dnsTypeTrack.addView(tv)
        }
        ToolboxUiHelper.stylePresetRow(typeViews, 0, this)
    }

    private fun setupServerPicker() {
        binding.dnsSelectedServerText.text = customServer
        binding.dnsServerRow.setOnClickListener {
            val items = (presetServers + getString(R.string.toolbox_custom_server_option)).toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.toolbox_dns_server_label)
                .setItems(items) { _, which ->
                    if (which < presetServers.size) {
                        customServer = presetServers[which]
                        binding.dnsSelectedServerText.text = customServer
                    } else {
                        showCustomServerInputDialog()
                    }
                }
                .show()
        }
    }

    private fun showCustomServerInputDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(customServer)
            setSelection(text.length)
            hint = getString(R.string.toolbox_dns_server_hint)
        }
        val container = FrameLayout(this).apply {
            val hPad = dp2px(22)
            setPadding(hPad, dp2px(8), hPad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_custom_server_option)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val valStr = input.text?.toString()?.trim().orEmpty()
                if (valStr.isNotEmpty()) {
                    customServer = valStr
                    binding.dnsSelectedServerText.text = customServer
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeQuery() {
        val domain = binding.dnsDomainInput.text?.toString()?.trim().orEmpty()
        if (domain.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_error_invalid_target, Toast.LENGTH_SHORT).show()
            return
        }
        val direct = binding.dnsDirectSwitch.isChecked

        binding.dnsQueryBtn.isEnabled = false
        binding.dnsEmptyState.isVisible = false
        binding.dnsLivePanel.isVisible = true
        binding.dnsResultTitle.setText(R.string.testing_dns)
        binding.dnsBadgesRow.removeAllViews()
        binding.dnsAnswersContainer.removeAllViews()

        val paramsJson = JSONObject().apply {
            put("domain", domain)
            put("type", recordType)
            put("mode", mode)
            put("server", customServer)
            put("direct", direct)
        }.toString()

        runOnDefaultDispatcher {
            val useBgService = (mode == "follow") || (mode == "custom" && !direct)
            val svc = connection.service
            val isConnected = ToolboxUiHelper.isServiceConnected(svc)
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
                    binding.dnsResultTitle.setText(R.string.toolbox_error_network)
                }
            }
        }
    }

    private fun addBadge(text: String, bgColor: Int, fgColor: Int) {
        binding.dnsBadgesRow.addView(
            TextView(this).apply {
                this.text = text
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(fgColor)
                background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(9).toFloat())
                setPadding(dp2px(9), dp2px(4), dp2px(9), dp2px(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp2px(6) }
            },
        )
    }

    private fun applyResult(res: DnsQueryResultModel) {
        lastResult = res
        copyMenuItem?.isVisible = true
        binding.dnsEmptyState.isVisible = false
        binding.dnsLivePanel.isVisible = true
        binding.dnsBadgesRow.removeAllViews()
        binding.dnsAnswersContainer.removeAllViews()

        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val okGreen = Color.parseColor("#22A06B")
        val warnAmber = Color.parseColor("#E59A1A")
        val errRed = Color.parseColor("#D93025")
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)

        if (res.error.isNotBlank()) {
            binding.dnsResultTitle.text = when (res.error) {
                "stopped" -> getString(R.string.toolbox_dns_error_stopped)
                "invalid" -> getString(R.string.toolbox_error_invalid_target)
                "server" -> getString(R.string.toolbox_dns_error_server)
                else -> "${getString(R.string.toolbox_error_network)}: ${res.error}"
            }
            addBadge(getString(R.string.error_title), ColorUtils.setAlphaComponent(errRed, 28), errRed)
            return
        }

        binding.dnsResultTitle.text = "${res.domain} (${res.type})"
        val rcodeColor = when (res.rcode) {
            "NOERROR" -> okGreen
            "NXDOMAIN" -> warnAmber
            else -> errRed
        }
        addBadge(res.rcode.ifBlank { "OK" }, ColorUtils.setAlphaComponent(rcodeColor, 28), rcodeColor)
        addBadge("${"%.1f".format(res.elapsed)} ms", ColorUtils.setAlphaComponent(textPrimary, 16), textSec)
        val routeText = when (res.route) {
            "fake-ip" -> "Fake-IP"
            "proxy" -> "代理 · ${res.outbound.ifBlank { "PROXY" }}"
            "direct" -> "直连"
            "system" -> "系统 DNS"
            else -> if (res.outbound.isNotBlank()) "规则 · ${res.outbound}" else res.server
        }
        if (routeText.isNotBlank()) {
            addBadge(routeText, ColorUtils.setAlphaComponent(primary, 26), primary)
        }

        if (res.answers.isEmpty()) {
            binding.dnsAnswersContainer.addView(
                TextView(this).apply {
                    setText(R.string.toolbox_dns_no_answers)
                    setTextColor(textSec)
                    textSize = 13.5f
                },
            )
            return
        }

        for (ans in res.answers) {
            val cardRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(
                    ColorUtils.setAlphaComponent(textPrimary, 10),
                    dp2px(12).toFloat(),
                )
                setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp2px(6) }
                isClickable = true
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("DNS Record", ans.data))
                    Toast.makeText(this@DnsQueryActivity, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
                }
            }
            cardRow.addView(
                TextView(this).apply {
                    text = ans.type
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(primary)
                    background = ToolboxUiHelper.makePillDrawable(
                        ColorUtils.setAlphaComponent(primary, 26),
                        dp2px(8).toFloat(),
                    )
                    setPadding(dp2px(8), dp2px(4), dp2px(8), dp2px(4))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp2px(10) }
                },
            )
            val center = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            center.addView(
                TextView(this).apply {
                    text = ans.data
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPrimary)
                },
            )
            center.addView(
                TextView(this).apply {
                    text = ans.name
                    textSize = 11.5f
                    setTextColor(textSec)
                },
            )
            cardRow.addView(center)
            cardRow.addView(
                TextView(this).apply {
                    text = "TTL ${ans.ttl}s"
                    textSize = 11.5f
                    setTextColor(textSec)
                },
            )
            binding.dnsAnswersContainer.addView(cardRow)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onServiceConnected(service: ISagerNetService) {}

    override fun onDestroy() {
        connection.disconnect(this)
        super.onDestroy()
    }
}
