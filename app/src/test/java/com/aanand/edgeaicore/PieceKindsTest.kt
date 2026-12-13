package com.aanand.edgeaicore

import dev.architanand.console.views.R as ConsoleR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The kinds of notice and brief message, and the resources they name (rule book 7.11; the library's `ui-notice` and `Toast`). */
class PieceKindsTest {

    @Test
    fun aBadNoticeHasTheRedLightAndTheBadEdge() {
        assertEquals(ConsoleR.color.console_bad, NoticeKind.BAD.light)
        assertEquals(R.drawable.notice_background_bad, NoticeKind.BAD.background)
        val background = drawable("notice_background_bad")
        assertTrue("a bad notice is solid", background.contains("?attr/consolePop"))
        assertTrue("a bad notice has the bad edge", background.contains("@color/console_notice_bad_edge"))
        val edge = File(RES_DIR, "color/console_notice_bad_edge.xml").readText()
        assertTrue("the bad edge is the bad colour", edge.contains("@color/console_bad"))
        assertTrue("the bad edge is at 45%", edge.contains("@dimen/notice_bad_edge_mix"))
    }

    @Test
    fun aWarnNoticeHasTheAmberLightAndThePanelEdge() {
        assertEquals(ConsoleR.color.console_warn, NoticeKind.WARN.light)
        assertEquals(R.drawable.notice_background, NoticeKind.WARN.background)
        val background = drawable("notice_background")
        assertTrue("a warn notice is solid", background.contains("?attr/consolePop"))
        assertTrue("a warn notice has the panel edge", background.contains("@color/console_edge\""))
    }

    @Test
    fun aDoneBriefHasTheGreenTickAndAnyOtherTheBlueInfoMark() {
        assertEquals(R.drawable.ic_check, BriefKind.DONE.icon)
        assertEquals(ConsoleR.color.console_ok, BriefKind.DONE.iconColour)
        assertEquals(R.drawable.ic_info, BriefKind.INFO.icon)
        assertEquals(ConsoleR.color.console_led, BriefKind.INFO.iconColour)
        // ConsoleIcons.Check and ConsoleIcons.Info (android/compose): the tick, and a ring with a line and a dot.
        assertTrue(drawable("ic_check").contains("M5,12.5L9.5,17L19,7.5"))
        assertTrue(drawable("ic_info").contains("M3,12a9,9 0,1 1,18 0a9,9 0,1 1,-18 0zM12,11L12,16.5M12,7.5L12.01,7.5"))
    }

    private fun drawable(name: String) = File(RES_DIR, "drawable/$name.xml").readText()

    companion object {
        private val RES_DIR = File("src/main/res")
    }

    @Test
    fun anInfoNoticeIsThePlainNoticeWithTheLightsOwnColour() {
        assertEquals(ConsoleR.color.console_led, NoticeKind.INFO.light)
        assertEquals(R.drawable.notice_background, NoticeKind.INFO.background)
    }
}
