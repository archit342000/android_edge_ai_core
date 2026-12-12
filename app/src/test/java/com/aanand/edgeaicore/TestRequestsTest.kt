package com.aanand.edgeaicore

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The bodies the tests send: each names the model under test, and the audio test sends OpenAI's `input_audio` part. */
class TestRequestsTest {
    private val gson = Gson()

    private fun body(request: ChatCompletionRequest) = JsonParser.parseString(gson.toJson(request)).asJsonObject

    @Test
    fun everyChatRequestNamesTheChosenModel() {
        assertEquals("m1", body(TestRequests.chat("m1", listOf(TestRequests.userText("hi"))))["model"].asString)
        assertEquals("m2", body(TestRequests.vision("m2", "p", "AAAA"))["model"].asString)
        assertEquals("m3", body(TestRequests.audio("m3", "p", "AAAA"))["model"].asString)
    }

    @Test
    fun theAudioTestSendsAnInputAudioPart() {
        val part = body(TestRequests.audio("m", "What is in this audio?", "QUJD")).getAsJsonArray("messages")[0].asJsonObject
            .getAsJsonArray("content")[1].asJsonObject
        assertEquals("input_audio", part["type"].asString)
        assertEquals("QUJD", part.getAsJsonObject("input_audio")["data"].asString)
        assertEquals("wav", part.getAsJsonObject("input_audio")["format"].asString)
        assertFalse(part.has("audio_url"))
    }

    @Test
    fun theVisionTestSendsADataUrlImagePart() {
        val content = body(TestRequests.vision("m", "What is in this image?", "QUJD")).getAsJsonArray("messages")[0].asJsonObject.getAsJsonArray("content")
        assertEquals("text", content[0].asJsonObject["type"].asString)
        assertEquals("data:image/jpeg;base64,QUJD", content[1].asJsonObject.getAsJsonObject("image_url")["url"].asString)
    }

    @Test
    fun chatRequestsStream() {
        assertEquals(true, body(TestRequests.chat("m", listOf(TestRequests.userText("hi"))))["stream"].asBoolean)
    }

    @Test
    fun embedTextSendsAStringInput() {
        val json = JsonParser.parseString(TestRequests.embedText("emb", "a cat")).asJsonObject
        assertEquals("emb", json["model"].asString)
        assertEquals("a cat", json["input"].asString)
    }

    @Test
    fun embedImageSendsOneItemWithAnImagePart() {
        val json = JsonParser.parseString(TestRequests.embedImage("emb", "QUJD")).asJsonObject
        val part = json.getAsJsonArray("input")[0].asJsonArray[0].asJsonObject
        assertEquals("image_url", part["type"].asString)
        assertEquals("data:image/png;base64,QUJD", part.getAsJsonObject("image_url")["url"].asString)
    }

    @Test
    fun embedAudioSendsOneItemWithAnInputAudioPart() {
        val json = JsonParser.parseString(TestRequests.embedAudio("emb", "QUJD")).asJsonObject
        assertEquals("emb", json["model"].asString)
        val part = json.getAsJsonArray("input")[0].asJsonArray[0].asJsonObject
        assertEquals("input_audio", part["type"].asString)
        assertEquals("wav", part.getAsJsonObject("input_audio")["format"].asString)
    }
}
