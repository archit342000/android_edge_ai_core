package com.aanand.edgeaicore

import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TokenBackupStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** AES-GCM with an in-memory key: the same layout as the Keystore cipher (IV, then ciphertext and tag). */
    private class MemoryCipher(keyBytes: ByteArray = ByteArray(32) { it.toByte() }) : BackupCipher {
        private val key = SecretKeySpec(keyBytes, "AES")
        override fun encrypt(plain: ByteArray): ByteArray {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return iv + c.doFinal(plain)
        }
        override fun decrypt(sealed: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
            return c.doFinal(sealed, 12, sealed.size - 12)
        }
    }

    private class FailingCipher : BackupCipher {
        override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("keystore down")
        override fun decrypt(sealed: ByteArray): ByteArray = throw IllegalStateException("keystore down")
    }

    private val token = "secret-token-1234"
    private val json = """{"manual_1":"$token"}"""

    private fun file() = File(tmp.root, "auth_tokens_backup.json")

    @Test
    fun roundTrip() {
        val store = TokenBackupStore(file(), MemoryCipher())
        assertTrue(store.write(json))
        assertEquals(json, store.read())
    }

    @Test
    fun migrateLeavesASealedFileUntouched() {
        val store = TokenBackupStore(file(), MemoryCipher())
        store.write(json)
        val before = file().readBytes()
        store.migrate()
        org.junit.Assert.assertArrayEquals(before, file().readBytes())
    }

    @Test
    fun fileHoldsNoPlaintext() {
        TokenBackupStore(file(), MemoryCipher()).write(json)
        val text = String(file().readBytes(), Charsets.ISO_8859_1)
        assertFalse(text.contains(token))
        assertFalse(text.contains("manual_1"))
        assertEquals(TokenBackupStore.VERSION, file().readBytes()[0])
    }

    @Test
    fun twoWritesOfTheSameJsonDiffer() {
        val store = TokenBackupStore(file(), MemoryCipher())
        store.write(json)
        val first = file().readBytes()
        store.write(json)
        assertFalse(first.contentEquals(file().readBytes()))
    }

    @Test
    fun legacyPlaintextIsReadAndMigratedToEncrypted() {
        file().writeText(json)
        val store = TokenBackupStore(file(), MemoryCipher())
        assertEquals(json, store.read())
        assertEquals("read has no side effects", json, file().readText())
        store.migrate()
        assertFalse(String(file().readBytes(), Charsets.ISO_8859_1).contains(token))
        assertEquals(json, store.read())
    }

    @Test
    fun legacyFileWithLeadingWhitespaceStillMigrates() {
        file().writeText("\n  $json")
        val store = TokenBackupStore(file(), MemoryCipher())
        store.migrate()
        assertEquals(TokenBackupStore.VERSION, file().readBytes()[0])
        assertEquals("\n  $json", store.read())
    }

    @Test
    fun corruptTruncatedOrWrongKeyGivesNull() {
        val store = TokenBackupStore(file(), MemoryCipher())
        store.write(json)
        val good = file().readBytes()
        file().writeBytes(good.copyOf(good.size - 5))
        assertNull(store.read())
        file().writeBytes(good)
        assertNull(TokenBackupStore(file(), MemoryCipher(ByteArray(32) { 9 })).read())
        file().writeBytes(byteArrayOf(TokenBackupStore.VERSION, 1, 2))
        assertNull(store.read())
    }

    @Test
    fun aSealedFileIsNeverParsedAsJson() {
        file().writeBytes(byteArrayOf(TokenBackupStore.VERSION) + json.toByteArray())
        assertNull(TokenBackupStore(file(), MemoryCipher()).read())
    }

    @Test
    fun emptyOrMissingFileGivesNull() {
        val store = TokenBackupStore(file(), MemoryCipher())
        assertNull(store.read())
        file().writeBytes(ByteArray(0))
        assertNull(store.read())
        file().writeText("not json at all")
        assertNull(store.read())
    }

    @Test
    fun encryptFailureWritesNothingAndRemovesAnExistingFile() {
        val path = file()
        TokenBackupStore(path, MemoryCipher()).write(json)
        assertTrue(path.exists())
        assertFalse(TokenBackupStore(path, FailingCipher()).write(json))
        assertFalse(path.exists())
        assertEquals(listOf<String>(), tmp.root.list()!!.toList())
    }

    @Test
    fun migrateWithAFailingCipherRemovesTheLegacyPlaintext() {
        file().writeText(json)
        TokenBackupStore(file(), FailingCipher()).migrate()
        assertFalse(file().exists())
    }

    @Test
    fun cipherFailureNeverPropagates() {
        val store = TokenBackupStore(file(), FailingCipher())
        store.write(json)
        file().writeBytes(byteArrayOf(TokenBackupStore.VERSION, 1, 2, 3))
        assertNull(store.read())
        store.migrate()
    }

    @Test
    fun aFailedWriteRemovesThePreviousFile() {
        val store = TokenBackupStore(file(), MemoryCipher())
        store.write(json)
        // A directory where the temp file goes makes the write fail before the move.
        File(tmp.root, "auth_tokens_backup.json.tmp").mkdir()
        assertFalse(store.write("""{"other":"value"}"""))
        // The failed write removes the file instead of leaving a stale (possibly revoked) token behind.
        assertFalse(file().exists())
        assertNull(store.read())
    }
}
