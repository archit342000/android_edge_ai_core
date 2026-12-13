package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class FramePolicyTest {
    @Test
    fun theNavigationPieceIsSolidOnTheOpenServerOnly() {
        assertEquals(listOf(true, false, false, false, false), Page.entries.map { FramePolicy.navSolid(it) })
    }

    @Test
    fun theHeaderIsBareOnTheOpenServerOnly() {
        assertEquals(listOf(true, false, false, false, false), Page.entries.map { FramePolicy.headerBare(it) })
    }

    @Test
    fun theHeaderShowsTheStatusOnlyOnBackendAndTokensAtComputerWidth() {
        assertEquals(listOf(false, false, false, true, true), Page.entries.map { FramePolicy.headerShowsStatus(computerFrame = true, page = it) })
        assertEquals(listOf(false, false, false, false, false), Page.entries.map { FramePolicy.headerShowsStatus(computerFrame = false, page = it) })
    }

    @Test
    fun courierPageIsAReadingPageWithItsOwnStateLineAndNoStatusInTheHeader() {
        assertEquals(false, FramePolicy.navSolid(Page.COURIER))
        assertEquals(false, FramePolicy.headerBare(Page.COURIER))
        assertEquals(false, FramePolicy.headerShowsStatus(computerFrame = true, page = Page.COURIER))
    }

    @Test
    fun theTickRuleShowsUnderEveryReadingHeaderAtComputerWidthAndNeverOnTheOpenServerOrBelow() {
        assertEquals(
            listOf(false, false, true, true, true),
            Page.entries.map { FramePolicy.headerShowsTickRule(computerFrame = true, page = it) },
        )
        assertEquals(List(5) { false }, Page.entries.map { FramePolicy.headerShowsTickRule(computerFrame = false, page = it) })
    }

    @Test
    fun theServerColumnIsTheReadingColumnOnlyWithTestsAndLogsOpen() {
        assertEquals(FramePolicy.Measure.OPEN_SCREEN, FramePolicy.serverColumnMeasure(reading = false))
        assertEquals(FramePolicy.Measure.READING, FramePolicy.serverColumnMeasure(reading = true))
    }

    @Test
    fun aColumnIsCentredInAWiderPanelAndKeepsTheLeastPaddingInANarrowOne() {
        assertEquals(36, FramePolicy.columnInset(width = 712, column = 640, minInset = 36))
        assertEquals(100, FramePolicy.columnInset(width = 840, column = 640, minInset = 36))
        assertEquals(16, FramePolicy.columnInset(width = 400, column = 640, minInset = 16))
    }

    @Test
    fun theStatusAndABareHeaderNeverMeet() {
        for (computer in listOf(true, false)) for (page in Page.entries) {
            assertEquals(false, FramePolicy.headerBare(page) && FramePolicy.headerShowsStatus(computer, page))
        }
    }
}
