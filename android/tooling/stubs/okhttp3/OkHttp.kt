// Minimal compile-time stubs of OkHttp. See the note in the coroutines stub.
package okhttp3

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream

class HttpUrl {
    val pathSegments: List<String> = emptyList()
    override fun toString(): String = ""
}

class Request {
    val url: HttpUrl = HttpUrl()

    class Builder {
        fun url(url: String): Builder = this
        fun header(name: String, value: String): Builder = this
        fun get(): Builder = this
        fun build(): Request = Request()
    }
}

class ResponseBody {
    fun byteStream(): InputStream = ByteArrayInputStream(ByteArray(0))
    fun contentLength(): Long = -1L
}

class Response : Closeable {
    val code: Int get() = 0
    val isSuccessful: Boolean get() = false
    val body: ResponseBody? get() = null
    val request: Request = Request()
    fun header(name: String): String? = null
    override fun close() {}
}

class Call {
    fun execute(): Response = Response()
}

class OkHttpClient {
    fun newCall(request: Request): Call = Call()
}
