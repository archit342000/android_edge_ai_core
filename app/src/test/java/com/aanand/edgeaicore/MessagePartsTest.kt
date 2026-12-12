package com.aanand.edgeaicore

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagePartsTest {
    private fun part(type: String) = JsonObject().apply { addProperty("type", type) }
    private fun message(vararg types: String) = ChatMessage("user", JsonArray().apply { types.forEach { add(part(it)) } })

    // The audio case uses input_audio: audio_url was removed in 4.0.0 (see theRemovedAudioUrlPartIsNoLongerAnAudioPart)
    @Test
    fun theVideoPartTypeIsNotAChatPart() {
        assertEquals("video_url", MessageParts.TYPE_VIDEO)
        assertFalse(MessageParts.hasImage(listOf(message(MessageParts.TYPE_VIDEO))))
        assertFalse(MessageParts.hasAudio(listOf(message(MessageParts.TYPE_VIDEO))))
    }

    @Test
    fun imageAndAudioPartsAreFound() {
        assertTrue(MessageParts.hasImage(listOf(message("text", "image_url"))))
        assertFalse(MessageParts.hasAudio(listOf(message("text", "image_url"))))
        assertTrue(MessageParts.hasAudio(listOf(ChatMessage("user", JsonPrimitive("hi")), message("input_audio"))))
        assertFalse(MessageParts.hasImage(listOf(ChatMessage("user", JsonPrimitive("hi")), ChatMessage("assistant", JsonPrimitive("x")))))
    }

    @Test
    fun theRemovedAudioUrlPartIsNoLongerAnAudioPart() {
        // 4.0.0 break: audio_url is gone, input_audio is OpenAI's part
        assertFalse(MessageParts.hasAudio(listOf(message("audio_url"))))
        assertTrue(MessageParts.hasRemovedAudioUrl(listOf(message("text", "audio_url"))))
        assertFalse(MessageParts.hasRemovedAudioUrl(listOf(message("input_audio"))))
    }

    @Test
    fun theDecodedSizeBoundNeverDecodesAndCountsPadding() {
        assertEquals(0L, MessageParts.decodedSizeBound(""))
        assertEquals(3L, MessageParts.decodedSizeBound("AAAA"))
        assertEquals(2L, MessageParts.decodedSizeBound("AAA="))
        assertEquals(1L, MessageParts.decodedSizeBound("AA=="))
        assertEquals(6L, MessageParts.decodedSizeBound("AAAAAAAA"))
        // a sum of many parts is a Long: 2 parts of 2 GiB of characters would wrap an Int
        assertTrue(MessageParts.decodedSizeBound("A".repeat(1000)) == 750L)
    }

    @Test
    fun base64IsDecodedStrictly() {
        assertArrayEquals(byteArrayOf(0, 0, 0), MessageParts.decodeBase64("AAAA"))
        assertArrayEquals("hi".toByteArray(), MessageParts.decodeBase64("aGk="))
        assertNull(MessageParts.decodeBase64(""))
        assertNull(MessageParts.decodeBase64("aGk"))      // unpadded tail
        assertNull(MessageParts.decodeBase64("aG k="))    // a space
        assertNull(MessageParts.decodeBase64("aGk-"))     // the URL-safe alphabet
        assertNull(MessageParts.decodeBase64("===="))
    }

    @Test
    fun malformedContentIsNeverAMediaPart() {
        val gson = Gson()
        val noContent = gson.fromJson("""{"role":"user"}""", ChatMessage::class.java) // Gson leaves the non-null field null
        val objectContent = gson.fromJson("""{"role":"user","content":{"type":"image_url"}}""", ChatMessage::class.java)
        val objectType = gson.fromJson("""{"role":"user","content":[{"type":{}}]}""", ChatMessage::class.java)
        val noType = gson.fromJson("""{"role":"user","content":[{"image_url":{"url":"x"}}]}""", ChatMessage::class.java)
        val nonObjectPart = gson.fromJson("""{"role":"user","content":["image_url", 3]}""", ChatMessage::class.java)
        for (m in listOf(noContent, objectContent, objectType, noType, nonObjectPart)) {
            assertFalse(MessageParts.hasImage(listOf(m)))
            assertFalse(MessageParts.hasAudio(listOf(m)))
        }
    }
}
