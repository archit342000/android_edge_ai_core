package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData
import com.google.gson.Gson
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingRequestValidatorTest {
    private fun parse(json: String) = Gson().fromJson(json, EmbeddingRequest::class.java)

    private fun validate(json: String, full: Int? = 768, inputs: InputModes = InputModes(), maxMedia: Long = MessageParts.MAX_MEDIA_BYTES) =
        EmbeddingRequestValidator.validate(parse(json), full, inputs, maxMedia)

    /** The texts of a job whose items are all plain strings (the 3.x shape of the job). */
    private val EmbeddingJob.texts: List<String> get() = items.map { (it.single() as InputData.Text).text }

    private val media = InputModes(image = true, audio = true)

    private fun assertRefused(json: String, param: String, message: String? = null, full: Int? = 768, inputs: InputModes = InputModes()) {
        val outcome = validate(json, full, inputs = inputs)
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

    private val png = "data:image/png;base64,AAAA"
    private fun image(url: String = png) = """{"type":"image_url","image_url":{"url":"$url"}}"""
    private fun audio(data: String = "AAAA", format: String = "wav") = """{"type":"input_audio","input_audio":{"data":"$data","format":"$format"}}"""
    private fun text(t: String = "a cat") = """{"type":"text","text":"$t"}"""
    private fun assertRefusedM(json: String, param: String, message: String? = null) = assertRefused(json, param, message, inputs = media)
    private fun input(vararg items: String) = """{"input":[${items.joinToString(",")}]}"""

    @Test
    fun eachPartTypeBecomesItsEngineInputInOrder() {
        val job = validate(input("[${text()},${image()},${audio()}]"), inputs = media).job!!
        val parts = job.items.single()
        assertEquals(InputData.Text("a cat"), parts[0])
        assertArrayEquals(byteArrayOf(0, 0, 0), (parts[1] as InputData.Image).bytes)
        assertArrayEquals(byteArrayOf(0, 0, 0), (parts[2] as InputData.Audio).bytes)
        assertEquals(3, parts.size)
    }

    @Test
    fun everyAcceptedImageTypeAndAudioFormatIsRead() {
        for (type in listOf("png", "jpeg", "webp")) assertNotNull(type, validate(input("[${image("data:image/$type;base64,AAAA")}]"), inputs = media).job)
        for (format in listOf("wav", "mp3")) assertNotNull(format, validate(input("[${audio(format = format)}]"), inputs = media).job)
    }

    @Test
    fun aStringItemAndAPartsItemKeepTheirOrderAndAreOneInputEach() {
        val job = validate(input("\"first\"", "[${text("second")},${image()}]", "\"third\""), inputs = media).job!!
        assertEquals(3, job.items.size)
        assertEquals(listOf<InputData>(InputData.Text("first")), job.items[0])
        assertEquals(2, job.items[1].size)
        assertEquals(listOf<InputData>(InputData.Text("third")), job.items[2])
    }

    @Test
    fun extraFieldsOnAPartAreIgnored() {
        assertNotNull(validate(input("""[{"type":"image_url","detail":"high","image_url":{"url":"$png","detail":"low"}}]"""), inputs = media).job)
    }

    @Test
    fun sixteenPartsAreAcceptedAndSeventeenAreNot() {
        val sixteen = (1..16).joinToString(",") { text("t$it") }
        assertEquals(16, validate(input("[$sixteen]")).job!!.items.single().size)
        assertRefusedM(input("[$sixteen,${text()}]"), "input", EmbeddingRequestValidator.MESSAGE_INPUT_SHAPE)
    }

    @Test
    fun malformedItemsAndPartsAreRefusedWithTheirParam() {
        val shape = EmbeddingRequestValidator.MESSAGE_INPUT_SHAPE
        val type = EmbeddingRequestValidator.MESSAGE_PART_TYPE
        assertRefusedM(input("[]"), "input", shape)
        assertRefusedM(input("""["not an object"]"""), "input", shape)
        assertRefusedM(input("[5,{\"type\":\"text\",\"text\":\"a\"}]"), "input", shape)
        assertRefusedM(input("[[1]]"), "input", shape)
        assertRefusedM(input("""[{}]"""), "input", type)
        assertRefusedM(input("""[{"type":5}]"""), "input", type)
        // AEAC-60 adds video_url as a part (a new 4.0.0 part, not a break): a part with no url is a bad video part
        assertRefusedM(input("""[{"type":"video_url"}]"""), "input", EmbeddingRequestValidator.MESSAGE_PART_VIDEO)
        assertRefusedM(input("""[{"type":"video"}]"""), "input", type)
        // 4.0.0 break: audio_url is no longer a part
        assertRefusedM(input("""[{"type":"audio_url","audio_url":{"url":"data:audio/wav;base64,AAAA"}}]"""), "input", type)
        assertRefusedM(input("[{\"type\":\"text\"}]"), "input", EmbeddingRequestValidator.MESSAGE_PART_TEXT)
        assertRefusedM(input("[${text("")}]"), "input", EmbeddingRequestValidator.MESSAGE_PART_TEXT)
        assertRefused("""{"input":{"type":"text","text":"x"}}""", "input", shape)
    }

    @Test
    fun malformedDataUrlsAndBase64AreInvalidRequestOnInput() {
        val image = EmbeddingRequestValidator.MESSAGE_PART_IMAGE
        val base64 = EmbeddingRequestValidator.MESSAGE_MALFORMED_BASE64
        assertRefusedM(input("[${image("https://example.com/cat.png")}]"), "input", image)
        assertRefusedM(input("[${image("data:image/gif;base64,AAAA")}]"), "input", image)
        assertRefusedM(input("[${image("data:image/png,AAAA")}]"), "input", image)
        assertRefusedM(input("""[{"type":"image_url","image_url":"data:image/png;base64,AAAA"}]"""), "input", image)
        assertRefusedM(input("""[{"type":"image_url","image_url":{"url":5}}]"""), "input", image)
        assertRefusedM(input("[${image("data:image/png;base64,")}]"), "input", base64)
        assertRefusedM(input("[${image("data:image/png;base64,AAA")}]"), "input", base64)
        assertRefusedM(input("[${image("data:image/png;base64,AA*A")}]"), "input", base64)
        assertRefusedM(input("[${audio(data = "AAA")}]"), "input", base64)
        val badAudio = EmbeddingRequestValidator.MESSAGE_PART_AUDIO
        assertRefusedM(input("[${audio(data = "")}]"), "input", badAudio)
        assertRefusedM(input("[${audio(format = "ogg")}]"), "input", badAudio)
        assertRefusedM(input("""[{"type":"input_audio","input_audio":{"data":"AAAA"}}]"""), "input", badAudio)
        assertRefusedM(input("""[{"type":"input_audio","input_audio":"AAAA"}]"""), "input", badAudio)
        assertRefusedM(input("""[{"type":"input_audio","input_audio":{"data":5,"format":"wav"}}]"""), "input", badAudio)
    }

    @Test
    fun aPartTheModelDoesNotTakeIsUnsupportedInputWhateverItsData() {
        val textOnly = InputModes()
        for (body in listOf(input("[${image()}]"), input("[${image("https://x/y.png")}]"), input("""[{"type":"image_url","image_url":{"url":5}}]""")))
            assertUnsupported(body, ErrorDetail.IMAGE_UNSUPPORTED, textOnly)
        for (body in listOf(input("[${audio()}]"), input("[${audio(format = "flac")}]"), input("""[{"type":"input_audio","input_audio":{"data":5}}]""")))
            assertUnsupported(body, ErrorDetail.AUDIO_UNSUPPORTED, textOnly)
        // an image-only model refuses audio and takes images
        assertUnsupported(input("[${audio()}]"), ErrorDetail.AUDIO_UNSUPPORTED, InputModes(image = true))
        assertNotNull(validate(input("[${image()}]"), inputs = InputModes(image = true)).job)
        // over the cap, still unsupported first
        assertUnsupported(input("[${image("data:image/png;base64," + "A".repeat(400))}]"), ErrorDetail.IMAGE_UNSUPPORTED, textOnly, maxMedia = 10)
    }

    private fun assertUnsupported(body: String, detail: ErrorDetail, inputs: InputModes, maxMedia: Long = MessageParts.MAX_MEDIA_BYTES) {
        val error = validate(body, inputs = inputs, maxMedia = maxMedia).error!!
        assertEquals(body, detail.copy(param = "input"), error)
        assertEquals("unsupported_input", error.code)
    }

    @Test
    fun theMediaCapSumsEveryPartExactly() {
        // 8 characters decode to at most 6 bytes: 6 + 6 is 12
        val eight = "AAAAAAAA"
        val two = input("[${image("data:image/png;base64,$eight")},${audio(eight)}]")
        assertNotNull(validate(two, inputs = media, maxMedia = 12).job)
        assertNotNull(validate(two, inputs = media, maxMedia = 11).error)
        // text parts and plain strings add nothing
        assertNotNull(validate(input("[${text("x".repeat(100))}]", "\"y\""), maxMedia = 0).job)
    }

    @Test
    fun theMediaCapIsRefusedBeforeAnyDecoding() {
        val eight = "AAAAAAAA"
        val over = input("[${image("data:image/png;base64,$eight")},${audio(eight)}]")
        val outcome = validate(over, inputs = media, maxMedia = 11)
        assertEquals(EmbeddingRequestValidator.MESSAGE_MEDIA_TOO_LARGE, outcome.error!!.message)
        assertEquals("input", outcome.error!!.param)
        assertEquals("invalid_request", outcome.error!!.code)
        // a malformed payload in the same over-cap request gets the cap message, not the base64 one
        val malformed = input("[${image("data:image/png;base64,$eight")},${audio("AAA*AAAA")}]")
        assertEquals(EmbeddingRequestValidator.MESSAGE_MEDIA_TOO_LARGE, validate(malformed, inputs = media, maxMedia = 11).error!!.message)
        // a data URL of a refused media type counts too
        val gif = input("[${image("data:image/gif;base64,$eight$eight")}]")
        assertEquals(EmbeddingRequestValidator.MESSAGE_MEDIA_TOO_LARGE, validate(gif, inputs = media, maxMedia = 11).error!!.message)
        // under the cap the same malformed payload is the base64 refusal
        assertEquals(EmbeddingRequestValidator.MESSAGE_MALFORMED_BASE64, validate(malformed, inputs = media).error!!.message)
    }

    @Test
    fun theStagesAnswerInTheirDocumentedOrder() {
        // shape before mode
        assertEquals(EmbeddingRequestValidator.MESSAGE_PART_TYPE, validate(input("[${image()},{\"type\":\"x\"}]")).error!!.message)
        // mode before cap
        assertEquals("unsupported_input", validate(input("[${image()}]"), maxMedia = 1).error!!.code)
        // cap before payload decode
        assertEquals(EmbeddingRequestValidator.MESSAGE_MEDIA_TOO_LARGE, validate(input("[${audio("AAA*AAAA")}]"), inputs = media, maxMedia = 1).error!!.message)
        // payload before encoding_format, encoding_format before dimensions
        assertEquals("input", validate("""{"input":[[${audio(format = "ogg")}]],"encoding_format":"x","dimensions":3}""", inputs = media).error!!.param)
        assertEquals("encoding_format", validate("""{"input":[[${image()}]],"encoding_format":"x","dimensions":3}""", inputs = media).error!!.param)
        assertEquals("dimensions", validate("""{"input":[[${image()}]],"dimensions":3}""", inputs = media).error!!.param)
    }

    @Test
    fun aPartsRefusalNeverEchoesTheData() {
        val outcome = validate(input("[${image("data:image/png;base64,SECRET*")}]"), inputs = media)
        assertFalse(outcome.error!!.message.contains("SECRET"))
        assertFalse(validate(input("[${text("secret words")},{\"type\":\"secret\"}]")).error!!.message.contains("secret"))
    }

    private val mp4 = "data:video/mp4;base64,"
    private fun video(url: String = mp4 + "AAAA") = """{"type":"video_url","video_url":{"url":"$url"}}"""
    private val withVideo = InputModes(image = true, audio = true)

    @Test
    fun aVideoPartLeavesAPlaceholderAndItsBytesInTheJob() {
        val job = validate(input("[${text()},${video()},${image()}]"), inputs = withVideo).job!!
        val parts = job.items.single()
        assertEquals(3, parts.size)
        assertTrue(parts[0] is InputData.Text && parts[1] is InputData.Image && parts[2] is InputData.Image)
        assertEquals(0, (parts[1] as InputData.Image).bytes.size)
        val part = job.videos.single()
        assertEquals(0, part.item)
        assertEquals(1, part.position)
        assertArrayEquals(byteArrayOf(0, 0, 0), part.bytes)
    }

    @Test
    fun aVideoNeedsImageInput() {
        assertUnsupported(input("[${video()}]"), ErrorDetail.VIDEO_UNSUPPORTED, InputModes())
        assertUnsupported(input("[${video()}]"), ErrorDetail.VIDEO_UNSUPPORTED, InputModes(audio = true))
        assertNotNull(validate(input("[${video()}]"), inputs = InputModes(image = true)).job)
    }

    @Test
    fun aVideoOfAnotherContainerIsUnsupportedBeforeTheCapAndTheBase64() {
        for (url in listOf("data:video/webm;base64,AAAA", "data:video/quicktime;base64,AAAA", "data:video/mp4;codecs=avc1;base64,AAAA", "data:video/webm;base64,AA*A")) {
            assertUnsupported(input("[${video(url)}]"), ErrorDetail.VIDEO_NOT_MP4, withVideo)
            assertUnsupported(input("[${video(url)}]"), ErrorDetail.VIDEO_NOT_MP4, withVideo, maxMedia = 1)
        }
    }

    @Test
    fun aMalformedVideoPartIsRefusedWithItsMessage() {
        val bad = EmbeddingRequestValidator.MESSAGE_PART_VIDEO
        assertRefusedM(input("[${video("https://x/y.mp4")}]"), "input", bad)
        assertRefusedM(input("[${video("AAAA")}]"), "input", bad)
        assertRefusedM(input("""[{"type":"video_url","video_url":"x"}]"""), "input", bad)
        assertRefusedM(input("""[{"type":"video_url","video_url":{"url":5}}]"""), "input", bad)
        assertRefusedM(input("[${video(mp4)}]"), "input", EmbeddingRequestValidator.MESSAGE_MALFORMED_BASE64)
        assertRefusedM(input("[${video(mp4 + "AAA")}]"), "input", EmbeddingRequestValidator.MESSAGE_MALFORMED_BASE64)
        assertRefusedM(input("[${video(mp4 + "AA*A")}]"), "input", EmbeddingRequestValidator.MESSAGE_MALFORMED_BASE64)
    }

    @Test
    fun theVideoBytesCountTowardTheMediaCap() {
        // 8 characters decode to at most 6 bytes: 6 + 6 is 12
        val two = input("[${video(mp4 + "AAAAAAAA")},${audio("AAAAAAAA")}]")
        assertNotNull(validate(two, inputs = media, maxMedia = 12).job)
        assertEquals(EmbeddingRequestValidator.MESSAGE_MEDIA_TOO_LARGE, validate(two, inputs = media, maxMedia = 11).error!!.message)
    }

    @Test
    fun atMostFourVideosPerRequestAcrossItems() {
        val four = input("[${video()},${video()}]", "[${video()},${video()}]")
        val job = validate(four, inputs = withVideo).job!!
        assertEquals(listOf(0 to 0, 0 to 1, 1 to 0, 1 to 1), job.videos.map { it.item to it.position })
        val five = input("[${video()},${video()}]", "[${video()},${video()},${video()}]")
        assertRefused(five, "input", "Input holds more than 4 videos", inputs = withVideo)
    }
}
