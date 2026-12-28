package com.aanand.edgeaicore

import dev.architanand.courier.SourceRosterStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Keeps the newest verified roster document across restarts, so a rollback is refused after the app was killed. The
 * document is signed and public: it holds no secret. Kept in the app's no-backup directory. Written atomically.
 */
class FileSourceRosterStore(private val file: File) : SourceRosterStore {
    @Synchronized
    @Throws(IOException::class)
    override fun load(): ByteArray? = if (file.isFile) file.readBytes() else null

    @Synchronized
    @Throws(IOException::class)
    override fun save(document: ByteArray) {
        val directory = file.absoluteFile.parentFile ?: throw IOException("the roster file has no directory")
        directory.mkdirs()
        val tmp = File(directory, ".${file.name}.tmp")
        try {
            tmp.writeBytes(document)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }
}
