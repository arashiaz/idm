package ir.idm.app.data

/**
 * How many sockets one download may open when several are running.
 *
 * The user's setting is a budget for the whole link, not per download: two downloads at eight
 * connections each would be sixteen sockets on one mobile connection, which measured as a
 * crawl. Pure so the rule can be tested.
 */
object ConnectionBudget {

    fun perDownload(maxConnections: Int, running: Int, minimum: Int = DownloadSettings.MIN_CONNECTIONS): Int {
        val jobs = running.coerceAtLeast(1)
        val share = maxConnections / jobs
        return share
            .coerceAtLeast(minimum)
            .coerceAtMost(maxConnections.coerceAtLeast(minimum))
    }
}
