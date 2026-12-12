package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextProbeResultTest {
    @Test
    fun clampedIsTrueOnlyWhenTheEngineGotLessThanAskedFor() {
        assertTrue(ContextProbeResult(10_000, 4096, ProbeOutcome.LOADED).clamped)
        assertFalse(ContextProbeResult(4096, 4096, ProbeOutcome.LOADED).clamped)
        assertFalse(ContextProbeResult(4096, 8192, ProbeOutcome.LOADED).clamped)
        assertFalse(ContextProbeResult(4096, null, ProbeOutcome.FAILED).clamped)
    }

    @Test
    fun unitsAreConvertedAndADeltaBelowTheBaselineReadsZero() {
        val r = ContextProbeResult(1, 1, ProbeOutcome.LOADED, loadMs = 1500, baselinePssKb = 100 * 1024, pssKb = 612 * 1024)
        assertEquals(1.5, r.loadSeconds, 0.0001)
        assertEquals(612, r.pssMb)
        assertEquals(512, r.deltaMb)
        assertEquals(0, ContextProbeResult(1, 1, ProbeOutcome.LOADED, baselinePssKb = 5000, pssKb = 4000).deltaMb)
    }

    @Test
    fun theFactoriesSetTheOutcomeAndWhetherTheModelIsBack() {
        val refused = ContextProbeResult.refused(7, ProbeOutcome.REFUSED_BUSY)
        assertEquals(ProbeOutcome.REFUSED_BUSY, refused.outcome)
        assertEquals(7, refused.requested)
        assertNull(refused.effective)
        assertTrue(refused.restored)
        assertEquals(ProbeOutcome.FAILED, ContextProbeResult.failed(7).outcome)
        assertFalse(ContextProbeResult.failed(7).restored) // an unexpected failure: whether the model is back is unknown
        val killed = ContextProbeResult.killed(9)
        assertEquals(ProbeOutcome.KILLED, killed.outcome)
        assertFalse(killed.restored)
    }
}
