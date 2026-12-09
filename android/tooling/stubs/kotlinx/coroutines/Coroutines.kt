// Minimal compile-time stubs of kotlinx.coroutines.
// They exist ONLY so `scripts/typecheck-engine.sh` can type-check the engine on a
// machine without Maven access. Never ship this file; the real library is used in the app.
package kotlinx.coroutines

interface Job {
    fun cancel()
    suspend fun join()
}

interface CoroutineContext
interface CoroutineScope {
    val coroutineContext: CoroutineContext
}

class CoroutineDispatcher : CoroutineContext

object Dispatchers {
    val IO: CoroutineDispatcher = CoroutineDispatcher()
    val Default: CoroutineDispatcher = IO
}

class SupervisorJob : Job {
    override fun cancel() {}
    override suspend fun join() {}
}

private object EmptyScope : CoroutineScope {
    override val coroutineContext: CoroutineContext = CoroutineDispatcher()
}

suspend fun delay(millis: Long) {}

suspend fun <T> coroutineScope(block: suspend CoroutineScope.() -> T): T = EmptyScope.block()

fun CoroutineScope.launch(
    context: CoroutineContext = Dispatchers.IO,
    block: suspend CoroutineScope.() -> Unit,
): Job = object : Job {
    override fun cancel() {}
    override suspend fun join() {}
}

suspend fun CoroutineScope.ensureActive() {}

fun CoroutineScope.cancel() {}
