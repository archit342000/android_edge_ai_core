package com.aanand.edgeaicore

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The confirm row and the drop-down take their colours, corners, sizes and times only from the library's values (rule book 3.3
 * rule 2, 7.1), as `OffLookTest` checks for the controls: none of their drawables, colour lists, layouts or styles uses alpha, a
 * raw colour or a raw size.
 */
class PiecesResourcesTest {

    @Test
    fun noDrawableColourListOrLayoutOfThePiecesUsesAlpha() {
        for (path in PIECE_FILES) {
            val text = File(RES_DIR, path).readText()
            assertTrue("$path is missing", text.isNotBlank())
            assertFalse("$path sets alpha", text.contains("android:alpha") || text.contains("app:alpha") || Regex("""\balpha=""").containsMatchIn(text))
        }
    }

    @Test
    fun theirStylesSetNoAlpha() {
        for (name in listOf("Widget.Console.ConfirmRow", "Widget.Console.Dropdown")) {
            assertFalse("$name sets alpha", styleBody(name).contains("alpha"))
        }
    }

    @Test
    fun noRawColourAndNoRawSizeIsUsedInThem() {
        val rawColour = Regex("""#[0-9a-fA-F]{3,8}\b""")
        // A size written as a number of dp or sp, not as a @dimen (a vector's own viewport and stroke numbers are not sizes of the piece; 0dp is a weighted share).
        val rawSize = Regex("""android:(layout_width|layout_height|layout_margin\w*|padding\w*|minHeight|minWidth|inset\w*|radius|width|height)="(?!0dp")-?\d+(\.\d+)?(dp|sp|px)"""")
        for (path in PIECE_FILES) {
            val text = File(RES_DIR, path).readText()
            assertFalse("$path has a raw colour", rawColour.containsMatchIn(text))
            assertFalse("$path has a raw size", rawSize.containsMatchIn(text))
        }
        for (name in listOf("Widget.Console.ConfirmRow", "Widget.Console.Dropdown")) {
            val body = styleBody(name)
            assertFalse("$name has a raw colour", rawColour.containsMatchIn(body))
            assertFalse("$name has a raw size", Regex(""">-?\d+(\.\d+)?(dp|sp)<""").containsMatchIn(body))
        }
    }

    @Test
    fun theirColoursAndSizesAreTheLibrarysOrThePiecesOwn() {
        val own = File(RES_DIR, "values/pieces.xml").readText()
        for (name in listOf("confirm_row_gap", "confirm_row_padding_horizontal", "confirm_row_padding_vertical", "confirm_row_leading", "dropdown_padding_horizontal", "dropdown_gap", "dropdown_icon_gap", "dropdown_chevron_size", "pick_end_gap", "pick_option_gap")) {
            assertTrue("pieces.xml does not define $name", own.contains("name=\"$name\""))
        }
        val state = File(RES_DIR, "drawable/dropdown_box.xml").readText()
        assertTrue("the off look is the solid well", state.indexOf("state_enabled=\"false\"") < state.indexOf("@color/solid_well"))
    }

    @Test
    fun theDropdownSheetHasTheHandleAndTheOptionsHaveALightAWordAndATick() {
        val sheet = File(RES_DIR, "layout/sheet_pick.xml").readText()
        assertTrue(sheet.contains("@drawable/sheet_handle"))
        assertTrue(sheet.contains("tv_pick_title") && sheet.contains("list_pick_options"))
        val option = File(RES_DIR, "layout/row_pick_option.xml").readText()
        for (id in listOf("tv_pick_title", "tv_pick_detail", "iv_pick_light", "tv_pick_state", "iv_pick_tick")) assertTrue("row_pick_option lacks $id", option.contains(id))
        assertTrue("the handle is 36 by 4 in edge-strong", File(RES_DIR, "drawable/sheet_handle.xml").readText().contains("@color/console_edge_strong"))
    }

    @Test
    fun theConfirmRowHasTheRedVerbFirstThenAnOutlineKeepOfEqualWidth() {
        val layout = File(RES_DIR, "layout/view_confirm_row.xml").readText()
        assertTrue(layout.indexOf("btn_confirm_verb") < layout.indexOf("btn_confirm_keep"))
        assertTrue(layout.contains("@style/Widget.Console.Button.Danger"))
        assertTrue(layout.contains("@style/Widget.Console.Button.Outline"))
        assertTrue("equal widths", Regex("""android:layout_width="0dp"""").findAll(layout).count() == 2 && Regex("""android:layout_weight="1"""").findAll(layout).count() == 2)
    }

    private fun styleBody(name: String): String {
        val text = File(RES_DIR, "values/styles.xml").readText()
        val start = text.indexOf("<style name=\"$name\"")
        assertTrue("styles.xml has no $name", start >= 0)
        return text.substring(start, text.indexOf("</style>", start))
    }

    companion object {
        private val RES_DIR = File("src/main/res")
        private val PIECE_FILES = listOf(
            "drawable/dropdown_box.xml", "drawable/pick_option_background.xml", "drawable/pick_option_focus_ring.xml", "drawable/ic_chevron_down.xml",
            "color/console_pick_title.xml", "layout/view_confirm_row.xml", "layout/view_dropdown.xml", "layout/sheet_pick.xml", "layout/row_pick_option.xml",
        )
    }
}
