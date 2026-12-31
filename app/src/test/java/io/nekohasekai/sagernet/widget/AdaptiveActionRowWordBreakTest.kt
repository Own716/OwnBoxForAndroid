package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AdaptiveActionRowWordBreakTest {
    private fun findRepoFile(relativePath: String): File =
        listOf(File(relativePath), File("../$relativePath")).first { it.exists() }

    @Test
    fun detectsMidWordBreaksAcrossNonCjkScripts() {
        assertTrue(isMidWordLineBreak("SUBSCRIPTION", 11))
        assertTrue(isMidWordLineBreak("IMPORT SUBSCRIPTION", "IMPORT SUBSCRIPTIO".length))
        assertTrue(isMidWordLineBreak("подписку", "подпис".length))
        assertTrue(isMidWordLineBreak("가져오기", "가져오".length))
    }

    @Test
    fun allowsWhitespacePunctuationAndCjkBreaks() {
        assertFalse(isMidWordLineBreak("Import Subscription", "Import ".length))
        assertFalse(isMidWordLineBreak("Import Subscription", "Import".length))
        assertFalse(isMidWordLineBreak("Auto-select", "Auto-".length))
        assertFalse(isMidWordLineBreak("Auto/Manual", "Auto/".length))
        assertFalse(isMidWordLineBreak("导入订阅", 2))
        assertFalse(isMidWordLineBreak("サブスクリプション", 4))
        assertFalse(isMidWordLineBreak("a", 0))
        assertFalse(isMidWordLineBreak("a", 1))
    }

    @Test
    fun emptyGroupButtonsDisableAllCapsAndRowChecksWordBreaks() {
        val layout = findRepoFile("app/src/main/res/layout/layout_profile_list.xml").readText()
        for (id in listOf("btn_empty_import_sub", "btn_empty_add_node")) {
            val start = layout.indexOf("""android:id="@+id/$id"""")
            assertTrue("Missing $id", start >= 0)
            val end = layout.indexOf("/>", start)
            assertTrue("Malformed tag for $id", end > start)
            val block = layout.substring(start, end)
            assertTrue("$id must set android:textAllCaps=\"false\"", block.contains("""android:textAllCaps="false""""))
        }

        val rowSource = findRepoFile("app/src/main/java/io/nekohasekai/sagernet/widget/AdaptiveActionRow.kt").readText()
        assertTrue(rowSource.contains("isMidWordLineBreak"))
        assertTrue(rowSource.contains("MeasureSpec.EXACTLY"))
    }
}
