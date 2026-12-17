package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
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
        setupRouteToggles()
        setupServerPicker()
        refreshRouteStatusCard()
        setRunningUi(false)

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
        binding.natEmptyIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))
        updateStepPills("")
    }

    private fun setupRouteToggles() {
        val toggle = {
            if (!running) {
                wantDirect = !wantDirect
                refreshRouteStatusCard()
            }
        }
        binding.natNodeRow.setOnClickListener { toggle() }
        binding.natRuleRow.setOnClickListener { toggle() }
    }

    private fun updateStepPills(phase: String) {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val doneGreen = Color.parseColor("#22A06B")
        val order = listOf("binding", "filtering", "mapping")
        val curIdx = when (phase) {
            "binding" -> 0
            "filtering" -> 1
            "mapping" -> 2
            "done" -> 3
            else -> -1
        }
        val views = listOf(binding.natStepBinding, binding.natStepFiltering, binding.natStepMapping)
        val radius = dp2px(12).toFloat()
        views.forEachIndexed { idx, tv ->
            when {
                idx < curIdx -> {
                    tv.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(doneGreen, 24), radius)
                    tv.setTextColor(doneGreen)
                    tv.setTypeface(null, Typeface.BOLD)
                }
                idx == curIdx -> {
                    tv.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), radius)
                    tv.setTextColor(primary)
                    tv.setTypeface(null, Typeface.BOLD)
                }
                else -> {
                    tv.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(textPrimary, 10), radius)
                    tv.setTextColor(textSecondary)
                    tv.setTypeface(null, Typeface.NORMAL)
                }
            }
        }
        order.size // keep reference clean
    }

    private fun refreshRouteStatusCard() {
        val svc = connection.service
        val connected = ToolboxUiHelper.isServiceConnected(svc)
        val profileName = runCatching {
            ProfileManager.getProfile(DataStore.selectedProxy)?.displayName()
        }.getOrNull().orEmpty()
        if (wantDirect || !connected) {
            binding.natOutboundValue.text = getString(R.string.direct)
            binding.natRouteValue.text = if (wantDirect) {
                getString(R.string.toolbox_nat_route_direct)
            } else {
                getString(R.string.toolbox_nat_route_disconnected)
            }
        } else {
            binding.natOutboundValue.text = profileName.ifBlank { getString(R.string.proxy) }
            binding.natRouteValue.text = getString(R.string.toolbox_nat_route_follow)
        }
    }

    private fun setupServerPicker() {
        binding.natSelectedServerText.text = selectedServer
        binding.stunServerCard.setOnClickListener {
            if (!running) showServerBottomSheet()
        }
    }

    private fun showServerBottomSheet() {
        val sheet = BottomSheetDialog(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColor(R.color.md3_surface)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.md3_background))
            setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(20))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.nat_stun_server_hint)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding(dp2px(4), dp2px(4), dp2px(4), dp2px(12))
        })

        val scroll = androidx.core.widget.NestedScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        presetServers.forEach { srv ->
            val selected = srv.equals(selectedServer, ignoreCase = true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(
                    if (selected) ColorUtils.setAlphaComponent(primary, 24) else surface,
                    dp2px(14).toFloat(),
                )
                setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp2px(6) }
                setOnClickListener {
                    selectedServer = srv
                    binding.natSelectedServerText.text = srv
                    sheet.dismiss()
                }
            }
            row.addView(TextView(this).apply {
                text = srv
                textSize = 14f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) primary else textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (selected) {
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_baseline_check_24)
                    imageTintList = ColorStateList.valueOf(primary)
                    layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
                })
            }
            listCol.addView(row)
        }
        scroll.addView(listCol)
        root.addView(scroll)

        // Inline custom server row
        val customCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
            setPadding(dp2px(12), dp2px(6), dp2px(8), dp2px(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp2px(10) }
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.toolbox_custom_server_option) + " (host:port)"
            setText(if (presetServers.contains(selectedServer)) "" else selectedServer)
            background = null
            textSize = 14f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val applyBtn = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.toolbox_nat_custom_apply)
            setPadding(dp2px(14), 0, dp2px(14), 0)
            minimumHeight = dp2px(36)
            setOnClickListener {
                val v = input.text?.toString()?.trim().orEmpty()
                if (v.isNotEmpty()) {
                    selectedServer = v
                    binding.natSelectedServerText.text = v
                    sheet.dismiss()
                }
            }
        }
        customCard.addView(input)
        customCard.addView(applyBtn)
        root.addView(customCard)

        sheet.setContentView(root)
        sheet.show()
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        ToolboxUiHelper.styleActionButton(
            binding.stunTest,
            isRunning = isRunning,
            idleBgColor = primary,
            idleText = getString(if (lastState != null) R.string.toolbox_retest else R.string.toolbox_nat_start_cta),
            stopText = getString(R.string.toolbox_nat_stop_cta),
        )
        binding.waitLayout.isVisible = isRunning
        copyMenuItem?.isVisible = (lastState != null)
    }

    fun doTest() {
        val svc = connection.service
        val useProxyInBg = !wantDirect && ToolboxUiHelper.isServiceConnected(svc)

        lastState = null
        binding.natEmptyState.isVisible = false
        binding.natVerdictPanel.isVisible = false
        binding.natBehaviorRow.isVisible = false
        binding.natDetailsCard.isVisible = false
        binding.natQualityCard.isVisible = false
        binding.stunProgressBar.progress = 8
        binding.stunProgressBar.isIndeterminate = useProxyInBg
        updateStepPills(if (useProxyInBg) "" else "binding")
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
        updateStepPills(state.phase)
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
            binding.natBehaviorRow.isVisible = false
            binding.natVerdictIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(errRed, 28))
            binding.natVerdictIconImg.imageTintList = ColorStateList.valueOf(errRed)
            binding.natTypeBadge.text = getString(R.string.error_title)
            binding.natTypeBadge.setTextColor(errRed)
            binding.natTypeBadge.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(errRed, 28),
                dp2px(10).toFloat(),
            )
            binding.natTypeHeadline.setText(R.string.error_title)
            binding.natTypeHeadline.setTextColor(errRed)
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
            binding.natVerdictIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(accent, 28))
            binding.natVerdictIconImg.imageTintList = ColorStateList.valueOf(accent)
            binding.natTypeBadge.text = if (state.direct) getString(R.string.msg_direct_probe) else getString(R.string.msg_proxy_label, state.outbound.ifBlank { "PROXY" })
            binding.natTypeBadge.setTextColor(accent)
            binding.natTypeBadge.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(accent, 28),
                dp2px(10).toFloat(),
            )
            binding.natTypeHeadline.text = natTypeLabel(state.natType)
            binding.natTypeHeadline.setTextColor(accent)
            binding.natTypeDesc.text = natTypeDescription(state.natType)

            binding.natBehaviorRow.isVisible = true
            binding.natMappingValue.text = natBehaviorLabel(state.mapping)
            binding.natFilteringValue.text = natBehaviorLabel(state.filtering)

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
            1 -> getString(R.string.msg_port_kept)
            0 -> getString(R.string.msg_port_mapped)
            else -> "--"
        }
        val rows = listOf(
            getString(R.string.msg_public_map) to ext,
            getString(R.string.msg_local_addr) to loc,
            getString(R.string.msg_port_preserve) to preserved,
            getString(R.string.msg_stun_protocol) to if (state.rfc5780) "RFC 5780 (${state.server})" else getString(R.string.msg_basic_binding, state.server),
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
        val green = Color.parseColor("#22A06B")
        val amber = Color.parseColor("#E59A1A")
        val red = Color.parseColor("#D93025")

        val latColor = when {
            state.latency <= 80.0 -> green
            state.latency <= 180.0 -> amber
            else -> red
        }
        val jitColor = when {
            state.jitter <= 15.0 -> green
            state.jitter <= 40.0 -> amber
            else -> red
        }
        val lossPct = if (state.packetLoss >= 0) state.packetLoss * 100.0 else 0.0
        val lossColor = when {
            lossPct == 0.0 -> green
            lossPct < 10.0 -> amber
            else -> red
        }

        binding.ringUdpLatency.setMetric(
            "${state.latency.toInt()}ms",
            getString(R.string.toolbox_nat_udp_latency),
            (state.latency / 250.0).toFloat().coerceIn(0.08f, 1f),
            latColor,
        )
        binding.ringUdpJitter.setMetric(
            "${"%.1f".format(state.jitter)}ms",
            getString(R.string.toolbox_metric_jitter),
            (state.jitter / 50.0).toFloat().coerceIn(0.08f, 1f),
            jitColor,
        )
        binding.ringUdpLoss.setMetric(
            "${"%.1f".format(lossPct)}%",
            getString(R.string.toolbox_metric_loss),
            (lossPct / 100.0).toFloat().coerceAtLeast(if (lossPct == 0.0) 1f else 0.08f),
            lossColor,
        )
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        refreshRouteStatusCard()
    }

    override fun onServiceConnected(service: ISagerNetService) {
        refreshRouteStatusCard()
    }

    override fun onDestroy() {
        Libcore.cancelNatTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveNatTest() }
        }
        connection.disconnect(this)
        super.onDestroy()
    }

    private fun natTypeLabel(code: String): String = when (code) {
        "open" -> getString(R.string.msg_nat_open)
        "full-cone" -> getString(R.string.msg_nat_full)
        "restricted" -> getString(R.string.msg_nat_restrict)
        "port-restricted" -> getString(R.string.msg_nat_port)
        "symmetric" -> getString(R.string.msg_nat_symmetric)
        "cone" -> getString(R.string.msg_nat_cone)
        "blocked" -> getString(R.string.msg_nat_blocked)
        else -> getString(R.string.msg_nat_unknown)
    }

    private fun natTypeDescription(code: String): String = when (code) {
        "open" -> getString(R.string.msg_nat_open_desc)
        "full-cone" -> getString(R.string.msg_nat_full_desc)
        "restricted" -> getString(R.string.msg_nat_restrict_desc)
        "port-restricted" -> getString(R.string.msg_nat_port_desc)
        "symmetric" -> getString(R.string.msg_nat_symmetric_desc)
        "cone" -> getString(R.string.msg_nat_cone_desc)
        "blocked" -> getString(R.string.msg_nat_blocked_desc)
        else -> getString(R.string.msg_nat_unknown_desc)
    }

    private fun natBehaviorLabel(code: String): String = when (code) {
        "independent" -> getString(R.string.msg_nat_independent)
        "address" -> getString(R.string.msg_nat_address)
        "address-port" -> getString(R.string.msg_nat_port_address)
        "dependent" -> getString(R.string.msg_nat_dependent)
        else -> getString(R.string.msg_nat_unmeasured)
    }
}
