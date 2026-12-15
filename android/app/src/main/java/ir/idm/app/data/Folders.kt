package ir.idm.app.data

import android.webkit.MimeTypeMap

/** Where a finished file belongs, decided before it is published. */
enum class MediaCategory { VIDEO, MUSIC, FILES }

/**
 * Files are sorted like ADM sorts them: video, music, everything else. The decision is a
 * pure function of (mime type, file name) so it can be tested without a phone.
 */
object Folders {

    fun categoryOf(mimeType: String?, fileName: String): MediaCategory {
        val mime = mimeType?.lowercase().orEmpty()
        if (mime.startsWith("video/")) return MediaCategory.VIDEO
        if (mime.startsWith("audio/")) return MediaCategory.MUSIC

        // Some servers send application/octet-stream for everything: fall back to the suffix.
        val extension = fileName.substringAfterLast('.', "").lowercase()
        // getSingleton() is null in host-side unit tests; the suffix sets below carry those cases.
        val guessed = runCatching {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        }.getOrNull()
        return when {
            extension in VIDEO_EXTENSIONS -> MediaCategory.VIDEO
            extension in AUDIO_EXTENSIONS -> MediaCategory.MUSIC
            guessed != null -> categoryOf(guessed, "")
            else -> MediaCategory.FILES
        }
    }

    /**
     * A MediaStore relative path such as `Movies/IDM`, or plain `Download` when the user
     * turned sorting off. Sub folder names are user input, so they are cleaned here.
     */
    fun relativeFolderFor(category: MediaCategory, settings: DownloadSettings): String {
        if (!settings.sortByType) return "Download"
        val base = when (category) {
            MediaCategory.VIDEO -> "Movies"
            MediaCategory.MUSIC -> "Music"
            MediaCategory.FILES -> "Download"
        }
        val sub = when (category) {
            MediaCategory.VIDEO -> settings.videoFolder
            MediaCategory.MUSIC -> settings.musicFolder
            MediaCategory.FILES -> settings.filesFolder
        }.cleanFolderName()
        return if (sub.isEmpty()) base else "$base/$sub"
    }

    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "avi", "mov", "m4v", "ts", "flv", "wmv", "3gp")
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma")
}

/** Keeps a user-typed folder name to one safe path segment. */
fun String.cleanFolderName(): String =
    trim()
        .replace('\\', '/')
        .split('/')
        .filter { it.isNotBlank() && it != "." && it != ".." }
        .joinToString("/")
        .take(48)
