package app.absentmotion.tools.custom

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
