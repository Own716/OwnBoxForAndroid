package io.nekohasekai.sagernet.widget

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProfileNameViewContractTest {

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun profileNameView_preservesDirectTextAssignmentsAndGuardedFormatting() {
        val viewSource = sourceFile("src/main/java/io/nekohasekai/sagernet/widget/ProfileNameView.kt").readText()
        assertTrue(
            "ProfileNameView must track bound state",
            viewSource.contains("private var bound = false")
        )
        assertTrue(
            "ProfileNameView must track internal formatting state",
            viewSource.contains("private var formatting = false")
        )
        assertTrue(
            "bindName must mark bound = true",
            viewSource.contains("bound = true")
        )
        assertTrue(
            "setText must reset bound when called externally after bindName",
            viewSource.contains("if (!formatting && bound)") && viewSource.contains("bound = false")
        )
        val onMeasureBody = viewSource.substringAfter("override fun onMeasure(").substringBefore("private fun formatName(")
        assertTrue(
            "onMeasure must only format when bound is true",
            onMeasureBody.contains("if (bound)")
        )
        assertTrue(
            "onMeasure must wrap internal text assignment with formatting flag",
            onMeasureBody.contains("formatting = true") && onMeasureBody.contains("finally {\n                        formatting = false\n                    }")
        )

        val chainSource = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/profile/ChainSettingsActivity.kt").readText()
        assertTrue(
            "ChainSettingsActivity must keep binding profileName.text on LayoutProfileBinding",
            chainSource.contains("LayoutProfileBinding") && chainSource.contains("profileName.text =")
        )
    }
}
