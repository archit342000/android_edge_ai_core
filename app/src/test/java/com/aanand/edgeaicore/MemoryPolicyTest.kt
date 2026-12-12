package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MemoryPolicyTest {
    private val gib = 1024L * 1024 * 1024
    private val size = 500L * 1024 * 1024
    private val chat = chatEntry(size = size)
    private val textEmbedding = embeddingEntry(size = size)
    private val mediaEmbedding = embeddingEntry(size = size).copy(inputs = InputModes(text = true, image = true))

    @Test
    fun aChatModelNeedsOneAndAHalfGibPlusATenthOfItsFile() {
        assertEquals(3 * gib / 2 + size / 10, MemoryPolicy.neededBytes(chat))
    }

    @Test
    fun anEmbeddingModelNeedsOnePointTwoTimesItsFileForTextAndTwoPointFiveWithAMediaBackend() {
        assertEquals((size * 1.2).toLong(), MemoryPolicy.neededBytes(textEmbedding))
        assertEquals((size * 2.5).toLong(), MemoryPolicy.neededBytes(mediaEmbedding))
        assertEquals((size * 2.5).toLong(), MemoryPolicy.neededBytes(textEmbedding.copy(inputs = InputModes(text = true, audio = true))))
    }

    @Test
    fun memoryIsShortWhenLessThanTwoAndAHalfGibIsLeftAfterTheNeed() {
        val line = MemoryPolicy.neededBytes(chat) + 5 * gib / 2
        assertTrue(MemoryPolicy.isShort(line - 1, listOf(chat)))
        assertFalse(MemoryPolicy.isShort(line, listOf(chat)))
    }

    @Test
    fun theNeedsOfTheModelsAboutToLoadAreSummed() {
        val both = listOf(chat, textEmbedding)
        val line = MemoryPolicy.neededBytes(chat) + MemoryPolicy.neededBytes(textEmbedding) + 5 * gib / 2
        assertTrue(MemoryPolicy.isShort(line - 1, both))
        assertFalse(MemoryPolicy.isShort(line, both))
        assertFalse(MemoryPolicy.isShort(line - 1, listOf(chat)))
    }

    @Test
    fun aShortLoadIsRefusedWithBothFiguresInBytes() {
        try {
            MemoryPolicy.check(freeBytes = 1_000, entries = listOf(chat))
            fail("expected MemoryShortException")
        } catch (e: MemoryShortException) {
            assertEquals(1_000L, e.freeBytes)
            assertEquals(MemoryPolicy.neededBytes(chat), e.neededBytes)
        }
    }

    @Test
    fun enoughMemoryPasses() {
        MemoryPolicy.check(freeBytes = 64 * gib, entries = listOf(chat, textEmbedding))
    }

    @Test
    fun memAvailableIsReadFromProcMeminfoInBytes() {
        val text = "MemTotal:        8000000 kB\nMemFree:          100000 kB\nMemAvailable:    3145728 kB\nBuffers: 1 kB\n"
        assertEquals(3L * gib, MemoryPolicy.parseMemAvailable(text))
        assertNull(MemoryPolicy.parseMemAvailable("MemTotal: 1 kB\n"))
        assertNull(MemoryPolicy.parseMemAvailable(null))
        assertNull(MemoryPolicy.parseMemAvailable("MemAvailable: lots kB"))
    }
}
