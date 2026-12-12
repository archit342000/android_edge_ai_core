package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test

/** The resources of the rail and navigation-panel frames: the mark, the rail's icons, the menu, the heads and the columns. */
class FrameResourcesTest {
    private fun parse(file: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(RES_DIR, file)).documentElement

    private fun Element.all(tag: String): List<Element> =
        (0 until getElementsByTagName(tag).length).map { getElementsByTagName(tag).item(it) as Element }

    @Test
    fun theMarkIsTheSeventeenDotsOfTheSmallDrawingInTheLitBlue() {
        val paths = parse("drawable/ic_mark.xml").all("path")
        assertEquals(1, paths.size)
        assertEquals("@color/console_led", paths[0].getAttribute("android:fillColor"))
        // Each dot is one closed circle: a move, two arcs and a close.
        assertEquals(17, paths[0].getAttribute("android:pathData").count { it == 'M' })
        assertEquals("24", parse("drawable/ic_mark.xml").getAttribute("android:viewportWidth"))
    }

    @Test
    fun theNavigationIconsAreOutlinesInTheTextColour() {
        for (name in listOf("server", "models", "tokens")) {
            val paths = parse("drawable/ic_nav_$name.xml").all("path")
            assertTrue(name, paths.isNotEmpty())
            for (p in paths) {
                assertEquals(name, "@color/console_fg", p.getAttribute("android:strokeColor"))
                assertEquals(name, "", p.getAttribute("android:fillColor"))
            }
        }
    }

    @Test
    fun oneMenuNamesTheThreeItemsWithTheBoltTheLayersAndTheKeyOnEveryFrame() {
        val items = parse("menu/bottom_nav_menu.xml").all("item")
        assertEquals(listOf("@+id/nav_server", "@+id/nav_models", "@+id/nav_tokens"), items.map { it.getAttribute("android:id") })
        assertEquals(
            listOf("@drawable/ic_nav_server", "@drawable/ic_nav_models", "@drawable/ic_nav_tokens"),
            items.map { it.getAttribute("android:icon") },
        )
        assertFalse("a second menu for the wide frames", File(RES_DIR, "menu-w600dp").exists())
        // The bolt of the hand-off (icon zap), not the two stacked units the phone bar drew before.
        assertTrue(File(RES_DIR, "drawable/ic_nav_server.xml").readText().contains("M13,2L4,14h7l-1,8l9,-12h-7z"))
        // The layers (icon layers, kit.mjs at fd470f6) and the key (icon key) of the hand-off.
        assertTrue(File(RES_DIR, "drawable/ic_nav_models.xml").readText().contains("M12 3 3 8l9 5 9-5zM3 13l9 5 9-5"))
        assertFalse(File(RES_DIR, "drawable/ic_nav_backend.xml").exists())
        assertTrue(File(RES_DIR, "drawable/ic_nav_tokens.xml").readText().contains("M15,4a5,5 0 1,0 0,10a5,5 0 0,0 0,-10z"))
        // The kind icon comes before the model's name on the Server model row.
        val page = File(RES_DIR, "layout/page_server.xml").readText()
        val row = page.substring(page.indexOf("android:id=\"@+id/row_model\""))
        assertTrue(row.indexOf("@drawable/ic_kind_chat") in 0 until row.indexOf("@+id/tv_model_path"))
    }

    @Test
    fun theFramesTakeTheirHeads() {
        assertTrue(File(RES_DIR, "layout-w600dp/activity_main.xml").readText().contains("app:headerLayout=\"@layout/rail_head\""))
        assertTrue(File(RES_DIR, "layout-w1024dp/activity_main.xml").readText().contains("app:headerLayout=\"@layout/panel_head\""))
        assertTrue(File(RES_DIR, "layout/panel_head.xml").readText().contains("@string/app_name"))
    }

    @Test
    fun theColumnsAreAsWideAsTheHandOffSays() {
        assertTrue(File(RES_DIR, "layout/page_server.xml").readText().contains("@dimen/server_measure"))
        assertTrue(File(RES_DIR, "layout/page_tokens.xml").readText().contains("@dimen/console_measure"))
        // Settings are never wider than 40rem (rule book 2.3), inside the hand-off's 44rem at most.
        assertTrue(File(RES_DIR, "layout/page_backend.xml").readText().contains("@dimen/settings_measure"))
    }

    companion object {
        private val RES_DIR = File("src/main/res")
    }
}
