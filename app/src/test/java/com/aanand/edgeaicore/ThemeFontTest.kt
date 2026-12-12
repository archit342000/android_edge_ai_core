package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test

/**
 * Fonts come from the text appearances, never from the theme: a theme's `fontFamily` is read after a view's own
 * `textAppearance` and wins over it, which once put every heading in the body face. The resolved typefaces on a device are
 * checked by the instrumented `TypefaceTest`.
 */
class ThemeFontTest {
    private fun styles(file: String): Map<String, Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(RES_DIR, file))
        val nodes = doc.getElementsByTagName("style")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associateBy { it.getAttribute("name") }
    }

    private fun Element.item(name: String): String? {
        val items = getElementsByTagName("item")
        return (0 until items.length).map { items.item(it) as Element }.firstOrNull { it.getAttribute("name") == name }?.textContent?.trim()
    }

    @Test
    fun theThemeSetsNoFontFamily() {
        val theme = requireNotNull(styles("values/themes.xml")["Theme.LiteRTLMServer"])
        assertEquals(null, theme.item("android:fontFamily"))
        assertEquals(null, theme.item("fontFamily"))
    }

    @Test
    fun theDefaultTextStyleNamesAnAppearanceAndNoFont() {
        val style = requireNotNull(styles("values/styles.xml")["Widget.Console.TextView"])
        assertEquals("@style/TextAppearance.Console", style.item("android:textAppearance"))
        assertEquals(null, style.item("android:fontFamily"))
        assertEquals(null, style.item("fontFamily"))
    }

    @Test
    fun everyHeadingAppearanceIsSoraAndEveryLabelAppearanceIsMono() {
        val type = styles("values/type.xml")
        for (name in listOf("Greeting", "Page", "Popup", "Section", "Heading")) {
            val font = type.getValue("TextAppearance.Console.$name").item("android:fontFamily")
            assertTrue("$name is $font", font != null && font.startsWith("@font/sora_"))
        }
        for (name in listOf("Label", "Code", "Address")) {
            assertEquals(name, "@font/jetbrains_mono_regular", type.getValue("TextAppearance.Console.$name").item("android:fontFamily"))
        }
        assertEquals("@font/instrument_sans_regular", type.getValue("TextAppearance.Console").item("android:fontFamily"))
    }

    companion object {
        private val RES_DIR = File("src/main/res")
    }
}
