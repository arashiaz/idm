package ir.idm.app.engine

import java.io.File
import java.security.MessageDigest

/**
 * One sequential read of the finished file, so "it downloaded" can be turned into
 * "and the bytes on disk are exactly the bytes the server sent".
 *
 * Hashing while writing is not possible here: workers write at arbitrary offsets in
 * parallel, and SHA-256 is a chain, not a Merkle tree. The verification pass reads the
 * `.part` file once from start to end right before it is published - local I/O, roughly
 * one order of magnitude faster than the network that produced it.
 */
object Sha256 {

    fun of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }
}
