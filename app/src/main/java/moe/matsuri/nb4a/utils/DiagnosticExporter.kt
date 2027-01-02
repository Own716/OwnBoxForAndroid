// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package moe.matsuri.nb4a.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.RuntimeConfigSnapshotStore
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ExportedRuntimeConfig(
    val file: File,
    val source: String,
    val usedEffectiveCore: Boolean,
    val sizeBytes: Long,
    val capturedAtMs: Long,
    val serviceMode: String,
    val profileType: String,
    val hasAmneziaWG: Boolean,
    val externalSummary: String,
    val startupError: String,
    val stats: RedactionStats,
)

class NoProfileForConfigExportException : IllegalStateException("No profile available")

object DiagnosticExporter {

    const val SOURCE_ACTIVE_RUNNING = "active_running"
    const val SOURCE_LAST_FAILED = "last_failed"
    const val SOURCE_LAST_STOPPED = "last_stopped"
    const val SOURCE_PREVIEW_NOT_RUNNING = "preview_not_running"

    private const val EXPORT_DIR_NAME = "export"
    private const val MAX_PREVIEW_CHARS = 64 * 1024

    private fun exportDirectory(): File =
        File(SagerNet.application.cacheDir, EXPORT_DIR_NAME).apply { mkdirs() }

    private fun timestamp(): String {
        val df = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        df.timeZone = TimeZone.getDefault()
        return df.format(Date())
    }

    private fun formatUtc(ms: Long): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US)
        df.timeZone = TimeZone.getTimeZone("UTC")
        return df.format(Date(ms))
    }

    suspend fun prepareRedactedRuntimeConfig(service: ISagerNetService?): ExportedRuntimeConfig =
        withContext(Dispatchers.IO) {
            if (service != null) {
                val rawMeta = runCatching { service.exportRedactedRuntimeConfigFile() }
                    .onFailure { Logs.w("exportRedactedRuntimeConfigFile IPC failed", it) }
                    .getOrNull()
                if (!rawMeta.isNullOrBlank()) {
                    parseServiceExportResult(rawMeta)?.let { return@withContext it }
                }
            }
            buildFallbackPreviewConfig()
        }

    private fun parseServiceExportResult(rawMeta: String): ExportedRuntimeConfig? {
        return runCatching {
            val obj = JSONObject(rawMeta)
            if (!obj.optBoolean("ok", false)) return null
            val path = obj.optString("path").takeIf { it.isNotBlank() } ?: return null
            val file = File(path)
            if (!file.isFile) return null
            val statsObj = obj.optJSONObject("stats")
            val stats = RedactionStats(
                redactedCredentials = statsObj?.optInt("redactedCredentials", 0) ?: 0,
                redactedServers = statsObj?.optInt("redactedServers", 0) ?: 0,
                redactedPathsAndUrls = statsObj?.optInt("redactedPathsAndUrls", 0) ?: 0,
                redactedTags = statsObj?.optInt("redactedTags", 0) ?: 0,
                outboundCount = statsObj?.optInt("outboundCount", 0) ?: 0,
                endpointCount = statsObj?.optInt("endpointCount", 0) ?: 0,
                dnsServerCount = statsObj?.optInt("dnsServerCount", 0) ?: 0,
                routeRuleCount = statsObj?.optInt("routeRuleCount", 0) ?: 0,
                ruleSetCount = statsObj?.optInt("ruleSetCount", 0) ?: 0,
            )
            ExportedRuntimeConfig(
                file = file,
                source = obj.optString("source", SOURCE_LAST_STOPPED),
                usedEffectiveCore = obj.optBoolean("usedEffectiveCore", false),
                sizeBytes = obj.optLong("sizeBytes", file.length()),
                capturedAtMs = obj.optLong("capturedAtMs", System.currentTimeMillis()),
                serviceMode = obj.optString("serviceMode", DataStore.serviceMode),
                profileType = obj.optString("profileType", "Unknown"),
                hasAmneziaWG = obj.optBoolean("hasAmneziaWG", false),
                externalSummary = obj.optString("externalSummary", ""),
                startupError = obj.optString("startupError", ""),
                stats = stats,
            )
        }.getOrNull()
    }

    private fun buildFallbackPreviewConfig(): ExportedRuntimeConfig {
        val selectedId = DataStore.selectedProxy
        val profile = (if (selectedId > 0L) SagerDatabase.proxyDao.getById(selectedId) else null)
            ?: SagerDatabase.proxyDao.getAll().firstOrNull()
            ?: throw NoProfileForConfigExportException()
        val built = buildConfig(profile, forTest = false, forExport = false)
        val redacted = RuntimeConfigRedactor.redact(built.config)
        val exportDir = exportDirectory()
        val file = File(exportDir, "ownbox_runtime_config_${timestamp()}.json")
        file.writeText(redacted.json, Charsets.UTF_8)
        RuntimeConfigSnapshotStore.pruneExportDir(exportDir)
        return ExportedRuntimeConfig(
            file = file,
            source = SOURCE_PREVIEW_NOT_RUNNING,
            usedEffectiveCore = false,
            sizeBytes = file.length(),
            capturedAtMs = System.currentTimeMillis(),
            serviceMode = DataStore.serviceMode,
            profileType = runCatching { profile.displayType() }.getOrDefault("Unknown"),
            hasAmneziaWG = built.externalIndex.any { it.amneziaWG.isNotEmpty() },
            externalSummary = RuntimeConfigSnapshotStore.buildExternalSummary(built, emptyMap()),
            startupError = "",
            stats = redacted.stats,
        )
    }

    fun readPreviewText(file: File, maxChars: Int = MAX_PREVIEW_CHARS): Pair<String, Boolean> {
        file.reader(Charsets.UTF_8).buffered().use { reader ->
            val buf = CharArray(maxChars + 1)
            var total = 0
            while (total < buf.size) {
                val n = reader.read(buf, total, buf.size - total)
                if (n < 0) break
                total += n
            }
            return if (total > maxChars) {
                String(buf, 0, maxChars) to true
            } else {
                String(buf, 0, total) to false
            }
        }
    }

    fun sourceLabel(context: Context, source: String): String {
        return when (source) {
            SOURCE_ACTIVE_RUNNING -> context.getString(R.string.runtime_config_source_active)
            SOURCE_LAST_FAILED -> context.getString(R.string.runtime_config_source_failed)
            SOURCE_LAST_STOPPED -> context.getString(R.string.runtime_config_source_stopped)
            else -> context.getString(R.string.runtime_config_source_preview)
        }
    }

    fun buildSummaryText(context: Context, exported: ExportedRuntimeConfig?): String {
        val sb = StringBuilder()
        sb.appendLine("OwnBox Diagnostic Summary")
        sb.appendLine("App Version: ${SagerNet.appVersionNameForDisplay} (${BuildConfig.VERSION_CODE})")
        sb.appendLine("Generated At: ${formatUtc(System.currentTimeMillis())}")
        sb.appendLine()
        if (exported == null) {
            sb.appendLine("Runtime Config: unavailable (no profile found)")
            return sb.toString()
        }
        sb.appendLine("Config Source: ${exported.source} (${sourceLabel(context, exported.source)})")
        sb.appendLine("Post-Core Effective Config: ${if (exported.usedEffectiveCore) "yes" else "no"}")
        sb.appendLine("Captured At: ${formatUtc(exported.capturedAtMs)}")
        sb.appendLine("Service Mode: ${exported.serviceMode}")
        sb.appendLine("Profile Type: ${exported.profileType}")
        sb.appendLine("Config Size Bytes: ${exported.sizeBytes}")
        if (exported.hasAmneziaWG || exported.externalSummary.isNotBlank()) {
            sb.appendLine("External Components: ${exported.externalSummary.ifBlank { "amneziawg" }} (secrets omitted)")
        }
        if (exported.startupError.isNotBlank()) {
            sb.appendLine("Last Startup Error (redacted): ${exported.startupError}")
        }
        sb.appendLine()
        sb.appendLine("Redaction Counts:")
        sb.appendLine("  Credentials/Secrets: ${exported.stats.redactedCredentials}")
        sb.appendLine("  Server/Host Addresses: ${exported.stats.redactedServers}")
        sb.appendLine("  Paths/URLs: ${exported.stats.redactedPathsAndUrls}")
        sb.appendLine("  Custom Tags: ${exported.stats.redactedTags}")
        sb.appendLine()
        sb.appendLine("Structure Counts:")
        sb.appendLine("  Outbounds: ${exported.stats.outboundCount}")
        sb.appendLine("  Endpoints: ${exported.stats.endpointCount}")
        sb.appendLine("  DNS Servers: ${exported.stats.dnsServerCount}")
        sb.appendLine("  Route Rules: ${exported.stats.routeRuleCount}")
        sb.appendLine("  Rule-Sets: ${exported.stats.ruleSetCount}")
        return sb.toString()
    }

    suspend fun exportDiagnosticBundleZip(
        context: Context,
        service: ISagerNetService?,
        titlePrefix: String = "OWN_Diagnostic",
    ): File {
        val appContext = context.applicationContext
        val exported = try {
            prepareRedactedRuntimeConfig(service)
        } catch (_: NoProfileForConfigExportException) {
            null
        }
        return runInterruptible(Dispatchers.IO) {
            val summaryText = buildSummaryText(appContext, exported)
            val logText = SendLog.buildRedactedLogText()
            val exportDir = exportDirectory()
            val zipFile = File(exportDir, "${SendLog.sanitizeFilenamePrefix(titlePrefix)}_${timestamp()}.zip")
            ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("diagnostic_summary.txt"))
                zip.write(summaryText.toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                if (exported != null && exported.file.isFile) {
                    zip.putNextEntry(ZipEntry("runtime_config_redacted.json"))
                    exported.file.inputStream().buffered().use { input ->
                        input.copyTo(zip)
                    }
                    zip.closeEntry()
                }

                zip.putNextEntry(ZipEntry("ownbox.log"))
                zip.write(logText.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            RuntimeConfigSnapshotStore.pruneExportDir(exportDir)
            zipFile
        }
    }

    fun shareFile(context: Context, file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(
            context,
            BuildConfig.APPLICATION_ID + ".cache",
            file,
        )
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType(mimeType)
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_STREAM, uri),
                context.getString(R.string.abc_shareactionprovider_share_with),
            )
        )
    }
}
