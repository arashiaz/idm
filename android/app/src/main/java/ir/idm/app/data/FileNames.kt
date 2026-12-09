package ir.idm.app.data

import java.net.URLDecoder

/**
 * Turns a URL into a real file name.
 *
 * CDNs hand out percent-encoded names ("Garsha%20Rezai.mp3"); keeping them as-is makes
 * the file look broken in every other app, so decode them and drop characters that
 * Android storage rejects.
 */
object FileNames {

    private val illegal = Regex("""[\\/:*?"<>|\u0000-\u001f]""")

    fun fromUrl(url: String): String {
        val raw = url.substringAfterLast('/').substringBefore('?').substringBefore('#')
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val cleaned = decoded
            .replace(illegal, "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(120)
        return when {
            cleaned.isEmpty() -> "download.bin"
            !cleaned.contains('.') -> "$cleaned.bin"
            else -> cleaned
        }
    }
}

object MimeTypes {

    fun forName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "mp4", "mkv", "webm" -> "video/mp4"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "apk" -> "application/vnd.android.package-archive"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }
}
