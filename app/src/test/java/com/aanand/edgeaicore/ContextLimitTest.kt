package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextLimitTest {
    @Test
    fun aNullRequestStaysNullForAFixedModelAndIsTheModelDefaultForEveryMaximum() {
        for (declared in listOf(0, 4096)) for (dynamic in listOf(false, true)) {
            assertEquals(ContextFit.MODEL_DEFAULT, ContextLimit.fit(null, declared, dynamic))
        }
        for (declared in listOf(0, 4096)) assertNull(ContextLimit.effective(null, declared, false))
    }

    @Test
    fun aNullRequestOnADynamicModelGetsTheDynamicDefaultAndAnExplicitSizeWins() {
        for (declared in listOf(0, 4096)) {
            assertEquals(131072, ContextLimit.effective(null, declared, true))
            assertEquals(2048, ContextLimit.effective(2048, declared, true))
            assertEquals(500_000, ContextLimit.effective(500_000, declared, true))
        }
        assertEquals(131072, ContextLimit.DYNAMIC_DEFAULT)
    }

    @Test
    fun aRequestWithinTheMaximumIsKeptAndAtTheMaximumIsWithin() {
        assertEquals(2048, ContextLimit.effective(2048, 4096, false))
        assertEquals(ContextFit.WITHIN, ContextLimit.fit(2048, 4096, false))
        assertEquals(4096, ContextLimit.effective(4096, 4096, false))
        assertEquals(ContextFit.WITHIN, ContextLimit.fit(4096, 4096, false))
        assertEquals(ContextFit.WITHIN, ContextLimit.fit(4096, 4096, true))
    }

    @Test
    fun aFixedModelClampsARequestAboveItsMaximum() {
        assertEquals(4096, ContextLimit.effective(4097, 4096, false))
        assertEquals(ContextFit.CLAMPED, ContextLimit.fit(4097, 4096, false))
    }

    @Test
    fun aDynamicModelKeepsARequestAboveItsMaximum() {
        assertEquals(10_000, ContextLimit.effective(10_000, 4096, true))
        assertEquals(ContextFit.ABOVE_DYNAMIC, ContextLimit.fit(10_000, 4096, true))
    }

    @Test
    fun aModelWithoutAMaximumKeepsTheRequestAndCannotBeChecked() {
        assertEquals(10_000, ContextLimit.effective(10_000, 0, false))
        assertEquals(ContextFit.UNDECLARED, ContextLimit.fit(10_000, 0, false))
        assertEquals(ContextFit.UNDECLARED, ContextLimit.fit(10_000, 0, true))
    }
}
