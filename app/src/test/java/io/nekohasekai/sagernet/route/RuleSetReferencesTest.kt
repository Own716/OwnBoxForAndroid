package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.database.RuleEntity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuleSetReferencesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val url = "https://example.org/a.srs"

    @Test fun emptyLibraryFindsAllNineteenWithoutChangingSelectionsOrRoutes() {
        val links = (1..19).map { "https://example.org/$it.srs" }
        val a = RuleEntity(id = 1, name = "A", enabled = true, ruleset = links.take(10).joinToString("\n"))
        val b = RuleEntity(id = 2, name = "B", enabled = false, ruleset = links.drop(9).joinToString(", "))
        val before = listOf(a.copy(), b.copy())
        val saved = RuleSetReferences(listOf(a, b), emptyList())
        val selected = linkedSetOf<String>()
        assertEquals(links, saved.entries(emptySet(), selected).toList())
        assertTrue(selected.isEmpty())
        selected.add(links.last())
        val imported = linkedSetOf(url, links.last())
        assertEquals(20, saved.entries(imported, selected).size)
        assertEquals(setOf(links.last()), selected)
        assertEquals(linkedSetOf(url, links.last()), imported)
        assertEquals(listOf("A", "B"), saved.routes(links[9]))
        assertEquals(listOf("B"), saved.routes(links.last()))
        assertEquals(before, listOf(a, b))
    }

    @Test fun countEachRouteOnceAndKeepDistinctParametersAndTypes() {
        val query = "$url?a=1,2&b=3"
        val entries = listOf(url, "rsip:$url", "rssite:$url", query, "$url?a=1,2&b=4")
        val text = (entries + url + "geoip:cn" + "geosite-cn").joinToString("\n")
        val saved = RuleSetReferences(listOf(RuleEntity(id = 7, ruleset = text)), emptyList())
        assertEquals(entries, saved.entries(emptySet(), emptySet()).toList())
        for (item in entries) assertEquals(listOf("Rule 7"), saved.routes(item))
        assertTrue(saved.routes("$url?not=used").isEmpty())
    }

    @Test fun localReferencesProtectImportedFileIncludingLegacyNames() {
        val file = tmp.newFile("target.srs")
        val rules = listOf(
            RuleEntity(id = 1, name = "A", ruleset = "local:target.srs\ntarget.srs"),
            RuleEntity(id = 2, name = "B", ruleset = "local:${file.absolutePath}"),
            RuleEntity(id = 3, name = "C", ruleset = "local:missing.srs\nlocal:../private.srs")
        )
        val saved = RuleSetReferences(rules, listOf(tmp.root))
        assertEquals(listOf("A", "B"), saved.routes("local:target.srs"))
        assertEquals(listOf("A", "B"), saved.routes("local:${file.absolutePath}"))
        assertEquals("local:target.srs", saved.key("target.srs"))
        assertEquals(setOf("local:target.srs", "local:missing.srs"),
            saved.entries(setOf("target.srs"), setOf("local:${file.absolutePath}")))
        assertTrue(file.isFile)
    }

    @Test fun onlySavedReferencesProtectDeletionAndDraftRemainsIndependent() {
        val rule = RuleEntity(name = "Current", ruleset = url)
        val saved = RuleSetReferences(listOf(rule), emptyList())
        assertTrue(saved.entries(emptySet(), emptySet()).contains(url))
        assertEquals(listOf("Current"), saved.routes(url))
        val afterSave = RuleSetReferences(listOf(rule.copy(ruleset = "")), emptyList())
        assertTrue(afterSave.routes(url).isEmpty())
        assertTrue(afterSave.entries(emptySet(), emptySet()).isEmpty())
        assertEquals(setOf(url), afterSave.entries(emptySet(), setOf(url)))
    }
}
