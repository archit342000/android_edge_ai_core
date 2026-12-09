package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

class ContextFitTest {
    @Test
    fun theValuesTheScreensMapAreTheseFiveInThisOrder() {
        assertEquals(
            listOf(ContextFit.MODEL_DEFAULT, ContextFit.WITHIN, ContextFit.CLAMPED, ContextFit.ABOVE_DYNAMIC, ContextFit.UNDECLARED),
            ContextFit.entries
        )
    }
}
