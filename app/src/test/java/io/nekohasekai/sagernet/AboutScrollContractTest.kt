package io.nekohasekai.sagernet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AboutScrollContractTest {

    @Test
    fun aboutCardsShareOneVerticalScrollerAndTheLicenseOpensSeparately() {
        val layout = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/layout/layout_about.xml"))
        val scrolls = layout.getElementsByTagName("androidx.core.widget.NestedScrollView")
        assertEquals(1, scrolls.length)
        val scroll = scrolls.item(0) as org.w3c.dom.Element
        assertEquals("@+id/about_scroll", scroll.getAttribute("android:id"))
        assertEquals("true", scroll.getAttribute("android:fillViewport"))
        val cards = scroll.getElementsByTagName("com.google.android.material.card.MaterialCardView")
        assertEquals(3, cards.length)
        assertEquals(0, scroll.getElementsByTagName("ScrollView").length)
        val holder = scroll.getElementsByTagName("androidx.fragment.app.FragmentContainerView")
            .item(0) as org.w3c.dom.Element
        assertEquals("wrap_content", holder.getAttribute("android:layout_height"))

        val ui = File("src/main/java/io/nekohasekai/sagernet/ui")
        val source = ui.resolve("AboutFragment.kt").readText()
        assertFalse(source.contains("RecyclerView"))
        assertTrue(source.contains("showAboutSheet(anchor, content, getString(R.string.about_license))"))
        assertTrue(ui.resolve("about/AboutViews.kt").readText().contains("scroll.addView(body"))
        assertTrue(ui.resolve("about/ContributorCloudView.kt").readText().contains(": HorizontalScrollView("))
    }
}
