package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoadedModelTest {

    @Test
    fun theIdIsTheFileNameWithoutAKnownExtension() {
        assertEquals("gemma-4-e2b", LoadedModel.idFromPath("/data/models/gemma-4-e2b.litertlm"))
        assertEquals("model", LoadedModel.idFromPath("/m/model.bin"))
        assertEquals("model", LoadedModel.idFromPath("/m/model.tflite"))
    }

    @Test
    fun aNameWithoutAKnownExtensionIsKept() {
        assertEquals("model", LoadedModel.idFromPath("/m/model"))
        assertEquals("model.gguf", LoadedModel.idFromPath("/m/model.gguf"))
    }

    @Test
    fun aNameThatIsOnlyAnExtensionKeepsTheFullName() {
        assertEquals(".litertlm", LoadedModel.idFromPath("/m/.litertlm"))
    }

    @Test
    fun onlyTheLastExtensionIsDroppedAndNeverTheDirectory() {
        assertEquals("a.bin", LoadedModel.idFromPath("/dir.litertlm/a.bin.litertlm"))
        assertEquals("plain", LoadedModel.idFromPath("plain.bin"))
        assertEquals("win", LoadedModel.idFromPath("C:\\models\\win.tflite"))
    }

    @Test
    fun theContextIsTheEffectiveRequestElseTheDeclaredMaximumElseUnknown() {
        val declared = FULL_LLM.copy(maxContextTokens = 8192)
        assertEquals(4096, LoadedModel.contextLengthOf(4096, declared))
        assertEquals(8192, LoadedModel.contextLengthOf(null, declared))
        assertNull(LoadedModel.contextLengthOf(null, FULL_LLM))
        assertEquals(1000, LoadedModel.contextLengthOf(1000, FULL_LLM))
        assertEquals(8192, LoadedModel.contextLengthOf(0, declared))
        assertNull(LoadedModel.contextLengthOf(0, FULL_LLM))
    }
}
