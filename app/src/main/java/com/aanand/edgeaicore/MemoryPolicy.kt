package com.aanand.edgeaicore

import android.app.ActivityManager
import android.content.Context

/** Reads the phone's memory, in bytes; tests replace it. */
fun interface MemoryReader {
    /** Memory available now (`MemAvailable`: free plus what the system can take back without killing apps). */
    fun availableBytes(): Long

    /** The phone's total RAM; a test reader that gives only [availableBytes] has a phone with exactly that much. */
    fun totalBytes(): Long = availableBytes()

    companion object {
        /**
         * The production reader: `MemAvailable` from `/proc/meminfo` (what the AEAC-52 measurement used); when that cannot be
         * read, `ActivityManager.MemoryInfo.availMem`. Total is `ActivityManager.MemoryInfo.totalMem`.
         */
        fun of(context: Context): MemoryReader = object : MemoryReader {
            private fun info() = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

            override fun availableBytes(): Long =
                MemoryPolicy.parseMemAvailable(runCatching { java.io.File("/proc/meminfo").readText() }.getOrNull()) ?: info().availMem

            override fun totalBytes(): Long = info().totalMem
        }
    }
}

/** A load was refused because it cannot fit; carries the room this phone has for models and the need, so a screen can show them. Nothing was unloaded. */
class MemoryShortException(val freeBytes: Long, val neededBytes: Long) :
    Exception("Not enough memory to load this model: room for about $freeBytes bytes, about $neededBytes bytes needed")

/**
 * The rule that says memory is short before models are loaded. It is the one place the rule lives.
 *
 * Android's "free" memory counts cached apps it kills to make room, and an app cannot read that (since Android 5.1 other
 * processes' memory is hidden from it), so `MemAvailable` is only a hint and never refuses a load by itself:
 * - **Refused** (hard, nothing unloaded) only when the models about to load, with the need of those already loaded, cannot fit
 *   at all: total RAM less [reserveBytes] (the system's own share, at least [MIN_RESERVE_BYTES], [RESERVE_FRACTION] of RAM).
 * - **Warned** when the need is more than `MemAvailable` less [warnMarginBytes]: Android may close background apps to make
 *   room, and the load still goes ahead.
 * Measured by AEAC-52 on an 8 GB emulator (Qwen3-0.6B with EmbeddingGemma 2 740M) and checked against a 16 GB phone.
 */
object MemoryPolicy {
    private const val GIB = 1024L * 1024 * 1024

    /** The least the system keeps for itself, whatever the RAM. */
    const val MIN_RESERVE_BYTES = 3L * GIB

    /** The share of RAM the system keeps for itself when that is more than [MIN_RESERVE_BYTES]. */
    const val RESERVE_FRACTION = 0.35

    /** The least that must be left of `MemAvailable` before a warning shows. */
    const val MIN_WARN_MARGIN_BYTES = GIB

    /** The share of RAM that must be left of `MemAvailable` before a warning shows, when more than [MIN_WARN_MARGIN_BYTES]. */
    const val WARN_MARGIN_FRACTION = 0.08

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

    /** What the system keeps for itself on a phone with [totalBytes] of RAM. */
    fun reserveBytes(totalBytes: Long): Long = maxOf(MIN_RESERVE_BYTES, (totalBytes * RESERVE_FRACTION).toLong())

    /** What must be left of `MemAvailable` after a load before no warning shows. */
    fun warnMarginBytes(totalBytes: Long): Long = maxOf(MIN_WARN_MARGIN_BYTES, (totalBytes * WARN_MARGIN_FRACTION).toLong())

    /** What models may use in all on a phone with [totalBytes] of RAM. */
    fun budgetBytes(totalBytes: Long): Long = totalBytes - reserveBytes(totalBytes)

    /** What is left to load into once [loaded] (models already loaded) took their need; never below zero. */
    fun roomBytes(totalBytes: Long, loaded: List<ModelEntry>): Long = (budgetBytes(totalBytes) - loaded.sumOf(::neededBytes)).coerceAtLeast(0)

    /** True when [entries] cannot fit at all beside [loaded] on a phone with [totalBytes] of RAM. */
    fun cannotFit(totalBytes: Long, loaded: List<ModelEntry>, entries: List<ModelEntry>): Boolean =
        entries.sumOf(::neededBytes) > roomBytes(totalBytes, loaded)

    /** @throws MemoryShortException (with the room and the needed bytes) when [entries] cannot fit beside [loaded]. */
    fun check(totalBytes: Long, loaded: List<ModelEntry>, entries: List<ModelEntry>) {
        if (cannotFit(totalBytes, loaded, entries)) throw MemoryShortException(roomBytes(totalBytes, loaded), entries.sumOf(::neededBytes))
    }

    /** True when [entries] need more than [availableBytes] less the margin: Android may have to close background apps. */
    fun warns(availableBytes: Long, totalBytes: Long, entries: List<ModelEntry>): Boolean =
        entries.sumOf(::neededBytes) > availableBytes - warnMarginBytes(totalBytes)

    /** `MemAvailable` of a `/proc/meminfo` text in bytes, or null when it has none. */
    fun parseMemAvailable(meminfo: String?): Long? {
        val line = meminfo?.lineSequence()?.firstOrNull { it.startsWith("MemAvailable:") } ?: return null
        val kb = line.removePrefix("MemAvailable:").trim().removeSuffix("kB").trim().toLongOrNull() ?: return null
        return kb * 1024
    }
}
