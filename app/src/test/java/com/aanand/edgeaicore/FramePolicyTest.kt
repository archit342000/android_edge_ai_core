package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class FramePolicyTest {
    @Test
    fun theNavigationPieceIsSolidOnServerOnly() {
        assertEquals(listOf(true, false, false), Page.entries.map { FramePolicy.navSolid(it) })
    }

    @Test
    fun theHeaderIsBareOnServerOnly() {
        assertEquals(listOf(true, false, false), Page.entries.map { FramePolicy.headerBare(it) })
    }

    @Test
    fun theHeaderShowsTheStatusOnlyOnReadingTabsAtComputerWidth() {
        assertEquals(listOf(false, true, true), Page.entries.map { FramePolicy.headerShowsStatus(computerFrame = true, page = it) })
        assertEquals(listOf(false, false, false), Page.entries.map { FramePolicy.headerShowsStatus(computerFrame = false, page = it) })
    }

    @Test
    fun theStatusAndABareHeaderNeverMeet() {
        for (computer in listOf(true, false)) for (page in Page.entries) {
            assertEquals(false, FramePolicy.headerBare(page) && FramePolicy.headerShowsStatus(computer, page))
        }
    }
}
