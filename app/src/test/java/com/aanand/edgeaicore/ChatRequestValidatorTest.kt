package com.aanand.edgeaicore

import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChatRequestValidatorTest {

    private val message = ChatMessage("user", JsonPrimitive("hi"))

    private fun request(
        messages: List<ChatMessage> = listOf(message),
        temperature: Double? = null,
        topP: Double? = null,
        topK: Int? = null,
        presence: Double? = null,
        frequency: Double? = null,
        maxTokens: Int? = null,
        maxCompletionTokens: Int? = null
    ) = ChatCompletionRequest(
        messages = messages, temperature = temperature, top_p = topP, top_k = topK,
        presence_penalty = presence, frequency_penalty = frequency,
        max_tokens = maxTokens, max_completion_tokens = maxCompletionTokens
    )

    private fun accepted(r: ChatCompletionRequest) = assertNull(ChatRequestValidator.validate(r))
    private fun rejected(r: ChatCompletionRequest) = assertNotNull(ChatRequestValidator.validate(r))

    @Test
    fun aPlainRequestIsAccepted() = accepted(request())

    @Test
    fun messagesMustBeBetweenOneAndTheLimit() {
        rejected(request(messages = emptyList()))
        accepted(request(messages = List(ChatRequestValidator.MAX_MESSAGES) { message }))
        rejected(request(messages = List(ChatRequestValidator.MAX_MESSAGES + 1) { message }))
    }

    @Test
    fun temperatureBoundsAreInclusive() {
        accepted(request(temperature = 0.0))
        accepted(request(temperature = 2.0))
        rejected(request(temperature = -0.1))
        rejected(request(temperature = 2.1))
        rejected(request(temperature = Double.NaN))
    }

    @Test
    fun topPMustBeGreaterThanZeroAndAtMostOne() {
        accepted(request(topP = 0.01))
        accepted(request(topP = 1.0))
        rejected(request(topP = 0.0))
        rejected(request(topP = 1.01))
    }

    @Test
    fun topKMustBeAtLeastOne() {
        accepted(request(topK = 1))
        rejected(request(topK = 0))
    }

    @Test
    fun penaltiesAreBetweenMinusTwoAndTwo() {
        accepted(request(presence = -2.0, frequency = 2.0))
        rejected(request(presence = 2.01))
        rejected(request(frequency = -2.01))
        rejected(request(presence = Double.NaN))
    }

    @Test
    fun maxTokensMustBePositive() {
        accepted(request(maxTokens = 1))
        rejected(request(maxTokens = 0))
        rejected(request(maxCompletionTokens = 0))
        rejected(request(maxTokens = 5, maxCompletionTokens = -1))
    }

    @Test
    fun maxCompletionTokensWinsOverMaxTokens() {
        assertEquals(7, request(maxTokens = 3, maxCompletionTokens = 7).maxOutputTokens)
        assertEquals(3, request(maxTokens = 3).maxOutputTokens)
        assertNull(request().maxOutputTokens)
    }

    @Test
    fun onlyOneChoiceIsSupported() {
        for (n in listOf(null, 1)) assertNull(ChatRequestValidator.validate(request().copy(n = n)))
        for (n in listOf(0, 2, -1)) assertEquals("n must be 1", ChatRequestValidator.validate(request().copy(n = n)))
    }

    @Test
    fun stopMustBeAStringOrUpToFourBoundedStrings() {
        val gson = com.google.gson.Gson()
        fun stop(json: String) = ChatRequestValidator.validate(request().copy(stop = gson.fromJson(json, com.google.gson.JsonElement::class.java)))
        for (ok in listOf("\"END\"", "[\"a\"]", "[]", "\"${"x".repeat(64)}\"", "[\"a\",\"b\",\"c\",\"d\"]", "null")) assertNull(ok, stop(ok))
        val message = "stop must be a string or up to 4 strings of 1 to 64 characters"
        for (bad in listOf("\"\"", "[\"a\",\"b\",\"c\",\"d\",\"e\"]", "\"${"x".repeat(65)}\"", "5", "[1]", "{}", "[\"\"]")) assertEquals(bad, message, stop(bad))
    }

    private fun withParts(vararg partJson: String) = request(
        messages = listOf(com.google.gson.Gson().fromJson("""{"role":"user","content":[${partJson.joinToString(",")}]}""", ChatMessage::class.java))
    )

    private val wav = """{"type":"input_audio","input_audio":{"data":"AAAA","format":"wav"}}"""

    @Test
    fun anInputAudioPartIsAccepted() {
        accepted(withParts(wav))
        accepted(withParts("""{"type":"input_audio","input_audio":{"data":"aGk=","format":"mp3"}}"""))
    }

    @Test
    fun theRemovedAudioUrlPartIs400() {
        // 4.0.0 break: audio_url was removed, input_audio replaces it
        val message = ChatRequestValidator.validate(withParts("""{"type":"audio_url","audio_url":{"url":"data:audio/wav;base64,AAAA"}}"""))
        assertEquals(ChatRequestValidator.MESSAGE_AUDIO_URL_REMOVED, message)
    }

    @Test
    fun aMalformedInputAudioPartIs400() {
        for (part in listOf(
            """{"type":"input_audio"}""",
            """{"type":"input_audio","input_audio":"AAAA"}""",
            """{"type":"input_audio","input_audio":{"format":"wav"}}""",
            """{"type":"input_audio","input_audio":{"data":"","format":"wav"}}""",
            """{"type":"input_audio","input_audio":{"data":"AAAA"}}""",
            """{"type":"input_audio","input_audio":{"data":"AAAA","format":"ogg"}}""",
            """{"type":"input_audio","input_audio":{"data":"AAA","format":"wav"}}""",
            """{"type":"input_audio","input_audio":{"data":"AA*A","format":"wav"}}"""
        )) {
            assertEquals(part, ChatRequestValidator.MESSAGE_AUDIO_PART, ChatRequestValidator.validate(withParts(part)))
        }
    }

    @Test
    fun audioOverTheCapIs400BeforeAnyDecoding() {
        val big = "A".repeat((MessageParts.MAX_MEDIA_BYTES / 3 * 4 + 8).toInt())
        // the payload is also malformed (a `*`): the cap message wins because the cap is checked before decoding
        val part = """{"type":"input_audio","input_audio":{"data":"${big}*AAA","format":"wav"}}"""
        assertEquals(ChatRequestValidator.MESSAGE_AUDIO_TOO_LARGE, ChatRequestValidator.validate(withParts(part)))
    }
}
