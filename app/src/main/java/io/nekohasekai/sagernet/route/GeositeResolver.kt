package io.nekohasekai.sagernet.route

import libcore.Libcore

/** One lookup per code and configuration build. Do not retain results across database updates. */
internal class GeositeResolver(private val available: (String) -> Boolean) {
    private val checked = mutableMapOf<String, Boolean>()

    fun has(code: String) = checked.getOrPut(code) { code.isNotBlank() && available(code) }

    // Only these country collections are verified aliases. Prefer the exact user selection.
    fun resolve(code: String): String? {
        if (has(code)) return code
        val alternate = when (code) {
            "ir", "ru" -> "category-$code"
            "category-ir", "category-ru" -> code.removePrefix("category-")
            else -> return null
        }
        return alternate.takeIf(::has)
    }

    fun resolveLegacy(entry: String): String {
        if (entry !in countryTags) return entry
        val code = entry.substringAfter(':')
        return resolve(code)?.let { "geosite:$it" } ?: entry
    }

    companion object {
        private val countryTags = setOf("geosite:ir", "geosite:ru", "geosite:category-ir", "geosite:category-ru")

        fun current(): GeositeResolver {
            // Same precedence as generateRuleSet. A remote catalog entry cannot satisfy a
            // missing local code while a database is installed.
            val local by lazy { SmartRouteRules.hasLocalDb("geosite.db") }
            return GeositeResolver { code ->
                if (local) runCatching { Libcore.hasGeositeCode(code) }.getOrDefault(false)
                else runCatching { RuleSetCatalog.current().urlOf("geosite:$code") != null }.getOrDefault(false)
            }
        }
    }
}
