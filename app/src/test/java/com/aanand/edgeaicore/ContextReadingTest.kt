package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextReadingTest {
    private fun model(declared: Int, dynamic: Boolean, effective: Int?, id: String = "gemma") = LoadedModel(
        id = id,
        createdSeconds = 1L,
        contextLength = effective,
        capabilities = FULL_LLM.copy(maxContextTokens = declared, dynamicContext = dynamic),
        vision = false,
        audio = false
    )

    @Test
    fun aNullSnapshotGivesNoReading() {
        assertNull(ContextReading.from(null, 4096))
    }

    @Test
    fun whatTheModelRunsWithIsCarriedIntoTheReadingAndDefaultsToNone() {
        val runs = RunsWith("GPU", "adaptive", "GPU", "CPU")
        assertEquals(runs, requireNotNull(ContextReading.from(model(4096, false, 2048), 2048, runs)).runs)
        assertNull(requireNotNull(ContextReading.from(model(4096, false, 2048), 2048)).runs)
    }

    @Test
    fun aClampedRequestIsReadWithTheClampedEffectiveContext() {
        val reading = requireNotNull(ContextReading.from(model(4096, false, 4096), 10_000))
        assertEquals(ContextReading("gemma", 4096, false, 10_000, 4096), reading)
        assertEquals(ContextFit.CLAMPED, reading.fit)
    }

    @Test
    fun aRequestWithinTheMaximumIsWithin() {
        val reading = requireNotNull(ContextReading.from(model(4096, false, 2048), 2048))
        assertEquals(ContextFit.WITHIN, reading.fit)
        assertEquals(2048, reading.effective)
    }

    @Test
    fun aDynamicModelAboveItsMaximumKeepsTheRequest() {
        val reading = requireNotNull(ContextReading.from(model(4096, true, 10_000), 10_000))
        assertEquals(ContextFit.ABOVE_DYNAMIC, reading.fit)
        assertEquals(10_000, reading.effective)
    }

    @Test
    fun aModelWithoutAMaximumIsUndeclaredWhenASizeWasRequested() {
        val reading = requireNotNull(ContextReading.from(model(0, false, 3000), 3000))
        assertNull(reading.declared)
        assertEquals(ContextFit.UNDECLARED, reading.fit)
    }

    @Test
    fun noRequestIsTheModelDefaultWhateverTheLoadRecorded() {
        val reading = requireNotNull(ContextReading.from(model(4096, false, 4096), null))
        assertNull(reading.requested)
        assertEquals(ContextFit.MODEL_DEFAULT, reading.fit)
        assertEquals(4096, reading.effective)
    }

    @Test
    fun aReadingFromAnOldSnapshotAndARequestNamesThatModelAndFitsTheRequest() {
        val reading = requireNotNull(ContextReading.from(model(4096, false, 4096, id = "old"), 5000))
        assertEquals("old", reading.modelId)
        assertEquals(ContextFit.CLAMPED, reading.fit)
    }

    @Test
    fun aTypedValueIsCheckedAgainstTheSameMaximum() {
        val fixed = requireNotNull(ContextReading.from(model(4096, false, null), null))
        assertEquals(ContextFit.WITHIN, fixed.fitFor(4096))
        assertEquals(ContextFit.CLAMPED, fixed.fitFor(4097))
        assertEquals(ContextFit.MODEL_DEFAULT, fixed.fitFor(null))
        val dynamic = requireNotNull(ContextReading.from(model(4096, true, null), null))
        assertEquals(ContextFit.ABOVE_DYNAMIC, dynamic.fitFor(5000))
        val undeclared = requireNotNull(ContextReading.from(model(0, false, null), null))
        assertEquals(ContextFit.UNDECLARED, undeclared.fitFor(5000))
    }
}
