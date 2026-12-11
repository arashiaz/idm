package ir.idm.app.engine

import java.io.File
import java.io.IOException

/** Thrown before a single byte is fetched when the target volume cannot hold the file. */
class InsufficientSpaceException(
    val requiredBytes: Long,
    val availableBytes: Long,
) : IOException("not enough space: need $requiredBytes bytes, $availableBytes available")

/**
 * Free-space reading, isolated behind an interface so the engine's guard can be tested
 * without actually filling a disk (which no CI runner would appreciate).
 */
fun interface DiskProbe {
    fun availableBytes(directory: File): Long
}

object StatFsProbe : DiskProbe {
    override fun availableBytes(directory: File): Long =
        android.os.StatFs(directory.absolutePath).availableBytes
}
