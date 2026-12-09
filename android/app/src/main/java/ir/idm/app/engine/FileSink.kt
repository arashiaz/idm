package ir.idm.app.engine

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Positional writes into a `.part` file.
 *
 * `FileChannel.write(buffer, position)` lets several workers write different
 * offsets at the same time without a mutex and without seek races - this is the
 * Android equivalent of `os.pwrite` in the reference engine.
 */
class FileSink(val file: File) : Closeable {
    private val randomAccess = RandomAccessFile(file, "rw")
    private val channel: FileChannel = randomAccess.channel

    /** Make the file exactly [length] bytes so offsets are addressable up front. */
    fun preallocate(length: Long?) {
        if (length == null || length <= 0) return
        if (randomAccess.length() != length) {
            randomAccess.setLength(length)
        }
    }

    fun size(): Long = randomAccess.length()

    fun write(data: ByteArray, offset: Long, length: Int = data.size): Int =
        channel.write(ByteBuffer.wrap(data, 0, length), offset)

    fun flush() {
        channel.force(false)
    }

    override fun close() {
        try {
            channel.force(true)
        } finally {
            channel.close()
            randomAccess.close()
        }
    }
}
