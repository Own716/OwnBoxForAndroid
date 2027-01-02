// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import moe.matsuri.nb4a.utils.SendLog
import java.io.File

/**
 * In-memory snapshot of the latest runtime sing-box configuration in the `:bg` process.
 *
 * Raw (unredacted) JSON is NEVER persisted to disk; callers must redact it via
 * [moe.matsuri.nb4a.utils.RuntimeConfigRedactor] before sharing or writing an export file.
 */
object RuntimeConfigSnapshotStore {

    enum class Source(val wireName: String) {
        ACTIVE_RUNNING("active_running"),
        LAST_FAILED("last_failed"),
        LAST_STOPPED("last_stopped"),
    }

    data class Snapshot(
        val rawConfigJson: String,
        val effectiveConfigJson: String?,
        val source: Source,
        val serviceMode: String,
        val profileType: String,
        val hasAmneziaWG: Boolean,
        val externalSummary: String,
        val startupError: String?,
        val capturedAtMs: Long,
    )

    @Volatile
    private var current: Snapshot? = null

    fun currentSnapshot(): Snapshot? = current

    fun recordBuilt(
        rawConfigJson: String,
        serviceMode: String,
        profileType: String,
        hasAmneziaWG: Boolean,
        externalSummary: String,
    ) {
        current = Snapshot(
            rawConfigJson = rawConfigJson,
            effectiveConfigJson = null,
            source = Source.LAST_STOPPED,
            serviceMode = serviceMode,
            profileType = profileType,
            hasAmneziaWG = hasAmneziaWG,
            externalSummary = externalSummary,
            startupError = null,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    fun recordEffective(effectiveJson: String?, externalSummary: String? = null) {
        val prev = current ?: return
        current = prev.copy(
            effectiveConfigJson = effectiveJson?.takeIf { it.isNotBlank() },
            externalSummary = externalSummary ?: prev.externalSummary,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    fun markConnected() {
        val prev = current ?: return
        current = prev.copy(
            source = Source.ACTIVE_RUNNING,
            startupError = null,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    fun markStopped() {
        val prev = current ?: return
        if (prev.source == Source.ACTIVE_RUNNING) {
            current = prev.copy(source = Source.LAST_STOPPED)
        }
    }

    fun markFailed(errorMessage: String?, effectiveJsonFallback: String? = null) {
        val prev = current ?: return
        val effective = prev.effectiveConfigJson?.takeIf { it.isNotBlank() }
            ?: effectiveJsonFallback?.takeIf { it.isNotBlank() }
        val sanitizedError = errorMessage?.takeIf { it.isNotBlank() }
            ?.let { SendLog.redactLogText(it).take(1024) }
        current = prev.copy(
            effectiveConfigJson = effective,
            source = Source.LAST_FAILED,
            startupError = sanitizedError,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    fun buildExternalSummary(
        config: ConfigBuildResult,
        pluginConfigs: Map<Int, Pair<Int, String>>,
    ): String {
        val awgCount = config.externalIndex.sumOf { it.amneziaWG.size }
        val pluginCounts = LinkedHashMap<String, Int>()
        pluginConfigs.values.forEach { (type, _) ->
            val label = when (type) {
                ProxyEntity.TYPE_TROJAN_GO -> "trojan-go"
                ProxyEntity.TYPE_MIERU -> "mieru"
                ProxyEntity.TYPE_NAIVE -> "naive"
                ProxyEntity.TYPE_HYSTERIA -> "hysteria1"
                else -> "plugin-$type"
            }
            pluginCounts[label] = (pluginCounts[label] ?: 0) + 1
        }
        val parts = mutableListOf<String>()
        if (awgCount > 0) parts.add("amneziawg=$awgCount")
        if (pluginCounts.isNotEmpty()) {
            parts.add("plugins=[" + pluginCounts.entries.joinToString(", ") { "${it.key}:${it.value}" } + "]")
        }
        return parts.joinToString(", ")
    }

    fun pruneExportDir(exportDir: File, maxKeep: Int = 5) {
        val files = exportDir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= maxKeep) return
        files.sortedByDescending { it.lastModified() }
            .drop(maxKeep)
            .forEach { runCatching { it.delete() } }
    }
}
