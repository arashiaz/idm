package ir.idm.app.data

/**
 * Browsers share text like "Kung-Fu-Animal (2026) https://example.com/f.apk - Chrome",
 * and users paste whole paragraphs. The manager only needs the first usable link.
 */
object UrlExtractor {

    private val URL_PATTERN = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val TRAILING = charArrayOf('.', ',', ';', ')', ']', '}', '"', '\'', '>', '\u00BB')

    /**
     * Every distinct http(s) link in the text, in order. The first one is the download
     * itself; the rest are treated as mirrors of the same file.
     */
    fun allUrls(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return URL_PATTERN.findAll(text)
            .map { it.value.trimEnd(*TRAILING) }
            .filter { it.substringAfter("://", "").isNotBlank() }
            .distinct()
            .toList()
    }

    fun firstUrl(text: String?): String? {
        val raw = text?.let { URL_PATTERN.find(it)?.value } ?: return null
        val cleaned = raw.trimEnd(*TRAILING)
        val schemeEnd = cleaned.indexOf("://")
        if (schemeEnd < 0 || cleaned.length - schemeEnd <= 3) return null
        return cleaned
    }
}
