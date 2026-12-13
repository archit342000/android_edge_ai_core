package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
            ContextSizeInput.Note(ContextFit.CLAMPED, "gemma", 4096, 5000),
            ContextSizeInput.noteFor(" 5000 ", reading(4096, false))
        )
    }

    @Test
    fun aValueAboveADynamicModelsMaximumGetsTheDynamicNote() {
        assertEquals(
            ContextSizeInput.Note(ContextFit.ABOVE_DYNAMIC, "gemma", 4096, 5000),
            ContextSizeInput.noteFor("5000", reading(4096, true))
        )
    }

    @Test
    fun numbersAreWrittenWithCommasBetweenTheThousands() {
        assertEquals("512", ContextSizeInput.grouped(512))
        assertEquals("4,096", ContextSizeInput.grouped(4096))
        assertEquals("65,536", ContextSizeInput.grouped(65536))
        assertEquals("131,072", ContextSizeInput.grouped(131072))
    }

    /** The Backend tab's words, as the hand-off gives them (console-at-rest `docs/apps/edge.md`, Backend). */
    @Test
    fun theBackendWordsAreTheHandOffs() {
        val help = string("strings_backend", "context_size_help")
        assertEquals(
            "How much the model can hold at once, your words and its replies together. Leave it empty for the model’s own size; " +
                "a model that can grow, such as Gemma 4, then runs at 131,072. Smaller uses less memory.",
            help
        )
        assertTrue("the help names the dynamic default", help.contains(ContextSizeInput.grouped(ContextLimit.DYNAMIC_DEFAULT)))
        // Follows the hand-off screen backend-bad: the model has its own page now (it said "in the model’s settings").
        assertEquals("Check the context size on the model’s page.", string("strings_server", "context_size_check_backend"))

        val fixed = requireNotNull(ContextSizeInput.noteFor("65536", ContextReading("Qwen3-0.6B", 4096, false, null, 4096)))
        assertEquals(
            "Qwen3-0.6B allows up to 4,096 tokens, so it will run at 4,096.",
            format(string("strings_backend", "context_note_clamped"), fixed.modelId, ContextSizeInput.grouped(fixed.declared))
        )
        val dynamic = requireNotNull(ContextSizeInput.noteFor("65536", ContextReading("gemma-4-e4b", 4096, true, null, 4096)))
        assertEquals(
            "gemma-4-e4b states 4,096 tokens and can go above it, so 65,536 is kept.",
            format(
                string("strings_backend", "context_note_dynamic"),
                dynamic.modelId,
                ContextSizeInput.grouped(dynamic.declared),
                ContextSizeInput.grouped(dynamic.typed)
            )
        )
    }

    /** A string's text as Android reads it: the `\'` escape undone. */
    private fun string(file: String, name: String): String {
        val xml = File(RES_DIR, "values/$file.xml").readText()
        val raw = Regex("""<string name="$name">(.*?)</string>""").find(xml)?.groupValues?.get(1) ?: error("No string $name in $file")
        return raw.replace("\\'", "'")
    }

    private fun format(template: String, vararg args: String) = String.format(java.util.Locale.ROOT, template, *args)

    companion object {
        private val RES_DIR = File("src/main/res")
    }
}
