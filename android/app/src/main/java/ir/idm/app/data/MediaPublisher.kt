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

    fun publish(
        context: Context,
        source: File,
        displayName: String,
        mimeType: String,
        relativeFolder: String = "Download",
        category: MediaCategory = MediaCategory.FILES,
    ): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishToMediaStore(context, source, displayName, mimeType, relativeFolder, category)
        } else {
            publishToAppExternal(context, source, displayName, relativeFolder)
        }

    /** Video goes to the video collection, music to audio, everything else to Downloads. */
    private fun collectionFor(category: MediaCategory): Uri = when (category) {
        MediaCategory.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        MediaCategory.MUSIC -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        MediaCategory.FILES -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    private fun publishToMediaStore(
        context: Context,
        source: File,
        displayName: String,
        mimeType: String,
        relativeFolder: String,
        category: MediaCategory,
    ): Uri? {
        val resolver = context.contentResolver
        val collection = collectionFor(category)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeFolder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output, DEFAULT_BUFFER_SIZE) }
            } ?: throw IOException("cannot open $uri for writing")

            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            source.delete()
            uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun publishToAppExternal(
        context: Context,
        source: File,
        displayName: String,
        relativeFolder: String,
    ): Uri? {
        val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
        // Pre-Q has no MediaStore relative paths: mirror the folder structure under our dir.
        val directory = File(root, relativeFolder).apply { mkdirs() }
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
