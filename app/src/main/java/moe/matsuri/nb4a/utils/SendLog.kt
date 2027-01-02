package moe.matsuri.nb4a.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.use
import io.nekohasekai.sagernet.utils.CrashHandler
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds

object SendLog {
    private const val MAX_NEKO_LOG_EXPORT_BYTES = 2L * 1024 * 1024
    private const val MAX_LOGCAT_EXPORT_BYTES = 4 * 1024 * 1024

    internal fun sanitizeFilenamePrefix(title: String): String {
        val replaced = if (title.isBlank() || title.contains("NB4A", ignoreCase = true)) {
            title.replace("NB4A", "OWN", ignoreCase = true).ifBlank { "OWN" }
        } else {
            title
        }
        val clean = replaced.replace(Regex("""[^A-Za-z0-9._-]"""), "_").trim('_', '.')
        return clean.ifBlank { "OWN" }.take(40)
    }

    private val pemPrivateKeyRegex = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"""
    )
    private val jsonSecretFieldRegex = Regex(
        """(?i)"(password|passwd|uuid|secret|token|private_key|public_key|peer_public_key|pre_shared_key|auth_str|auth|short_id|client_key)"\s*:\s*"[^"]*""""
    )
    private val sensitiveSettingLineRegex = Regex(
        """(?i)^(\s*(?:webdavServer|webdavUrl|webdavUsername|webdavPassword|webdavPath|mixedUsername|mixedPassword|clashApiSecret)\s*:\s*)(.+)$"""
    )
    private val dnsHostsSettingLineRegex = Regex("""(?i)^(\s*dnsHosts\s*:\s*)(.*)$""")
    private val settingEntryRegex = Regex("""^[A-Za-z][A-Za-z0-9_.-]*\s*:""")

    internal fun redactLogText(input: String): String {
        val preCleaned = input
            .replace(pemPrivateKeyRegex, "[REDACTED_PEM]")
            .replace(jsonSecretFieldRegex, "\"$1\":\"[REDACTED]\"")
            .replace(Regex("""(?i)(authorization\s*[:=]\s*basic\s+)\S+"""), "$1[REDACTED]")
            .replace(Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)\S+"""), "$1[REDACTED]")
            .replace(Regex("""(?i)\b(bearer)\s+[A-Za-z0-9\-._~+/]+=*"""), "$1 [REDACTED]")
            .replace(
                Regex("""(?i)\b(password|passwd|secret|token|api_key|apikey|clashApiSecret|webdavPassword|mixedPassword)\b\s*[:=]\s*("[^"]*"|'[^']*'|\S+)"""),
                "$1=[REDACTED]"
            )
            .replace(Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/\s:@]+):([^/\s@]+)@"""), "$1$2:[REDACTED]@")
            .replace(Regex("""AGE-SECRET-KEY-1[0-9A-Z]+"""), "[REDACTED_AGE_SECRET_KEY]")

        var inDnsHostsBlock = false
        val out = StringBuilder(preCleaned.length)
        val lines = preCleaned.lines()
        for ((index, line) in lines.withIndex()) {
            if (index > 0) out.append('\n')
            val dnsMatch = dnsHostsSettingLineRegex.matchEntire(line)
            if (dnsMatch != null) {
                val value = dnsMatch.groupValues[2]
                out.append(dnsMatch.groupValues[1])
                if (value.isNotBlank()) out.append("[REDACTED]")
                inDnsHostsBlock = true
                continue
            }
            if (inDnsHostsBlock) {
                if (line.isBlank() || settingEntryRegex.containsMatchIn(line) || line == "Logcat:") {
                    inDnsHostsBlock = false
                } else {
                    out.append("[REDACTED]")
                    continue
                }
            }
            val settingMatch = sensitiveSettingLineRegex.matchEntire(line)
            if (settingMatch != null) {
                out.append(settingMatch.groupValues[1]).append("[REDACTED]")
            } else {
                out.append(line)
            }
        }
        return out.toString()
    }

    internal fun buildRedactedLogText(): String {
        val sb = StringBuilder()
        sb.appendLine(redactLogText(CrashHandler.buildReportHeader()))
        sb.appendLine("Logcat:")
        try {
            sb.appendLine(redactLogText(readLogcat()))
        } catch (e: java.io.IOException) {
            Logs.w(e)
            sb.appendLine("Export logcat error: " + redactLogText(CrashHandler.formatThrowable(e)))
        }
        sb.appendLine(redactLogText(getNekoLog(MAX_NEKO_LOG_EXPORT_BYTES).toString(Charsets.UTF_8)))
        return sb.toString()
    }

    suspend fun sendLog(context: Context, title: String) {
        var pendingFile: File? = null
        try {
            val logFile = runInterruptible(Dispatchers.IO) {
                val directory = File(app.cacheDir, "log").also { it.mkdirs() }
                val file = File.createTempFile("${sanitizeFilenamePrefix(title)}_", ".log", directory)
                pendingFile = file
                file.bufferedWriter().use { writer ->
                    writer.write(buildRedactedLogText())
                }
                file
            }
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/x-log")
                        .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(
                            Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                                context, BuildConfig.APPLICATION_ID + ".cache", logFile,
                            ),
                        ),
                    context.getString(R.string.abc_shareactionprovider_share_with),
                ),
            )
            pendingFile = null
        } finally {
            pendingFile?.delete()
        }
    }

    private fun readLogcat(): String {
        val process = ProcessBuilder("logcat", "-d").redirectErrorStream(true).start()
        try {
            val deadline = TimeSource.Monotonic.markNow() + 5.seconds
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            process.inputStream.use { input ->
                while (!deadline.hasPassedNow() && output.size() < MAX_LOGCAT_EXPORT_BYTES) {
                    val available = input.available()
                    if (available == 0) {
                        if (runCatching { process.exitValue() }.isSuccess) break
                        Thread.sleep(25)
                        continue
                    }
                    val count = input.read(buffer, 0, minOf(buffer.size, available, MAX_LOGCAT_EXPORT_BYTES - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
            return output.toString(Charsets.UTF_8.name()) +
                if (deadline.hasPassedNow()) "\n[Logcat capture timed out]" else ""
        } finally {
            process.destroy()
        }
    }

    // Get log bytes from neko.log
    fun getNekoLog(max: Long): ByteArray {
        return try {
            val file = File(
                SagerNet.application.cacheDir,
                "neko.log"
            )
            if (!file.exists()) return ByteArray(0)
            val len = file.length()
            val effectiveMax = if (max > 0) max else MAX_NEKO_LOG_EXPORT_BYTES
            FileInputStream(file).use { stream ->
                if (len > effectiveMax) {
                    var remaining = len - effectiveMax
                    while (remaining > 0) {
                        val skipped = stream.skip(remaining)
                        if (skipped <= 0) break
                        remaining -= skipped
                    }
                }
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var remaining = minOf(effectiveMax, MAX_NEKO_LOG_EXPORT_BYTES)
                while (remaining > 0) {
                    val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    remaining -= count
                }
                out.toByteArray()
            }
        } catch (e: Exception) {
            e.stackTraceToString().toByteArray()
        }
    }
}
