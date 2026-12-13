package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The notice's light sits on the first line of its words, at that line's middle, however many lines there are (drawings: `fail()`). */
class NoticeLightTest {
    private val res = File("src/main/res")
    private fun dimen(name: String): Double =
        Regex("""<dimen name="$name">([0-9.]+)[a-z]+</dimen>""").find(File(res, "values/pieces.xml").readText())!!.groupValues[1].toDouble()

    @Test
    fun theLightIsInsetToTheMiddleOfOneBodyLine() {
        // the light is 7 (console_status_light) and a body line is line_height_body
        assertEquals((dimen("line_height_body") - 7.0) / 2, dimen("notice_light_top"), 0.0)
        assertTrue(File(res, "drawable/notice_light.xml").readText().contains("""android:insetTop="@dimen/notice_light_top""""))
    }

    @Test
    fun theNoticesWordsAreTopAlignedSoTheLightStaysOnTheFirstLine() {
        val layout = File(res, "layout/view_notice.xml").readText()
        assertTrue(layout.contains("""android:gravity="top""""))
        assertTrue(!layout.contains("""android:gravity="center_vertical""""))
    }

    @Test
    fun theCourierRowStartsAtTheSameInsetAsTheRowsBesideIt() {
        val row = File(res, "layout/page_server.xml").readText().substringAfter("""android:id="@+id/row_courier"""").substringBefore("</LinearLayout>")
        assertTrue(row.contains("""android:paddingStart="@dimen/rows_padding_horizontal""""))
        assertTrue(row.contains("""android:paddingEnd="@dimen/rows_padding_horizontal""""))
    }
}
