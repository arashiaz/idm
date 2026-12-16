package ir.idm.app

import ir.idm.app.engine.ResumePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression for the device log where a resume started from zero and the card's progress went
 * backwards (5.4MB -> 1.1MB): a valid chunk plan must be reused whenever the bytes still match.
 */
class ResumePolicyTest {

    private fun check(
        entryLength: Long? = 10_000L,
        nowLength: Long? = 10_000L,
        entryValidator: String? = "\"abc\"",
        nowValidator: String? = "\"abc\"",
        partLength: Long? = 10_000L,
        planSize: Int = 4,
    ) = ResumePolicy.check(entryLength, nowLength, entryValidator, nowValidator, partLength, planSize)

    @Test
    fun aMatchingPlanIsUsable() {
        assertEquals(ResumePolicy.Verdict.Usable, check())
    }

    @Test
    fun aRedirectDoesNotMatterBecauseTheUrlIsNotPartOfTheDecision() {
        // Same length, same validator, part file intact: the only difference was the URL.
        assertEquals(ResumePolicy.Verdict.Usable, check())
    }

    @Test
    fun aDifferentLengthIsRefused() {
        assertEquals(ResumePolicy.Verdict.LengthChanged, check(nowLength = 10_001L))
        assertEquals(ResumePolicy.Verdict.LengthChanged, check(entryLength = null))
    }

    @Test
    fun aDifferentETagIsRefusedButAMissingOneIsNot() {
        assertEquals(
            ResumePolicy.Verdict.ValidatorChanged("\"abc\"", "\"def\""),
            check(nowValidator = "\"def\""),
        )
        // Servers without ETag/Last-Modified send neither; length has to carry the decision.
        assertEquals(ResumePolicy.Verdict.Usable, check(entryValidator = null, nowValidator = null))
    }

    @Test
    fun aLostOrTruncatedPartFileIsRefused() {
        assertEquals(
            ResumePolicy.Verdict.PartFileMissing(10_000L, null),
            check(partLength = null),
        )
        assertEquals(
            ResumePolicy.Verdict.PartFileMissing(10_000L, 5_000L),
            check(partLength = 5_000L),
        )
    }

    @Test
    fun anEmptyPlanIsRefused() {
        assertEquals(ResumePolicy.Verdict.EmptyPlan, check(planSize = 0))
    }
}
