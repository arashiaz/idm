package ir.idm.app.service

import ir.idm.core.DownloadState

/**
 * What a run really ended as.
 *
 * The engine reports CANCELLED whenever its job is cancelled - pause is implemented by
 * cancelling the job too, so the service has to translate that back into PAUSED. This
 * used to be checked only in the "engine threw" branch, which is why pressing Pause
 * looked exactly like pressing Cancel.
 */
fun outcomeState(resultState: DownloadState?, paused: Boolean): DownloadState = when {
    // A finished file is never downgraded by a pause that arrived too late.
    resultState == DownloadState.COMPLETED -> DownloadState.COMPLETED
    paused -> DownloadState.PAUSED
    resultState == null -> DownloadState.CANCELLED
    else -> resultState
}
