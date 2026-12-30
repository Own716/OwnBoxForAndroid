package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SettingsTranslationTest {
    private val res = listOf("src/main/res", "app/src/main/res", "../app/src/main/res")
        .map(::File).first { it.resolve("xml/global_preferences.xml").exists() }
    private val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    private val references = Regex("""@string/(\w+)|(?<!\.)R\.string\.(\w+)""")
    private val variables = Regex("""%[0-9$.]*[sdf%]|\{[a-z_]+}""")

    private fun resources(folder: String): Map<String, Element> = buildMap {
        for (file in res.resolve(folder).listFiles().orEmpty().filter { it.extension == "xml" }) {
            val children = parser.parse(file).documentElement.childNodes
            for (i in 0 until children.length) {
                val item = children.item(i) as? Element ?: continue
                val name = item.getAttribute("name")
                when (item.tagName) {
                    "string" -> put(name, item)
                    "string-array" -> put("@array/$name", item)
                }
            }
        }
    }

    private fun Element.items(): List<String> {
        val items = getElementsByTagName("item")
        return List(items.length) { items.item(it).textContent.trim() }
    }

    @Test
    fun selectableLanguagesCoverSettingsAndDrawer() {
        val base = resources("values")
        val ui = res.resolveSibling("java/io/nekohasekai/sagernet/ui")
        val files = listOf(
            res.resolve("xml/global_preferences.xml"),
            res.resolve("menu/main_drawer_menu.xml"),
            res.resolve("layout/layout_drawer_proxy_mode.xml"),
            res.resolve("layout/activity_lan_sharing.xml"),
            ui.resolve("AppearanceSettingsFragment.kt"),
            ui.resolve("UiScaleSettingsActivity.kt"),
            ui.resolve("LanSharingActivity.kt"),
            ui.resolve("motion/MotionIntensityDialog.kt"),
            ui.resolve("AppManagerActivity.kt"),
            ui.resolve("route/RuleSetAutoUpdateDialog.kt"),
            ui.resolveSibling("AppIcon.kt"),
            res.resolve("menu/per_app_proxy_menu.xml"),
            res.resolve("menu/app_list_menu.xml"),
            res.resolveSibling("java/moe/matsuri/nb4a/ui/MTUPreference.kt"),
            res.resolveSibling("java/moe/matsuri/nb4a/ui/ColorPickerPreference.kt"),
            ui.resolveSibling("utils/UiScaleManager.kt"),
        ) + ui.resolve("settings").listFiles().orEmpty().filter { it.extension == "kt" } +
            res.resolve("xml").listFiles().orEmpty().filter { it.name.startsWith("settings_") }
        val sources = files.joinToString("\n") { it.readText() }
        val choices = Regex("""(?:entries="@array/|R\.array\.)(\w+)""")
            .findAll(sources).map { "@array/${it.groupValues[1]}" }.toSet()
        val labels = choices.flatMap { base.getValue(it).items() }.joinToString("\n")
        val keys = references.findAll("$sources\n$labels").map { it.groupValues[1] + it.groupValues[2] }
            .filter { base[it]?.getAttribute("translatable") != "false" }.toSet() +
            setOf("status_disabled", "status_smart_routing", "status_global_active", "status_rule_active", "status_rule_inactive")

        fun tokens(s: String) = variables.findAll(s).map { it.value }.sorted().toList()
        for (tag in base.getValue("@array/language_values").items().filter { it.isNotEmpty() && it != "en" }) {
            val translated = resources("values-" + tag.replace("-", "-r"))
            for (key in keys) {
                val value = translated[key]?.textContent.orEmpty()
                assertTrue("$tag missing $key", value.isNotBlank())
                assertEquals("$tag variables in $key", tokens(base.getValue(key).textContent), tokens(value))
            }
            for (key in listOf("@array/ui_log_levels", "@array/ui_dns_options")) {
                assertTrue("$tag missing $key", key in translated)
            }
            for (key in choices) {
                val options = translated[key] ?: base.getValue(key)
                assertEquals("$tag choices in $key", base.getValue(key).items().size, options.items().size)
            }
        }
    }
}
