package io.github.bluebricks7.clairvoyant.data

import java.net.URI
import java.net.URLDecoder

/** Connection details from the dashboard's QR code: clairvoyant://pair?h=HOST&p=PORT&t=TOKEN&n=NAME */
data class Pairing(val host: String, val port: Int, val token: String, val name: String = "")

object PairingParser {
  private val LINK = Regex("""clairvoyant://pair\?[^\s"'<>]+""", RegexOption.IGNORE_CASE)
  private val TOKEN = Regex("""^[A-Za-z0-9._~-]{16,128}$""")
  private val HOST = Regex("""^[A-Za-z0-9.:\[\]%_-]{1,253}$""")

  /** Accepts a raw pairing link, or any text that contains one (like the dashboard's "Copy settings"). */
  fun parse(text: String?): Pairing? {
    if (text.isNullOrBlank()) return null
    val link = LINK.find(text)?.value ?: return parseLabeled(text)
    return parseLink(link)
  }

  private fun parseLink(link: String): Pairing? {
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    if (!uri.scheme.equals("clairvoyant", ignoreCase = true)) return null
    if (!uri.host.equals("pair", ignoreCase = true)) return null
    val query = uri.rawQuery ?: return null
    val params =
        query.split('&').mapNotNull { part ->
          val i = part.indexOf('=')
          if (i <= 0) null
          else part.substring(0, i) to URLDecoder.decode(part.substring(i + 1), "UTF-8")
        }.toMap()
    return build(params["h"], params["p"], params["t"], params["n"].orEmpty())
  }

  /** "Host: 192.168.1.5\nPort: 18790\nToken: abc…" */
  private fun parseLabeled(text: String): Pairing? {
    fun field(name: String) =
        Regex("""(?im)^\s*$name\s*[:=]\s*(\S+)\s*$""").find(text)?.groupValues?.get(1)
    return build(field("host"), field("port"), field("token"), "")
  }

  private fun build(host: String?, port: String?, token: String?, name: String): Pairing? {
    val h = host?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return null
    val t = token?.trim() ?: return null
    if (!HOST.matches(h) || !TOKEN.matches(t)) return null
    val p = port?.trim()?.toIntOrNull() ?: 18790
    if (p !in 1..65535) return null
    return Pairing(h, p, t, name.take(64))
  }
}
