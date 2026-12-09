package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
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
import io.nekohasekai.sagernet.databinding.LayoutStunBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.NatTestStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class StunActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutStunBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var running = false
    private var lastState: NatTestStateModel? = null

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

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainLayout) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        for (i in 0 until binding.stunServerPresets.childCount) {
            val chip = binding.stunServerPresets.getChildAt(i) as? Chip ?: continue
            chip.setOnClickListener {
                binding.natStunServer.setText(chip.text)
            }
        }

        binding.stunTest.setOnClickListener {
            if (running) {
                stopTest()
            } else {
                doTest()
            }
        }

        binding.stunCopyBtn.setOnClickListener {
            val state = lastState ?: return@setOnClickListener
            val report = ToolboxModels.formatNatTestReport(state)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("NatTest", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }

        connection.connect(this, this)
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        binding.stunTest.setText(if (isRunning) R.string.stop else R.string.start)
        binding.waitLayout.isVisible = isRunning
        binding.stunCopyBtn.isEnabled = (lastState != null)
    }

    fun doTest() {
        val server = binding.natStunServer.text?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "stun.cloudflare.com:3478"
        val wantDirect = (binding.natModeGroup.checkedChipId == R.id.chipNatDirect)
        val svc = connection.service
        val useProxyInBg = !wantDirect && DataStore.serviceState.connected && svc != null

        lastState = null
        binding.natResultCard.isVisible = false
        binding.stunProgressBar.progress = 5
        binding.stunProgressBar.isIndeterminate = useProxyInBg
        binding.stunPhaseText.setText(R.string.toolbox_nat_phase_connecting)
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("server", server)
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

    private fun applyNatState(state: NatTestStateModel) {
        lastState = state
        binding.stunCopyBtn.isEnabled = true
        binding.stunProgressBar.isIndeterminate = false
        binding.stunProgressBar.progress = (state.progress * 100).toInt().coerceIn(5, 100)
        binding.stunPhaseText.text = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_nat_phase_connecting)
            "binding" -> getString(R.string.toolbox_nat_phase_binding)
            "filtering" -> getString(R.string.toolbox_nat_phase_filtering)
            "mapping" -> getString(R.string.toolbox_nat_phase_mapping)
            else -> getString(R.string.toolbox_completed)
        }

        if (state.error.isNotBlank()) {
            binding.natResultCard.isVisible = true
            binding.natTypeBadge.setText(R.string.error_title)
            binding.natTypeDesc.text = when (state.error) {
                "unsupported" -> getString(R.string.toolbox_nat_error_unsupported)
                "cancelled" -> getString(R.string.toolbox_cancelled)
                else -> getString(R.string.toolbox_nat_error_unavailable)
            }
            binding.natResult.text = ""
            setRunningUi(false)
            return
        }

        if (state.externalIp.isNotBlank() || state.natType == "blocked" || state.phase == "done") {
            binding.natResultCard.isVisible = true
            binding.natTypeBadge.text = ToolboxModels.natTypeLabel(state.natType)
            binding.natTypeDesc.text = ToolboxModels.natTypeDescription(state.natType)
            binding.natResult.text = ToolboxModels.formatNatTestReport(state)
        }
        if (state.phase == "done") {
            setRunningUi(false)
        }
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
