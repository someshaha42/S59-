package app.absentmotion.ui.home

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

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

internal fun redirectTarget(from: URI, location: String?, source: UpdateSource): URI? {
    val raw = location?.trim()?.takeIf { text -> text.isNotEmpty() && text.none { it.isWhitespace() || it.code < 0x20 || it == '\\' } } ?: return null
    val next = runCatching { from.resolve(URI(raw)) }.getOrNull() ?: return null
    if (from.scheme.equals("https", ignoreCase = true) && !next.scheme.equals("https", ignoreCase = true)) return null
    return next.takeIf { source.allows(it, first = false) }
}

internal class UpdateProblem(val failure: UpdateFailure, cause: Throwable? = null) : IOException(failure.toString(), cause)

internal class TrustedHttp(private val source: UpdateSource, private val connectMs: Int = 15_000, private val readMs: Int = 30_000, private val quiet: Boolean = false) {
    @Volatile private var current: HttpURLConnection? = null
    @Volatile private var aborted = false

    fun abort() {
        aborted = true
        current?.let { runCatching { it.disconnect() } }
    }

    fun <T> get(url: String, headers: Map<String, String> = emptyMap(), read: (HttpURLConnection) -> T): T {
        var target = runCatching { URI(url) }.getOrNull() ?: throw UpdateProblem(UpdateFailure.Untrusted)
        if (!source.allows(target, first = true)) throw UpdateProblem(UpdateFailure.Untrusted)
        app.absentmotion.platform.MobileData.check(quiet)
        repeat(MAX_REDIRECTS + 1) {
            if (aborted) throw UpdateProblem(UpdateFailure.Connection)
            val connection = target.toURL().openConnection() as HttpURLConnection
            if (source.https && connection !is HttpsURLConnection) throw UpdateProblem(UpdateFailure.Untrusted)
            current = connection
            try {
                if (aborted) throw UpdateProblem(UpdateFailure.Connection)
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = connectMs
                connection.readTimeout = readMs
                connection.setRequestProperty("User-Agent", "AbsentMotion")
                connection.setRequestProperty("Accept-Encoding", "identity")
                headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
                val code = connection.responseCode
                if (code in REDIRECTS) {
                    target = redirectTarget(target, connection.getHeaderField("Location"), source) ?: throw UpdateProblem(UpdateFailure.Untrusted)
                } else {
                    return read(connection)
                }
            } finally {
                connection.disconnect()
                current = null
            }
        }
        throw UpdateProblem(UpdateFailure.Untrusted)
    }

    private companion object {
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
