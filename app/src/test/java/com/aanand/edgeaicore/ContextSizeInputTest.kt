package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextSizeInputTest {
    @Test
    fun emptyIsTheModelDefault() {
        assertEquals(ContextSizeInput.ModelDefault, ContextSizeInput.parse(""))
        assertEquals(ContextSizeInput.ModelDefault, ContextSizeInput.parse("   "))
        assertEquals(0, ContextSizeInput.toStored(ContextSizeInput.ModelDefault))
    }

    @Test
    fun aWholeNumberAboveZeroIsTokens() {
        assertEquals(ContextSizeInput.Tokens(4096), ContextSizeInput.parse(" 4096 "))
        assertEquals(4096, ContextSizeInput.toStored(ContextSizeInput.Tokens(4096)))
    }

    @Test
    fun zeroNegativeAndTextAreInvalid() {
        for (text in listOf("0", "-5", "abc", "12a", "1.5")) assertEquals(text, ContextSizeInput.Invalid, ContextSizeInput.parse(text))
        assertNull(ContextSizeInput.toStored(ContextSizeInput.Invalid))
    }

    private fun reading(declared: Int?, dynamic: Boolean) = ContextReading("gemma", declared, dynamic, null, declared)

    @Test
    fun noNoteForAnEmptyOrInvalidBoxOrWithoutARunningModel() {
        val fixed = reading(4096, false)
        assertNull(ContextSizeInput.noteFor("", fixed))
        for (text in listOf("0", "abc", "-1")) assertNull(text, ContextSizeInput.noteFor(text, fixed))
        assertNull(ContextSizeInput.noteFor("9999", null))
    }

    @Test
    fun noNoteForAValueWithinTheMaximumOrForAModelThatDeclaresNone() {
        assertNull(ContextSizeInput.noteFor("4096", reading(4096, false)))
        assertNull(ContextSizeInput.noteFor("1024", reading(4096, true)))
        assertNull(ContextSizeInput.noteFor("99999", reading(null, false)))
    }

    @Test
    fun aValueAboveAFixedModelsMaximumGetsTheClampNote() {
        assertEquals(
            ContextSizeInput.Note(ContextFit.CLAMPED, "gemma", 4096),
            ContextSizeInput.noteFor(" 5000 ", reading(4096, false))
        )
    }

    @Test
    fun aValueAboveADynamicModelsMaximumGetsTheDynamicNote() {
        assertEquals(
            ContextSizeInput.Note(ContextFit.ABOVE_DYNAMIC, "gemma", 4096),
            ContextSizeInput.noteFor("5000", reading(4096, true))
        )
    }
}
