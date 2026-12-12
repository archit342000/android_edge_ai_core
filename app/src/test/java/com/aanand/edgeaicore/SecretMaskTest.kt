package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretMaskTest {
    private val token = "7c2e91d4-3b6a-4f0e-9a51-d08c4be27f13"
    private val dots = "•".repeat(SecretMask.DOTS)

    @Test
    fun aTokenShowsTwelveDotsAndItsLastFour() {
        assertEquals(dots + "7f13", SecretMask.mask(token))
        assertEquals("7f13", SecretMask.ending(token))
    }

    @Test
    fun nothingElseOfTheTokenShows() {
        val hidden = token.dropLast(SecretMask.SHOWN_END)
        val masked = SecretMask.mask(token)
        assertFalse("a hidden character shows", masked.dropLast(SecretMask.SHOWN_END).any { it in hidden })
        assertTrue(masked.startsWith(dots))
    }

    @Test
    fun theLengthDoesNotShow() {
        assertEquals(SecretMask.mask("abcdefgh").length, SecretMask.mask(token).length)
        assertEquals(SecretMask.DOTS + SecretMask.SHOWN_END, SecretMask.mask(token).length)
    }

    @Test
    fun aShortSecretShowsOnlyDots() {
        for (short in listOf("", "a", "abcd")) {
            assertEquals(dots, SecretMask.mask(short))
            assertEquals("", SecretMask.ending(short))
        }
        assertEquals(dots + "bcde", SecretMask.mask("abcde"))
    }
}
