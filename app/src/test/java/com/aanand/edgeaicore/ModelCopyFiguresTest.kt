package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelCopyFiguresTest {
    // Counted in 1000s (design ruling): a 484,622,336-byte file is 485 MB.
    private val gb = 1000L * 1000 * 1000
    private val mb = 1000L * 1000

    @Test
    fun aLargeFileIsInGigabytesWithOneDecimal() {
        assertEquals("3.6 GB", ModelCopyFigures.size((3.6 * gb).toLong()))
    }

    @Test
    fun aSmallFileIsInWholeMegabytesOrKilobytes() {
        assertEquals("512 MB", ModelCopyFigures.size(512 * mb))
        assertEquals("3 KB", ModelCopyFigures.size(3 * 1000L))
        assertEquals("485 MB", ModelCopyFigures.size(484_622_336L))
    }

    @Test
    fun theProgressIsInTheUnitOfTheTotal() {
        assertEquals("2.1 of 3.6 GB", ModelCopyFigures.progress((2.1 * gb).toLong(), (3.6 * gb).toLong()))
        assertEquals("100 of 512 MB", ModelCopyFigures.progress(100 * mb, 512 * mb))
    }

    @Test
    fun aCopyPastItsTotalStopsAtTheTotalAndAnUnknownTotalShowsWhatIsCopied() {
        assertEquals("1.0 of 1.0 GB", ModelCopyFigures.progress(2 * gb, gb))
        assertEquals("200 MB", ModelCopyFigures.progress(200 * mb, -1))
    }

    @Test
    fun justUnderAGigabyteRoundsUpToOneGigabyteNotTo1024Megabytes() {
        assertEquals("1.0 GB", ModelCopyFigures.size(gb - 100_000))
    }

    /** Follows `server`: sizes count in 1000s, as the download page does. */
    @Test
    fun theUnitsAreThousandsAtTheirBoundaries() {
        assertEquals("1 MB", ModelCopyFigures.size(999_999))
        assertEquals("1 MB", ModelCopyFigures.size(1_000_000))
        assertEquals("1.0 GB", ModelCopyFigures.size(999_999_999))
        assertEquals("1.0 GB", ModelCopyFigures.size(1_000_000_000))
        assertEquals("485 MB", ModelCopyFigures.size(484_622_336))
        assertEquals("1 KB", ModelCopyFigures.size(1))
    }
}
