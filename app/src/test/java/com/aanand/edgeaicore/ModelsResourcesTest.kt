package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test

/** The Models tab's resources: its icons (the `P` paths of the hand-off's kit at fd470f6), its page in every frame and the none-yet drawing. */
class ModelsResourcesTest {
    private fun parse(file: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(RES_DIR, file)).documentElement

    private fun paths(file: String): List<Element> {
        val nodes = parse(file).getElementsByTagName("path")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test
    fun theNewIconsAreTwoLineOutlinesOnTheTwentyFourGridDrawnFromTheKitPaths() {
        val expected = mapOf(
            "ic_nav_models" to "M12 3 3 8l9 5 9-5zM3 13l9 5 9-5",
            "ic_kind_chat" to "M4 5h16v11H9l-5 4z",
            "ic_kind_embedding" to "M6 3.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM18 6.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM9 15.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM8.4 6.6l7.2 1.8M6.6 8.4l1.8 7.2M16.3 10.9l-5.6 5.4",
            "ic_plus" to "M12 5v14M5 12h14",
        )
        for ((name, data) in expected) {
            val file = "drawable/$name.xml"
            assertEquals(name, "24", parse(file).getAttribute("android:viewportWidth"))
            val path = paths(file).single()
            assertEquals(name, data, path.getAttribute("android:pathData"))
            assertEquals(name, "2", path.getAttribute("android:strokeWidth"))
            assertEquals(name, "round", path.getAttribute("android:strokeLineCap"))
            assertEquals(name, "round", path.getAttribute("android:strokeLineJoin"))
            assertEquals(name, "@color/console_fg", path.getAttribute("android:strokeColor"))
            assertEquals(name, "", path.getAttribute("android:fillColor"))
        }
    }

    @Test
    fun everyFrameCarriesTheModelsPage() {
        for (layout in listOf("layout", "layout-w600dp", "layout-w1024dp")) {
            val text = File(RES_DIR, "$layout/activity_main.xml").readText()
            assertTrue(layout, text.contains("@layout/page_models"))
            assertFalse(layout, text.contains("nav_backend"))
        }
        // The panel runs the full width and its words are the 640 dp reading column, set by `ReadingColumn` (follows `models-wide`, AEAC-66).
        assertFalse(File(RES_DIR, "layout/page_models.xml").readText().contains("layout_constraintWidth_max"))
        val main = File("src/main/java/com/aanand/edgeaicore/MainActivity.kt").readText()
        assertTrue(main.contains("R.id.models_panel") && main.contains("R.dimen.settings_measure"))
        assertTrue(File(RES_DIR, "values/pieces.xml").readText().contains("<dimen name=\"settings_measure\">640dp</dimen>"))
    }

    @Test
    fun theNoneYetBlockUsesTheDottedDrawingAndAddModelAsMain() {
        val page = File(RES_DIR, "layout/page_models.xml").readText()
        assertTrue(page.contains("@drawable/drawing_nothing_yet"))
        val empty = page.substring(page.indexOf("android:id=\"@+id/models_empty\""))
        assertTrue(empty.contains("style=\"@style/Widget.Console.Button\""))
        assertTrue(empty.contains("@string/models_empty_title"))
    }

    @Test
    fun noLayoutOrCodeOffersSelectModelAnyMore() {
        assertFalse(File(RES_DIR, "layout/page_server.xml").readText().contains("select_model"))
        assertFalse(File(RES_DIR, "values/strings_server.xml").readText().contains("Select model"))
    }

    companion object {
        private val RES_DIR = File("src/main/res")
    }
}
