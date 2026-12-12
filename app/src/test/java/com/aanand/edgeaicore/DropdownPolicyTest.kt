package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drop-down's option model (rule book 7.2): which option is chosen, the state word and light of each, what is said aloud. */
class DropdownPolicyTest {
    private val chat = DropdownOption("gemma-4-e4b", "gemma-4-e4b", "Chat · 3.6 GB", "Chat", 0, OptionState.READY)
    private val small = DropdownOption("qwen3-0.6b", "qwen3-0.6b", "Chat · 586 MB", "Chat", 0, OptionState.NOT_LOADED)
    private val embedding = DropdownOption("embeddinggemma-2-740m", "embeddinggemma-2-740m", "Embedding · 485 MB", "Embedding", 0, OptionState.LOADING)
    private val bare = DropdownOption("plain", "plain")
    private val options = listOf(chat, small, embedding, bare)

    @Test
    fun theChosenOptionIsTheOneWhoseIdMatches() {
        assertEquals(small, DropdownPolicy.chosen(options, "qwen3-0.6b"))
        assertTrue(DropdownPolicy.isChosen(small, "qwen3-0.6b"))
        assertFalse(DropdownPolicy.isChosen(chat, "qwen3-0.6b"))
    }

    @Test
    fun nothingIsChosenWhenTheIdIsNotListedOrNull() {
        assertNull(DropdownPolicy.chosen(options, "gone"))
        assertNull(DropdownPolicy.chosen(options, null))
        assertFalse(options.any { DropdownPolicy.isChosen(it, null) })
    }

    @Test
    fun pickingAListedOptionChoosesItAndAnythingElseKeepsTheChoice() {
        assertEquals("qwen3-0.6b", DropdownPolicy.choose(options, "gemma-4-e4b", "qwen3-0.6b"))
        assertEquals("gemma-4-e4b", DropdownPolicy.choose(options, "gemma-4-e4b", "gone"))
        assertNull(DropdownPolicy.choose(options, null, "gone"))
    }

    @Test
    fun eachStateHasItsWordFromTheStringsAndItsLight() {
        assertEquals("Ready", word(chat))
        assertEquals("Not loaded", word(small))
        assertEquals("Loading", word(embedding))
        // drawable/status_light.xml: 0 off, 1 starting, 2 ready, 3 error
        assertEquals(2, DropdownPolicy.stateLevel(chat))
        assertEquals(0, DropdownPolicy.stateLevel(small))
        assertEquals(1, DropdownPolicy.stateLevel(embedding))
    }

    @Test
    fun anOptionWithNoStateHasNoWordAndNoLight() {
        assertNull(DropdownPolicy.stateWord(bare))
        assertNull(DropdownPolicy.stateLevel(bare))
    }

    @Test
    fun everyStateWordIsDefinedInTheStrings() {
        assertEquals("Ready", StringResources.get("strings.xml", "pick_state_ready"))
        assertEquals("Loading", StringResources.get("strings.xml", "pick_state_loading"))
        assertEquals("Not loaded", StringResources.get("strings.xml", "pick_state_not_loaded"))
        assertEquals(OptionState.entries.size, 3)
    }

    @Test
    fun anOptionSaysItsTitleDetailStateAndWhetherItIsChosen() {
        assertEquals("gemma-4-e4b, Chat · 3.6 GB, Ready, Selected", DropdownPolicy.spoken(chat, "Ready", chosen = true, selectedWord = "Selected"))
        assertEquals("qwen3-0.6b, Chat · 586 MB, Not loaded", DropdownPolicy.spoken(small, "Not loaded", chosen = false, selectedWord = "Selected"))
        assertEquals("plain", DropdownPolicy.spoken(bare, null, chosen = false, selectedWord = "Selected"))
    }

    @Test
    fun theClosedBoxSaysTheLabelTheChosenTitleAndItsShortWord() {
        assertEquals("Model to test, gemma-4-e4b, Chat", DropdownPolicy.boxSpoken("Model to test", chat))
        assertEquals("Model to test", DropdownPolicy.boxSpoken("Model to test", null))
        assertEquals("Model to test, plain", DropdownPolicy.boxSpoken("Model to test", bare))
    }

    private fun word(option: DropdownOption): String =
        StringResources.get("strings.xml", wordName(DropdownPolicy.stateWord(option)!!))

    /** The string name behind a state's word: the state's own name in the resources. */
    private fun wordName(id: Int): String = OptionState.entries.first { it.word == id }.let {
        when (it) {
            OptionState.READY -> "pick_state_ready"
            OptionState.LOADING -> "pick_state_loading"
            OptionState.NOT_LOADED -> "pick_state_not_loaded"
        }
    }
}
