package app.absentmotion.ui.home

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

internal interface UpdateSource {
    val releases: String
    val https: Boolean get() = true
    val label: String? get() = null
    val signers: Set<String>? get() = null
    fun asset(tag: String, name: String): String
    fun allows(url: URI, first: Boolean): Boolean
}

internal enum class UpdateFailure { Untrusted, Connection }

internal const val MAX_REDIRECTS = 5

internal fun redirectTarget(from: URI, location: String?, source: UpdateSource): URI? = null

internal class UpdateProblem(val failure: UpdateFailure, cause: Throwable? = null) : IOException(failure.toString(), cause)

internal class TrustedHttp(private val source: UpdateSource, private val connectMs: Int = 15_000, private val readMs: Int = 30_000, private val quiet: Boolean = false) {
    fun abort() {}

    fun <T> get(url: String, headers: Map<String, String> = emptyMap(), read: (HttpURLConnection) -> T): T {
        throw UpdateProblem(UpdateFailure.Connection)
    }
}
