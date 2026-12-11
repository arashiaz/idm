package ir.idm.app.engine

/**
 * Logging seam.
 *
 * The engine is pure JVM code and is exercised in unit tests on the host, where
 * `android.util.Log` would either explode or be silently dropped. Everything the engine
 * wants to say goes through this interface so tests can stay silent and production can
 * keep using logcat under the `IDM` tag.
 */
interface EngineLog {
    fun i(message: String)
    fun d(message: String)

    object None : EngineLog {
        override fun i(message: String) = Unit
        override fun d(message: String) = Unit
    }
}

/** Production sink: `adb logcat -s IDM`. */
object AndroidEngineLog : EngineLog {
    private const val TAG = "IDM"

    override fun i(message: String) {
        android.util.Log.i(TAG, message)
    }

    override fun d(message: String) {
        android.util.Log.d(TAG, message)
    }
}
