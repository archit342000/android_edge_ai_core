package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEmbeddingTest {
    private val options = EmbeddingRequestOptions(normalize = true, outputSize = 4)
    private val placeholder get() = InputData.Image(ByteArray(0))
    private fun text(t: String) = InputData.Text(t)

    private fun job(items: List<List<InputData>>, videos: List<VideoPart>) = EmbeddingJob(items, base64 = false, dimensions = null, videos = videos)

    @Test
    fun itemsWithoutVideoFormOneGroupWithTheRequestsOptionsAndEachVideoItemItsOwn() {
        val items = listOf(listOf(text("a")), listOf(text("b"), placeholder), listOf(text("c")), listOf(placeholder))
        val job = job(items, listOf(VideoPart(1, 1, byteArrayOf(1)), VideoPart(3, 0, byteArrayOf(2))))
        val groups = VideoEmbedding.groups(job, options, FakeVideoDecoder())
        assertEquals(listOf(listOf(0, 2), listOf(1), listOf(3)), groups.map { it.itemIndices })
        assertEquals(options, groups[0].options)
        assertEquals(options.copy(visionTokensPerImage = VideoSampling.VISION_TOKENS_PER_FRAME), groups[1].options)
        assertEquals(groups[1].options, groups[2].options)
        assertNull(groups[0].options.visionTokensPerImage)
    }

    @Test
    fun aGroupDecodesItsVideoOnlyWhenItsItemsAreMadeAndPutsTheFramesInPlaceInTimeOrder() {
        val decoder = FakeVideoDecoder(frames = 3)
        val job = job(listOf(listOf(text("before"), placeholder, text("after"))), listOf(VideoPart(0, 1, byteArrayOf(7))))
        val group = VideoEmbedding.groups(job, options, decoder).single()
        assertTrue(decoder.videos.isEmpty())
        val parts = group.items().single()
        assertEquals(1, decoder.videos.size)
        assertArrayEquals(byteArrayOf(7), decoder.videos[0])
        assertEquals(listOf(16), decoder.maxFramesAsked.toList())
        assertEquals(5, parts.size)
        assertEquals("before", (parts[0] as InputData.Text).text)
        assertEquals(listOf<Byte>(0, 1, 2), parts.subList(1, 4).map { (it as InputData.Image).bytes[0] })
        assertEquals("after", (parts[4] as InputData.Text).text)
    }

    @Test
    fun theVideosOfAnItemShareTheItemsFrameBudget() {
        val decoder = FakeVideoDecoder(frames = 20)
        val job = job(listOf(listOf(placeholder, placeholder)), listOf(VideoPart(0, 0, byteArrayOf(1)), VideoPart(0, 1, byteArrayOf(2))))
        val parts = VideoEmbedding.groups(job, options, decoder).single().items().single()
        assertEquals(listOf(8, 8), decoder.maxFramesAsked.toList())
        assertEquals(16, parts.size)
    }

    @Test
    fun assembleRestoresTheOrderOfTheRequest() {
        val groups = listOf(
            EmbeddingCallGroup(listOf(0, 2), options) { emptyList() },
            EmbeddingCallGroup(listOf(1), options) { emptyList() }
        )
        val a = floatArrayOf(1f)
        val b = floatArrayOf(2f)
        val c = floatArrayOf(3f)
        val ordered = VideoEmbedding.assemble(3, groups, listOf(listOf(a, c), listOf(b)))
        assertEquals(listOf(a, b, c), ordered)
    }

    @Test
    fun assembleRefusesAWrongNumberOfVectors() {
        val groups = listOf(EmbeddingCallGroup(listOf(0, 1), options) { emptyList() })
        try {
            VideoEmbedding.assemble(2, groups, listOf(listOf(floatArrayOf(1f))))
            throw AssertionError("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            // expected
        }
    }
}
