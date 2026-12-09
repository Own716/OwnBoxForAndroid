package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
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
import io.nekohasekai.sagernet.databinding.LayoutStunBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.NatTestStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class StunActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutStunBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var running = false
    private var lastState: NatTestStateModel? = null
    private var wantDirect = false
    private var selectedServer = "stun.voipgate.com:3478"
    private var copyMenuItem: MenuItem? = null

    private val presetServers = listOf(
        "stun.voipgate.com:3478",
        "stun.miwifi.com:3478",
        "stun.cloudflare.com:3478",
        "stun.l.google.com:19302",
        "stun.nextcloud.com:443",
        "stun.sonetel.com:3478",
        "stun.12voip.com:3478",
        "stun.ringostat.com:3478",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = LayoutStunBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.stun_test)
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
        setupServerPicker()

        binding.stunTest.setOnClickListener {
            if (running) stopTest() else doTest()
        }

        connection.connect(this, this)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_toolbox_copy, menu)
        copyMenuItem = menu.findItem(R.id.action_copy_report)
        copyMenuItem?.isVisible = (lastState != null)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_copy_report) {
            val state = lastState ?: return true
            val report = ToolboxModels.formatNatTestReport(state)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("NatTest", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupVisualStyles() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val tileFill = ColorUtils.setAlphaComponent(textPrimary, 12)
        val tileRadius = dp2px(12).toFloat()

        binding.natModeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.stunServerIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(11).toFloat())
        binding.natEmptyIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(12).toFloat())
        listOf(binding.tileUdpLatency, binding.tileUdpJitter, binding.tileUdpLoss).forEach {
            it.background = ToolboxUiHelper.makePillDrawable(tileFill, tileRadius)
        }
    }

    private fun setupModeTabs() {
        val tabs = listOf(binding.tabNatFollow, binding.tabNatDirect)
        fun select(idx: Int) {
            wantDirect = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(tabs, idx, this)
        }
        tabs[0].setOnClickListener { if (!running) select(0) }
        tabs[1].setOnClickListener { if (!running) select(1) }
        select(0)
    }

    private fun setupServerPicker() {
        binding.natSelectedServerText.text = selectedServer
        binding.stunServerCard.setOnClickListener {
            if (running) return@setOnClickListener
            val items = (presetServers + getString(R.string.toolbox_custom_server_option)).toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.nat_stun_server_hint)
                .setItems(items) { _, which ->
                    if (which < presetServers.size) {
                        selectedServer = presetServers[which]
                        binding.natSelectedServerText.text = selectedServer
                    } else {
                        showCustomServerDialog()
                    }
                }
                .show()
        }
    }

    private fun showCustomServerDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(selectedServer)
            setSelection(text.length)
            hint = "host:port (e.g. stun.voipgate.com:3478)"
        }
        val container = FrameLayout(this).apply {
            setPadding(dp2px(22), dp2px(8), dp2px(22), 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_custom_server_option)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val v = input.text?.toString()?.trim().orEmpty()
                if (v.isNotEmpty()) {
                    selectedServer = v
                    binding.natSelectedServerText.text = selectedServer
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val stopRed = Color.parseColor("#D93025")
        binding.stunTest.backgroundTintList = ColorStateList.valueOf(if (isRunning) stopRed else primary)
        binding.stunTest.setText(if (isRunning) R.string.toolbox_nat_stop_cta else R.string.toolbox_nat_start_cta)
        binding.waitLayout.isVisible = isRunning
        copyMenuItem?.isVisible = (lastState != null)
    }

    fun doTest() {
        val svc = connection.service
        val useProxyInBg = !wantDirect && ToolboxUiHelper.isServiceConnected(svc)

        lastState = null
        binding.natEmptyState.isVisible = false
        binding.natVerdictPanel.isVisible = false
        binding.natDetailsCard.isVisible = false
        binding.natQualityCard.isVisible = false
        binding.stunProgressBar.progress = 8
        binding.stunProgressBar.isIndeterminate = useProxyInBg
        binding.stunPhaseText.setText(
            if (useProxyInBg) R.string.toolbox_nat_phase_proxy_wait else R.string.toolbox_nat_phase_connecting,
        )
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("server", selectedServer)
            put("direct", !useProxyInBg)
        }.toString()

        runOnDefaultDispatcher {
            val finalJson = if (useProxyInBg) {
                runCatching { svc!!.runActiveNatTestJson(paramsJson) }
                    .getOrElse { """{"phase":"done","error":"unavailable"}""" }
            } else {
                val cb = ToolboxCallback { stateJson ->
                    if (stateJson.isNullOrBlank()) return@ToolboxCallback
                    val parsed = ToolboxModels.parseNatTestState(stateJson) ?: return@ToolboxCallback
                    runOnMainDispatcher {
                        if (isFinishing || isDestroyed) return@runOnMainDispatcher
                        applyNatState(parsed)
                    }
                }
                Libcore.startNatTest(paramsJson, cb)
            }
            val finalState = ToolboxModels.parseNatTestState(finalJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (finalState != null) {
                    applyNatState(finalState)
                }
                setRunningUi(false)
            }
        }
    }

    private fun stopTest() {
        Libcore.cancelNatTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveNatTest() }
        }
        setRunningUi(false)
    }

    private fun natVerdictColor(code: String): Int = when (code) {
        "open", "full-cone" -> Color.parseColor("#22A06B")
        "restricted", "cone" -> Color.parseColor("#5BAA3C")
        "port-restricted" -> Color.parseColor("#E59A1A")
        "symmetric", "blocked" -> Color.parseColor("#E5602B")
        else -> getColorAttr(com.google.android.material.R.attr.colorPrimary)
    }

    private fun applyNatState(state: NatTestStateModel) {
        lastState = state
        copyMenuItem?.isVisible = true
        binding.stunProgressBar.isIndeterminate = false
        binding.stunProgressBar.progress = (state.progress * 100).toInt().coerceIn(8, 100)
        binding.stunPhaseText.text = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_nat_phase_connecting)
            "binding" -> getString(R.string.toolbox_nat_phase_binding)
            "filtering" -> getString(R.string.toolbox_nat_phase_filtering)
            "mapping" -> getString(R.string.toolbox_nat_phase_mapping)
            else -> getString(R.string.toolbox_completed)
        }

        if (state.error.isNotBlank()) {
            val errRed = Color.parseColor("#D93025")
            binding.natVerdictPanel.isVisible = true
            binding.natTypeBadge.text = getString(R.string.error_title)
            binding.natTypeBadge.setTextColor(errRed)
            binding.natTypeBadge.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(errRed, 28),
                dp2px(10).toFloat(),
            )
            binding.natTypeHeadline.setText(R.string.error_title)
            binding.natTypeDesc.text = when (state.error) {
                "unsupported" -> getString(R.string.toolbox_nat_error_unsupported)
                "cancelled" -> getString(R.string.toolbox_cancelled)
                else -> getString(R.string.toolbox_nat_error_unavailable)
            }
            setRunningUi(false)
            return
        }

        if (state.externalIp.isNotBlank() || state.natType == "blocked" || state.phase == "done") {
            val accent = natVerdictColor(state.natType)
            binding.natVerdictPanel.isVisible = true
            binding.natTypeBadge.text = if (state.direct) "直连探测" else "代理 · ${state.outbound.ifBlank { "PROXY" }}"
            binding.natTypeBadge.setTextColor(accent)
            binding.natTypeBadge.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(accent, 28),
                dp2px(10).toFloat(),
            )
            binding.natTypeHeadline.text = ToolboxModels.natTypeLabel(state.natType)
            binding.natTypeHeadline.setTextColor(accent)
            binding.natTypeDesc.text = ToolboxModels.natTypeDescription(state.natType)

            populateDetailsGrid(state)
            populateUdpQuality(state)
        }
        if (state.phase == "done") {
            setRunningUi(false)
        }
    }

    private fun populateDetailsGrid(state: NatTestStateModel) {
        binding.natDetailsCard.isVisible = true
        binding.natDetailsGrid.removeAllViews()

        val ext = if (state.externalIp.isNotBlank()) "${state.externalIp}:${state.externalPort}" else "--"
        val loc = if (state.localIp.isNotBlank()) "${state.localIp}:${state.localPort}" else "--"
        val preserved = when (state.portPreserved) {
            1 -> "是 (端口保留)"
            0 -> "否 (端口已映射)"
            else -> "--"
        }
        val rows = listOf(
            "映射行为" to ToolboxModels.natBehaviorLabel(state.mapping),
            "过滤行为" to ToolboxModels.natBehaviorLabel(state.filtering),
            "公网映射" to ext,
            "本地地址" to loc,
            "端口保留" to preserved,
            "STUN 协议" to if (state.rfc5780) "支持 RFC 5780 (${state.server})" else "仅基础绑定 (${state.server})",
        )

        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val tileFill = ColorUtils.setAlphaComponent(textPrimary, 10)
        val radius = dp2px(12).toFloat()

        for (i in rows.indices step 2) {
            val pairRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (i + 2 < rows.size) bottomMargin = dp2px(8) }
            }
            for (offset in 0..1) {
                val (label, value) = rows[i + offset]
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = ToolboxUiHelper.makePillDrawable(tileFill, radius)
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (offset == 0) marginEnd = dp2px(8)
                    }
                }
                cell.addView(
                    TextView(this).apply {
                        text = label
                        textSize = 11.5f
                        setTextColor(textSec)
                    },
                )
                cell.addView(
                    TextView(this).apply {
                        text = value
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(textPrimary)
                        setPadding(0, dp2px(3), 0, 0)
                    },
                )
                pairRow.addView(cell)
            }
            binding.natDetailsGrid.addView(pairRow)
        }
    }

    private fun populateUdpQuality(state: NatTestStateModel) {
        if (state.latency < 0) {
            binding.natQualityCard.isVisible = false
            return
        }
        binding.natQualityCard.isVisible = true
        binding.udpLatencyValue.text = "${"%.1f".format(state.latency)} ms"
        binding.udpJitterValue.text = "${"%.1f".format(state.jitter)} ms"
        val lossPct = if (state.packetLoss >= 0) state.packetLoss * 100.0 else 0.0
        binding.udpLossValue.text = "${"%.1f".format(lossPct)}%"
        binding.udpLossValue.setTextColor(
            when {
                lossPct == 0.0 -> Color.parseColor("#22A06B")
                lossPct < 10.0 -> Color.parseColor("#E59A1A")
                else -> Color.parseColor("#D93025")
            },
        )
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onServiceConnected(service: ISagerNetService) {}

    override fun onDestroy() {
        Libcore.cancelNatTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveNatTest() }
        }
        connection.disconnect(this)
        super.onDestroy()
    }
}
