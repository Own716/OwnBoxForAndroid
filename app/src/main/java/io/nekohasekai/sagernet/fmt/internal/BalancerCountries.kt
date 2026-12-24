package io.nekohasekai.sagernet.fmt.internal

import java.util.Locale

/** Offline display-name matching only. A label is not evidence of the exit IP's location. */
internal object BalancerCountries {
    private val codes by lazy { Locale.getISOCountries().toSet() }
    private val iso3 by lazy {
        codes.mapNotNull { code ->
            runCatching { Locale("", code).getISO3Country() }.getOrNull()
                ?.takeIf { it.length == 3 }?.let { it to code }
        }.toMap()
    }

    fun parse(saved: String?): Set<String> {
        if (saved.isNullOrBlank()) return emptySet()
        return saved.split(',').map { it.trim().uppercase(Locale.ROOT) }.filterTo(sortedSetOf()) { it in codes }
    }

    private val aliases by lazy {
        val names = mutableMapOf<String, String>()
        val locales = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE, Locale("ru"))
        for (code in codes) {
            val country = Locale("", code)
            for (locale in locales) {
                val name = country.getDisplayCountry(locale).lowercase(Locale.ROOT)
                if (name.isNotBlank() && !name.equals(code, ignoreCase = true)) names[name] = code
            }
        }
        names.putAll(mapOf(
            "香港" to "HK", "中国香港" to "HK", "中國香港" to "HK", "hong kong" to "HK", "hongkong" to "HK",
            "澳门" to "MO", "澳門" to "MO", "中国澳门" to "MO", "中國澳門" to "MO", "macau" to "MO",
            "台湾" to "TW", "台灣" to "TW", "中国台湾" to "TW", "中國台灣" to "TW", "台北" to "TW",
            "美国" to "US", "美國" to "US", "united states" to "US", "сша" to "US",
            "соединённые штаты" to "US", "соединенные штаты" to "US",
            "los angeles" to "US", "洛杉矶" to "US", "纽约" to "US", "new york" to "US",
            "硅谷" to "US", "西雅图" to "US", "korea" to "KR", "首尔" to "KR", "seoul" to "KR",
            "tokyo" to "JP", "osaka" to "JP", "东京" to "JP", "大阪" to "JP", "狮城" to "SG",
            "london" to "GB", "伦敦" to "GB", "frankfurt" to "DE", "法兰克福" to "DE",
            "moscow" to "RU", "莫斯科" to "RU", "москва" to "RU", "印尼" to "ID", "澳洲" to "AU",
            "россия" to "RU", "russia" to "RU", "токио" to "JP", "япония" to "JP",
            "сингапур" to "SG", "германия" to "DE", "южная корея" to "KR", "south korea" to "KR",
            "韩国" to "KR", "韓國" to "KR", "united kingdom" to "GB", "great britain" to "GB",
        ))
        names
    }

    private val byInitial by lazy {
        // Match longer names first, e.g. Indonesia (印度尼西亚) before India (印度).
        aliases.entries.sortedByDescending { it.key.length }.groupBy { it.key.first() }
    }
    private val searchTerms by lazy { aliases.entries.groupBy({ it.value }, { it.key }) }
    private val abbreviation = Regex("(?<![a-z])[a-z]{2,3}(?![a-z])")

    private fun codeFor(word: String): String? = when {
        word == "UK" -> "GB"
        word in codes -> word
        word.length == 3 -> iso3[word]
        else -> null
    }

    private fun flagCode(name: String): String? {
        for (i in 0 until name.length - 3) {
            val first = name.codePointAt(i) - 0x1F1E6
            if (first !in 0..25) continue
            val second = name.codePointAt(i + 2) - 0x1F1E6
            if (second !in 0..25) continue
            val code = "" + ('A' + first) + ('A' + second)
            if (code in codes) return code
        }
        return null
    }

    // Resolve exact codes first so a search for US never returns Russia or Australia.
    fun search(query: String, labels: Map<String, String>): Set<String> {
        val term = query.trim().lowercase(Locale.ROOT)
        if (term.isEmpty()) return labels.keys
        val exact = flagCode(term) ?: codeFor(term.uppercase(Locale.ROOT)) ?: aliases[term]
        if (exact != null) return if (exact in labels) setOf(exact) else emptySet()
        return labels.filter { (code, label) ->
            label.contains(term, ignoreCase = true) || code.startsWith(term, ignoreCase = true) ||
                searchTerms[code].orEmpty().any { it.startsWith(term) }
        }.keys
    }

    fun identify(name: String): String {
        flagCode(name)?.let { return it }
        val text = io.nekohasekai.sagernet.utils.RegionExtractor.stripNonRegionMetadata(name).lowercase(Locale.ROOT)
        for (i in text.indices) {
            val options = byInitial[text[i]] ?: continue
            for ((word, code) in options) {
                if (!text.startsWith(word, i)) continue
                if (word.first() in '\u3400'..'\u9fff' ||
                    (text.getOrNull(i - 1)?.isLetter() != true && text.getOrNull(i + word.length)?.isLetter() != true)
                ) return code
            }
        }
        for (match in abbreviation.findAll(text)) {
            val code = match.value.uppercase(Locale.ROOT)
            // Common protocol and service labels in subscriptions are ambiguous as ISO codes.
            if (code == "WS" || code == "SS" || code == "AI" || code == "TLS") continue
            codeFor(code)?.let { return it }
        }
        return ""
    }
}
