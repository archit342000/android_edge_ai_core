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

    // Gemma-like chat model: 2.6 GB file, needs 1.5 GiB + 10% of the file.
    private val gemma = chatEntry(size = 2_600_000_000L)

    @Test
    fun theReserveIsThreeGibOrAThirdAndAHalfOfRam() {
        assertEquals(3 * gib, MemoryPolicy.reserveBytes(8 * gib))
        assertEquals((16 * gib * 0.35).toLong(), MemoryPolicy.reserveBytes(16 * gib))
        assertEquals(3 * gib, MemoryPolicy.reserveBytes(4 * gib))
    }

    @Test
    fun theRefusalLineSitsAtTotalLessReserveOn8And16Gib() {
        for (total in listOf(8 * gib, 16 * gib)) {
            val room = MemoryPolicy.budgetBytes(total)
            val big = chatEntry(size = ((room - 3 * gib / 2) * 10)) // needs exactly room
            assertEquals(room, MemoryPolicy.neededBytes(big))
            assertFalse(MemoryPolicy.cannotFit(total, emptyList(), listOf(big)))
            assertTrue(MemoryPolicy.cannotFit(total, emptyList(), listOf(big.copy(sizeBytes = big.sizeBytes + 20))))
        }
    }

    @Test
    fun aPhoneWith16GibTakesGemmaAndTheEmbedderTogetherAtAnyAvailableFigure() {
        MemoryPolicy.check(16 * gib, emptyList(), listOf(gemma, textEmbedding))
        MemoryPolicy.check(16 * gib, listOf(textEmbedding), listOf(gemma))
    }

    @Test
    fun aModelTooBigForAn8GibPhoneIsRefusedAndFitsOn16() {
        val heavy = chatEntry(size = 40_000_000_000L) // needs about 5.4 GiB
        assertTrue(MemoryPolicy.cannotFit(8 * gib, emptyList(), listOf(heavy)))
        assertFalse(MemoryPolicy.cannotFit(16 * gib, emptyList(), listOf(heavy)))
    }

    @Test
    fun modelsAlreadyLoadedCountAgainstTheRoom() {
        val room = MemoryPolicy.roomBytes(8 * gib, listOf(gemma))
        assertEquals(MemoryPolicy.budgetBytes(8 * gib) - MemoryPolicy.neededBytes(gemma), room)
        assertTrue(MemoryPolicy.cannotFit(8 * gib, listOf(gemma, gemma), listOf(gemma)))
    }

    @Test
    fun theWarningLineIsNeedAboveAvailableLessTheMargin() {
        for (total in listOf(8 * gib, 16 * gib)) {
            val margin = MemoryPolicy.warnMarginBytes(total)
            val line = MemoryPolicy.neededBytes(gemma) + margin
            assertFalse(MemoryPolicy.warns(line, total, listOf(gemma)))
            assertTrue(MemoryPolicy.warns(line - 1, total, listOf(gemma)))
        }
        assertEquals(gib, MemoryPolicy.warnMarginBytes(8 * gib))
        assertEquals((16 * gib * 0.08).toLong(), MemoryPolicy.warnMarginBytes(16 * gib))
    }

    @Test
    fun thePhoneInTheBugReportWarnsButIsNotRefused() {
        val total = 16_300_000_000L
        val available = 1_700_000_000L
        assertFalse(MemoryPolicy.cannotFit(total, listOf(textEmbedding), listOf(gemma)))
        assertTrue(MemoryPolicy.warns(available, total, listOf(gemma)))
    }

    @Test
    fun aRefusalCarriesTheRoomAndTheNeed() {
        try {
            MemoryPolicy.check(totalBytes = 4 * gib, loaded = emptyList(), entries = listOf(chat))
            fail("expected MemoryShortException")
        } catch (e: MemoryShortException) {
            assertEquals(MemoryPolicy.roomBytes(4 * gib, emptyList()), e.freeBytes)
            assertEquals(MemoryPolicy.neededBytes(chat), e.neededBytes)
        }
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
