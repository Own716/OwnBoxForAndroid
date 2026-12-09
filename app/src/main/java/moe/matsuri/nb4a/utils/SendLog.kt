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
import java.io.IOException
import java.util.concurrent.TimeUnit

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

    internal fun redactLogText(input: String): String {
        return input
            .replace(Regex("""(?i)(authorization\s*[:=]\s*basic\s+)\S+"""), "$1[REDACTED]")
            .replace(Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)\S+"""), "$1[REDACTED]")
            .replace(Regex("""(?i)\b(bearer)\s+[A-Za-z0-9\-._~+/]+=*"""), "$1 [REDACTED]")
            .replace(
                Regex("""(?i)\b(password|passwd|secret|token|api_key|apikey|clashApiSecret|webdavPassword|mixedPassword)\b\s*[:=]\s*("[^"]*"|'[^']*'|\S+)"""),
                "$1=[REDACTED]"
            )
            .replace(Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/\s:@]+):([^/\s@]+)@"""), "$1$2:[REDACTED]@")
            .replace(Regex("""AGE-SECRET-KEY-1[0-9A-Z]+"""), "[REDACTED_AGE_SECRET_KEY]")
    }

    // Create full log and send
    fun sendLog(context: Context, title: String) {
        val safeTitle = sanitizeFilenamePrefix(title)
        val logFile = File.createTempFile(
            "${safeTitle}_",
            ".log",
            File(app.cacheDir, "log").also { it.mkdirs() }
        )

        var report = CrashHandler.buildReportHeader()
        report += "Logcat: \n\n"
        logFile.writeText(redactLogText(report))

        var proc: Process? = null
        try {
            proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d"))
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            proc.inputStream.use { inp ->
                while (total < MAX_LOGCAT_EXPORT_BYTES) {
                    val r = inp.read(buf, 0, minOf(buf.size, MAX_LOGCAT_EXPORT_BYTES - total))
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    total += r
                }
            }
            proc.waitFor(5, TimeUnit.SECONDS)
            logFile.appendText(redactLogText(out.toString(Charsets.UTF_8.name())))
            logFile.appendText("\n")
        } catch (e: Exception) {
            Logs.w(e)
            logFile.appendText("Export logcat error: " + redactLogText(CrashHandler.formatThrowable(e)))
        } finally {
            runCatching { proc?.destroy() }
        }

        logFile.appendText("\n")
        val nekoTail = getNekoLog(MAX_NEKO_LOG_EXPORT_BYTES).toString(Charsets.UTF_8)
        logFile.appendText(redactLogText(nekoTail))

        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/x-log")
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(
                        Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                            context, BuildConfig.APPLICATION_ID + ".cache", logFile
                        )
                    ), context.getString(R.string.abc_shareactionprovider_share_with)
            )
        )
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
                stream.readBytes()
            }
        } catch (e: Exception) {
            e.stackTraceToString().toByteArray()
        }
    }
}
