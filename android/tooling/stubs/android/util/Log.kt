// Compile-time stub for the one Android API the engine uses. See the note in the
// coroutines stub: only for `scripts/typecheck-engine.sh`.
package android.util

object Log {
    fun d(tag: String, msg: String): Int = 0
    fun i(tag: String, msg: String): Int = 0
    fun w(tag: String, msg: String): Int = 0
    fun e(tag: String, msg: String): Int = 0
}
