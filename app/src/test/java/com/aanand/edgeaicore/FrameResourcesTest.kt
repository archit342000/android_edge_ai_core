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
        // The kind's icon comes before the model's id on a row of the Server model box (follows `server`: the chip is the kind now).
        val row = File(RES_DIR, "layout/row_server_model.xml").readText()
        assertTrue(row.indexOf("@+id/iv_model_kind") in 0 until row.indexOf("@+id/tv_model_id"))
    }

    @Test
    fun theFramesTakeTheirHeads() {
        assertTrue(File(RES_DIR, "layout-w600dp/activity_main.xml").readText().contains("app:headerLayout=\"@layout/rail_head\""))
        assertTrue(File(RES_DIR, "layout-w1024dp/activity_main.xml").readText().contains("app:headerLayout=\"@layout/panel_head\""))
        assertTrue(File(RES_DIR, "layout/panel_head.xml").readText().contains("@string/app_name"))
    }

    /**
     * Follows `server-rail`, `tests-rail` and `models-wide` (CAR-2): a reading panel runs the full width of the content and its words are one
     * column of 640 dp (the open Server column 32rem), centred by `ReadingColumn` from `FramePolicy.columnInset`, so no page caps its panel.
     */
    @Test
    fun theColumnsAreAsWideAsTheHandOffSays() {
        assertEquals("512dp", dimen("server_measure"))
        // Settings are never wider than 40rem (rule book 2.3): the reading column, for Tokens, Models, a model's page and Server with Tests and logs open.
        assertEquals("640dp", dimen("settings_measure"))
        for (page in listOf("page_server", "page_tokens", "page_model", "page_models", "page_courier")) {
            assertFalse(page, File(RES_DIR, "layout/$page.xml").readText().contains("layout_constraintWidth_max"))
        }
        // The column's width is read from these dimens in code.
        assertTrue(File("src/main/java/com/aanand/edgeaicore/ServerTab.kt").readText().contains("R.dimen.server_measure"))
        assertTrue(File("src/main/java/com/aanand/edgeaicore/ServerTab.kt").readText().contains("R.dimen.settings_measure"))
        assertTrue(File("src/main/java/com/aanand/edgeaicore/MainActivity.kt").readText().contains("R.dimen.settings_measure"))
        // Each reading panel is centred in the 640 dp column by ReadingColumn (the page's side padding is the least it ever has), on both frames.
        val main = File("src/main/java/com/aanand/edgeaicore/MainActivity.kt").readText()
        for (panel in listOf("models_panel", "model_panel", "tokens_panel", "courier_panel")) {
            assertTrue(panel, main.contains("R.id.$panel"))
            assertTrue(panel, File(RES_DIR, "layout/page_${panel.removeSuffix("_panel")}.xml").readText().contains("@+id/$panel"))
        }
        // The loop that gives each of the four panels its column (the ids also appear in fillToBottom, so the list itself is checked).
        assertTrue(main.contains("listOf(R.id.models_panel, R.id.model_panel, R.id.tokens_panel, R.id.courier_panel)"))
        assertTrue(main.contains("ReadingColumn.attach"))
        for (frame in listOf("layout-w600dp", "layout-w1024dp")) {
            val text = File(RES_DIR, "$frame/activity_main.xml").readText()
            for (page in listOf("page_server", "page_models", "page_model", "page_tokens", "page_courier")) assertTrue("$frame $page", text.contains("@layout/$page"))
        }
    }

    private fun dimen(name: String): String? =
        parse("values/pieces.xml").all("dimen").firstOrNull { it.getAttribute("name") == name }?.textContent

    private fun styleItem(style: String, item: String): String? =
        parse("values/styles.xml").all("style").first { it.getAttribute("name") == style }
            .all("item").firstOrNull { it.getAttribute("name") == item }?.textContent

    @Test
    fun aRailTileIsFortyEightSquare() {
        assertEquals("48dp", dimen("rail_tile"))
        assertEquals("@dimen/rail_tile", styleItem("Widget.Console.NavIndicator.Rail", "android:width"))
        assertEquals("@dimen/rail_tile", styleItem("Widget.Console.NavIndicator.Rail", "android:height"))
        // The item is its tile alone (Material's own 2 dp above and below are the only gap: 52 apart, measured on the device).
        assertEquals("@dimen/nav_item_inset_none", styleItem("Widget.Console.Rail", "itemPaddingTop"))
        assertEquals("@dimen/nav_item_inset_none", styleItem("Widget.Console.Rail", "itemPaddingBottom"))
        assertEquals("@dimen/rail_tile", styleItem("Widget.Console.Rail", "itemMinHeight"))
    }

    @Test
    fun aFocusedRailTabShowsItsWholeRingAboveTheCheckedTile() {
        // The ring is the tab's foreground (a child, the checked tile, covers a background), the same outline as the other tabs' ring.
        val ring = parse("drawable/nav_rail_focus_ring.xml")
        assertEquals("true", ring.all("item").single().getAttribute("android:state_focused"))
        assertEquals("@dimen/focus_ring_width", ring.all("stroke").single().getAttribute("android:width"))
        assertEquals("@dimen/focus_ring_offset", ring.all("inset").single().getAttribute("android:inset"))
        val main = File("src/main/java/com/aanand/edgeaicore/MainActivity.kt").readText()
        assertTrue(main.contains("it.foreground = ContextCompat.getDrawable(this, R.drawable.nav_rail_focus_ring)"))
    }

    @Test
    fun aPanelRowIsAsTallAsAPhoneControl() {
        // Android reads a view's android:theme from its tag, so the panel itself names the overlay.
        assertTrue(File(RES_DIR, "layout-w1024dp/activity_main.xml").readText().contains("android:theme=\"@style/ThemeOverlay.Console.NavPanel\""))
        val overlay = parse("values/themes.xml").all("style").first { it.getAttribute("name") == "ThemeOverlay.Console.NavPanel" }
        assertEquals("@dimen/piece_touch", overlay.all("item").first { it.getAttribute("name") == "listPreferredItemHeightSmall" }.textContent)
        assertEquals("@dimen/console_touch_phone", parse("values/pieces.xml").all("dimen").first { it.getAttribute("name") == "piece_touch" }.textContent)
    }

    companion object {
        private val RES_DIR = File("src/main/res")
    }
}
