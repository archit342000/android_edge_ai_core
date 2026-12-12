package com.aanand.edgeaicore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TempVideoFileTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun dir() = File(tmp.root, "video")

    @Test
    fun theFileHoldsTheBytesInsideTheBlockAndIsGoneAfterIt() {
        var seen: File? = null
        val result = TempVideoFile.use(byteArrayOf(1, 2, 3), dir()) { file ->
            seen = file
            assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
            assertTrue(file.name.startsWith(TempVideoFile.PREFIX) && file.name.endsWith(TempVideoFile.SUFFIX))
            "done"
        }
        assertEquals("done", result)
        assertFalse(seen!!.exists())
        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun theFileIsGoneAlsoWhenTheBlockThrows() {
        var seen: File? = null
        try {
            TempVideoFile.use(byteArrayOf(1), dir()) { file ->
                seen = file
                throw IllegalStateException("boom")
            }
        } catch (e: IllegalStateException) {
            // expected
        }
        assertFalse(seen!!.exists())
        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun purgeRemovesOnlyOldFilesOfItsOwnNaming() {
        dir().mkdirs()
        val now = 10_000_000L
        val old = File(dir(), "video-1.mp4").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 11 * 60 * 1000) }
        val fresh = File(dir(), "video-2.mp4").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 60 * 1000) }
        val other = File(dir(), "notes.txt").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 60 * 60 * 1000) }
        assertEquals(1, TempVideoFile.purgeStale(dir(), now))
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertTrue(other.exists())
    }

    @Test
    fun purgeOfAMissingFolderDoesNothing() {
        assertEquals(0, TempVideoFile.purgeStale(File(tmp.root, "never-made"), 1L))
    }
}
