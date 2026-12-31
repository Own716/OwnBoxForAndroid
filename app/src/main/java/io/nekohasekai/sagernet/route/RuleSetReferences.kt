package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.database.RuleEntity
import java.io.File

/** Read-only snapshot of saved routes. A draft selection is never a saved reference. */
internal class RuleSetReferences(rules: List<RuleEntity>, localDirs: List<File>) {
    private val owners = linkedMapOf<String, MutableList<String>>()
    private val aliases = mutableMapOf<String, String>()

    init {
        for (rule in rules) {
            val seen = hashSetOf<String>()
            for (entry in RuleSets.entries(rule.ruleset)) {
                // Keep URL parameters and explicit IP/domain prefixes intact.
                val key = when {
                    RuleSets.isUrl(entry) -> entry
                    entry.startsWith("local:") || entry.endsWith(".srs", true) ||
                        entry.endsWith(".json", true) || entry.endsWith(".db", true) ->
                        aliases[entry] ?: localKey(entry, localDirs)?.also { aliases[entry] = it } ?: continue
                    else -> continue
                }
                if (seen.add(key)) owners.getOrPut(key) { mutableListOf() }.add(rule.displayName())
            }
        }
    }

    fun key(entry: String): String = aliases[entry] ?: entry

    fun routes(entry: String): List<String> = owners[key(entry)].orEmpty()

    fun entries(imported: Set<String>, selected: Set<String>): Set<String> {
        val result = linkedSetOf<String>()
        for (item in imported + selected) {
            val entry = key(item)
            if (entry.startsWith("local:") || RuleSets.isUrl(entry)) result.add(entry)
        }
        result.addAll(owners.keys)
        return result
    }

    private fun localKey(entry: String, dirs: List<File>): String? {
        val name = entry.removePrefix("local:").trim()
        if (name.isEmpty() || name == "." || name == "..") return null
        // Only expose imported files here. Never make an arbitrary route path deletable.
        if (File(name).name == name) {
            if (entry.startsWith("local:") || RuleSetCatalog.findLocalRuleSetFile(name, dirs) != null) {
                return "local:$name"
            }
            return null
        }
        val file = RuleSetCatalog.findLocalRuleSetFile(name, dirs) ?: return null
        val imported = RuleSetCatalog.findLocalRuleSetFile(file.name, dirs) ?: return null
        return if (file.absoluteFile == imported.absoluteFile || file.canonicalFile == imported.canonicalFile) {
            "local:${file.name}"
        } else null
    }
}
