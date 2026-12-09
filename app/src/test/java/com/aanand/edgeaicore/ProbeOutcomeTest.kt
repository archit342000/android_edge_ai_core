package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class ProbeOutcomeTest {
    @Test
    fun theOutcomesAreTheSixTheUiMapsAndNoOtherShapeIsAssumed() {
        assertEquals(
            listOf("LOADED", "FAILED", "FAILED_TIMEOUT", "REFUSED_BUSY", "REFUSED_NO_MODEL", "KILLED"),
            ProbeOutcome.values().map { it.name }
        )
    }
}
