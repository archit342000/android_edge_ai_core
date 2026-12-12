package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class EyeLookTest {
    @Test
    fun theEyeIsPlainWhileHiddenAndStruckThroughWhileShown() {
        assertEquals(EyeLook(R.drawable.ic_eye, R.string.show_token), EyeLook.of(shown = false))
        assertEquals(EyeLook(R.drawable.ic_eye_off, R.string.hide_token), EyeLook.of(shown = true))
    }

    @Test
    fun theEyeDrawablesAreTheDesignSetsTwoPixelRoundLines() {
        val library = File("src/main/res/drawable")
        for (name in listOf("ic_eye", "ic_eye_off")) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(library, "$name.xml"))
            assertEquals("$name viewport width", "24", doc.documentElement.getAttribute("android:viewportWidth"))
            assertEquals("$name viewport height", "24", doc.documentElement.getAttribute("android:viewportHeight"))
            val paths = doc.getElementsByTagName("path")
            assertTrue("$name has no path", paths.length > 0)
            for (i in 0 until paths.length) {
                val p = paths.item(i) as org.w3c.dom.Element
                assertEquals("$name stroke", "2", p.getAttribute("android:strokeWidth"))
                assertEquals("$name cap", "round", p.getAttribute("android:strokeLineCap"))
                assertEquals("$name join", "round", p.getAttribute("android:strokeLineJoin"))
            }
        }
        // eye-off is the eye's two shapes struck through by the line from 3,3 to 21,21 (icon-paths.ts).
        val off = File(library, "ic_eye_off.xml").readText()
        assertTrue(off.contains("M3,3l18,18"))
        for ((name, count) in mapOf("ic_eye" to 2, "ic_eye_off" to 3)) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(library, "$name.xml"))
            assertEquals("$name paths (icon-paths.ts)", count, doc.getElementsByTagName("path").length)
        }
    }
}
