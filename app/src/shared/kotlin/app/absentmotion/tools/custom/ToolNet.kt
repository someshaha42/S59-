package app.absentmotion.tools.custom

import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Socket
import java.net.URI

class ToolStop(message: String) : Exception(message)

private val Label = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
private val LocalNames = listOf("localhost", "local", "internal", "lan", "home.arpa", "intranet", "corp", "localdomain", "home")

internal fun ipv4Literal(host: String) = host.split('.').let { parts -> parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && p.toInt() <= 255 } }

internal fun allowedHost(entry: String, local: Boolean): String? {
    val host = entry.substringBeforeLast(':', entry)
    val port = if (':' in entry) entry.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 && it != 443 } ?: return null else null
    if (host.length > 253 || host != host.lowercase() || host.any { it.code > 127 }) return null
    if (ipv4Literal(host)) return if (local) entry else null
    val labels = host.split('.')
    if (labels.size < 2 || !labels.all { Label.matches(it) } || labels.last().all(Char::isDigit) || labels.last().startsWith("0x")) return null
    if (!local && LocalNames.any { host == it || host.endsWith(".$it") }) return null
    return if (port == null) host else "$host:$port"
}

internal class Target(val host: String, val port: Int, val path: String, val url: String)

internal fun targetOf(url: String, hosts: List<String>, local: Boolean): Target {
    if (url.length > 2048 || url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) throw ToolStop("bad address")
    val uri = runCatching { URI(url) }.getOrNull() ?: throw ToolStop("bad address")
    if (!uri.scheme.equals("https", ignoreCase = true)) throw ToolStop("only https:// addresses are allowed: $url")
    if (uri.rawUserInfo != null) throw ToolStop("bad address: $url")
    val host = uri.host?.lowercase() ?: throw ToolStop("bad address: $url")
    val port = if (uri.port == -1) 443 else uri.port
    val key = if (port == 443) host else "$host:$port"
    if (key !in hosts || allowedHost(key, local) == null) throw ToolStop("this tool may not connect to $key")
    val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
    return Target(host, port, path, url)
}

internal fun publicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
    val b = address.address.map { it.toInt() and 0xFF }
    if (address is Inet4Address) return publicV4(b)
    if (address is Inet6Address) {
        if (b[0] and 0xFE == 0xFC) return false
        if (b[0] == 0xFE && b[1] and 0xC0 == 0xC0) return false
        if (b.subList(0, 10).all { it == 0 } && (b[10] == 0xFF && b[11] == 0xFF || b[10] == 0 && b[11] == 0)) return publicV4(b.subList(12, 16))
        if (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B) return b[4] == 0 && b[5] == 0 && publicV4(b.subList(12, 16))
        if (b[0] == 0x20 && b[1] == 0x02) return publicV4(b.subList(2, 6))
        if (b[0] == 0x20 && b[1] == 0x01 && (b[2] == 0x0D && b[3] == 0xB8 || b[2] == 0 && b[3] == 0)) return false
        return true
    }
    return false
}

private fun publicV4(b: List<Int>): Boolean = !(
    b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 ||
        b[0] == 100 && b[1] in 64..127 || b[0] == 169 && b[1] == 254 || b[0] == 172 && b[1] in 16..31 ||
        b[0] == 192 && b[1] == 168 || b[0] == 192 && b[1] == 0 && (b[2] == 0 || b[2] == 2) ||
        b[0] == 198 && b[1] in 18..19 || b[0] == 198 && b[1] == 51 && b[2] == 100 || b[0] == 203 && b[1] == 0 && b[2] == 113
    )

internal class ToolHttp(
    private val hosts: List<String>,
    private val local: Boolean,
    private val resolve: (String) -> List<InetAddress> = { emptyList() },
    private val open: ((InetAddress, Target) -> Socket)? = null,
    private val stopped: () -> Boolean = { false },
    private val totalMs: Long = TOTAL_MS,
) {
    fun abort() {}

    fun text(url: String, limit: Int): String {
        throw ToolStop("Network access is disabled")
    }

    fun file(url: String, limit: Long, into: File) {
        throw ToolStop("Network access is disabled")
    }

    companion object {
        const val MAX_REDIRECTS = 5
        const val TOTAL_MS = 300_000L
        const val READ_MS = 30_000
        const val CONNECT_MS = 15_000
        const val MAX_HEADER_BYTES = 32 shl 10
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
