package ir.idm.app.data

/**
 * A download window, e.g. 02:00 to 06:00, because that is when mobile operators give
 * their data away. Minutes since midnight, and the window may cross midnight.
 *
 * Pure on purpose: [isOpen] and [minutesUntilOpen] take "now" as a number so the rules
 * can be tested without a clock, an alarm or Android.
 */
data class Schedule(
    val enabled: Boolean = false,
    val startMinute: Int = 2 * 60,
    val endMinute: Int = 6 * 60,
) {
    fun sanitized(): Schedule = copy(
        startMinute = startMinute.coerceIn(0, 1439),
        endMinute = endMinute.coerceIn(0, 1439),
    )

    /** Empty window means "always": an accidental 00:00-00:00 must not block everything. */
    private val alwaysOpen: Boolean
        get() = !enabled || startMinute == endMinute

    fun isOpen(nowMinute: Int): Boolean {
        if (alwaysOpen) return true
        val now = nowMinute.coerceIn(0, 1439)
        return if (startMinute < endMinute) {
            now >= startMinute && now < endMinute
        } else {
            now >= startMinute || now < endMinute
        }
    }

    /** How long until the window opens; 0 when it is open right now. */
    fun minutesUntilOpen(nowMinute: Int): Int {
        if (isOpen(nowMinute)) return 0
        val now = nowMinute.coerceIn(0, 1439)
        return ((startMinute - now) + 1440) % 1440
    }
}
