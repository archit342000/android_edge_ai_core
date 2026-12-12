package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoadReadingTest {
    private val withModels = StringResources.get(STRINGS, "log_load")
    private val totalOnly = StringResources.get(STRINGS, "log_load_total")
    private val unreadable = StringResources.get(STRINGS, "log_load_unreadable")

    private fun line(body: String) = LoadReading.logLine(body, withModels, totalOnly, unreadable)

    @Test
    fun theAnswerReadsAsTheTotalAndTheCountOfEachModel() {
        assertEquals(
            "Requests running: 0 (gemma-4-e4b 0, embeddinggemma-2-740m 0)",
            line("""{"load":0,"models":{"gemma-4-e4b":0,"embeddinggemma-2-740m":0}}""")
        )
        assertEquals("Requests running: 1 (a 1, b 0)", line("""{"load":1,"models":{"a":1,"b":0}}"""))
        assertEquals(LoadReading(1, linkedMapOf("a" to 1, "b" to 0)), LoadReading.parse("""{"load":1,"models":{"a":1,"b":0}}"""))
    }

    @Test
    fun theOrderOfTheModelsIsKept() {
        assertEquals(listOf("z", "a", "m"), LoadReading.parse("""{"load":0,"models":{"z":0,"a":0,"m":0}}""")!!.models.keys.toList())
    }

    @Test
    fun anAnswerWithoutModelsShowsTheTotalAlone() {
        assertEquals("Requests running: 3", line("""{"load":3}"""))
        assertEquals("Requests running: 3", line("""{"load":3,"models":{}}"""))
        assertEquals("Requests running: 3", line("""{"load":3,"models":[1]}"""))
        assertEquals("Requests running: 3 (a 2)", line("""{"load":3,"models":{"a":2,"b":"x"}}"""))
    }

    @Test
    fun anAnswerThatCannotBeReadIsShownAsItCame() {
        for (body in listOf("not json", "[1]", """{"models":{"a":1}}""", """{"load":"1"}""", """{"load":1.5}""", "")) {
            assertNull(body, LoadReading.parse(body))
            assertEquals("Load check: $body", line(body))
        }
    }

    companion object {
        private const val STRINGS = "strings_tests.xml"
    }
}
