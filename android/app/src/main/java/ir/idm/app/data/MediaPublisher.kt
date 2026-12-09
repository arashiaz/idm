package ir.idm.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/**
 * Moves a finished download out of app-private storage so the rest of the phone can
 * see it (and any player can open it).
 *
 * * Android 10+: a `MediaStore.Downloads` entry (pending until fully copied), which is
 *   what file managers and media players index.
 * * Android 8/9: the app-specific external Downloads folder, exposed through
 *   `FileProvider` because those versions cannot write to public storage without a
 *   runtime permission.
 */
object MediaPublisher {

    fun publish(context: Context, source: File, displayName: String, mimeType: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishToMediaStore(context, source, displayName, mimeType)
        } else {
            publishToAppExternal(context, source, displayName)
        }

    private fun publishToMediaStore(
        context: Context,
        source: File,
        displayName: String,
        mimeType: String,
    ): Uri? {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output, DEFAULT_BUFFER_SIZE) }
            } ?: throw IOException("cannot open $uri for writing")

            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            source.delete()
            uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun publishToAppExternal(context: Context, source: File, displayName: String): Uri? {
        val directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
        directory.mkdirs()
        val target = File(directory, displayName)
        return try {
            source.copyTo(target, overwrite = true)
            source.delete()
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        } catch (error: Exception) {
            null
        }
    }
}
