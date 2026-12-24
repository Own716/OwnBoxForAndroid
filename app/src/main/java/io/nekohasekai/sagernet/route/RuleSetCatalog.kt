package io.nekohasekai.sagernet.route

import android.content.Context
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.tryProxyOutbound
import libcore.Libcore
import moe.matsuri.nb4a.utils.Util
import moe.matsuri.nb4a.utils.listByLineOrComma
import java.io.File
import java.util.regex.Pattern

/** The name -> .srs URL map of `routeprofiles/srslist.h` (~2300+ remote rule-sets). */
class RuleSetCatalog(entries: List<Pair<String, String>>) {
    private val map = LinkedHashMap<String, String>()

    init {
        for ((name, url) in entries) if (!map.containsKey(name)) map[name] = url
    }

    private val nameList: List<String> = ArrayList(map.keys)

    val size: Int get() = map.size

    fun urlOf(name: String): String? {
        val trimmed = name.trim()
        return map[trimmed] ?: map[trimmed.replace(':', '-')]
    }

    fun names(): List<String> = nameList

    /** Case-insensitive: exact match, then prefix matches, then substring matches, each in list order. */
    fun search(query: String, limit: Int): List<Pair<String, String>> {
        if (limit <= 0) return emptyList()
        val q = query.trim()
        if (q.isEmpty()) return map.entries.take(limit).map { it.key to it.value }
        val normalizedQ = q.replace(':', '-')
        val exact = ArrayList<Pair<String, String>>()
        val prefix = ArrayList<Pair<String, String>>()
        val contains = ArrayList<Pair<String, String>>()
        for ((name, url) in map) {
            when {
                name.equals(q, ignoreCase = true) || name.equals(normalizedQ, ignoreCase = true) -> exact.add(name to url)
                name.startsWith(q, ignoreCase = true) || name.startsWith(normalizedQ, ignoreCase = true) -> prefix.add(name to url)
                name.contains(q, ignoreCase = true) || name.contains(normalizedQ, ignoreCase = true) -> contains.add(name to url)
            }
        }
        return (exact + prefix + contains).take(limit)
    }

    companion object {
        private const val DIR = "routeprofiles"
        const val SRS_LIST = "srslist.h"
        private const val SRS_LIST_URL = "https://raw.githubusercontent.com/throneproj/routeprofiles/rule-set/srslist.h"
        private val ENTRY = Pattern.compile("\\{\\s*\"([^\"]+)\"\\s*,\\s*\"([^\"]+)\"\\s*\\}")

        @Volatile
        private var cached: RuleSetCatalog? = null

        fun parseSrsList(text: String): RuleSetCatalog {
            val matcher = ENTRY.matcher(text)
            val entries = ArrayList<Pair<String, String>>()
            while (matcher.find()) entries.add(matcher.group(1)!! to matcher.group(2)!!)
            return RuleSetCatalog(entries)
        }

        private fun srsListFile(): File? = runCatching {
            File(File(SagerNet.application.filesDir, DIR), SRS_LIST)
        }.getOrNull()

        private fun readBundledAsset(): String? {
            val appAsset = runCatching {
                SagerNet.application.assets.open("$DIR/$SRS_LIST").bufferedReader().use { it.readText() }
            }.getOrNull()
            if (!appAsset.isNullOrEmpty()) return appAsset

            // 兼顾 JVM 单元测试无 Application 上下文环境
            val localFile = sequenceOf(
                File("src/main/assets/$DIR/$SRS_LIST"),
                File("app/src/main/assets/$DIR/$SRS_LIST"),
                File("../app/src/main/assets/$DIR/$SRS_LIST")
            ).firstOrNull { it.isFile }
            return localFile?.runCatching { readText() }?.getOrNull()
        }

        fun current(): RuleSetCatalog {
            cached?.let { return it }
            synchronized(this) {
                cached?.let { return it }
                val runtimeFile = srsListFile()
                val text = if (runtimeFile != null && runtimeFile.isFile) {
                    runCatching { runtimeFile.readText() }.getOrNull()
                } else {
                    null
                } ?: readBundledAsset().orEmpty()
                val parsed = parseSrsList(text)
                val finalCatalog = if (parsed.size > 0) {
                    parsed
                } else {
                    parseSrsList(readBundledAsset().orEmpty())
                }
                cached = finalCatalog
                return finalCatalog
            }
        }

        fun invalidate() {
            synchronized(this) {
                cached = null
            }
        }

        fun localRuleSetTag(pathOrName: String): String {
            val clean = pathOrName.trim().removePrefix("local:").trim()
            val file = File(clean)
            val base = file.nameWithoutExtension.ifEmpty { file.name }
            return "local-" + base.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        }

        fun localRuleSetDirs(context: Context = SagerNet.application): List<File> {
            val raw = listOf(
                File(context.getExternalFilesDir("rulesets") ?: context.filesDir, "rulesets"),
                context.getExternalFilesDir(null) ?: context.filesDir,
                context.filesDir
            )
            return raw.distinctBy { runCatching { it.canonicalPath }.getOrElse { _ -> it.absolutePath } }
        }

        fun findLocalRuleSetFile(pathOrName: String, candidateDirs: List<File>): File? {
            val clean = pathOrName.trim().removePrefix("local:").trim()
            if (clean.isEmpty()) return null
            val direct = File(clean)
            if (direct.isAbsolute) return direct.takeIf { it.isFile }
            return candidateDirs.map { File(it, clean) }.firstOrNull { it.isFile }
        }

        fun findLocalRuleSetFile(pathOrName: String, context: Context = SagerNet.application): File? =
            findLocalRuleSetFile(pathOrName, localRuleSetDirs(context))

        fun resolveLocalRuleSetFile(pathOrName: String, candidateDirs: List<File>): File {
            val clean = pathOrName.trim().removePrefix("local:").trim()
            findLocalRuleSetFile(clean, candidateDirs)?.let { return it }
            val direct = File(clean)
            if (direct.isAbsolute || candidateDirs.isEmpty()) return direct
            return File(candidateDirs.first(), clean)
        }

        fun resolveLocalRuleSetFile(pathOrName: String, context: Context = SagerNet.application): File =
            resolveLocalRuleSetFile(pathOrName, localRuleSetDirs(context))

        /**
         * Resolves any rule-set entry (catalog name like `geoip-ad` / `geosite-cn` / `geosite:cn`,
         * direct `.srs` URL, or legacy `rsip:` / `rssite:` URL) to `(url, isIPRuleset, tag)`.
         */
        fun resolveEntry(origEntry: String): Triple<String, Boolean, String> {
            val trimmed = origEntry.trim()
            if (trimmed.startsWith("local:")) {
                val pathOrName = trimmed.removePrefix("local:").trim()
                val file = resolveLocalRuleSetFile(pathOrName)
                val tag = localRuleSetTag(pathOrName)
                val isIp = RuleSets.isIpRuleSet(trimmed, file.absolutePath, tag)
                return Triple(file.absolutePath, isIp, tag)
            }
            val candidateFile = findLocalRuleSetFile(trimmed)
            if (candidateFile != null) {
                val tag = localRuleSetTag(candidateFile.name)
                val isIp = RuleSets.isIpRuleSet(trimmed, candidateFile.absolutePath, tag)
                return Triple(candidateFile.absolutePath, isIp, tag)
            }
            val catalog = current()
            catalog.urlOf(trimmed)?.let { url ->
                val tag = RuleSets.tagFor(trimmed)
                val isIp = RuleSets.isIpRuleSet(trimmed, url, tag)
                return Triple(url, isIp, tag)
            }
            if (RuleSets.isUrl(trimmed)) {
                val url = RuleSets.cleanUrl(trimmed)
                val tag = RuleSets.tagFor(trimmed)
                val isIp = RuleSets.isIpRuleSet(trimmed, url, tag)
                return Triple(url, isIp, tag)
            }
            val normalized = trimmed.replace(':', '-')
            if (normalized.startsWith("geoip-")) {
                val code = normalized.removePrefix("geoip-")
                val url = "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/sing/geo/geoip/$code.srs"
                return Triple(url, true, normalized)
            }
            if (normalized.startsWith("geosite-")) {
                val code = normalized.removePrefix("geosite-")
                val url = "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/sing/geo/geosite/$code.srs"
                return Triple(url, false, normalized)
            }
            val safeTag = "rs-" + kotlin.math.abs(trimmed.hashCode())
            return Triple(trimmed, RuleSets.isIpRuleSet(trimmed, trimmed, safeTag), safeTag)
        }

        /**
         * Refreshes `srslist.h` from GitHub (with automatic jsDelivr mirror fallbacks).
         * Returns `null` on success, or an error message on failure.
         */
        fun refreshCatalog(): String? {
            val urls = listOf(
                SRS_LIST_URL,
                RuleSets.mirrorLink(SRS_LIST_URL, RuleSets.MIRROR_CLOUDFLARE),
                RuleSets.mirrorLink(SRS_LIST_URL, RuleSets.MIRROR_FASTLY),
                RuleSets.mirrorLink(SRS_LIST_URL, RuleSets.MIRROR_GCORE)
            ).distinct()
            var lastError = "Unable to download $SRS_LIST"
            for (candidateUrl in urls) {
                for (useProxy in listOf(DataStore.serviceState.started, false).distinct()) {
                    val client = Libcore.newHttpClient().apply {
                        modernTLS()
                        keepAlive()
                        if (useProxy) tryProxyOutbound()
                    }
                    try {
                        val response = client.newRequest().apply {
                            setURL(candidateUrl)
                        }.execute()
                        val body = Util.getStringBox(response.contentString)
                        val parsed = parseSrsList(body)
                        if (parsed.size > 0) {
                            val dst = srsListFile() ?: return "Unable to determine storage directory"
                            dst.parentFile?.mkdirs()
                            val tmp = File(dst.parentFile, dst.name + ".tmp")
                            tmp.writeText(body)
                            if (!tmp.renameTo(dst)) {
                                dst.writeText(body)
                                tmp.delete()
                            }
                            synchronized(this) {
                                cached = parsed
                            }
                            return null
                        }
                    } catch (e: Exception) {
                        lastError = e.readableMessage
                    } finally {
                        client.close()
                    }
                }
            }
            return lastError
        }

        /** Manual and scheduled downloads share the same validation and atomic replacement. */
        @Synchronized
        fun refreshUsedRuleSets(service: io.nekohasekai.sagernet.aidl.ISagerNetService?): Pair<Int, List<String>> {
            val entries = linkedSetOf<String>()
            val app = SagerNet.application
            fun needsRemote(db: String) = !File(app.externalAssets, db).isFile && !File(app.filesDir, db).isFile
            val remoteSites = needsRemote("geosite.db")
            val remoteIPs = needsRemote("geoip.db")
            for (rule in SagerDatabase.rulesDao.enabledRules()) {
                entries += RuleSets.entries(rule.ruleset).filterNot { it.startsWith("local:") }
                if (remoteSites) entries += rule.domains.listByLineOrComma()
                    .filter { it.startsWith("geosite:") || it.startsWith("geosite-") }
                if (remoteIPs) entries += rule.ip.listByLineOrComma()
                    .filter { (it.startsWith("geoip:") || it.startsWith("geoip-")) && it !in listOf("geoip:private", "geoip-private") }
            }
            val errors = arrayListOf<String>()
            val seen = hashSetOf<String>()
            var updated = 0
            for (entry in entries) {
                try {
                    val (url, _, tag) = resolveEntry(entry)
                    if (!RuleSets.isUrl(url) || !seen.add(tag)) continue
                    if (service != null) {
                        service.refreshRuleSet(tag, url).takeIf { it.isNotEmpty() }?.let { error(it) }
                    } else {
                        // App-managed rules request the proxy. Without an active
                        // instance we cannot prove which outbound owns this file.
                        error(app.getString(R.string.not_connected))
                    }
                    updated++
                } catch (e: Exception) {
                    val reason = when (val detail = e.readableMessage) {
                        "rule-set download failed" -> app.getString(R.string.port_test_failed)
                        else -> detail
                    }
                    errors += "${RuleSets.shortName(entry)} · $reason"
                }
            }
            return updated to errors
        }
    }
}
