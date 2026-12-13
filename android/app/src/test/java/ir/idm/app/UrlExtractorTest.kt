package ir.idm.app

import ir.idm.app.data.UrlExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UrlExtractorTest {

    @Test
    fun takesTheLinkOutOfAShareBlob() {
        val shared = "Kung-Fu-Animal (2026) — https://dl.example.com/f.apk — Chrome"
        assertEquals("https://dl.example.com/f.apk", UrlExtractor.firstUrl(shared))
    }

    @Test
    fun trimsTrailingPunctuation() {
        assertEquals("https://example.com/a.mp4", UrlExtractor.firstUrl("see (https://example.com/a.mp4)."))
        assertEquals("https://example.com/a.mp4", UrlExtractor.firstUrl("<https://example.com/a.mp4>"))
    }

    @Test
    fun keepsQueryStringsIntact() {
        assertEquals(
            "https://example.com/get?id=42&token=abc",
            UrlExtractor.firstUrl("https://example.com/get?id=42&token=abc"),
        )
    }

    @Test
    fun collectsEveryDistinctLinkAsAPotentialMirror() {
        val text = "https://a.example/f.bin https://b.example/f.bin\nhttps://a.example/f.bin"
        assertEquals(listOf("https://a.example/f.bin", "https://b.example/f.bin"), UrlExtractor.allUrls(text))
    }

    @Test
    fun refusesTextWithoutALink() {
        assertNull(UrlExtractor.firstUrl(null))
        assertNull(UrlExtractor.firstUrl(""))
        assertNull(UrlExtractor.firstUrl("no link here"))
        assertNull(UrlExtractor.firstUrl("ftp://example.com/file"))
    }
}
