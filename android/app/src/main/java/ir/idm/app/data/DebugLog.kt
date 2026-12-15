package ir.idm.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-app diagnostics.
 *
 * Not every phone gives you `adb logcat -s IDM` (MIUI, in particular, asks for a Xiaomi
 * account and a lot of patience). The engine's own log and the service's decisions are
 * mirrored here so they can be read - and copied - from the app itself.
 */
object DebugLog {

    private const val MAX_LINES = 400

    private val buffer = ArrayDeque<String>()
    private val _lines = MutableStateFlow<List<String>>(emptyList())

    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun add(tag: String, message: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(this) {
            buffer.addLast("$stamp [$tag] $message")
            while (buffer.size > MAX_LINES) buffer.removeFirst()
            _lines.value = buffer.toList()
        }
    }

    fun clear() {
        synchronized(this) {
            buffer.clear()
            _lines.value = emptyList()
        }
    }
}
