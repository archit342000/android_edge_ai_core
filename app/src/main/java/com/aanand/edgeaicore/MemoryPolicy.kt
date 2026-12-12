package com.aanand.edgeaicore

import android.app.ActivityManager
import android.content.Context

/** Reads the memory available to load a model into, in bytes; tests replace it. */
fun interface MemoryReader {
    fun availableBytes(): Long

    companion object {
        /**
         * The production reader: `MemAvailable` from `/proc/meminfo` (what the AEAC-52 measurement used); when that cannot be
         * read, `ActivityManager.MemoryInfo.availMem`.
         */
        fun of(context: Context): MemoryReader = MemoryReader {
            MemoryPolicy.parseMemAvailable(runCatching { java.io.File("/proc/meminfo").readText() }.getOrNull())
                ?: ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem
        }
    }
}

/** A load was refused because memory is short; carries both figures so a screen can show them. Nothing was unloaded. */
class MemoryShortException(val freeBytes: Long, val neededBytes: Long) :
    Exception("Not enough free memory to load this model: $freeBytes bytes free, about $neededBytes bytes needed")

/**
 * The rule that says memory is short before models are loaded. It is the one place the rule lives.
 *
 * Measured by AEAC-52 on an 8 GB emulator only (a chat model, Qwen3-0.6B, with EmbeddingGemma 2 740M); the figures are to be
 * re-checked on a phone. Before a load, `MemAvailable` is read and the summed expected need of the models about to load is
 * subtracted; memory is short when what is left is below [MIN_LEFT_BYTES]. A short load is refused (never a warning) and
 * nothing already loaded is unloaded.
 */
object MemoryPolicy {
    private const val GIB = 1024L * 1024 * 1024

    /** Memory that must be left after the models about to load took their expected need. */
    const val MIN_LEFT_BYTES = 5L * GIB / 2

    /** An embedding model with text only needs this multiple of its file size. */
    const val EMBEDDING_TEXT_FACTOR = 1.2

    /** An embedding model with a vision or audio backend set needs this multiple of its file size. */
    const val EMBEDDING_MEDIA_FACTOR = 2.5

    /** A chat model needs [CHAT_BASE_BYTES] plus [CHAT_FILE_FACTOR] of its file size. */
    const val CHAT_BASE_BYTES = 3L * GIB / 2
    const val CHAT_FILE_FACTOR = 0.1

    /** The memory [entry] is expected to need, in bytes. */
    fun neededBytes(entry: ModelEntry): Long = when {
        entry.kind == EntryKind.CHAT -> CHAT_BASE_BYTES + (entry.sizeBytes * CHAT_FILE_FACTOR).toLong()
        entry.inputs.image || entry.inputs.audio -> (entry.sizeBytes * EMBEDDING_MEDIA_FACTOR).toLong()
        else -> (entry.sizeBytes * EMBEDDING_TEXT_FACTOR).toLong()
    }

    /** True when [freeBytes] less the summed need of [entries] is below [MIN_LEFT_BYTES]. */
    fun isShort(freeBytes: Long, entries: List<ModelEntry>): Boolean = freeBytes - entries.sumOf(::neededBytes) < MIN_LEFT_BYTES

    /** @throws MemoryShortException (with the free and the needed bytes) when memory is short for [entries]. */
    fun check(freeBytes: Long, entries: List<ModelEntry>) {
        if (isShort(freeBytes, entries)) throw MemoryShortException(freeBytes, entries.sumOf(::neededBytes))
    }

    /** `MemAvailable` of a `/proc/meminfo` text in bytes, or null when it has none. */
    fun parseMemAvailable(meminfo: String?): Long? {
        val line = meminfo?.lineSequence()?.firstOrNull { it.startsWith("MemAvailable:") } ?: return null
        val kb = line.removePrefix("MemAvailable:").trim().removeSuffix("kB").trim().toLongOrNull() ?: return null
        return kb * 1024
    }
}
