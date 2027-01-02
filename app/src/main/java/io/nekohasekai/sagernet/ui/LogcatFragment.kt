package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutLogcatBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.ListListener
import libcore.Libcore
import moe.matsuri.nb4a.utils.SendLog

class LogcatFragment : ToolbarFragment(R.layout.layout_logcat),
    Toolbar.OnMenuItemClickListener {

    lateinit var binding: LayoutLogcatBinding
    private var reloadJob: Job? = null
    private var pendingSaveConfigPath: String? = null
    private val saveConfigLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val path = pendingSaveConfigPath
        pendingSaveConfigPath = null
        RuntimeConfigExportDialog.writeExportedFileToUri(this, path, uri)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("pendingSaveConfigPath", pendingSaveConfigPath)
    }

    @SuppressLint("RestrictedApi", "WrongConstant")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        pendingSaveConfigPath = savedInstanceState?.getString("pendingSaveConfigPath")
        toolbar.setTitle(R.string.menu_log)

        toolbar.inflateMenu(R.menu.logcat_menu)
        toolbar.setOnMenuItemClickListener(this)

        binding = LayoutLogcatBinding.bind(view)

        if (Build.VERSION.SDK_INT >= 23) {
            binding.textview.breakStrategy = 0 // simple
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.root, ListListener)

        reloadSession()
    }

    private fun reloadSession() {
        reloadJob?.cancel()
        val empty = getString(R.string.ui_no_logs)
        reloadJob = viewLifecycleOwner.lifecycleScope.launch {
            val (level, text) = withContext(Dispatchers.IO) {
                val content = String(SendLog.getNekoLog(50 * 1024)).ifBlank { empty }
                val span = SpannableString(content)
                var start = 0
                for (line in content.lineSequence()) {
                    ensureActive()
                    val color = when {
                        line.contains("INFO[") || line.contains(" [Info]") -> 0xFF86C166.toInt()
                        line.contains("ERROR[") || line.contains(" [Error]") -> Color.RED
                        line.contains("WARN[") || line.contains(" [Warning]") -> Color.RED
                        else -> Color.GRAY
                    }
                    val end = start + line.length
                    if (end > start) span.setSpan(ForegroundColorSpan(color), start, end, SPAN_EXCLUSIVE_EXCLUSIVE)
                    start = end + if (content.startsWith("\r\n", end)) 2 else 1
                }
                DataStore.logLevel to span
            }
            toolbar.subtitle = resources.getStringArray(R.array.ui_log_levels).getOrNull(level)
            binding.textview.text = text
            binding.textview.clearFocus()
            binding.textview.doOnLayout { binding.scroolview.scrollTo(0, it.height) }
        }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_clear_logcat -> {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.diagnostics_clear_logs_title)
                    .setMessage(R.string.diagnostics_clear_logs_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.clear) { _, _ ->
                        reloadJob?.cancel()
                        item.isEnabled = false
                        viewLifecycleOwner.lifecycleScope.launch {
                            try {
                                val cleared = withTimeoutOrNull(5000) {
                                    runInterruptible(Dispatchers.IO) {
                                        Libcore.nekoLogClear()
                                        val process = ProcessBuilder("/system/bin/logcat", "-c").start()
                                        try {
                                            process.waitFor() == 0
                                        } finally {
                                            process.destroy()
                                        }
                                    }
                                }
                                if (cleared != true) error("Could not clear Android logcat")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                snackbar(e.readableMessage).show()
                            } finally {
                                item.isEnabled = true
                            }
                            reloadSession()
                        }
                    }
                    .show()
            }

            R.id.action_send_logcat -> {
                RuntimeConfigExportDialog.showExportOptionsDialog(
                    fragment = this,
                    logTitlePrefix = "OWN",
                    onSaveConfigToFile = { exported ->
                        pendingSaveConfigPath = exported.file.absolutePath
                        saveConfigLauncher.launch("ownbox_runtime_config_redacted.json")
                    },
                )
            }

            R.id.action_refresh -> {
                reloadSession()
            }
        }
        return true
    }

}
