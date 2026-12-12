package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData

/** Plans and orders the engine calls of an embeddings request that holds video. */
object VideoEmbedding {
    /**
     * The calls to make for [job]: the items without video in one group with [options]; each item with a video in a group of
     * its own whose options lower the vision cost of a frame, with the video decoded by [decoder] when the group runs.
     */
    fun groups(job: EmbeddingJob, options: EmbeddingRequestOptions, decoder: VideoFrameDecoder): List<EmbeddingCallGroup> {
        val videoItems = job.videos.map { it.item }.distinct()
        val plain = job.items.indices.filter { it !in videoItems }
        val groups = mutableListOf<EmbeddingCallGroup>()
        if (plain.isNotEmpty()) groups += EmbeddingCallGroup(plain, options) { plain.map { job.items[it] } }
        val framed = options.copy(visionTokensPerImage = VideoSampling.VISION_TOKENS_PER_FRAME)
        for (index in videoItems) {
            val videos = job.videos.filter { it.item == index }
            groups += EmbeddingCallGroup(listOf(index), framed) { listOf(withFrames(job.items[index], videos, decoder)) }
        }
        return groups
    }

    /** [parts] with the placeholder of every video of the item replaced by that video's frames, in time order. */
    private fun withFrames(parts: List<InputData>, videos: List<VideoPart>, decoder: VideoFrameDecoder): List<InputData> {
        val maxFrames = VideoSampling.framesPerVideo(videos.size)
        val byPosition = videos.associateBy { it.position }
        return parts.flatMapIndexed { position, part ->
            val video = byPosition[position]
            if (video == null) listOf(part) else decoder.frames(video.bytes, maxFrames).map { InputData.Image(it) }
        }
    }

    /** The vectors of [groups], as [results] gives them in group order, put in the order of the request's [count] items. */
    fun assemble(count: Int, groups: List<EmbeddingCallGroup>, results: List<List<FloatArray>>): List<FloatArray> {
        val ordered = arrayOfNulls<FloatArray>(count)
        groups.forEachIndexed { g, group ->
            val vectors = results[g]
            check(vectors.size == group.itemIndices.size) { "Wrong number of vectors" }
            group.itemIndices.forEachIndexed { i, index -> ordered[index] = vectors[i] }
        }
        return ordered.map { checkNotNull(it) { "Missing vector" } }
    }
}
