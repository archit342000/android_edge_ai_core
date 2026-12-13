package com.aanand.edgeaicore

import android.app.ActivityManager
import android.content.Context

/** Reads the phone's total RAM, in bytes; tests replace it. */
fun interface MemoryReader {
    fun totalBytes(): Long

    companion object {
        /** The production reader: `ActivityManager.MemoryInfo.totalMem`. */
        fun of(context: Context): MemoryReader = MemoryReader {
            ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
        }
    }
}

/** A load was refused because it cannot fit; carries the room this phone has for models and the need, so a screen can show them. Nothing was unloaded. */
class MemoryShortException(val freeBytes: Long, val neededBytes: Long) :
    Exception("Not enough memory to load this model: room for about $freeBytes bytes, about $neededBytes bytes needed")

/**
 * The rule that says a model cannot be loaded. It is the one place the rule lives.
 *
 * Only total RAM and the models' own sizes are used. How much memory is free now is never read: an app cannot see the cached
 * apps Android closes to make room (since Android 5.1 other processes' memory is hidden from it), so `MemAvailable` or
 * `availMem` would be wrong on a real phone (AEAC-52, Archit's 16 GB phone). A load is refused (nothing unloaded) only when the
 * models about to load, with the need of those already loaded, cannot fit at all: total RAM less [reserveBytes] (the system's own
 * share, at least [MIN_RESERVE_BYTES], [RESERVE_FRACTION] of RAM). Every other load goes ahead, and if Android is short it closes
 * background apps or the load fails with its own reason.
 */
object MemoryPolicy {
    private const val GIB = 1024L * 1024 * 1024

    /** The least the system keeps for itself, whatever the RAM. */
    const val MIN_RESERVE_BYTES = 3L * GIB

    /** The share of RAM the system keeps for itself when that is more than [MIN_RESERVE_BYTES]. */
    const val RESERVE_FRACTION = 0.35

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
}
