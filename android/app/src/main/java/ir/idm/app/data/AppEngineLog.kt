package ir.idm.app.data

import ir.idm.app.engine.EngineLog

/**
 * The app's sink for the engine: logcat for `adb`, and the in-app buffer for phones where
 * getting an `adb` shell is a project of its own (Xiaomi being the usual example).
 */
object AppEngineLog : EngineLog {
    private const val TAG = "IDM"

    override fun i(message: String) {
        android.util.Log.i(TAG, message)
        DebugLog.add("engine", message)
    }

    override fun d(message: String) {
        android.util.Log.d(TAG, message)
        DebugLog.add("engine", message)
    }
}
