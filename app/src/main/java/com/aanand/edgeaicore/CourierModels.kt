package com.aanand.edgeaicore

import courier.Model

/**
 * The heartbeat's model list from the models that are ready ([ModelHost.readyModels]). A chat model advertises `chat`, plus
 * `vision` when a usable image encoder exists; an embedding model advertises `embeddings`. Audio is not a heartbeat kind
 * (it stays in `GET /v1/models`). The library accepts at most [MAX_MODELS] models of at most [MAX_ID_BYTES] bytes each.
 */
object CourierModels {
    const val CHAT = "chat"
    const val VISION = "vision"
    const val EMBEDDINGS = "embeddings"
    const val MAX_MODELS = 64
    const val MAX_ID_BYTES = 256

    fun kindsOf(info: ModelInfo): List<String> =
        if (info.kind == ModelKindName.EMBEDDING) {
            listOf(EMBEDDINGS)
        } else {
            buildList {
                add(CHAT)
                if (info.capabilities?.vision == true) add(VISION)
            }
        }

    fun heartbeatModels(ready: List<ModelInfo>): List<Model> =
        ready.filter { it.id.toByteArray(Charsets.UTF_8).size <= MAX_ID_BYTES }
            .take(MAX_MODELS)
            .map { Model(it.id, loaded = true, kinds = kindsOf(it)) }
}
