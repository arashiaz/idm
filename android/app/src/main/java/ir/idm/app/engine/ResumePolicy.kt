package ir.idm.app.engine

/**
 * Whether a saved chunk plan may be reused for the file we are about to download.
 *
 * Pure and tested, because getting it wrong is invisible: the download still completes, it
 * just silently starts from byte zero (the device log showed exactly that - 5.4MB of progress
 * thrown away on one resume). The URL is deliberately *not* part of the decision: a redirect
 * changes it while the bytes stay the same, and the row already identifies the download.
 */
object ResumePolicy {

    /** Why a journal was rejected, for the diagnostics log. */
    sealed interface Verdict {
        data object Usable : Verdict
        data object NoEntry : Verdict
        data object EmptyPlan : Verdict
        data object LengthChanged : Verdict

        /** Either side missing means "no validator" and is acceptable. */
        data class ValidatorChanged(val was: String?, val now: String?) : Verdict
        data class PartFileMissing(val expected: Long?, val actual: Long?) : Verdict
    }

    fun check(
        entryLength: Long?,
        nowLength: Long?,
        entryValidator: String?,
        nowValidator: String?,
        partFileLength: Long?,
        planSize: Int,
    ): Verdict = when {
        planSize == 0 -> Verdict.EmptyPlan
        entryLength == null || entryLength != nowLength -> Verdict.LengthChanged
        entryValidator != null && nowValidator != null && entryValidator != nowValidator ->
            Verdict.ValidatorChanged(entryValidator, nowValidator)
        // preallocate() gives the part file the full length; anything else means we lost it.
        nowLength == null || partFileLength != nowLength -> Verdict.PartFileMissing(nowLength, partFileLength)
        else -> Verdict.Usable
    }
}
