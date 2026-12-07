package com.aanand.edgeaicore

/** Encrypts and decrypts the automatic token backup. A seam so [TokenBackupStore] can be tested without the Keystore. */
interface BackupCipher {
    /** Returns the sealed bytes (IV and ciphertext with tag); throws when it cannot encrypt. */
    fun encrypt(plain: ByteArray): ByteArray

    /** Returns the plain bytes; throws when the bytes are corrupt or the key is gone. */
    fun decrypt(sealed: ByteArray): ByteArray
}
