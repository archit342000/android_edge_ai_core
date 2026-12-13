package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The confirm row's states (rule book 7.8, "Asking first, in place"): asking, busy, kept, and one row asking at a time. */
class ConfirmRowPolicyTest {

    @Test
    fun aRestingRowIsNotShown() {
        val look = ConfirmRowPolicy.look(ConfirmRowState.REST)
        assertFalse(look.visible)
        assertFalse(look.verbBusy)
        assertFalse(look.backKeeps)
    }

    @Test
    fun anAskingRowShowsTheQuestionWithBothButtonsOnAndFocusOnKeep() {
        val look = ConfirmRowPolicy.look(ConfirmRowState.ASKING)
        assertTrue(look.visible)
        assertTrue(look.verbEnabled)
        assertTrue(look.keepEnabled)
        assertFalse(look.verbBusy)
        assertTrue("focus lands on Keep", look.focusOnKeep)
        assertTrue("Back keeps", look.backKeeps)
    }

    @Test
    fun aBusyRowSwitchesKeepOffAndTheRedVerbIsBusyKeepingItsOwnLook() {
        val look = ConfirmRowPolicy.look(ConfirmRowState.BUSY)
        assertTrue(look.visible)
        // Corrects AEAC-61: a busy button keeps its own look (rule book 7.1), so the red verb stays red; only Keep takes the off look.
        assertTrue(look.verbEnabled)
        assertFalse(look.keepEnabled)
        assertTrue(look.verbBusy)
        assertFalse("focus does not jump while it works", look.focusOnKeep)
        assertFalse("Back changes nothing while the action runs", look.backKeeps)
    }

    @Test
    fun theBinAsksKeepAndBackGoBackToResting() {
        val asking = ConfirmRowPolicy.ask(ConfirmRowState.REST)
        assertEquals(ConfirmRowState.ASKING, asking)
        assertEquals(ConfirmRowState.REST, ConfirmRowPolicy.keep(asking))
    }

    @Test
    fun theRedVerbRunsTheActionAndFinishingRestsTheRow() {
        val busy = ConfirmRowPolicy.confirm(ConfirmRowState.ASKING)
        assertEquals(ConfirmRowState.BUSY, busy)
        assertEquals(ConfirmRowState.REST, ConfirmRowPolicy.finish(busy))
    }

    @Test
    fun aBusyRowCannotBeKeptOrAskedAgain() {
        assertEquals(ConfirmRowState.BUSY, ConfirmRowPolicy.keep(ConfirmRowState.BUSY))
        assertEquals(ConfirmRowState.BUSY, ConfirmRowPolicy.ask(ConfirmRowState.BUSY))
        assertEquals(ConfirmRowState.BUSY, ConfirmRowPolicy.confirm(ConfirmRowState.BUSY))
    }

    @Test
    fun aRowThatIsNotAskingCannotBeConfirmedOrFinished() {
        assertEquals(ConfirmRowState.REST, ConfirmRowPolicy.confirm(ConfirmRowState.REST))
        assertEquals(ConfirmRowState.REST, ConfirmRowPolicy.keep(ConfirmRowState.REST))
        assertEquals(ConfirmRowState.ASKING, ConfirmRowPolicy.finish(ConfirmRowState.ASKING))
        assertEquals(ConfirmRowState.ASKING, ConfirmRowPolicy.ask(ConfirmRowState.ASKING))
    }

    @Test
    fun onlyOneRowAsksAtATime() {
        val kept = mutableListOf<String>()
        val group = ConfirmRowGroup<String> { kept += it }
        group.ask("a")
        assertSame("a", group.current)
        group.ask("b")
        assertEquals(listOf("a"), kept)
        assertSame("b", group.current)
    }

    @Test
    fun askingAgainOnTheSameRowKeepsNothing() {
        val kept = mutableListOf<String>()
        val group = ConfirmRowGroup<String> { kept += it }
        group.ask("a")
        group.ask("a")
        assertTrue(kept.isEmpty())
    }

    @Test
    fun aRowThatStoppedAskingIsNotKeptWhenTheNextAsks() {
        val kept = mutableListOf<String>()
        val group = ConfirmRowGroup<String> { kept += it }
        group.ask("a")
        group.release("a")
        assertNull(group.current)
        group.ask("b")
        assertTrue(kept.isEmpty())
    }

    @Test
    fun releasingARowThatIsNotTheAskingOneChangesNothing() {
        val group = ConfirmRowGroup<String> { }
        group.ask("a")
        group.release("b")
        assertSame("a", group.current)
    }

    @Test
    fun keepWordIsKeep() {
        assertEquals("Keep", StringResources.get("strings.xml", "confirm_keep"))
    }
}
