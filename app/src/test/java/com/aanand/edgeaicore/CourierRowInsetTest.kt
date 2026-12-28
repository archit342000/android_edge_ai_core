package com.aanand.edgeaicore

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The Courier row in the Server tab's box starts at the same inset as the rows beside it (AEAC-72). */
class CourierRowInsetTest {
    @Test
    fun theCourierRowStartsAtTheSameInsetAsTheRowsBesideIt() {
        val row = File("src/main/res/layout/page_server.xml").readText().substringAfter("""android:id="@+id/row_courier"""").substringBefore("</LinearLayout>")
        assertTrue(row.contains("""android:paddingStart="@dimen/rows_padding_horizontal""""))
        assertTrue(row.contains("""android:paddingEnd="@dimen/rows_padding_horizontal""""))
    }
}
