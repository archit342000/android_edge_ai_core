package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData

/**
 * Items of one request that go to the engine in one call with the same [options]. [items] makes them when the call is
 * about to run (a group with a video decodes it then, inside the model's slot, and drops the frames after the call);
 * [itemIndices] are the positions of those items in the request's `input`.
 */
class EmbeddingCallGroup(
    val itemIndices: List<Int>,
    val options: EmbeddingRequestOptions,
    val items: () -> List<List<InputData>>
)
