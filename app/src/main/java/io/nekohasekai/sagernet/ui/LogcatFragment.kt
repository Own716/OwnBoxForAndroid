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
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutLogcatBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.ListListener
import libcore.Libcore
import moe.matsuri.nb4a.utils.SendLog

class LogcatFragment : ToolbarFragment(R.layout.layout_logcat),
    Toolbar.OnMenuItemClickListener {

    lateinit var binding: LayoutLogcatBinding

    @SuppressLint("RestrictedApi", "WrongConstant")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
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

    private fun getColorForLine(line: String): ForegroundColorSpan {
        var color = ForegroundColorSpan(Color.GRAY)
        when {
            line.contains("INFO[") || line.contains(" [Info]") -> {
                color = ForegroundColorSpan((0xFF86C166).toInt())
            }

            line.contains("ERROR[") || line.contains(" [Error]") -> {
                color = ForegroundColorSpan(Color.RED)
            }

            line.contains("WARN[") || line.contains(" [Warning]") -> {
                color = ForegroundColorSpan(Color.RED)
            }
        }
        return color
    }

    private fun reloadSession() {
        val levels = resources.getStringArray(R.array.ui_log_levels)
        toolbar.subtitle = levels.getOrNull(io.nekohasekai.sagernet.database.DataStore.logLevel)
        val content = String(SendLog.getNekoLog(50 * 1024))
        val span = SpannableString(content.ifBlank { getString(R.string.ui_no_logs) })
        var offset = 0
        for (line in span.lines()) {
            val color = getColorForLine(line)
            span.setSpan(
                color, offset, offset + line.length, SPAN_EXCLUSIVE_EXCLUSIVE
            )
            offset += line.length + 1
        }
        binding.textview.text = span
        binding.textview.clearFocus()
        // 等 textview 完成最终 layout 再滚动到底部
        binding.textview.doOnLayout {
            binding.scroolview.scrollTo(0, binding.textview.height)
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
                val context = requireContext()
                item.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        SendLog.sendLog(context, "OWN")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                        snackbar(getString(R.string.diagnostics_log_export_failed)).show()
                    } finally {
                        item.isEnabled = true
                    }
                }
            }

            R.id.action_refresh -> {
                reloadSession()
            }
        }
        return true
    }

}