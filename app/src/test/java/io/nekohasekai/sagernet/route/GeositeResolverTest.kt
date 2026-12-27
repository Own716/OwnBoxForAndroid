package io.nekohasekai.sagernet.route

import org.junit.Assert.*
import org.junit.Test

class GeositeResolverTest {
    @Test fun bundledCountryCodesAndOldTemplatesUseVerifiedAliases() {
        val lookup = GeositeResolver(setOf("cn", "category-ir", "category-ru", "category-government-ir")::contains)
        assertEquals("cn", lookup.resolve("cn"))
        for (country in listOf("ir", "ru")) {
            assertEquals("category-$country", lookup.resolve(country))
            assertEquals("geosite:category-$country", lookup.resolveLegacy("geosite:$country"))
        }
        for (country in listOf("tr", "id", "in", "vn", "br")) assertNull(lookup.resolve(country))
    }

    @Test fun userSelectionWinsAndOfficialFilesAndUnrelatedCategoriesRemainUntouched() {
        val both = GeositeResolver { true }
        val exact = GeositeResolver { it == "ir" }
        val missing = GeositeResolver { false }
        for (tag in listOf("geosite:ir", "geosite:category-ir", "geosite-ir", "geosite:bank-ir", "geosite:private")) {
            assertEquals(tag, both.resolveLegacy(tag))
            assertEquals(tag, missing.resolveLegacy(tag))
        }
        assertEquals("geosite:ir", exact.resolveLegacy("geosite:category-ir"))
        assertNull(GeositeResolver { it == "category-in" }.resolve("in"))
    }

    @Test fun repeatedEntriesAreCheckedOnceAndANewDatabaseGetsANewCheck() {
        var count = 0
        val lookup = GeositeResolver { count++; false }
        repeat(20) { assertNull(lookup.resolve("ir")) }
        assertEquals(2, count)
        assertEquals("ir", GeositeResolver { true }.resolve("ir"))
    }
}
