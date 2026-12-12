package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The List models line: "gemma-4-e4b (chat), embeddinggemma-2-740m (embedding)" (hand-off screen `tests-embedding`). */
class ModelListReadingTest {
    private val body = """{"object":"list","data":[{"id":"gemma-4-e4b","object":"model","kind":"chat"},{"id":"embeddinggemma-2-740m","object":"model","kind":"embedding"}]}"""

    @Test
    fun everyModelIsNamedWithItsKindInTheServersOrder() {
        assertEquals(listOf("gemma-4-e4b (chat)", "embeddinggemma-2-740m (embedding)"), ModelListReading.parse(body))
        assertEquals(
            "List models: gemma-4-e4b (chat), embeddinggemma-2-740m (embedding)",
            ModelListReading.logLine(body, "List models: %1\$s", "List models: none", "List models: %1\$s"),
        )
    }

    @Test
    fun anEmptyListSaysNone() {
        assertEquals("List models: none", ModelListReading.logLine("""{"object":"list","data":[]}""", "List models: %1\$s", "List models: none", "x %1\$s"))
    }

    @Test
    fun anEntryWithoutAnIdMakesTheAnswerUnreadableNotEmpty() {
        assertNull(ModelListReading.parse("""{"data":[{"object":"model"}]}"""))
        assertNull(ModelListReading.parse("""{"data":["x"]}"""))
        assertEquals("unreadable", ModelListReading.logLine("""{"data":[{"object":"model"}]}""", "L %1\$s", "none", "unreadable"))
    }

    @Test
    fun anAnswerThatIsNotAListIsLoggedBySizeNeverByText() {
        assertNull(ModelListReading.parse("""{"error":1}"""))
        assertEquals("List models: unreadable, 4 bytes", ModelListReading.logLine("oops", "L %1\$s", "none", "List models: unreadable, %1\$d bytes"))
    }
}
