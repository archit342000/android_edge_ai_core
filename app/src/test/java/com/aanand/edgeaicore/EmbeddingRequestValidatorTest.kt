package com.aanand.edgeaicore

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingRequestValidatorTest {
    private fun parse(json: String) = Gson().fromJson(json, EmbeddingRequest::class.java)

    private fun validate(json: String, full: Int? = 768) = EmbeddingRequestValidator.validate(parse(json), full)

    private fun assertRefused(json: String, param: String, message: String? = null, full: Int? = 768) {
        val outcome = validate(json, full)
        assertNull(json, outcome.job)
        val error = outcome.error!!
        assertEquals(json, param, error.param)
        assertEquals(json, "invalid_request", error.code)
        assertEquals(json, "invalid_request_error", error.type)
        if (message != null) assertEquals(json, message, error.message)
    }

    @Test
    fun aStringIsOneText() {
        val job = validate("""{"model":"e","input":"hello"}""").job!!
        assertEquals(listOf("hello"), job.texts)
        assertFalse(job.base64)
        assertNull(job.dimensions)
    }

    @Test
    fun anArrayOfOneToSixtyFourStringsIsAccepted() {
        assertEquals(listOf("a"), validate("""{"input":["a"]}""").job!!.texts)
        val many = (1..64).joinToString(",") { "\"t$it\"" }
        assertEquals(64, validate("""{"input":[$many]}""").job!!.texts.size)
    }

    @Test
    fun theRefusedInputShapesAllNameInput() {
        val tooMany = (1..65).joinToString(",") { "\"t$it\"" }
        val shape = EmbeddingRequestValidator.MESSAGE_INPUT_SHAPE
        assertRefused("""{"model":"e"}""", "input", "input is required")
        assertRefused("""{"input":null}""", "input", "input is required")
        assertRefused("""{"input":""}""", "input", EmbeddingRequestValidator.MESSAGE_INPUT_EMPTY)
        assertRefused("""{"input":[]}""", "input", shape)
        assertRefused("""{"input":[$tooMany]}""", "input", shape)
        assertRefused("""{"input":["a",""]}""", "input", EmbeddingRequestValidator.MESSAGE_INPUT_EMPTY)
        assertRefused("""{"input":5}""", "input", shape)
        assertRefused("""{"input":true}""", "input", shape)
        assertRefused("""{"input":{"a":"b"}}""", "input", shape)
        assertRefused("""{"input":["a",5]}""", "input", shape)
        assertRefused("""{"input":["a",null]}""", "input", shape)
        assertRefused("""{"input":[["a"],["b"]]}""", "input", shape)
        assertRefused("""{"input":[[]]}""", "input", shape)
    }

    @Test
    fun tokenArraysAreRefusedWithTheirOwnMessage() {
        val message = "Token arrays are not supported"
        assertRefused("""{"input":[1,2,3]}""", "input", message)
        assertRefused("""{"input":[[1,2],[3]]}""", "input", message)
        assertRefused("""{"input":[1.5]}""", "input", message)
        // The count is checked first: 65 numbers are a too long array, not a token array
        assertRefused("""{"input":[${(1..65).joinToString(",")}]}""", "input", EmbeddingRequestValidator.MESSAGE_INPUT_SHAPE)
    }

    @Test
    fun theEncodingFormatIsFloatBase64OrAbsent() {
        assertFalse(validate("""{"input":"a","encoding_format":"float"}""").job!!.base64)
        assertTrue(validate("""{"input":"a","encoding_format":"base64"}""").job!!.base64)
        assertFalse(validate("""{"input":"a","encoding_format":null}""").job!!.base64)
        for (bad in listOf("\"Base64\"", "\"\"", "\"hex\"", "1", "true", "[\"float\"]")) {
            assertRefused("""{"input":"a","encoding_format":$bad}""", "encoding_format", "encoding_format must be float or base64")
        }
    }

    @Test
    fun dimensionsMustBeASupportedInteger() {
        for (ok in listOf(128, 256, 512, 768)) assertEquals(ok, validate("""{"input":"a","dimensions":$ok}""").job!!.dimensions)
        assertNull(validate("""{"input":"a","dimensions":null}""").job!!.dimensions)
        assertRefused("""{"input":"a","dimensions":300}""", "dimensions", "dimensions must be one of 128, 256, 512, 768")
        for (bad in listOf("0", "-256", "1024", "769")) assertRefused("""{"input":"a","dimensions":$bad}""", "dimensions")
        for (bad in listOf("256.0", "2.56e2", "\"256\"", "true", "[256]", "4294967552", "99999999999999999999")) {
            assertRefused("""{"input":"a","dimensions":$bad}""", "dimensions", "dimensions must be an integer")
        }
    }

    @Test
    fun theSupportedLengthsAreTheFullOnePlusTheShorterOfFiveTwelveTwoFiftySixAndOneTwentyEight() {
        assertEquals(listOf(128, 256, 512, 768), EmbeddingDimensions.supported(768).sorted())
        assertEquals(listOf(128, 256, 512), EmbeddingDimensions.supported(512).sorted())
        assertEquals(listOf(128, 256, 300), EmbeddingDimensions.supported(300).sorted())
        assertEquals(listOf(100), EmbeddingDimensions.supported(100).sorted())
        assertEquals(listOf(128, 256, 512, 1024), EmbeddingDimensions.supported(1024).sorted())
        // The one definition is EmbeddingDimensions (AEAC-57, what /v1/models lists, largest first); the validator uses it smallest first.
        // A model of unknown length serves no cut.
        val unknown = EmbeddingRequestValidator.validate(Gson().fromJson("""{"input":"a","dimensions":128}""", EmbeddingRequest::class.java), null)
        assertEquals("dimensions is not supported by this model", unknown.error?.message)
    }

    @Test
    fun anUnknownModelDimensionRefusesEveryDimensionsValue() {
        assertNotNull(validate("""{"input":"a"}""", full = null).job)
        assertRefused("""{"input":"a","dimensions":256}""", "dimensions", "dimensions is not supported by this model", full = null)
    }

    @Test
    fun userAndUnknownFieldsAreIgnored() {
        val job = validate("""{"model":"e","input":"a","user":"u-1","extra":{"x":1},"user_id":3}""").job!!
        assertEquals(listOf("a"), job.texts)
        assertNull(validate("""{"input":"a","user":null}""").error)
    }

    @Test
    fun theFirstProblemWinsInInputEncodingDimensionsOrder() {
        assertRefused("""{"input":"","encoding_format":"x","dimensions":3}""", "input")
        assertRefused("""{"input":"a","encoding_format":"x","dimensions":3}""", "encoding_format")
    }

    @Test
    fun aRefusalNeverEchoesTheInput() {
        val outcome = validate("""{"input":["secret text",""],"dimensions":"secret"}""")
        assertFalse(outcome.error!!.message.contains("secret"))
        assertFalse(validate("""{"input":"a","dimensions":"secret"}""").error!!.message.contains("secret"))
    }
}
