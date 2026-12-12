package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextPanelTest {
    private fun reading(declared: Int?, dynamic: Boolean, requested: Int?, effective: Int?, id: String = "gemma") =
        ContextReading(id, declared, dynamic, requested, effective)

    private fun ready(reading: ContextReading?) = ServerStatusSnapshot(StatusReason.RUNNING, "ready", reading)

    @Test
    fun nothingShowsUnlessTheServerIsReady() {
        val r = reading(4096, false, 2048, 2048)
        for (reason in StatusReason.entries.filter { it.kind != ServerStatus.READY }) {
            assertNull(reason.name, ContextPanel.server(ServerStatusSnapshot(reason, "x", r)))
        }
    }

    @Test
    fun theNoteIsCheckedAgainstTheReadingOnlyWhileReady() {
        val r = reading(4096, false, 2048, 2048)
        assertEquals(r, ContextPanel.noteReading(ready(r)))
        assertNull(ContextPanel.noteReading(ready(null)))
        for (reason in StatusReason.entries.filter { it.kind != ServerStatus.READY }) {
            assertNull(reason.name, ContextPanel.noteReading(ServerStatusSnapshot(reason, "x", r)))
        }
    }

    @Test
    fun aReadyServerWithoutAReadingShowsNothing() {
        assertNull(ContextPanel.server(ready(null)))
    }

    @Test
    fun aClampedSizeShowsTheContextTheEngineReceived() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(4096, false, 10_000, 4096))))
        assertEquals(ServerContext("gemma", 4096, false, 4096, ContextFit.CLAMPED), panel)
    }

    @Test
    fun aSizeWithinTheMaximumShowsTheSize() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(4096, false, 2048, 2048))))
        assertEquals(2048, panel.tokens)
        assertEquals(ContextFit.WITHIN, panel.fit)
    }

    @Test
    fun aDynamicModelShowsTheLargerSize() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(4096, true, 10_000, 10_000))))
        assertEquals(10_000, panel.tokens)
        assertEquals(true, panel.dynamic)
        assertEquals(ContextFit.ABOVE_DYNAMIC, panel.fit)
    }

    @Test
    fun anUndeclaredMaximumHasNoDeclaredFigure() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(null, false, 3000, 3000))))
        assertNull(panel.declared)
        assertEquals(ContextFit.UNDECLARED, panel.fit)
    }

    @Test
    fun noSizeShowsTheModelDefaultWithoutANumber() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(4096, false, null, 4096))))
        assertNull(panel.tokens)
        assertEquals(ContextFit.MODEL_DEFAULT, panel.fit)
    }

    @Test
    fun noSizeOnADynamicModelShowsTheDefaultSizeItRunsAt() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(4096, true, null, 131072))))
        assertEquals(131072, panel.tokens)
        assertEquals(ContextFit.MODEL_DEFAULT, panel.fit)
    }

    @Test
    fun aKeptModelReadingNamesTheOldModel() {
        val panel = requireNotNull(ContextPanel.server(ready(reading(4096, false, 4096, 4096, id = "old"))))
        assertEquals("old", panel.modelId)
    }
}
