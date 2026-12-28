package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CourierModelsTest {
    private fun chat(id: String, vision: Boolean = false, audio: Boolean = false) = ModelInfo(
        id = id, created = 1, capabilities = ModelCapabilityFlags(vision = vision, audio = audio),
    )

    private fun embedding(id: String) = ModelInfo(
        id = id, created = 1, kind = ModelKindName.EMBEDDING, capabilities = null, dynamic_context = null,
    )

    @Test
    fun aChatModelAdvertisesChatAndVisionOnlyWithAUsableImageEncoder() {
        assertEquals(listOf("chat"), CourierModels.kindsOf(chat("a")))
        assertEquals(listOf("chat", "vision"), CourierModels.kindsOf(chat("a", vision = true)))
    }

    @Test
    fun audioIsNotAHeartbeatKind() {
        assertEquals(listOf("chat"), CourierModels.kindsOf(chat("a", audio = true)))
        assertEquals(listOf("chat", "vision"), CourierModels.kindsOf(chat("a", vision = true, audio = true)))
    }

    @Test
    fun anEmbeddingModelAdvertisesEmbeddings() {
        assertEquals(listOf("embeddings"), CourierModels.kindsOf(embedding("e")))
    }

    @Test
    fun readyModelsBecomeLoadedHeartbeatEntriesInOrder() {
        val models = CourierModels.heartbeatModels(listOf(chat("gemma", vision = true), embedding("emb")))
        assertEquals(listOf("gemma", "emb"), models.map { it.id })
        assertTrue(models.all { it.loaded })
        assertEquals(listOf("chat", "vision"), models[0].kinds)
        assertEquals(listOf("embeddings"), models[1].kinds)
        assertTrue(CourierModels.heartbeatModels(emptyList()).isEmpty())
    }

    @Test
    fun theLibrarysLimitsAreKept() {
        val many = (1..70).map { chat("m$it") }
        assertEquals(CourierModels.MAX_MODELS, CourierModels.heartbeatModels(many).size)
        val longId = "x".repeat(CourierModels.MAX_ID_BYTES + 1)
        assertEquals(listOf("ok"), CourierModels.heartbeatModels(listOf(chat(longId), chat("ok"))).map { it.id })
    }
}
