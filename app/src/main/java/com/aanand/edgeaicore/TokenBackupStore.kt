package com.aanand.edgeaicore

import android.util.Log
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The automatic token backup file: the token map as JSON, sealed by a [BackupCipher]. Plain Kotlin so it is unit-tested with
 * a fake cipher. It never writes plaintext: when the cipher fails, the write is skipped and an old file is removed. A
 * failure never reaches the caller (prefs are the primary store); logs carry no token text.
 *
 * File layout: [VERSION] byte, then the cipher's output. A file that does not start with [VERSION] is read as the legacy
 * plaintext JSON and rewritten sealed by [migrate].
 */
class TokenBackupStore(private val file: File, private val cipher: BackupCipher) {

    /**
     * Seals [json] and replaces the file atomically. On any failure the write is skipped and an existing file (an older
     * backup or a legacy plaintext one) is removed, so nothing stale or readable lingers. Returns whether the file was written.
     * Runs on the caller's thread (under `TokenManager`'s lock); the first call creates the Keystore key.
     */
    fun write(json: String): Boolean {
        val sealed = try {
            byteArrayOf(VERSION) + cipher.encrypt(json.toByteArray(Charsets.UTF_8))
        } catch (e: Throwable) {
            Log.e(TAG, "Could not encrypt the token backup; skipping it", e)
            delete()
            return false
        }
        val temp = File(file.parentFile, file.name + TEMP_SUFFIX)
        try {
            temp.writeBytes(sealed)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save the token backup", e)
            temp.delete()
            delete()
            return false
        }
    }

    /** Returns the stored JSON, or null when the file is missing, empty, corrupt or cannot be decrypted. No side effects. */
    fun read(): String? = readState()?.json

    /** Rewrites a legacy plaintext file sealed. Runs once from `TokenManager`'s constructor, before the instance is shared. Does nothing for a missing, unreadable or already sealed file. */
    fun migrate() {
        val state = readState() ?: return
        if (state.legacy) write(state.json)
    }

    private class State(val json: String, val legacy: Boolean)

    private fun readState(): State? {
        val bytes = try {
            if (!file.exists()) return null
            file.readBytes()
        } catch (e: Exception) {
            Log.e(TAG, "Error reading the token backup", e)
            return null
        }
        if (bytes.isEmpty()) return null
        if (bytes[0] == VERSION) {
            return try {
                State(String(cipher.decrypt(bytes.copyOfRange(1, bytes.size)), Charsets.UTF_8), legacy = false)
            } catch (e: Throwable) {
                Log.e(TAG, "Could not decrypt the token backup", e)
                null
            }
        }
        val text = String(bytes, Charsets.UTF_8)
        return if (text.trimStart().startsWith("{")) State(text, legacy = true) else {
            Log.e(TAG, "The token backup has an unknown format")
            null
        }
    }

    private fun delete() {
        try {
            Files.deleteIfExists(file.toPath())
        } catch (e: Exception) {
            Log.e(TAG, "Could not remove the old token backup", e)
        }
    }

    companion object {
        private const val TAG = "TokenBackupStore"
        private const val TEMP_SUFFIX = ".tmp"

        /** First byte of a sealed file. Plain JSON starts with '{' or whitespace, never this. */
        const val VERSION: Byte = 0x01
    }
}
