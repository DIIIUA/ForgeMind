package com.forgemind.app.data.knowledge

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.sync.Mutex

class KnowledgeSourceStore(val directory: File) {
    fun file(hash: String): File {
        require(hash.matches(Regex("[a-f0-9]{64}")))
        return File(directory, hash)
    }
    fun verified(hash: String, bytes: Int): File? = file(hash).takeIf {
        it.isFile && it.length() == bytes.toLong() && KnowledgePolicy.sha(it.readBytes()) == hash
    }
    /** Caller holds mutationLock. Source filenames contain only a verified content hash. */
    fun put(bytes: ByteArray): String {
        require(bytes.size in 1..KnowledgePolicy.MAX_SOURCE_BYTES)
        val hash = KnowledgePolicy.sha(bytes)
        if (verified(hash, bytes.size) != null) return hash
        directory.mkdirs()
        val staged = File.createTempFile("source-", ".part", directory)
        try {
            java.io.FileOutputStream(staged).use { it.write(bytes); it.fd.sync() }
            try { Files.move(staged.toPath(), file(hash).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(staged.toPath(), file(hash).toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } finally { staged.delete() }
        check(verified(hash, bytes.size) != null)
        return hash
    }
    companion object {
        val mutationLock = Mutex()
        fun readBounded(input: InputStream, limit: Int = KnowledgePolicy.MAX_SOURCE_BYTES): ByteArray {
            require(limit >= 0)
            val out = ByteArrayOutputStream(minOf(limit, 65536))
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(out.size().toLong() + count <= limit) { "Source exceeds $limit bytes; index retained" }
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        }
    }
}
