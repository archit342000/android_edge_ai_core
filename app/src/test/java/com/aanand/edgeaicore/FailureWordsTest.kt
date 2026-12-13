package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The words of the failure notices of the hand-off screens server-failed and server-partfail (design `docs/apps/edge.md`). */
class FailureWordsTest {
    private val strings: Map<String, String> by lazy {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings_server.xml"))
        val nodes = doc.getElementsByTagName("string")
        (0 until nodes.length).associate { (nodes.item(it) as Element).let { e -> e.getAttribute("name") to e.textContent } }
    }

    @Test
    fun theSentencesAreTheDesignSessionsAndNeverSayTheModel() {
        assertEquals("These models do not fit in this phone’s memory together. Unload one, then try again.", strings["failed_all_memory"])
        // The headline's line already reads "No model could load": the notice does not open with the same words.
        assertEquals("Each one says why below. Try again when you have changed something.", strings["failed_all_differ"])
        assertEquals("No model could load", strings["hero_none_loaded"])
        assertFalse(strings.getValue("failed_all_differ").startsWith(strings.getValue("hero_none_loaded")))
        assertEquals("Some models couldn’t load. Each one says why below. Try again when you have changed something.", strings["partfail_some_differ"])
        for (name in listOf("failed_all_memory", "failed_all_other", "failed_all_differ", "partfail_some_memory", "partfail_some_other", "partfail_some_differ")) {
            assertFalse(name, strings.getValue(name).contains("the model", ignoreCase = true))
        }
    }
}
