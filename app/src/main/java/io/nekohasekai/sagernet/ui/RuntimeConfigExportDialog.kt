// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.utils.DiagnosticExporter
import moe.matsuri.nb4a.utils.ExportedRuntimeConfig
import moe.matsuri.nb4a.utils.NoProfileForConfigExportException
import moe.matsuri.nb4a.utils.SendLog
import java.io.File

object RuntimeConfigExportDialog {

    private const val MAX_CLIPBOARD_BYTES = 512L * 1024L

    fun showExportOptionsDialog(
        fragment: Fragment,
        logTitlePrefix: String = "OWN",
        onSaveConfigToFile: ((ExportedRuntimeConfig) -> Unit)? = null,
    ) {
        if (!fragment.isAdded || fragment.view == null) return
        val context = fragment.requireContext()
        val options = arrayOf(
            context.getString(R.string.runtime_config_export_option_logs),
            context.getString(R.string.runtime_config_export_option_config),
            context.getString(R.string.runtime_config_export_option_bundle),
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.runtime_config_export_menu_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportLogsOnly(fragment, logTitlePrefix)
                    1 -> showRuntimeConfigPreviewDialog(fragment, onSaveConfigToFile)
                    2 -> exportBundleZip(fragment, logTitlePrefix)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun exportLogsOnly(fragment: Fragment, logTitlePrefix: String) {
        val rootView = fragment.view ?: return
        val context = fragment.requireContext()
        val progress = Snackbar.make(rootView, R.string.diagnostics_log_exporting, Snackbar.LENGTH_INDEFINITE)
        val job = fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                SendLog.sendLog(context, logTitlePrefix)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                if (fragment.isAdded && fragment.view != null) {
                    Snackbar.make(fragment.requireView(), R.string.diagnostics_log_export_failed, Snackbar.LENGTH_LONG).show()
                }
            } finally {
                progress.dismiss()
            }
        }
        progress.setAction(android.R.string.cancel) { job.cancel() }.show()
    }

    fun exportBundleZip(fragment: Fragment, titlePrefix: String = "OWN_Diagnostic") {
        val rootView = fragment.view ?: return
        val context = fragment.requireContext()
        val service = (fragment.activity as? MainActivity)?.connection?.service
        val progress = Snackbar.make(rootView, R.string.runtime_config_bundle_exporting, Snackbar.LENGTH_INDEFINITE)
        val job = fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val zipFile = DiagnosticExporter.exportDiagnosticBundleZip(context, service, titlePrefix)
                if (!fragment.isAdded || fragment.view == null) return@launch
                DiagnosticExporter.shareFile(fragment.requireContext(), zipFile, "application/zip")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                if (fragment.isAdded && fragment.view != null) {
                    Snackbar.make(fragment.requireView(), R.string.runtime_config_export_failed, Snackbar.LENGTH_LONG).show()
                }
            } finally {
                progress.dismiss()
            }
        }
        progress.setAction(android.R.string.cancel) { job.cancel() }.show()
    }

    fun showRuntimeConfigPreviewDialog(
        fragment: Fragment,
        onSaveConfigToFile: ((ExportedRuntimeConfig) -> Unit)? = null,
    ) {
        if (!fragment.isAdded || fragment.view == null) return
        val context = fragment.requireContext()
        val service = (fragment.activity as? MainActivity)?.connection?.service

        val loadingContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp2px(24), dp2px(20), dp2px(24), dp2px(20))
            addView(ProgressBar(context))
            addView(
                TextView(context).apply {
                    text = context.getString(R.string.runtime_config_preparing)
                    setPaddingRelative(dp2px(16), 0, 0, 0)
                }
            )
        }
        val loadingDialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.runtime_config_export_title)
            .setView(loadingContainer)
            .setCancelable(false)
            .show()

        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val result = try {
                val exported = DiagnosticExporter.prepareRedactedRuntimeConfig(service)
                val (previewText, truncated) = withContext(Dispatchers.IO) {
                    DiagnosticExporter.readPreviewText(exported.file)
                }
                Triple(exported, previewText, truncated)
            } catch (e: CancellationException) {
                runCatching { loadingDialog.dismiss() }
                throw e
            } catch (_: NoProfileForConfigExportException) {
                runCatching { loadingDialog.dismiss() }
                if (fragment.isAdded && fragment.view != null) {
                    Snackbar.make(fragment.requireView(), R.string.runtime_config_no_profile, Snackbar.LENGTH_LONG).show()
                }
                return@launch
            } catch (e: Exception) {
                Logs.w("Failed to prepare redacted runtime config", e)
                runCatching { loadingDialog.dismiss() }
                if (fragment.isAdded && fragment.view != null) {
                    Snackbar.make(fragment.requireView(), R.string.runtime_config_export_failed, Snackbar.LENGTH_LONG).show()
                }
                return@launch
            }

            runCatching { loadingDialog.dismiss() }
            if (!fragment.isAdded || fragment.view == null) return@launch

            val (exported, previewText, truncated) = result
            val dlgCtx = fragment.requireContext()
            val textPrimary = dlgCtx.getColorAttr(android.R.attr.textColorPrimary)
            val textSecondary = dlgCtx.getColorAttr(android.R.attr.textColorSecondary)

            val content = LinearLayout(dlgCtx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp2px(20), dp2px(8), dp2px(20), dp2px(4))
            }

            val sourceText = buildString {
                append(DiagnosticExporter.sourceLabel(dlgCtx, exported.source))
                append(" · ")
                append(
                    dlgCtx.getString(
                        if (exported.usedEffectiveCore) R.string.runtime_config_effective_yes
                        else R.string.runtime_config_effective_no
                    )
                )
            }
            content.addView(TextView(dlgCtx).apply {
                text = sourceText
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
            })

            val statsText = dlgCtx.getString(
                R.string.runtime_config_summary_line,
                exported.stats.redactedCredentials,
                exported.stats.redactedServers,
                exported.stats.outboundCount,
                exported.stats.dnsServerCount,
                exported.stats.routeRuleCount,
                Formatter.formatShortFileSize(dlgCtx, exported.sizeBytes),
            )
            content.addView(TextView(dlgCtx).apply {
                text = statsText
                setTextColor(textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp2px(4), 0, 0)
            })

            if (exported.hasAmneziaWG || exported.externalSummary.isNotBlank()) {
                content.addView(TextView(dlgCtx).apply {
                    text = dlgCtx.getString(
                        R.string.runtime_config_external_note,
                        exported.externalSummary.ifBlank { "amneziawg" }
                    )
                    setTextColor(textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp2px(4), 0, 0)
                })
            }

            if (exported.startupError.isNotBlank()) {
                content.addView(TextView(dlgCtx).apply {
                    text = dlgCtx.getString(R.string.runtime_config_error_line, exported.startupError)
                    setTextColor(dlgCtx.getColorAttr(com.google.android.material.R.attr.colorError))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, dp2px(4), 0, 0)
                    setTextIsSelectable(true)
                })
            }

            if (truncated) {
                content.addView(TextView(dlgCtx).apply {
                    text = dlgCtx.getString(R.string.runtime_config_preview_truncated)
                    setTextColor(textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(0, dp2px(4), 0, 0)
                })
            }

            val quickActions = LinearLayout(dlgCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp2px(6), 0, dp2px(6))
            }
            quickActions.addView(
                MaterialButton(dlgCtx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    text = dlgCtx.getString(R.string.action_copy)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setOnClickListener {
                        copyConfigToClipboard(fragment, exported)
                    }
                }
            )
            quickActions.addView(
                MaterialButton(dlgCtx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    text = dlgCtx.getString(R.string.runtime_config_bundle_short)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setOnClickListener {
                        exportBundleZip(fragment)
                    }
                }
            )
            content.addView(quickActions)

            val codeView = TextView(dlgCtx).apply {
                text = previewText
                typeface = Typeface.MONOSPACE
                setTextColor(textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextIsSelectable(true)
                setPadding(dp2px(8), dp2px(8), dp2px(8), dp2px(8))
            }
            val horizontalScroll = HorizontalScrollView(dlgCtx).apply {
                addView(codeView)
            }
            val verticalScroll = ScrollView(dlgCtx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp2px(320),
                )
                addView(horizontalScroll)
            }
            content.addView(verticalScroll)

            val builder = MaterialAlertDialogBuilder(dlgCtx)
                .setTitle(R.string.runtime_config_export_title)
                .setView(content)
                .setNegativeButton(R.string.close, null)
                .setPositiveButton(R.string.runtime_config_share) { _, _ ->
                    runCatching {
                        DiagnosticExporter.shareFile(dlgCtx, exported.file, "application/json")
                    }.onFailure {
                        Logs.w(it)
                        Toast.makeText(dlgCtx, R.string.runtime_config_export_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            if (onSaveConfigToFile != null) {
                builder.setNeutralButton(R.string.runtime_config_save) { _, _ ->
                    onSaveConfigToFile(exported)
                }
            }
            builder.show()
        }
    }

    private fun copyConfigToClipboard(fragment: Fragment, exported: ExportedRuntimeConfig) {
        if (!fragment.isAdded || fragment.view == null) return
        val context = fragment.requireContext()
        if (exported.sizeBytes > MAX_CLIPBOARD_BYTES) {
            Toast.makeText(context, R.string.runtime_config_copy_too_large, Toast.LENGTH_LONG).show()
            return
        }
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val content = try {
                withContext(Dispatchers.IO) {
                    exported.file.readText(Charsets.UTF_8)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                Toast.makeText(context, R.string.runtime_config_export_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (!fragment.isAdded) return@launch
            val cm = ContextCompat.getSystemService(context, ClipboardManager::class.java)
            if (cm != null) {
                runCatching {
                    cm.setPrimaryClip(ClipData.newPlainText("ownbox_runtime_config_redacted.json", content))
                    Toast.makeText(context, R.string.runtime_config_copied, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, R.string.runtime_config_copy_too_large, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun writeExportedFileToUri(fragment: Fragment, sourcePath: String?, targetUri: Uri?) {
        if (sourcePath.isNullOrBlank() || targetUri == null || !fragment.isAdded) return
        val appContext = fragment.requireContext().applicationContext
        val sourceFile = File(sourcePath)
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    check(sourceFile.isFile) { "Missing exported config file" }
                    appContext.contentResolver.openOutputStream(targetUri)?.use { out ->
                        sourceFile.inputStream().buffered().use { input -> input.copyTo(out) }
                    } ?: error("Output stream unavailable")
                }.isSuccess
            }
            if (!fragment.isAdded || fragment.view == null) return@launch
            val msg = if (ok) R.string.runtime_config_saved else R.string.runtime_config_export_failed
            Snackbar.make(fragment.requireView(), msg, Snackbar.LENGTH_SHORT).show()
        }
    }
}
