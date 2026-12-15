package ir.idm.app

import ir.idm.app.data.DownloadSettings
import ir.idm.app.data.Folders
import ir.idm.app.data.MediaCategory
import ir.idm.app.data.cleanFolderName
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sorting files into Movies / Music / Download is the whole point of the category switch. */
class FoldersTest {

    @Test
    fun mimeTypeWins() {
        assertEquals(MediaCategory.VIDEO, Folders.categoryOf("video/mp4", "a.bin"))
        assertEquals(MediaCategory.MUSIC, Folders.categoryOf("audio/mpeg", "a.bin"))
        assertEquals(MediaCategory.FILES, Folders.categoryOf("application/pdf", "a.pdf"))
    }

    @Test
    fun theSuffixCoversServersThatSendOctetStream() {
        assertEquals(MediaCategory.VIDEO, Folders.categoryOf("application/octet-stream", "movie.mkv"))
        assertEquals(MediaCategory.MUSIC, Folders.categoryOf(null, "song.MP3"))
        assertEquals(MediaCategory.FILES, Folders.categoryOf("", "app.apk"))
    }

    @Test
    fun sortingOffMeansThePlainDownloadFolder() {
        val settings = DownloadSettings(sortByType = false)
        assertEquals("Download", Folders.relativeFolderFor(MediaCategory.VIDEO, settings))
    }

    @Test
    fun sortingOnUsesTheStandardRootsAndTheChosenName() {
        val settings = DownloadSettings(videoFolder = "Films", musicFolder = "Songs", filesFolder = "Stuff")
        assertEquals("Movies/Films", Folders.relativeFolderFor(MediaCategory.VIDEO, settings))
        assertEquals("Music/Songs", Folders.relativeFolderFor(MediaCategory.MUSIC, settings))
        assertEquals("Download/Stuff", Folders.relativeFolderFor(MediaCategory.FILES, settings))
    }

    @Test
    fun aFolderNameCannotEscapeItsDirectory() {
        assertEquals("etc", "../../etc".cleanFolderName())
        assertEquals("a/b", " a\\b ".cleanFolderName())
        assertEquals("", "   ".cleanFolderName())
        assertEquals("Download", Folders.relativeFolderFor(MediaCategory.FILES, DownloadSettings(filesFolder = "..")))
    }
}
