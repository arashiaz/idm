package ir.idm.app.ui

import androidx.annotation.StringRes
import ir.idm.app.R
import ir.idm.core.DownloadState

/**
 * Keeps a Latin/digit run in reading order inside an RTL paragraph.
 * Without the isolate, "6.42 MB/s · peak 4 conns" renders as
 * "MB/s · peak 4 conns 6.42" because the bidi algorithm reorders the units.
 */
internal fun ltr(text: String): String = "\u2066" + text + "\u2069"

/** `00:07` under an hour (same shape as ADM's stopwatch), `1:02:03` above it. */
internal fun formatDuration(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    val rest = seconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, rest)
    } else {
        "%02d:%02d".format(minutes, rest)
    }
}

/** `02:30` from minutes since midnight. */
internal fun formatMinute(minute: Int): String {
    val safe = ((minute % 1440) + 1440) % 1440
    return "%02d:%02d".format(safe / 60, safe % 60)
}

internal fun formatMegabytes(bytes: Long): String = "%.1f MB".format(bytes / 1e6)

/** `APK`, `MKV`, … for the little badge on a card. Empty for names without a suffix. */
internal fun extensionOf(name: String): String =
    name.substringAfterLast('.', "").take(4).uppercase()

/** The word a user sees for a state, in their language. */
@StringRes
internal fun statusRes(state: String): Int = when (state) {
    DownloadState.QUEUED.name -> R.string.status_queued
    DownloadState.RUNNING.name -> R.string.status_running
    DownloadState.PAUSED.name -> R.string.status_paused
    DownloadState.COMPLETED.name -> R.string.status_completed
    DownloadState.FAILED.name -> R.string.status_failed
    else -> R.string.status_cancelled
}
